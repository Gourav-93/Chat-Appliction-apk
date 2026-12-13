// Owns the authenticated SignalR lifecycle and dispatches events for the current session.
package com.example.sandesh.data.auth

import com.example.sandesh.model.SharedLocation


import com.example.sandesh.data.auth.SessionSignalRClient.Event
import com.example.sandesh.data.auth.SessionSignalRClient.StartOutcome
import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.MessageMutationResult
import com.example.sandesh.data.messages.MessageSendResult
import com.example.sandesh.model.ChatActivityEvent
import com.example.sandesh.model.ChatActivitySnapshot
import com.example.sandesh.model.UserPresencePayload
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val DefaultReconnectDelaysMillis = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L)

internal enum class SessionSignalRConnectionState {
    Connecting,
    Connected,
    Reconnecting,
    Disconnected
}

internal data class ContentRevision(val version: Long = 0L, val sensitiveVersion: Long = 0L)

internal enum class SessionRevalidation {
    Active,
    Unauthorized,
    TemporaryFailure,
    InvalidBearer
}

internal class SessionSignalROwner(
    val userId: String,
    val accessToken: String,
    val backendOrigin: String,
    val allowLocalDebugHttp: Boolean
) {
    fun matches(other: SessionSignalROwner): Boolean =
        userId == other.userId &&
                accessToken == other.accessToken &&
                backendOrigin == other.backendOrigin &&
                allowLocalDebugHttp == other.allowLocalDebugHttp

    override fun toString(): String = "SessionSignalROwner(userId=<redacted>, backendOrigin=<redacted>)"
}

internal interface SessionSignalRConnection {
    suspend fun start(): StartOutcome
    suspend fun requestMessages(
        conversationId: Int,
        pageNumber: Int,
        pageSize: Int
    ): MessageHistoryResult
    // Default implementations preserve existing test fakes.
    fun setContentListener(listener: (Boolean) -> Unit) = Unit
    fun setActivityListener(listener: (ChatActivityEvent) -> Unit) = Unit
    suspend fun authorizePrivacy(token: String): Boolean = false
    suspend fun markDelivered(id: Int): Boolean = false
    suspend fun markPrivateDelivered(token: String): Boolean = false
    suspend fun markRead(id: Int): Boolean = false
    suspend fun setTyping(id: Int, typing: Boolean): Boolean = false
    suspend fun getPresence(userId: String): UserPresencePayload? = null
    suspend fun sendTextMessage(conversationId: Int, text: String, clientMessageId: UUID): MessageSendResult =
        MessageSendResult.Disconnected
    suspend fun sendTextMessage(
        conversationId: Int, text: String, clientMessageId: UUID, replyToMessageId: Int?
    ): MessageSendResult = if (replyToMessageId == null) {
        sendTextMessage(conversationId, text, clientMessageId)
    } else MessageSendResult.Disconnected
    suspend fun sendMediaMessage(conversationId: Int, text: String, clientMessageId: UUID, replyToMessageId: Int?,
                                 attachmentIds: List<String>, location: SharedLocation?): MessageSendResult = MessageSendResult.Disconnected
    suspend fun editMessage(messageId: Int, text: String): MessageMutationResult = MessageMutationResult.Disconnected
    suspend fun deleteMessage(messageId: Int, forEveryone: Boolean): MessageMutationResult = MessageMutationResult.Disconnected
    suspend fun close()
}

internal fun interface SessionSignalRConnectionFactory {
    fun create(
        owner: SessionSignalROwner,
        onEvent: (Event) -> Unit
    ): SessionSignalRConnection
}

