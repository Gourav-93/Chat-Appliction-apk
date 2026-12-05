package com.example.sandesh.ui.chats

import com.example.sandesh.data.attachments.AttachmentCapabilities
import com.example.sandesh.data.attachments.AttachmentDraft
import com.example.sandesh.data.attachments.AttachmentDraftStatus
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.MessageSendResult
import com.example.sandesh.model.Attachment
import com.example.sandesh.model.ConversationSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentDraftLifecycleTest {
    private val session = SessionRecord("token", "11111111-1111-1111-1111-111111111111", "Me",
        "+919876543210", Long.MAX_VALUE, "https://example.test")
    private val draft = AttachmentDraft("report:100:content://test/report", "content://test/report",
        "report.pdf", "application/pdf", 100, false)
    private val limits = AttachmentCapabilities(true, 1_000, 1_000, 5, 5_000)

    @Test fun selectionDoesNotUpload_sendUploadsThenSends() {
        val vm = readyVm()
        var uploads = 0
        var sentIds: List<String>? = null
        val transfer = transfer { selected ->
            uploads++
            assertEquals(draft.key, selected.key)
            Attachment("aabbccdd-1111-2222-3333-444455556666", selected.fileName, selected.contentType, selected.fileSize)
        }
        vm.addAttachment(session, 1, draft)
        assertEquals(0, uploads)
        assertEquals(AttachmentDraftStatus.Selected, vm.composer.attachments.single().status)
        vm.sendMessage(noText(), MediaSendGateway { _, _, _, _, _, ids, _ ->
            sentIds = ids
            MessageSendResult.Accepted
        }, transfer)
        assertEquals(1, uploads)
        assertEquals(listOf("aabbccdd-1111-2222-3333-444455556666"), sentIds)
        assertTrue(vm.composer.attachments.isEmpty())
    }

    @Test fun uploadFailurePreservesDraftForIndividualRetry() {
        val vm = readyVm()
        var attempts = 0
        val transfer = transfer {
            attempts++
            if (attempts == 1) error("temporary")
            Attachment("aabbccdd-1111-2222-3333-444455556666", it.fileName, it.contentType, it.fileSize)
        }
        vm.addAttachment(session, 1, draft)
        vm.sendMessage(noText(), MediaSendGateway { _, _, _, _, _, _, _ -> MessageSendResult.Accepted }, transfer)
        assertEquals(AttachmentDraftStatus.Failed, vm.composer.attachments.single().status)
        assertFalse(vm.composer.sending)
        vm.sendMessage(noText(), MediaSendGateway { _, _, _, _, _, _, _ -> MessageSendResult.Accepted }, transfer)
        assertEquals(2, attempts)
        assertTrue(vm.composer.attachments.isEmpty())
    }

    @Test fun expiredPendingBatchIsResetAndReusesClientMessageId() {
        val vm = readyVm()
        var uploads = 0
        val operations = mutableListOf<java.util.UUID>()
        val transfer = transfer {
            uploads++
            Attachment(if (uploads == 1) "aabbccdd-1111-2222-3333-444455556666" else "aabbccdd-1111-2222-3333-444455556667",
                it.fileName, it.contentType, it.fileSize)
        }
        vm.addAttachment(session, 1, draft)
        vm.sendMessage(noText(), MediaSendGateway { _, _, _, operation, _, _, _ ->
            operations += operation
            if (operations.size == 1) MessageSendResult.PendingAttachmentsUnavailable else MessageSendResult.Accepted
        }, transfer)
        assertEquals(AttachmentDraftStatus.RetryRequired, vm.composer.attachments.single().status)
        assertNull(vm.composer.attachments.single().uploaded)
        vm.sendMessage(noText(), MediaSendGateway { _, _, _, operation, _, _, _ ->
            operations += operation
            MessageSendResult.Accepted
        }, transfer)
        assertEquals(2, uploads)
        assertEquals(operations.first(), operations.last())
    }

    private fun readyVm(): ChatViewModel {
        val vm = ChatViewModel(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
        vm.onConnectionStateChanged(SessionSignalRConnectionState.Connected)
        vm.openConversation(session, ConversationSummary(
                conversationId = 1, otherUserId = "22222222-2222-2222-2222-222222222222",
                otherUserName = "Other", otherUserMobileNumber = "+919999999999", lastMessage = null,
                lastMessageAt = null, lastMessageSenderId = null, unreadCount = 0, isLocked = false, isArchived = false,
            ),
            MessageHistoryGateway { _, _, _, _ -> MessageHistoryResult.Success(emptyList()) })
        return vm
    }

    private fun transfer(upload: suspend (AttachmentDraft) -> Attachment) = object : AttachmentTransferGateway {
        override suspend fun capabilities(session: SessionRecord) = limits
        override suspend fun upload(session: SessionRecord, conversationId: Int, draft: AttachmentDraft,
                                    limits: AttachmentCapabilities, remainingBytes: Long) = upload(draft)
        override suspend fun cancel(session: SessionRecord, attachmentId: String) = Unit
    }

    private fun noText() = MessageSendGateway { _, _, _, _, _ -> error("text gateway must not be used") }
}
