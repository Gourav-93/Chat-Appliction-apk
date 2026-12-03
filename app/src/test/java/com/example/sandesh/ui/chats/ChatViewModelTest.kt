package com.example.sandesh.ui.chats

import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.MessageSendResult
import com.example.sandesh.data.auth.ContentRevision
import java.util.UUID
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.SignalRMessagePayload
import com.example.sandesh.model.SignalRReplyPreviewPayload
import com.example.sandesh.model.toChatMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ChatViewModelTest {
    private val session = SessionRecord(
        token = "token",
        userId = "11111111-1111-1111-1111-111111111111",
        userName = "Current user",
        mobileNumber = "+919876543210",
        expiresAtMillis = Long.MAX_VALUE,
        backendOrigin = "https://example.test",
    )

    @Test
    fun messagePayload_mapsVerifiedBackendFields() {
        val payload = SignalRMessagePayload().apply {
            id = 7
            conversationId = 42
            senderId = "22222222-2222-2222-2222-222222222222"
            senderName = "Other user"
            receiverId = session.userId
            text = "Hello"
            sentAt = "2026-12-03T10:15:30.123Z"
            type = 0
            editedAt = "2026-12-03T10:16:00Z"
            replyToMessageId = 6
            replyPreview = SignalRReplyPreviewPayload().apply {
                senderId = session.userId
                senderName = "Current user"
                text = "Original"
                sentAt = "2026-12-03T10:14:00Z"
            }
        }

        val message = payload.toChatMessage(expectedConversationId = 42)

        assertEquals(7, message?.id)
        assertEquals("Hello", message?.text)
        assertEquals("Other user", message?.senderName)
        assertEquals("2026-12-03T10:16:00Z", message?.editedAt)
        assertEquals(6, message?.replyToMessageId)
        assertEquals("Original", message?.replyPreview?.text)
        assertNull(payload.toChatMessage(expectedConversationId = 99))
    }

    @Test
    fun openConversation_selectsConversationAndPreventsDuplicateNavigation() {
        val calls = AtomicInteger()
        val viewModel = viewModel()
        val gateway = MessageHistoryGateway { _, _, _, _ ->
            calls.incrementAndGet()
            MessageHistoryResult.Success(emptyList())
        }

        viewModel.openConversation(session, conversation(1), gateway)
        viewModel.openConversation(session, conversation(1), gateway)

        assertEquals(1, viewModel.selection?.conversationId)
        assertEquals(1, calls.get())
        assertFalse(viewModel.history.isLoading)
    }

    @Test
    fun loadOlder_deduplicatesAndKeepsChronologicalOrder() {
        val viewModel = viewModel()
        val gateway = MessageHistoryGateway { _, _, page, _ ->
            when (page) {
                1 -> MessageHistoryResult.Success((31..60).map { message(it) })
                else -> MessageHistoryResult.Success(listOf(message(30), message(31)))
            }
        }

        viewModel.openConversation(session, conversation(1), gateway)
        assertTrue(viewModel.history.hasMore)
        viewModel.loadOlder()

        assertEquals(31, viewModel.history.messages.size)
        assertEquals(30, viewModel.history.messages.first().id)
        assertEquals(60, viewModel.history.messages.last().id)
        assertEquals(31, viewModel.history.messages.map { it.id }.distinct().size)
    }

    @Test
    fun switchingConversation_rejectsStaleHistoryResponse() {
        val first = CompletableDeferred<MessageHistoryResult>()
        val second = CompletableDeferred<MessageHistoryResult>()
        val viewModel = viewModel()
        val gateway = MessageHistoryGateway { _, conversationId, _, _ ->
            withContext(NonCancellable) {
                if (conversationId == 1) first.await() else second.await()
            }
        }

        viewModel.openConversation(session, conversation(1), gateway)
        viewModel.openConversation(session, conversation(2), gateway)
        second.complete(MessageHistoryResult.Success(listOf(message(20, 2))))
        first.complete(MessageHistoryResult.Success(listOf(message(10, 1))))

        assertEquals(2, viewModel.selection?.conversationId)
        assertEquals(listOf(20), viewModel.history.messages.map { it.id })
    }

    @Test
    fun sessionReplacement_rejectsLateHistoryAndClearsSelection() {
        val result = CompletableDeferred<MessageHistoryResult>()
        val viewModel = viewModel()
        val gateway = MessageHistoryGateway { _, _, _, _ ->
            withContext(NonCancellable) { result.await() }
        }

        viewModel.openConversation(session, conversation(1), gateway)
        viewModel.bindSession(
            SessionRecord(
                token = "replacement-token",
                userId = "33333333-3333-3333-3333-333333333333",
                userName = "Replacement user",
                mobileNumber = "+919999999999",
                expiresAtMillis = Long.MAX_VALUE,
                backendOrigin = "https://example.test",
            ),
        )
        result.complete(MessageHistoryResult.Success(listOf(message(1))))

        assertNull(viewModel.selection)
        assertTrue(viewModel.history.messages.isEmpty())
    }

    @Test
    fun reconnect_replacesStaleHistoryWithAuthoritativeFirstPage() {
        val calls = AtomicInteger()
        val viewModel = viewModel()
        val gateway = MessageHistoryGateway { _, _, _, _ ->
            val call = calls.incrementAndGet()
            MessageHistoryResult.Success(
                if (call == 1) listOf(message(1)) else listOf(message(2)),
            )
        }

        viewModel.onConnectionStateChanged(SessionSignalRConnectionState.Connected)
        viewModel.openConversation(session, conversation(1), gateway)
        viewModel.onConnectionStateChanged(SessionSignalRConnectionState.Reconnecting)
        viewModel.onConnectionStateChanged(SessionSignalRConnectionState.Connected)

        assertEquals(listOf(2), viewModel.history.messages.map { it.id })
        assertEquals(2, calls.get())
    }

    @Test
    fun activePageRequest_preventsDuplicatePaginationRequest() {
        val older = CompletableDeferred<MessageHistoryResult>()
        val calls = AtomicInteger()
        val viewModel = viewModel()
        val gateway = MessageHistoryGateway { _, _, page, _ ->
            calls.incrementAndGet()
            if (page == 1) {
                MessageHistoryResult.Success((31..60).map { message(it) })
            } else {
                older.await()
            }
        }

        viewModel.openConversation(session, conversation(1), gateway)
        viewModel.loadOlder()
        viewModel.loadOlder()

        assertEquals(2, calls.get())
        older.complete(MessageHistoryResult.Success(emptyList()))
    }

    @Test
    fun uncertainSend_retriesWithSameOperationId() {
        val vm = viewModel()
        vm.onConnectionStateChanged(SessionSignalRConnectionState.Connected)
        vm.openConversation(session, conversation(1), MessageHistoryGateway { _, _, _, _ ->
            MessageHistoryResult.Success(emptyList())
        })
        vm.updateDraft("Hello")
        val ids = mutableListOf<UUID>()
        val sender = MessageSendGateway { _, _, _, id, _ ->
            ids += id
            if (ids.size == 1) MessageSendResult.Unconfirmed("Unknown") else MessageSendResult.Accepted
        }
        vm.sendMessage(sender)
        assertTrue(vm.composer.uncertain)
        vm.sendMessage(sender)
        assertEquals(2, ids.size)
        assertEquals(ids.first(), ids.last())
        assertEquals("", vm.composer.text)
    }

    @Test
    fun disconnectedSend_doesNotInvokeGateway() {
        val vm = viewModel()
        vm.openConversation(session, conversation(1), MessageHistoryGateway { _, _, _, _ ->
            MessageHistoryResult.Success(emptyList())
        })
        vm.updateDraft("Hello")
        var calls = 0
        vm.sendMessage(MessageSendGateway { _, _, _, _, _ -> calls++; MessageSendResult.Accepted })
        assertEquals(0, calls)
        assertEquals("Hello", vm.composer.text)
    }

    @Test
    fun contentRevision_refreshesHistoryAndSensitiveRevisionClearsChat() {
        val vm = viewModel()
        var count = 0
        vm.onConnectionStateChanged(SessionSignalRConnectionState.Connected)
        vm.observeContentRevision(session, ContentRevision())
        vm.openConversation(session, conversation(1), MessageHistoryGateway { _, _, _, _ ->
            MessageHistoryResult.Success(listOf(message(++count)))
        })
        vm.observeContentRevision(session, ContentRevision(1, 0))
        assertEquals(listOf(2), vm.history.messages.map { it.id })
        vm.updateDraft("Private draft")
        vm.observeContentRevision(session, ContentRevision(2, 1))
        assertNull(vm.selection)
        assertTrue(vm.history.messages.isEmpty())
        assertEquals("", vm.composer.text)
    }

    @Test
    fun cachedHistory_isVisibleButCannotSendUntilAuthoritativeRefresh() {
        val vm = viewModel()
        var online = false
        val gateway = MessageHistoryGateway { _, _, _, _ ->
            if (online) MessageHistoryResult.Success(listOf(message(2)))
            else MessageHistoryResult.Cached(listOf(message(1)))
        }
        vm.openConversation(session, conversation(1), gateway)
        assertEquals(listOf(1), vm.history.messages.map { it.id })
        assertTrue(vm.history.fromCache)
        assertEquals(0, vm.history.loadedPage)
        vm.updateDraft("Hello offline")
        var calls = 0
        vm.sendMessage(MessageSendGateway { _, _, _, _, _ -> calls++; MessageSendResult.Accepted })
        assertEquals(0, calls)
        online = true
        vm.onConnectionStateChanged(SessionSignalRConnectionState.Connected)
        assertFalse(vm.history.fromCache)
        assertEquals(listOf(2), vm.history.messages.map { it.id })
        assertEquals(1, vm.history.loadedPage)
    }

    @Test
    fun disconnect_preservesDisplayedMessagesAndDisablesConfirmedHistoryActions() {
        val vm = viewModel()
        vm.onConnectionStateChanged(SessionSignalRConnectionState.Connected)
        vm.openConversation(session, conversation(1), MessageHistoryGateway { _, _, _, _ ->
            MessageHistoryResult.Success(listOf(message(1)))
        })
        vm.onConnectionStateChanged(SessionSignalRConnectionState.Reconnecting)
        assertTrue(vm.history.fromCache)
        assertEquals(listOf(1), vm.history.messages.map { it.id })
        assertEquals(0, vm.history.loadedPage)
        assertFalse(vm.history.hasMore)
        vm.clearSession()
        assertTrue(vm.history.messages.isEmpty())
        assertFalse(vm.history.fromCache)
    }

    private fun viewModel() = ChatViewModel(
        scopeOverride = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    )

    private fun conversation(id: Int) = ConversationSummary(
        conversationId = id,
        otherUserId = "22222222-2222-2222-2222-222222222222",
        otherUserName = "Other user",
        otherUserMobileNumber = "+919123456789",
        lastMessage = null,
        lastMessageAt = null,
        lastMessageSenderId = null,
        unreadCount = 0,
        isLocked = false,
        isArchived = false,
    )

    private fun message(id: Int, conversationId: Int = 1) = ChatMessage(
        id = id,
        conversationId = conversationId,
        senderId = if (id % 2 == 0) session.userId else "22222222-2222-2222-2222-222222222222",
        senderName = "User",
        receiverId = if (id % 2 == 0) "22222222-2222-2222-2222-222222222222" else session.userId,
        text = "Message " + id,
        sentAt = "2026-12-03T10:00:00." + id.toString().padStart(3, '0') + "Z",
        type = 0,
        isDeletedForEveryone = false,
    )
}
