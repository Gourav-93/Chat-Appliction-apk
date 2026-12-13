/*
 * SessionSignalRClient owns one authenticated SignalR connection for session revocation events.
 */
package com.example.sandesh.data.auth

import com.example.sandesh.model.SharedLocation


import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.MessageMutationResult
import com.example.sandesh.data.messages.MessageSendResult
import com.example.sandesh.model.ChatActivityEvent
import com.example.sandesh.model.MessageDeletionPayload
import com.example.sandesh.model.MessageReceiptPayload
import com.example.sandesh.model.PrivateDeliveryPayload
import com.example.sandesh.model.TypingNotice
import com.example.sandesh.model.TypingPayload
import com.example.sandesh.model.UserPresencePayload
import com.example.sandesh.model.toReceipt
import com.example.sandesh.model.SignalRMessagePayload
import com.example.sandesh.model.toChatMessage
import com.microsoft.signalr.HubConnectionBuilder
import com.microsoft.signalr.HubConnectionState
import com.microsoft.signalr.TransportEnum
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Single
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

private const val HubPath = "/hubs/chat"
private const val SessionReplacedEvent = "SessionReplaced"
private const val MessageHistoryEvent = "MessageHistory"
private const val GetMessagesMethod = "GetMessages"
private const val SendMessageMethod = "SendMessage"
private const val EditMessageMethod = "EditMessage"
private const val DeleteForMeMethod = "DeleteMessageForMe"
private const val DeleteForEveryoneMethod = "DeleteMessageForEveryone"
private const val SendTimeoutMillis = 20_000L
private const val HttpTimeoutMillis = 15_000L
private const val HistoryTimeoutMillis = 20_000L
private const val StartTimeoutMillis = 30_000L
private const val StopTimeoutMillis = 10_000L