private object DefaultSessionSignalRConnectionFactory : SessionSignalRConnectionFactory {
    override fun create(
        owner: SessionSignalROwner,
        onEvent: (Event) -> Unit
    ): SessionSignalRConnection {
        val client = SessionSignalRClient(
            backendOrigin = owner.backendOrigin,
            accessToken = owner.accessToken,
            allowLocalDebugHttp = owner.allowLocalDebugHttp
        ) { _, event ->
            onEvent(event)
        }
        return object : SessionSignalRConnection {
            override suspend fun start(): StartOutcome = client.start()

            override suspend fun requestMessages(
                conversationId: Int,
                pageNumber: Int,
                pageSize: Int
            ): MessageHistoryResult = client.requestMessages(
                conversationId, pageNumber, pageSize
            )

            override fun setContentListener(listener: (Boolean) -> Unit) = client.setContentListener(listener)
            override fun setActivityListener(listener: (ChatActivityEvent) -> Unit) = client.setActivityListener(listener)
            override suspend fun authorizePrivacy(token: String) = client.authorizePrivacy(token)
            override suspend fun markDelivered(id: Int) = client.markDelivered(id)
            override suspend fun markPrivateDelivered(token: String) = client.markPrivateDelivered(token)
            override suspend fun markRead(id: Int) = client.markRead(id)
            override suspend fun setTyping(id: Int, typing: Boolean) = client.setTyping(id, typing)
            override suspend fun getPresence(userId: String) = client.getPresence(userId)

            override suspend fun sendTextMessage(conversationId: Int, text: String, clientMessageId: UUID) =
                client.sendTextMessage(conversationId, text, clientMessageId)
            override suspend fun sendTextMessage(
                conversationId: Int, text: String, clientMessageId: UUID, replyToMessageId: Int?
            ) = client.sendTextMessage(conversationId, text, clientMessageId, replyToMessageId)
            override suspend fun sendMediaMessage(conversationId: Int, text: String, clientMessageId: UUID, replyToMessageId: Int?,
                                                  attachmentIds: List<String>, location: SharedLocation?) =
                client.sendTextMessage(conversationId, text, clientMessageId, replyToMessageId, attachmentIds, location)
            override suspend fun editMessage(messageId: Int, text: String) = client.editMessage(messageId, text)
            override suspend fun deleteMessage(messageId: Int, forEveryone: Boolean) =
                client.deleteMessage(messageId, forEveryone)

            override suspend fun close() {
                client.close()
            }
        }
    }
}

/**
 * Owns exactly one authenticated SignalR transport. Each transport is single-use, so a reconnect
 * first revalidates the JWT and then creates a fresh transport.
 */
