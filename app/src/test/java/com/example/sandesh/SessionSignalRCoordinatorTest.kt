package com.example.sandesh

import com.example.sandesh.data.auth.SessionRevalidation
import com.example.sandesh.data.auth.SessionSignalRClient.Event
import com.example.sandesh.data.auth.SessionSignalRClient.StartOutcome
import com.example.sandesh.data.auth.SessionSignalRConnection
import com.example.sandesh.data.auth.SessionSignalRConnectionFactory
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.auth.SessionSignalRCoordinator
import com.example.sandesh.data.auth.SessionSignalROwner
import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.MessageMutationResult
import com.example.sandesh.data.messages.MessageSendResult
import com.example.sandesh.model.ChatActivityEvent
import com.example.sandesh.model.SignalRMessagePayload
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class SessionSignalRCoordinatorTest {
    private val ownerA = owner("user-a", "token-a")
    private val ownerB = owner("user-b", "token-b")

    @Test
    fun localConversationActionInvalidatesOnlyCurrentOwner() = runBlocking {
        val coordinator = coordinator(FakeConnectionFactory())
        try {
            coordinator.bind(ownerA)
            awaitState(coordinator, SessionSignalRConnectionState.Connected)
            val initial = coordinator.contentRevision.value
            coordinator.invalidateAfterConversationAction(ownerB)
            assertEquals(initial, coordinator.contentRevision.value)
            coordinator.invalidateAfterConversationAction(ownerA)
            assertEquals(initial.version + 1, coordinator.contentRevision.value.version)
            assertEquals(initial.sensitiveVersion + 1, coordinator.contentRevision.value.sensitiveVersion)
        } finally {
            coordinator.shutdown()
        }
    }

    @Test
    fun bind_sameOwner_preventsDuplicateConnection() = runBlocking {
        val factory = FakeConnectionFactory()
        val coordinator = coordinator(factory)

        coordinator.bind(ownerA)
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        coordinator.bind(owner("user-a", "token-a"))
        delay(25)

        assertEquals(1, factory.createdCount.get())
        coordinator.shutdown()
    }

    @Test
    fun bind_newOwner_closesPreviousBeforeConnectingReplacement() = runBlocking {
        val factory = FakeConnectionFactory()
        val coordinator = coordinator(factory)

        coordinator.bind(ownerA)
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        val first = factory.connections.single()

        coordinator.bind(ownerB)
        awaitCondition { factory.createdCount.get() == 2 }
        awaitState(coordinator, SessionSignalRConnectionState.Connected)

        assertTrue(first.closed)
        coordinator.shutdown()
    }

    @Test
    fun sessionReplaced_notifiesCurrentOwnerAndRetiresConnection() = runBlocking {
        val factory = FakeConnectionFactory()
        val replaced = CompletableDeferred<SessionSignalROwner>()
        val coordinator = coordinator(factory, onReplaced = { replaced.complete(it) })

        coordinator.bind(ownerA)
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        factory.connections.single().emit(Event.SessionReplaced)

        assertTrue(withTimeout(1_000) { replaced.await() }.matches(ownerA))
        awaitState(coordinator, SessionSignalRConnectionState.Disconnected)
        assertTrue(factory.connections.single().closed)
        coordinator.shutdown()
    }

    @Test
    fun retiredConnectionCallback_cannotReplaceNewOwner() = runBlocking {
        val factory = FakeConnectionFactory()
        val replaced = Collections.synchronizedList(mutableListOf<SessionSignalROwner>())
        val coordinator = coordinator(factory, onReplaced = { replaced += it })

        coordinator.bind(ownerA)
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        val retired = factory.connections.single()

        coordinator.bind(ownerB)
        awaitCondition { factory.createdCount.get() == 2 }
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        retired.emit(Event.SessionReplaced)
        delay(25)

        assertTrue(replaced.isEmpty())
        factory.connections.last().emit(Event.SessionReplaced)
        awaitCondition { replaced.size == 1 }
        assertTrue(replaced.single().matches(ownerB))
        coordinator.shutdown()
    }

    @Test
    fun unexpectedClose_revalidatesBeforeCreatingFreshConnection() = runBlocking {
        val factory = FakeConnectionFactory()
        val validations = AtomicInteger()
        val coordinator = coordinator(
            factory = factory,
            revalidate = {
                validations.incrementAndGet()
                SessionRevalidation.Active
            },
            reconnectDelays = longArrayOf(0L)
        )

        coordinator.bind(ownerA)
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        factory.connections.single().emit(Event.UnexpectedClosed)

        awaitCondition { factory.createdCount.get() == 2 }
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        assertEquals(1, validations.get())
        coordinator.shutdown()
    }

    @Test
    fun stopDuringBackoff_cancelsReconnect() = runBlocking {
        val factory = FakeConnectionFactory()
        val validations = AtomicInteger()
        val coordinator = coordinator(
            factory = factory,
            revalidate = {
                validations.incrementAndGet()
                SessionRevalidation.Active
            },
            reconnectDelays = longArrayOf(150L)
        )

        coordinator.bind(ownerA)
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        factory.connections.single().emit(Event.UnexpectedClosed)
        awaitState(coordinator, SessionSignalRConnectionState.Reconnecting)
        coordinator.stop()
        delay(200)

        assertEquals(SessionSignalRConnectionState.Disconnected, coordinator.state.value)
        assertEquals(1, factory.createdCount.get())
        assertEquals(0, validations.get())
        coordinator.shutdown()
    }

    @Test
    fun historyRequest_usesOnlyCurrentOwnedConnection() = runBlocking {
        val factory = FakeConnectionFactory()
        val coordinator = coordinator(factory)

        coordinator.bind(ownerA)
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        val current = coordinator.requestMessages(ownerA, 7, 1, 30)

        coordinator.bind(ownerB)
        awaitCondition { factory.createdCount.get() == 2 }
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        val retired = coordinator.requestMessages(ownerA, 7, 1, 30)

        assertTrue(current is MessageHistoryResult.Success)
        assertEquals(MessageHistoryResult.Disconnected, retired)
        assertEquals(1, factory.connections.first().historyRequests.get())
        coordinator.shutdown()
    }

    @Test
    fun unauthorizedRevalidation_doesNotReconnectAndReportsAuthenticationFailure() = runBlocking {
        val factory = FakeConnectionFactory()
        val authenticationFailure = CompletableDeferred<SessionSignalROwner>()
        val coordinator = coordinator(
            factory = factory,
            revalidate = { SessionRevalidation.Unauthorized },
            onAuthenticationFailure = { authenticationFailure.complete(it) },
            reconnectDelays = longArrayOf(0L)
        )

        coordinator.bind(ownerA)
        awaitState(coordinator, SessionSignalRConnectionState.Connected)
        factory.connections.single().emit(Event.UnexpectedClosed)

        assertTrue(withTimeout(1_000) { authenticationFailure.await() }.matches(ownerA))
        awaitState(coordinator, SessionSignalRConnectionState.Disconnected)
        assertEquals(1, factory.createdCount.get())
        coordinator.shutdown()
    }

    @Test
    fun sendUsesCurrentOwnerAndRetiredContentCallbackIsIgnored() = runBlocking {
        val factory = FakeConnectionFactory()
        val coordinator = coordinator(factory)
        try {
            coordinator.bind(ownerA)
            awaitState(coordinator, SessionSignalRConnectionState.Connected)
            val first = factory.connections.single()
            val initial = coordinator.contentRevision.value.version
            first.emitContent(false)
            assertEquals(initial + 1, coordinator.contentRevision.value.version)
            assertEquals(MessageSendResult.Accepted, coordinator.sendTextMessage(ownerA, 7, "Hello", UUID.randomUUID()))
            assertEquals(1, first.sendRequests.get())
            coordinator.bind(ownerB)
            awaitState(coordinator, SessionSignalRConnectionState.Connected)
            val before = coordinator.contentRevision.value
            first.emitContent(true)
            assertEquals(before, coordinator.contentRevision.value)
            assertEquals(MessageSendResult.Disconnected, coordinator.sendTextMessage(ownerA, 7, "Hello", UUID.randomUUID()))
            assertEquals(1, first.sendRequests.get())
            factory.connections.last().emitContent(true)
            assertEquals(before.sensitiveVersion + 1, coordinator.contentRevision.value.sensitiveVersion)
        } finally {
            coordinator.shutdown()
        }
    }

    @Test
    fun failedDeliveryIsRetainedForManualRetryAndClearedOnOwnerChange() = runBlocking {
        val factory = FakeConnectionFactory()
        val coordinator = coordinator(factory)
        try {
            coordinator.bind(ownerA)
            awaitState(coordinator, SessionSignalRConnectionState.Connected)
            val first = factory.connections.single()
            first.deliveryResults.add(false)
            first.emitIncoming(41, ownerA.userId)
            awaitCondition { coordinator.activity.value.receiptError != null }
            assertEquals(1, first.deliveryAttempts.get())

            first.deliveryResults.add(true)
            assertTrue(coordinator.retryDeliveryReceipts(ownerA))
            assertEquals(2, first.deliveryAttempts.get())
            assertEquals(null, coordinator.activity.value.receiptError)

            first.deliveryResults.add(false)
            first.emitIncoming(42, ownerA.userId)
            awaitCondition { coordinator.activity.value.receiptError != null }
            coordinator.bind(ownerB)
            awaitState(coordinator, SessionSignalRConnectionState.Connected)
            assertEquals(null, coordinator.activity.value.receiptError)
            assertFalse(coordinator.retryDeliveryReceipts(ownerA))
        } finally {
            coordinator.shutdown()
        }
    }

    @Test
    fun mutationUsesOnlyCurrentOwnedConnectionAndInvalidatesContent() = runBlocking {
        val factory = FakeConnectionFactory()
        val coordinator = coordinator(factory)
        try {
            coordinator.bind(ownerA)
            awaitState(coordinator, SessionSignalRConnectionState.Connected)
            val first = factory.connections.single()
            val revision = coordinator.contentRevision.value.version
            assertEquals(MessageMutationResult.Deleted, coordinator.deleteMessage(ownerA, 7, true))
            assertEquals(1, first.mutationRequests.get())
            assertEquals(revision + 1, coordinator.contentRevision.value.version)

            coordinator.bind(ownerB)
            awaitState(coordinator, SessionSignalRConnectionState.Connected)
            assertEquals(MessageMutationResult.Disconnected, coordinator.deleteMessage(ownerA, 7, true))
            assertEquals(1, first.mutationRequests.get())
        } finally {
            coordinator.shutdown()
        }
    }

    private fun coordinator(
        factory: FakeConnectionFactory,
        revalidate: suspend (String) -> SessionRevalidation = { SessionRevalidation.Active },
        onReplaced: (SessionSignalROwner) -> Unit = {},
        onAuthenticationFailure: (SessionSignalROwner) -> Unit = {},
        reconnectDelays: LongArray = longArrayOf(0L, 1L)
    ) = SessionSignalRCoordinator(
        revalidate = revalidate,
        onSessionReplaced = onReplaced,
        onAuthenticationFailure = onAuthenticationFailure,
        connectionFactory = factory,
        reconnectDelaysMillis = reconnectDelays,
        dispatcher = Dispatchers.Default
    )

    private fun owner(userId: String, token: String) = SessionSignalROwner(
        userId = userId,
        accessToken = token,
        backendOrigin = "https://example.com",
        allowLocalDebugHttp = false
    )

    private suspend fun awaitState(
        coordinator: SessionSignalRCoordinator,
        expected: SessionSignalRConnectionState
    ) = awaitCondition { coordinator.state.value == expected }

    private suspend fun awaitCondition(condition: () -> Boolean) {
        withTimeout(1_000) {
            while (!condition()) delay(5)
        }
    }

    private class FakeConnectionFactory : SessionSignalRConnectionFactory {
        val createdCount = AtomicInteger()
        val connections = Collections.synchronizedList(mutableListOf<FakeConnection>())

        override fun create(
            owner: SessionSignalROwner,
            onEvent: (Event) -> Unit
        ): SessionSignalRConnection {
            createdCount.incrementAndGet()
            return FakeConnection(onEvent).also(connections::add)
        }
    }

    private class FakeConnection(
        private val onEvent: (Event) -> Unit
    ) : SessionSignalRConnection {
        val historyRequests = AtomicInteger()
        val sendRequests = AtomicInteger()
        val mutationRequests = AtomicInteger()
        val deliveryAttempts = AtomicInteger()
        val deliveryResults = java.util.concurrent.ConcurrentLinkedQueue<Boolean>()
        private var contentListener: ((Boolean) -> Unit)? = null
        private var activityListener: ((ChatActivityEvent) -> Unit)? = null

        override fun setContentListener(listener: (Boolean) -> Unit) {
            contentListener = listener
        }

        fun emitContent(sensitive: Boolean) { contentListener?.invoke(sensitive) }

        override fun setActivityListener(listener: (ChatActivityEvent) -> Unit) {
            activityListener = listener
        }

        fun emitIncoming(messageId: Int, receiverId: String) {
            val payload = SignalRMessagePayload().apply {
                id = messageId
                conversationId = 7
                senderId = "sender"
                senderName = "Sender"
                this.receiverId = receiverId
                text = "hello"
                sentAt = "2026-12-04T00:00:00Z"
            }
            activityListener?.invoke(ChatActivityEvent.Incoming(listOf(payload)))
        }

        override suspend fun markDelivered(id: Int): Boolean {
            deliveryAttempts.incrementAndGet()
            return deliveryResults.poll() ?: true
        }

        override suspend fun sendTextMessage(conversationId: Int, text: String, clientMessageId: UUID): MessageSendResult {
            sendRequests.incrementAndGet()
            return MessageSendResult.Accepted
        }
        override suspend fun deleteMessage(messageId: Int, forEveryone: Boolean): MessageMutationResult {
            mutationRequests.incrementAndGet()
            return MessageMutationResult.Deleted
        }

        @Volatile
        var closed = false
            private set

        override suspend fun start(): StartOutcome = StartOutcome.Started

        override suspend fun requestMessages(
            conversationId: Int,
            pageNumber: Int,
            pageSize: Int,
        ): MessageHistoryResult {
            historyRequests.incrementAndGet()
            return MessageHistoryResult.Success(emptyList())
        }

        override suspend fun close() {
            closed = true
        }

        fun emit(event: Event) {
            assertFalse(closed && event == Event.UnexpectedClosed)
            onEvent(event)
        }
    }
}