internal class SessionSignalRClient(
    backendOrigin: String,
    accessToken: String,
    allowLocalDebugHttp: Boolean,
    // Enqueue callbacks to the owner, which must recheck this instance after dispatch.
    onEvent: (SessionSignalRClient, Event) -> Unit
) {
    enum class State { New, Starting, Connected, Disconnected, Closing, Closed }
    enum class StartOutcome { Started, AlreadyStarted, Retired, Failed, TimedOut }
    enum class CloseOutcome { Stopped, Failed, TimedOut }
    enum class Event { SessionReplaced, MalformedSessionReplaced, UnexpectedClosed }

    private val hubUrl = configuredHubUrl(backendOrigin, allowLocalDebugHttp)
    private val bearer = AtomicReference<String?>(accessToken)
    private val dispatcher = Dispatcher()
    private val connectionPool = ConnectionPool()
    private val lifecycleLock = Any()
    private val closed = CompletableDeferred<CloseOutcome>()
    private val mutableState = MutableStateFlow(State.New)
    private var eventListener: ((SessionSignalRClient, Event) -> Unit)? = onEvent
    private var contentListener: ((Boolean) -> Unit)? = null
    private var activityListener: ((ChatActivityEvent) -> Unit)? = null
    private var pendingHistory: CompletableDeferred<List<SignalRMessagePayload>>? = null

    val state = mutableState.asStateFlow()

    init {
        require(accessToken.isNotEmpty() && accessToken.all { it in '!'..'~' }) {
            "Invalid SignalR bearer token."
        }
    }

    // The Java builder uses JSON by default.
    private val connection = HubConnectionBuilder.create(hubUrl.toString())
        .withTransport(TransportEnum.WEBSOCKETS)
        .shouldSkipNegotiate(false)
        .withHandshakeResponseTimeout(HttpTimeoutMillis)
        .withAccessTokenProvider(Single.defer {
            val token = bearer.get()
            if (token == null) Single.error(IllegalStateException("SignalR connection retired."))
            else Single.just(token)
        })
        .setHttpClientBuilderCallback { builder ->
            builder.dispatcher(dispatcher)
                .connectionPool(connectionPool)
                .cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(HttpTimeoutMillis, TimeUnit.MILLISECONDS)
                .readTimeout(HttpTimeoutMillis, TimeUnit.MILLISECONDS)
                .addInterceptor { chain ->
                    val request = chain.request()
                    // SignalR can issue a new request for a URL returned by negotiation.
                    if (!isHubRequest(request.url)) throw IOException("Unapproved SignalR endpoint.")
                    val token = bearer.get() ?: throw IOException("SignalR connection retired.")
                    if (request.header("Authorization") != "Bearer $token") {
                        throw IOException("Unexpected SignalR authentication.")
                    }
                    chain.proceed(request)
                }
        }
        .build()

    private val historySubscription = connection.on(
        MessageHistoryEvent,
        { payload: Array<SignalRMessagePayload>? ->
            val pending = synchronized(lifecycleLock) {
                pendingHistory.takeIf { mutableState.value == State.Connected }
            }
            pending?.complete(payload?.toList().orEmpty())
        },
        Array<SignalRMessagePayload>::class.java
    )

    // These events invalidate server-authoritative history rather than caching private payloads.
    // Subscribe before start so startup PendingMessages is not missed.
    private val contentSubscriptions = listOf(
        "ConversationUnreadChanged" to false,
        "ConversationVisibilityChanged" to true,
        "PrivacyStateChanged" to true,
    ).map { (eventName, sensitive) ->
        connection.on(eventName, { _: Any? ->
            val listener = synchronized(lifecycleLock) {
                contentListener.takeIf {
                    mutableState.value == State.Starting || mutableState.value == State.Connected
                }
            }
            listener?.invoke(sensitive)
        }, Any::class.java)
    }

    private fun emitActivity(event: ChatActivityEvent) {
        val listener = synchronized(lifecycleLock) {
            activityListener.takeIf { mutableState.value == State.Starting || mutableState.value == State.Connected }
        }
        listener?.invoke(event)
    }

    private fun invalidateIncoming() {
        val listener = synchronized(lifecycleLock) {
            contentListener.takeIf { mutableState.value == State.Starting || mutableState.value == State.Connected }
        }
        listener?.invoke(false)
    }

    private val activitySubscriptions = listOf(
        connection.on("MessageEdited", { payload: SignalRMessagePayload? ->
            payload?.let { emitActivity(ChatActivityEvent.Edited(it)) }
            invalidateIncoming()
        }, SignalRMessagePayload::class.java),
        connection.on("MessageDeletedForMe", { payload: MessageDeletionPayload? ->
            if (payload != null && payload.messageId > 0 && payload.conversationId > 0) {
                emitActivity(ChatActivityEvent.DeletedForMe(payload.messageId, payload.conversationId))
            }
            invalidateIncoming()
        }, MessageDeletionPayload::class.java),
        connection.on("MessageDeletedForEveryone", { payload: MessageDeletionPayload? ->
            if (payload != null && payload.messageId > 0 && payload.conversationId > 0) {
                emitActivity(ChatActivityEvent.DeletedForEveryone(payload.messageId, payload.conversationId))
            }
            invalidateIncoming()
        }, MessageDeletionPayload::class.java),
        connection.on("ReceiveMessage", { payload: SignalRMessagePayload? ->
            payload?.let { emitActivity(ChatActivityEvent.Incoming(listOf(it))) }
            invalidateIncoming()
        }, SignalRMessagePayload::class.java),
        connection.on("PendingMessages", { payload: Array<SignalRMessagePayload>? ->
            emitActivity(ChatActivityEvent.Incoming(payload?.toList().orEmpty()))
            invalidateIncoming()
        }, Array<SignalRMessagePayload>::class.java),
        connection.on("PrivateMessageAvailable", { payload: PrivateDeliveryPayload? ->
            payload?.acknowledgement?.takeIf { it.isNotBlank() }?.let {
                emitActivity(ChatActivityEvent.PrivateDelivery(it))
            }
        }, PrivateDeliveryPayload::class.java),
        connection.on("MessageStatusUpdated", { payload: MessageReceiptPayload? ->
            payload?.toReceipt()?.let { emitActivity(ChatActivityEvent.Receipt(it)) }
        }, MessageReceiptPayload::class.java),
        connection.on("UserTyping", { payload: TypingPayload? ->
            val user = payload?.userId
            if (payload != null && payload.conversationId > 0 && !user.isNullOrBlank()) {
                emitActivity(ChatActivityEvent.Typing(TypingNotice(
                    payload.conversationId, user, payload.isTyping, System.nanoTime()
                )))
            }
        }, TypingPayload::class.java),
    ) + listOf("UserOnline", "UserOffline").map { name ->
        connection.on(name, { payload: UserPresencePayload? ->
            val userId = payload?.userId
            // A redacted event must invalidate presence even if no participant can be identified.
            val event = if (userId.isNullOrBlank() || payload?.isOnline == null) ChatActivityEvent.PresenceChanged
                else ChatActivityEvent.ParticipantPresenceChanged(userId)
            emitActivity(event)
        }, UserPresencePayload::class.java)
    } + listOf("PresenceRefresh", "UserBlockStateChanged").map { name ->
        connection.on(name, { _: Any? -> emitActivity(ChatActivityEvent.PresenceChanged) }, Any::class.java)
    }

    fun setActivityListener(listener: (ChatActivityEvent) -> Unit) {
        synchronized(lifecycleLock) {
            if (mutableState.value == State.New) activityListener = listener
        }
    }

    private suspend fun invokeActivity(method: String, vararg args: Any): Boolean = withContext(Dispatchers.IO) {
        try {
            val task = synchronized(lifecycleLock) {
                if (mutableState.value == State.Connected && bearer.get() != null)
                    connection.invoke(method, *args) else null
            } ?: return@withContext false
            withTimeoutOrNull(8_000L) { task.awaitFailure() == null } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { false }
    }

    suspend fun authorizePrivacy(token: String): Boolean = token.isNotBlank() && invokeActivity("AuthorizePrivacy", token)
    suspend fun markDelivered(id: Int): Boolean = id > 0 && invokeActivity("MarkDelivered", id)
    suspend fun markPrivateDelivered(token: String): Boolean = token.isNotBlank() && invokeActivity("MarkPrivateDelivered", token)
    suspend fun markRead(id: Int): Boolean = id > 0 && invokeActivity("MarkRead", id)
    suspend fun setTyping(id: Int, typing: Boolean): Boolean = id > 0 && invokeActivity("Typing", id, typing)

    suspend fun getPresence(userId: String): UserPresencePayload? = withContext(Dispatchers.IO) {
        try {
            val task = synchronized(lifecycleLock) {
                if (mutableState.value == State.Connected && bearer.get() != null)
                    connection.invoke(UserPresencePayload::class.java, "GetUserStatus", userId) else null
            } ?: return@withContext null
            withTimeoutOrNull(8_000L) {
                suspendCancellableCoroutine<UserPresencePayload?> { continuation ->
                    val observer = task.subscribe({ continuation.resume(it) }, { continuation.resume(null) })
                    continuation.invokeOnCancellation { observer.dispose() }
                }
            }?.takeIf { it.userId.equals(userId, true) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { null }
    }

    fun setContentListener(listener: (Boolean) -> Unit) {
        synchronized(lifecycleLock) {
            if (mutableState.value == State.New) contentListener = listener
        }
    }

    private val replacementSubscription = connection.on(
        SessionReplacedEvent,
        { payload: Any? ->
            val message = (payload as? Map<*, *>)?.get("message") as? String
            // The server text is display data. Only the event classification leaves this transport.
            val event = if (message.isNullOrBlank()) Event.MalformedSessionReplaced else Event.SessionReplaced
            val listener = synchronized(lifecycleLock) {
                val current = mutableState.value
                eventListener.takeIf { current == State.Starting || current == State.Connected }
            }
            listener?.invoke(this, event)
        },
        Any::class.java
    )

    init {
        connection.onClosed {
            val listener = synchronized(lifecycleLock) {
                val previous = mutableState.value
                if (previous != State.Starting && previous != State.Connected) return@onClosed
                bearer.set(null)
                mutableState.value = State.Disconnected
                pendingHistory?.completeExceptionally(IOException("SignalR connection closed."))
                pendingHistory = null
                val notify = eventListener.takeIf { previous == State.Connected }
                eventListener = null
                notify
            }
            listener?.invoke(this, Event.UnexpectedClosed)
        }
    }

    // A wrapper is single-use. Its owner must close it after an unexpected disconnect.
    suspend fun start(): StartOutcome {
        var ownsStart = false
        val outcome = try {
            withContext(Dispatchers.IO) {
                val task = synchronized(lifecycleLock) {
                    when (mutableState.value) {
                        State.New -> Unit
                        State.Starting, State.Connected -> return@withContext StartOutcome.AlreadyStarted
                        State.Disconnected, State.Closing, State.Closed -> return@withContext StartOutcome.Retired
                    }
                    ownsStart = true
                    mutableState.value = State.Starting
                    connection.start()
                }
                val started = withTimeoutOrNull(StartTimeoutMillis) { task.awaitSuccess() }
                synchronized(lifecycleLock) {
                    when {
                        mutableState.value == State.Closing || mutableState.value == State.Closed -> StartOutcome.Retired
                        started == null -> StartOutcome.TimedOut
                        started && mutableState.value == State.Starting -> {
                            mutableState.value = State.Connected
                            StartOutcome.Started
                        }
                        else -> StartOutcome.Failed
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            if (ownsStart) withContext(NonCancellable) { close() }
            throw cancelled
        } catch (_: RuntimeException) {
            StartOutcome.Failed
        }
        if (ownsStart && outcome != StartOutcome.Started) close()
        return outcome
    }

    suspend fun requestMessages(
        conversationId: Int,
        pageNumber: Int,
        pageSize: Int
    ): MessageHistoryResult = withContext(NonCancellable + Dispatchers.IO) {
        if (conversationId < 1 || pageNumber < 1 || pageSize !in 1..100) {
            return@withContext MessageHistoryResult.InvalidRequest(
                "Invalid message history request."
            )
        }

        val pending = synchronized(lifecycleLock) {
            if (mutableState.value != State.Connected || pendingHistory != null) {
                null
            } else {
                CompletableDeferred<List<SignalRMessagePayload>>().also {
                    pendingHistory = it
                }
            }
        } ?: return@withContext MessageHistoryResult.Disconnected

        var invocationFailure: Throwable? = null
        val payload = try {
            withTimeoutOrNull(HistoryTimeoutMillis) {
                invocationFailure = connection.invoke(
                    GetMessagesMethod,
                    conversationId,
                    pageNumber,
                    pageSize
                ).awaitFailure()
                if (invocationFailure == null) pending.await() else null
            }
        } catch (failure: Exception) {
            invocationFailure = failure
            null
        } finally {
            synchronized(lifecycleLock) {
                if (pendingHistory === pending) pendingHistory = null
            }
        }

        val failure = invocationFailure
        when {
            failure != null && (
                    failure.containsMessage("Unable to access this conversation.") ||
                            failure.containsMessage("privacy_access_required") ||
                            failure.containsMessage("conversation_unavailable") ||
                            failure.containsMessage("Unlock Locked Chats")
                    ) -> MessageHistoryResult.Restricted
            failure != null && failure.containsMessage("Invalid message history request.") ->
                MessageHistoryResult.InvalidRequest("Invalid message history request.")
            failure != null -> {
                notifyUnexpectedClosure()
                MessageHistoryResult.Failure("Unable to load message history. Please try again.",
                    allowCached = failure is IOException || failure.cause is IOException)
            }
            payload == null -> {
                notifyUnexpectedClosure()
                MessageHistoryResult.Failure("Loading message history timed out. Please try again.", allowCached = true)
            }
            else -> {
                val messages = payload.mapNotNull { it.toChatMessage(conversationId) }
                if (messages.size != payload.size) {
                    MessageHistoryResult.Failure("The server returned invalid message history.")
                } else {
                    MessageHistoryResult.Success(messages.distinctBy { it.id })
                }
            }
        }
    }

    suspend fun sendTextMessage(
        conversationId: Int,
        text: String,
        clientMessageId: UUID,
        replyToMessageId: Int? = null,
        attachmentIds: List<String> = emptyList(),
        location: SharedLocation? = null,
    ): MessageSendResult = withContext(Dispatchers.IO) {
        val body = text.trim()
        if (conversationId < 1 || (body.isEmpty() && attachmentIds.isEmpty() && location == null) || body.length > 5000 ||
            attachmentIds.any { !com.example.sandesh.model.validAttachmentId(it) } || attachmentIds.distinct().size != attachmentIds.size ||
            (location != null && (!location.isValid() || attachmentIds.isNotEmpty())) ||
            clientMessageId == UUID(0L, 0L) || (replyToMessageId != null && replyToMessageId < 1)) {
            return@withContext MessageSendResult.InvalidRequest("Enter a message of 1–5000 characters.")
        }
        val payload = mutableMapOf<String, Any>(
            "conversationId" to conversationId,
            "text" to body,
            "clientMessageId" to clientMessageId.toString(),
            "attachmentIds" to attachmentIds,
        ).apply {
            replyToMessageId?.let { put("replyToMessageId", it) }
            location?.let { put("location", mapOf("latitude" to it.latitude, "longitude" to it.longitude)) }
        }
        try {
            val invocation = synchronized(lifecycleLock) {
                if (mutableState.value != State.Connected || bearer.get() == null) null
                else connection.invoke(SendMessageMethod, payload)
            } ?: return@withContext MessageSendResult.Disconnected
            val outcome = withTimeoutOrNull(SendTimeoutMillis) {
                val failure = invocation.awaitFailure()
                when {
                    failure == null -> MessageSendResult.Accepted
                    failure.containsMessage("pending_attachments_unavailable") ->
                        MessageSendResult.PendingAttachmentsUnavailable
                    failure.containsMessage("contact_blocked:") -> MessageSendResult.InvalidRequest("Unblock this contact before sending messages.")
                    failure.containsMessage("privacy_access_required:") || failure.containsMessage("conversation_unavailable:") ->
                        MessageSendResult.Restricted
                    else -> MessageSendResult.Unconfirmed("Send not confirmed. Retry uses the same message ID.")
                }
            }
            outcome ?: MessageSendResult.Unconfirmed("Send not confirmed. Retry uses the same message ID.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            MessageSendResult.Unconfirmed("Send not confirmed. Retry uses the same message ID.")
        }
    }

    suspend fun editMessage(messageId: Int, text: String): MessageMutationResult =
        withContext(NonCancellable + Dispatchers.IO) {
            val body = text.trim()
            if (messageId < 1 || body.length !in 1..5000) {
                return@withContext MessageMutationResult.Rejected("Message must contain 1 to 5,000 characters.")
            }
            val task = synchronized(lifecycleLock) {
                if (mutableState.value == State.Connected && bearer.get() != null) {
                    connection.invoke(SignalRMessagePayload::class.java, EditMessageMethod, messageId, mapOf("text" to body))
                } else null
            } ?: return@withContext MessageMutationResult.Disconnected
            val outcome = withTimeoutOrNull(SendTimeoutMillis) { task.awaitValueOrFailure() }
                ?: return@withContext MessageMutationResult.Unconfirmed("Edit not confirmed. Refresh before retrying.")
            val failure = outcome.second
            when {
                failure != null -> classifyMutationFailure(failure, "Unable to edit this message.")
                outcome.first == null -> MessageMutationResult.Unconfirmed("Edit not confirmed. Refresh before retrying.")
                else -> outcome.first!!.toChatMessage(outcome.first!!.conversationId)?.let(MessageMutationResult::Edited)
                    ?: MessageMutationResult.Rejected("The server returned an invalid edited message.")
            }
        }

    suspend fun deleteMessage(messageId: Int, forEveryone: Boolean): MessageMutationResult =
        withContext(NonCancellable + Dispatchers.IO) {
            if (messageId < 1) return@withContext MessageMutationResult.Rejected("Invalid message.")
            val task = synchronized(lifecycleLock) {
                if (mutableState.value == State.Connected && bearer.get() != null) {
                    connection.invoke(if (forEveryone) DeleteForEveryoneMethod else DeleteForMeMethod, messageId)
                } else null
            } ?: return@withContext MessageMutationResult.Disconnected
            val outcome = withTimeoutOrNull(SendTimeoutMillis) { Unit to task.awaitFailure() }
                ?: return@withContext MessageMutationResult.Unconfirmed("Deletion not confirmed. Refresh before retrying.")
            val failure = outcome.second
            if (failure == null) MessageMutationResult.Deleted
            else classifyMutationFailure(failure, "Unable to delete this message.")
        }

    private fun classifyMutationFailure(failure: Throwable, fallback: String): MessageMutationResult = when {
        failure.containsMessage("privacy_access_required:") ||
                failure.containsMessage("conversation_unavailable:") ||
                failure.containsMessage("Unlock Locked Chats") -> MessageMutationResult.Restricted
        failure.containsMessage("only your own") || failure.containsMessage("15 minutes") ||
                failure.containsMessage("48 hours") || failure.containsMessage("Message unavailable") ||
                failure.containsMessage("Message not found") || failure.containsMessage("text-only") ||
                failure.containsMessage("contact_blocked:") || failure.containsMessage("changed while") ->
            MessageMutationResult.Rejected(failure.safeMessage(fallback))
        else -> MessageMutationResult.Unconfirmed(fallback)
    }

    suspend fun close(): CloseOutcome {
        val shouldClose = synchronized(lifecycleLock) {
            if (mutableState.value == State.Closing || mutableState.value == State.Closed) {
                false
            } else {
                bearer.set(null)
                eventListener = null
                contentListener = null
                activityListener = null
                pendingHistory?.completeExceptionally(IOException("SignalR connection retired."))
                pendingHistory = null
                mutableState.value = State.Closing
                true
            }
        }
        if (!shouldClose) return closed.await()

        return withContext(NonCancellable + Dispatchers.IO) {
            val outcome = try {
                disposeConnection()
            } catch (_: RuntimeException) {
                CloseOutcome.Failed
            }
            mutableState.value = State.Closed
            closed.complete(outcome)
            outcome
        }
    }

    private suspend fun disposeConnection(): CloseOutcome {
        try {
            activitySubscriptions.forEach { it.unsubscribe() }
            contentSubscriptions.forEach { it.unsubscribe() }
            historySubscription.unsubscribe()
            replacementSubscription.unsubscribe()
            if (connection.connectionState == HubConnectionState.CONNECTING) dispatcher.cancelAll()
            val stopped = withTimeoutOrNull(StopTimeoutMillis) { connection.stop().awaitSuccess() }
            if (stopped == null) return CloseOutcome.TimedOut
            if (!stopped || connection.connectionState != HubConnectionState.DISCONNECTED) return CloseOutcome.Failed
            // The SDK's close() waits for stop(), so call it only after disconnection.
            connection.close()
            return CloseOutcome.Stopped
        } finally {
            dispatcher.cancelAll()
            connectionPool.evictAll()
            dispatcher.executorService.shutdown()
        }
    }

    private fun notifyUnexpectedClosure() {
        val listener = synchronized(lifecycleLock) {
            if (mutableState.value != State.Connected) return
            bearer.set(null)
            mutableState.value = State.Disconnected
            val notify = eventListener
            eventListener = null
            notify
        }
        listener?.invoke(this, Event.UnexpectedClosed)
    }

    private fun isHubRequest(url: HttpUrl): Boolean =
        url.scheme == hubUrl.scheme && url.host == hubUrl.host && url.port == hubUrl.port &&
                url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
                when (url.encodedPath) {
                    HubPath -> url.queryParameterNames.all { it == "id" }
                    "$HubPath/negotiate" -> url.queryParameterNames.all { it == "negotiateVersion" }
                    else -> false
                }
}

private fun configuredHubUrl(value: String, allowLocalDebugHttp: Boolean): HttpUrl {
    require(value.length in 1..512) { "Invalid SignalR backend origin." }
    val origin = try {
        URI(value)
    } catch (_: URISyntaxException) {
        throw IllegalArgumentException("Invalid SignalR backend origin.")
    }
    val scheme = origin.scheme?.lowercase(Locale.ROOT)
    val host = origin.host?.lowercase(Locale.ROOT)
    val port = origin.port
    require(
        host != null && (port == -1 || port in 1..65_535) &&
                origin.rawAuthority?.endsWith(':') == false && origin.rawUserInfo == null &&
                origin.rawQuery == null && origin.rawFragment == null &&
                (origin.rawPath.isNullOrEmpty() || origin.rawPath == "/")
    ) { "Invalid SignalR backend origin." }
    require(scheme == "https" || (allowLocalDebugHttp && scheme == "http" && host == "localhost" && port == 5261)) {
        "Unsupported SignalR backend origin."
    }
    return origin.resolve(HubPath).toASCIIString().toHttpUrlOrNull()
        ?: throw IllegalArgumentException("Invalid SignalR backend origin.")
}

private fun Throwable.containsMessage(expected: String): Boolean {
    var current: Throwable? = this
    while (current != null) {
        if (current.message?.contains(expected, ignoreCase = true) == true) return true
        current = current.cause
    }
    return false
}

private suspend fun Completable.awaitFailure(): Throwable? = suspendCancellableCoroutine { continuation ->
    val observer = subscribe(
        { continuation.resume(null) },
        { failure -> continuation.resume(failure) }
    )
    continuation.invokeOnCancellation { observer.dispose() }
}

private suspend fun Completable.awaitSuccess(): Boolean = suspendCancellableCoroutine { continuation ->
    val observer = subscribe({ continuation.resume(true) }, { continuation.resume(false) })
    // Disposing this observer does not stop the SDK's underlying connection attempt.
    continuation.invokeOnCancellation { observer.dispose() }
}

private suspend fun <T : Any> Single<T>.awaitValueOrFailure(): Pair<T?, Throwable?> =
    suspendCancellableCoroutine { continuation ->
        val observer = subscribe(
            { value -> continuation.resume(value to null) },
            { failure -> continuation.resume(null to failure) },
        )
        continuation.invokeOnCancellation { observer.dispose() }
    }

private fun Throwable.safeMessage(fallback: String): String {
    val allowed = listOf(
        "You can edit only your own messages.",
        "Only text-only messages can be edited.",
        "Messages can be edited for 15 minutes after sending.",
        "This message changed while you were editing it. Reload and try again.",
        "You can delete only your own messages.",
        "Messages can be deleted for everyone for 48 hours after sending.",
        "Message unavailable.",
        "Message not found.",
        "Unblock this contact before editing messages.",
    )
    return allowed.firstOrNull { containsMessage(it) } ?: fallback
}