internal class SessionSignalRCoordinator(
    private val revalidate: suspend (String) -> SessionRevalidation,
    private val onSessionReplaced: (SessionSignalROwner) -> Unit,
    private val onAuthenticationFailure: (SessionSignalROwner) -> Unit,
    private val connectionFactory: SessionSignalRConnectionFactory =
        DefaultSessionSignalRConnectionFactory,
    reconnectDelaysMillis: LongArray = DefaultReconnectDelaysMillis,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onMessageDeleted: (SessionSignalROwner, Int, Int) -> Unit = { _, _, _ -> },
) {
    private val reconnectDelays = reconnectDelaysMillis.copyOf()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lifecycleLock = Any()
    private val historyMutex = Mutex()
    private val sendMutex = Mutex()
    private val mutationMutex = Mutex()
    private val mutableContentRevision = MutableStateFlow(ContentRevision())
    val contentRevision = mutableContentRevision.asStateFlow()
    private val mutableActivity = MutableStateFlow(ChatActivitySnapshot())
    val activity = mutableActivity.asStateFlow()
    private val mutableState = MutableStateFlow(SessionSignalRConnectionState.Disconnected)

    private var generation = 0L
    private var owner: SessionSignalROwner? = null
    private var lifecycleJob: Job? = null
    private var activeConnection: SessionSignalRConnection? = null
    private var activeConnectionGeneration = 0L
    private val failedDeliveryIds = LinkedHashSet<Int>()

    val state = mutableState.asStateFlow()

    init {
        require(reconnectDelays.all { it >= 0L }) { "Reconnect delays must not be negative." }
    }

    fun bind(newOwner: SessionSignalROwner) {
        synchronized(lifecycleLock) {
            val currentJob = lifecycleJob
            if (owner?.matches(newOwner) == true && currentJob?.isActive == true) return

            val ownerGeneration = ++generation
            owner = newOwner
            resetActivity()
            currentJob?.cancel()
            mutableState.value = SessionSignalRConnectionState.Connecting
            lifecycleJob = scope.launch {
                withContext(NonCancellable) {
                    currentJob?.join()
                }
                currentCoroutineContext().ensureActive()
                if (owns(newOwner, ownerGeneration)) runOwner(newOwner, ownerGeneration)
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            generation++
            owner = null
            resetActivity()
            val currentJob = lifecycleJob
            currentJob?.cancel()
            mutableState.value = SessionSignalRConnectionState.Disconnected
            lifecycleJob = scope.launch {
                withContext(NonCancellable) {
                    currentJob?.join()
                }
            }
        }
    }

    fun shutdown() {
        stop()
    }

    suspend fun requestMessages(
        expectedOwner: SessionSignalROwner,
        conversationId: Int,
        pageNumber: Int,
        pageSize: Int
    ): MessageHistoryResult = historyMutex.withLock {
        val connection = synchronized(lifecycleLock) {
            activeConnection.takeIf {
                owner?.matches(expectedOwner) == true &&
                        activeConnectionGeneration == generation &&
                        mutableState.value == SessionSignalRConnectionState.Connected
            }
        } ?: return@withLock MessageHistoryResult.Disconnected

        val result = connection.requestMessages(conversationId, pageNumber, pageSize)
        synchronized(lifecycleLock) {
            if (activeConnection === connection && owner?.matches(expectedOwner) == true &&
                activeConnectionGeneration == generation) result else MessageHistoryResult.Disconnected
        }
    }

    suspend fun sendTextMessage(
        expectedOwner: SessionSignalROwner,
        conversationId: Int,
        text: String,
        clientMessageId: UUID,
        replyToMessageId: Int? = null,
        attachmentIds: List<String> = emptyList(),
        location: SharedLocation? = null,
    ): MessageSendResult = sendMutex.withLock {
        val connection = synchronized(lifecycleLock) {
            activeConnection.takeIf {
                owner?.matches(expectedOwner) == true && activeConnectionGeneration == generation &&
                        mutableState.value == SessionSignalRConnectionState.Connected
            }
        } ?: return@withLock MessageSendResult.Disconnected
        val result = if (attachmentIds.isEmpty() && location == null) connection.sendTextMessage(conversationId, text, clientMessageId, replyToMessageId)
        else connection.sendMediaMessage(conversationId, text, clientMessageId, replyToMessageId, attachmentIds, location)
        synchronized(lifecycleLock) {
            if (activeConnection === connection && owner?.matches(expectedOwner) == true &&
                activeConnectionGeneration == generation) {
                if (result is MessageSendResult.Accepted || result is MessageSendResult.Unconfirmed) {
                    invalidateContent(false)
                } else if (result is MessageSendResult.Restricted) {
                    invalidateContent(true)
                }
                result
            } else {
                MessageSendResult.Unconfirmed("Connection changed. Send may have completed.")
            }
        }
    }

    suspend fun editMessage(
        expectedOwner: SessionSignalROwner, messageId: Int, text: String
    ): MessageMutationResult = mutationMutex.withLock {
        val connection = currentConnection(expectedOwner) ?: return@withLock MessageMutationResult.Disconnected
        val result = connection.editMessage(messageId, text)
        synchronized(lifecycleLock) {
            if (activeConnection !== connection || owner?.matches(expectedOwner) != true ||
                activeConnectionGeneration != generation) {
                return@synchronized MessageMutationResult.Unconfirmed("Connection changed. Refresh before retrying.")
            }
            when (result) {
                is MessageMutationResult.Edited, MessageMutationResult.Deleted -> invalidateContent(false)
                MessageMutationResult.Restricted -> invalidateContent(true)
                else -> Unit
            }
            result
        }
    }

    suspend fun deleteMessage(
        expectedOwner: SessionSignalROwner, messageId: Int, forEveryone: Boolean
    ): MessageMutationResult = mutationMutex.withLock {
        val connection = currentConnection(expectedOwner) ?: return@withLock MessageMutationResult.Disconnected
        val result = connection.deleteMessage(messageId, forEveryone)
        synchronized(lifecycleLock) {
            if (activeConnection !== connection || owner?.matches(expectedOwner) != true ||
                activeConnectionGeneration != generation) {
                return@synchronized MessageMutationResult.Unconfirmed("Connection changed. Refresh before retrying.")
            }
            when (result) {
                is MessageMutationResult.Edited, MessageMutationResult.Deleted -> invalidateContent(false)
                MessageMutationResult.Restricted -> invalidateContent(true)
                else -> Unit
            }
            result
        }
    }

    private fun resetActivity() {
        failedDeliveryIds.clear()
        val previous = mutableActivity.value
        mutableActivity.value = ChatActivitySnapshot(
            presenceRevision = previous.presenceRevision + 1,
            presenceInvalidationRevision = previous.presenceInvalidationRevision + 1,
        )
    }

    private fun currentConnection(expectedOwner: SessionSignalROwner): SessionSignalRConnection? =
        synchronized(lifecycleLock) {
            activeConnection.takeIf {
                owner?.matches(expectedOwner) == true && activeConnectionGeneration == generation &&
                        mutableState.value == SessionSignalRConnectionState.Connected
            }
        }

    suspend fun authorizePrivacy(expectedOwner: SessionSignalROwner, token: String): Boolean {
        val connection = currentConnection(expectedOwner) ?: return false
        return connection.authorizePrivacy(token) && currentConnection(expectedOwner) === connection
    }

    suspend fun markRead(expectedOwner: SessionSignalROwner, id: Int): Boolean {
        val connection = currentConnection(expectedOwner) ?: return false
        val result = connection.markRead(id)
        return result && currentConnection(expectedOwner) === connection
    }

    suspend fun retryDeliveryReceipts(expectedOwner: SessionSignalROwner): Boolean {
        val connection = currentConnection(expectedOwner) ?: return false
        val ids = synchronized(lifecycleLock) {
            if (owner?.matches(expectedOwner) != true) return false
            failedDeliveryIds.toList()
        }
        if (ids.isEmpty()) return true
        for (id in ids) {
            if (currentConnection(expectedOwner) !== connection) return false
            if (connection.markDelivered(id)) {
                synchronized(lifecycleLock) {
                    if (owner?.matches(expectedOwner) == true && activeConnection === connection) {
                        failedDeliveryIds.remove(id)
                    }
                }
            }
        }
        return synchronized(lifecycleLock) {
            if (owner?.matches(expectedOwner) != true || activeConnection !== connection) false
            else {
                val remaining = failedDeliveryIds.isNotEmpty()
                mutableActivity.value = mutableActivity.value.copy(
                    receiptError = if (remaining) "Some delivery updates failed. You can retry receipts." else null,
                )
                !remaining
            }
        }
    }

    suspend fun setTyping(expectedOwner: SessionSignalROwner, id: Int, typing: Boolean): Boolean {
        val connection = currentConnection(expectedOwner) ?: return false
        val result = connection.setTyping(id, typing)
        return result && currentConnection(expectedOwner) === connection
    }

    suspend fun getPresence(expectedOwner: SessionSignalROwner, userId: String): UserPresencePayload? {
        val connection = currentConnection(expectedOwner) ?: return null
        val result = connection.getPresence(userId)
        return result.takeIf { currentConnection(expectedOwner) === connection }
    }

    fun invalidateAfterConversationAction(expectedOwner: SessionSignalROwner) {
        synchronized(lifecycleLock) {
            if (owner?.matches(expectedOwner) == true) invalidateContent(sensitive = true)
        }
    }

    private sealed interface Delivery {
        data class Public(val id: Int) : Delivery
        // Opaque capability; never expose or log it.
        class Private(val token: String) : Delivery
    }

    // Must be called under lifecycleLock. A monotonic revision coalesces bursts without losing the
    // fact that content changed, even if a screen is temporarily not collecting the flow.
    private fun invalidateContent(sensitive: Boolean) {
        val old = mutableContentRevision.value
        if (sensitive) resetActivity()
        mutableContentRevision.value = ContentRevision(
            old.version + 1, old.sensitiveVersion + if (sensitive) 1L else 0L
        )
    }

    private suspend fun runOwner(expectedOwner: SessionSignalROwner, ownerGeneration: Long) {
        var failures = 0
        var requiresRevalidation = false

        try {
            while (owns(expectedOwner, ownerGeneration)) {
                if (requiresRevalidation) {
                    val reconnectDelay = reconnectDelays.getOrNull(failures - 1) ?: return
                    mutableState.value = SessionSignalRConnectionState.Reconnecting
                    delay(reconnectDelay)
                    if (!owns(expectedOwner, ownerGeneration)) return

                    when (revalidate(expectedOwner.accessToken)) {
                        SessionRevalidation.Active -> Unit
                        SessionRevalidation.Unauthorized,
                        SessionRevalidation.InvalidBearer -> {
                            if (owns(expectedOwner, ownerGeneration)) {
                                onAuthenticationFailure(expectedOwner)
                            }
                            return
                        }
                        SessionRevalidation.TemporaryFailure -> {
                            failures++
                            continue
                        }
                    }
                }

                mutableState.value = if (failures == 0) {
                    SessionSignalRConnectionState.Connecting
                } else {
                    SessionSignalRConnectionState.Reconnecting
                }

                val event = CompletableDeferred<Event>()
                val connection = try {
                    connectionFactory.create(expectedOwner) { received ->
                        event.complete(received)
                    }
                } catch (_: RuntimeException) {
                    failures++
                    requiresRevalidation = true
                    continue
                }

                var acceptingEvents = true
                // Queue contains only acknowledgement IDs/capabilities, never message content.
                // The queue is connection-owned and discarded on session replacement.
                val deliveries = Channel<Delivery>(Channel.UNLIMITED)
                try {
                    connection.setContentListener { sensitive ->
                        synchronized(lifecycleLock) {
                            if (acceptingEvents && !event.isCompleted && generation == ownerGeneration &&
                                owner?.matches(expectedOwner) == true) invalidateContent(sensitive)
                        }
                    }
                    connection.setActivityListener { received ->
                        synchronized(lifecycleLock) {
                            if (acceptingEvents && !event.isCompleted && generation == ownerGeneration &&
                                owner?.matches(expectedOwner) == true) {
                                val snapshot = mutableActivity.value
                                when (received) {
                                    is ChatActivityEvent.Edited -> Unit
                                    // Retire local image previews even if their conversation is offscreen.
                                    is ChatActivityEvent.DeletedForMe ->
                                        onMessageDeleted(expectedOwner, received.conversationId, received.messageId)
                                    is ChatActivityEvent.DeletedForEveryone ->
                                        onMessageDeleted(expectedOwner, received.conversationId, received.messageId)
                                    is ChatActivityEvent.Incoming -> received.messages.forEach { message ->
                                        if (message.id > 0 && !message.isDeletedForEveryone &&
                                            message.receiverId.equals(expectedOwner.userId, true) &&
                                            !message.senderId.isNullOrBlank() &&
                                            !message.senderId.equals(expectedOwner.userId, true) &&
                                            message.deliveredAt.isNullOrBlank()) {
                                            deliveries.trySend(Delivery.Public(message.id))
                                        }
                                    }
                                    is ChatActivityEvent.PrivateDelivery -> deliveries.trySend(Delivery.Private(received.token))
                                    is ChatActivityEvent.Receipt -> {
                                        val receipt = received.receipt
                                        if (receipt.senderId.equals(expectedOwner.userId, true)) {
                                            val old = snapshot.receipts[receipt.messageId]?.takeIf {
                                                it.conversationId == receipt.conversationId &&
                                                        it.senderId.equals(receipt.senderId, true) && it.receiverId.equals(receipt.receiverId, true)
                                            }
                                            val merged = receipt.copy(
                                                deliveredAt = old?.deliveredAt ?: receipt.deliveredAt,
                                                readAt = old?.readAt ?: receipt.readAt,
                                            )
                                            mutableActivity.value = snapshot.copy(receipts =
                                                (snapshot.receipts + (receipt.messageId to merged)).entries.toList().takeLast(512)
                                                    .associate { it.key to it.value })
                                        }
                                    }
                                    is ChatActivityEvent.Typing -> {
                                        val notice = received.notice
                                        if (!notice.userId.equals(expectedOwner.userId, true)) {
                                            mutableActivity.value = snapshot.copy(typing =
                                                (snapshot.typing + (notice.conversationId to notice)).entries.toList().takeLast(128)
                                                    .associate { it.key to it.value })
                                        }
                                    }
                                    is ChatActivityEvent.ParticipantPresenceChanged -> {
                                        val participant = received.userId.lowercase()
                                        val revision = snapshot.presenceRevision + 1
                                        val revisions = (snapshot.participantPresenceRevisions - participant) + (participant to revision)
                                        mutableActivity.value = snapshot.copy(
                                            presenceRevision = revision,
                                            participantPresenceRevisions = revisions.entries.toList().takeLast(128)
                                                .associate { it.key to it.value },
                                            typing = snapshot.typing.filterValues { !it.userId.equals(participant, true) },
                                        )
                                    }
                                    ChatActivityEvent.PresenceChanged -> mutableActivity.value = snapshot.copy(
                                        presenceRevision = snapshot.presenceRevision + 1,
                                        presenceInvalidationRevision = snapshot.presenceInvalidationRevision + 1,
                                        typing = emptyMap(),
                                    )
                                }
                            }
                        }
                    }
                    when (connection.start()) {
                        StartOutcome.Started,
                        StartOutcome.AlreadyStarted -> {
                            val accepted = synchronized(lifecycleLock) {
                                if (generation == ownerGeneration &&
                                    owner?.matches(expectedOwner) == true
                                ) {
                                    activeConnection = connection
                                    activeConnectionGeneration = ownerGeneration
                                    invalidateContent(false)
                                    mutableState.value = SessionSignalRConnectionState.Connected
                                    true
                                } else {
                                    false
                                }
                            }
                            if (!accepted) return
                            val terminal = coroutineScope {
                                val worker = launch {
                                    val acknowledged = LinkedHashSet<Int>()
                                    for (delivery in deliveries) {
                                        if (event.isCompleted || currentConnection(expectedOwner) !== connection) break
                                        when (delivery) {
                                            is Delivery.Public -> if (delivery.id !in acknowledged) {
                                                val previouslyFailed = synchronized(lifecycleLock) {
                                                    delivery.id in failedDeliveryIds
                                                }
                                                if (!previouslyFailed) {
                                                    // React records the first failure and waits for the
                                                    // explicit activity retry action; reconnect alone does not
                                                    // silently repeat an acknowledgement.
                                                    val success = connection.markDelivered(delivery.id)
                                                    synchronized(lifecycleLock) {
                                                        if (generation == ownerGeneration && owner?.matches(expectedOwner) == true) {
                                                            if (success) {
                                                                failedDeliveryIds.remove(delivery.id)
                                                            } else {
                                                                failedDeliveryIds.add(delivery.id)
                                                                mutableActivity.value = mutableActivity.value.copy(
                                                                    receiptError = "Some delivery updates failed. You can retry receipts.",
                                                                )
                                                            }
                                                        }
                                                    }
                                                    if (success) {
                                                        acknowledged.add(delivery.id)
                                                        if (acknowledged.size > 4096) acknowledged.remove(acknowledged.first())
                                                    }
                                                }
                                            }
                                            is Delivery.Private -> connection.markPrivateDelivered(delivery.token)
                                        }
                                    }
                                }
                                try { event.await() } finally { worker.cancel() }
                            }
                            when (terminal) {
                                Event.SessionReplaced,
                                Event.MalformedSessionReplaced -> {
                                    if (owns(expectedOwner, ownerGeneration)) {
                                        onSessionReplaced(expectedOwner)
                                    }
                                    return
                                }
                                Event.UnexpectedClosed -> {
                                    failures = 1
                                    requiresRevalidation = true
                                }
                            }
                        }
                        StartOutcome.Retired -> return
                        StartOutcome.Failed,
                        StartOutcome.TimedOut -> {
                            failures++
                            requiresRevalidation = true
                        }
                    }
                } finally {
                    synchronized(lifecycleLock) {
                        acceptingEvents = false
                        deliveries.cancel()
                        if (activeConnection === connection) {
                            activeConnection = null
                            activeConnectionGeneration = 0L
                            if (generation == ownerGeneration) resetActivity()
                        }
                    }
                    try {
                        connection.close()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: RuntimeException) {
                        // The transport already retires its token and network resources before returning.
                    }
                }
            }
        } finally {
            if (owns(expectedOwner, ownerGeneration)) {
                mutableState.value = SessionSignalRConnectionState.Disconnected
            }
        }
    }

    private fun owns(expectedOwner: SessionSignalROwner, ownerGeneration: Long): Boolean =
        synchronized(lifecycleLock) {
            generation == ownerGeneration && owner?.matches(expectedOwner) == true
        }
}
