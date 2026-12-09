// Covers chat message actions, receipts, and outbound message contracts.
package com.example.sandesh.ui.chats

import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.MessageMutationResult
import com.example.sandesh.data.messages.MessageSendResult
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.MessageReceipt
import com.example.sandesh.model.ReceiptLevel
import com.example.sandesh.model.ReplyPreview
import com.example.sandesh.model.receiptLevel
import com.example.sandesh.model.ConversationSummary
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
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

class AdvancedMessagingTest {
    private val session = SessionRecord(
        token = "token",
        userId = "11111111-1111-1111-1111-111111111111",
        userName = "Me",
        mobileNumber = "+919876543210",
        expiresAtMillis = Long.MAX_VALUE,
        backendOrigin = "https://example.test",
    )
    private val sentAt = "2026-12-03T10:00:00.000Z"
    private val now = requireNotNull(
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSX", Locale.US).parse(sentAt),
    ).time + 60_000

    @Test
    fun replyToIncomingAndOutgoing_preservesOriginalIdInSendContract() {
        listOf(message(1, outgoing = false), message(2, outgoing = true)).forEach { original ->
            val vm = readyVm(listOf(original))
            vm.beginReply(original)
            vm.updateDraft("Reply 😀")
            var replyId: Int? = null
            vm.sendMessage(MessageSendGateway { _, _, _, _, id ->
                replyId = id
                MessageSendResult.Accepted
            })
            assertEquals(original.id, replyId)
            assertEquals("", vm.composer.text)
        }
    }

    @Test
    fun cancelReply_keepsDraftAndClearsQuotedMessage() {
        val original = message(1)
        val vm = readyVm(listOf(original))
        vm.updateDraft("Draft")
        vm.beginReply(original)
        vm.cancelReply()
        assertEquals("Draft", vm.composer.text)
        assertNull(vm.composer.replyToMessageId)
    }

    @Test
    fun deletedMessage_cannotBeRepliedToOrCopied() {
        val deleted = message(1).copy(isDeletedForEveryone = true, text = "")
        val vm = readyVm(listOf(deleted))
        vm.beginReply(deleted)
        assertNull(vm.composer.replyToMessageId)
        assertFalse(deleted.canCopy())
    }

    @Test
    fun editOwnMessage_updatesMessageAndReplyPreviewsWithoutChangingIdentityOrReceipts() {
        val original = message(2, outgoing = true).copy(
            deliveredAt = sentAt,
            readAt = sentAt,
        )
        val reply = message(3).copy(
            replyToMessageId = original.id,
            replyPreview = original.replyPreviewForComposer(session.userId),
        )
        val vm = readyVm(listOf(original, reply))
        vm.beginEdit(original)
        vm.updateDraft("Edited")
        val edited = original.copy(text = "Edited", editedAt = "2026-12-03T10:01:00Z")
        vm.submitComposer(noSend(), gateway(edit = MessageMutationResult.Edited(edited)))
        val result = vm.history.messages.first { it.id == original.id }
        assertEquals(original.id, result.id)
        assertEquals(original.sentAt, result.sentAt)
        assertEquals(original.deliveredAt, result.deliveredAt)
        assertEquals("Edited", result.text)
        assertEquals("Edited", vm.history.messages.first { it.id == reply.id }.replyPreview?.text)
    }

    @Test
    fun editingAnotherUsersMessage_isRejectedLocally() {
        val incoming = message(1, outgoing = false)
        val vm = readyVm(listOf(incoming))
        vm.beginEdit(incoming)
        assertNull(vm.composer.editingMessageId)
        assertEquals("", vm.composer.text)
    }

    @Test
    fun cancelEdit_restoresPreviousDraft() {
        val own = message(2, outgoing = true)
        val vm = readyVm(listOf(own))
        vm.updateDraft("Previous draft")
        vm.beginEdit(own)
        vm.cancelEdit()
        assertEquals("Previous draft", vm.composer.text)
        assertNull(vm.composer.editingMessageId)
    }

    @Test
    fun serverEditRejection_doesNotCorruptOriginalMessage() {
        val own = message(2, outgoing = true)
        val vm = readyVm(listOf(own))
        vm.beginEdit(own)
        vm.updateDraft("Rejected")
        vm.submitComposer(noSend(), gateway(edit = MessageMutationResult.Rejected("Edit window expired.")))
        assertEquals(own.text, vm.history.messages.single().text)
        assertEquals("Edit window expired.", vm.composer.error)
        assertEquals(own.id, vm.composer.editingMessageId)
    }

    @Test
    fun deleteForMe_removesOnlySelectedMessageAndStaleHistoryCannotRestoreIt() {
        val first = message(1)
        val second = message(2)
        val vm = readyVm(listOf(first, second))
        vm.requestDelete(first, forEveryone = false)
        vm.confirmDelete(gateway(delete = MessageMutationResult.Deleted))
        assertEquals(listOf(2), vm.history.messages.map { it.id })
        vm.observeContentRevision(session, com.example.sandesh.data.auth.ContentRevision(1, 0))
        assertEquals(listOf(2), vm.history.messages.map { it.id })
    }

    @Test
    fun deleteForEveryone_createsContentFreeTombstoneAndProtectsReplies() {
        val own = message(2, outgoing = true)
        val reply = message(3).copy(replyToMessageId = own.id, replyPreview = ReplyPreview(text = own.text))
        val vm = readyVm(listOf(own, reply))
        vm.requestDelete(own, forEveryone = true)
        vm.confirmDelete(gateway(delete = MessageMutationResult.Deleted))
        val tombstone = vm.history.messages.first { it.id == own.id }
        assertTrue(tombstone.isDeletedForEveryone)
        assertEquals("", tombstone.text)
        assertNull(tombstone.editedAt)
        assertEquals("This message was deleted", vm.history.messages.first { it.id == reply.id }.replyPreview?.text)
    }

    @Test
    fun duplicateDeleteConfirmation_invokesServerOnce() {
        val own = message(2, outgoing = true)
        val vm = readyVm(listOf(own))
        val pending = CompletableDeferred<MessageMutationResult>()
        val calls = AtomicInteger()
        val gateway = MessageMutationGateway(
            edit = { _, _, _ -> MessageMutationResult.Disconnected },
            delete = { _, _, _, _ ->
                calls.incrementAndGet()
                pending.await()
            },
        )
        vm.requestDelete(own, forEveryone = true)
        vm.confirmDelete(gateway)
        vm.confirmDelete(gateway)
        assertEquals(1, calls.get())
        pending.complete(MessageMutationResult.Deleted)
    }

    @Test
    fun unauthorizedDelete_closesConversationAndClearsPrivateState() {
        val own = message(2, outgoing = true)
        val vm = readyVm(listOf(own))
        vm.requestDelete(own, forEveryone = true)
        vm.confirmDelete(gateway(delete = MessageMutationResult.Restricted))
        assertNull(vm.selection)
        assertTrue(vm.history.messages.isEmpty())
    }

    @Test
    fun sessionReplacementDuringMutation_rejectsStaleCompletion() {
        val own = message(2, outgoing = true)
        val vm = readyVm(listOf(own))
        val pending = CompletableDeferred<MessageMutationResult>()
        vm.requestDelete(own, forEveryone = true)
        vm.confirmDelete(MessageMutationGateway(
            edit = { _, _, _ -> MessageMutationResult.Disconnected },
            delete = { _, _, _, _ -> withContext(NonCancellable) { pending.await() } },
        ))
        vm.clearSession()
        pending.complete(MessageMutationResult.Deleted)
        assertNull(vm.selection)
        assertTrue(vm.history.messages.isEmpty())
    }

    @Test
    fun unicodeEmojiComposer_preservesTextAndSendsExactUnicode() {
        val vm = readyVm(emptyList())
        val value = "Namaste 🙏🏽 भारत 🇮🇳"
        vm.updateDraft(value)
        var sent: String? = null
        vm.sendMessage(MessageSendGateway { _, _, text, _, _ ->
            sent = text
            MessageSendResult.Accepted
        })
        assertEquals(value, sent)
    }

    @Test
    fun messageInfoReceipt_usesActualCachedAndRealtimeTimestampsWithoutDowngrade() {
        val message = message(2, outgoing = true).copy(deliveredAt = sentAt)
        val receipt = MessageReceipt(
            message.id, message.conversationId, message.senderId, message.receiverId,
            deliveredAt = sentAt, readAt = "2026-12-03T10:02:00Z",
        )
        assertEquals(ReceiptLevel.Read, message.receiptLevel(receipt))
        assertEquals(ReceiptLevel.Delivered, message.receiptLevel(null))
    }

    @Test
    fun offlineServerActionsAreDisabled_butCopyEligibilityRemains() {
        val own = message(2, outgoing = true)
        val vm = readyVm(listOf(own), connected = false)
        vm.beginEdit(own)
        vm.requestDelete(own, forEveryone = true)
        assertNull(vm.composer.editingMessageId)
        assertNull(vm.actions.deleteConfirmation)
        assertTrue(own.canCopy())
    }

    @Test
    fun attachmentOnlySend_reusesOperationIdAndPreservesReplyOnRetry() {
        val vm = readyVm(listOf(message(1)))
        val attachment = com.example.sandesh.model.Attachment("aabbccdd-1111-2222-3333-444455556666", "report.pdf", "application/pdf", 100)
        val draft = com.example.sandesh.data.attachments.AttachmentDraft(
            key = "report.pdf:100:content://test/report", uri = "content://test/report",
            fileName = "report.pdf", contentType = "application/pdf", fileSize = 100, isImage = false,
            status = com.example.sandesh.data.attachments.AttachmentDraftStatus.Uploaded, uploaded = attachment,
        )
        vm.beginReply(message(1))
        vm.addAttachment(session, 1, draft)
        val operations = mutableListOf<java.util.UUID>()
        val gateway = MediaSendGateway { _, conversationId, text, operationId, replyId, ids, location ->
            assertEquals(1, conversationId)
            assertEquals("", text)
            assertEquals(1, replyId)
            assertEquals(listOf(attachment.id), ids)
            assertNull(location)
            operations += operationId
            if (operations.size == 1) MessageSendResult.Unconfirmed("Retry") else MessageSendResult.Accepted
        }
        vm.sendMessage(noSend(), gateway)
        assertTrue(vm.composer.uncertain)
        vm.cancelReply()
        vm.removeAttachment(draft.key)
        assertEquals(listOf(draft), vm.composer.attachments)
        vm.sendMessage(noSend(), gateway)
        assertEquals(2, operations.size)
        assertEquals(operations.first(), operations.last())
        assertTrue(vm.composer.attachments.isEmpty())
    }

    @Test
    fun locationOnlySend_usesExistingMediaGatewayAndRejectsInvalidCoordinates() {
        val original = message(1)
        val vm = readyVm(listOf(original))
        val selected = requireNotNull(vm.selection)
        vm.beginReply(original)
        vm.updateDraft("Draft reply")
        val draft = vm.composer

        val invalidPoint = com.example.sandesh.model.SharedLocation(91.0, 0.0)
        val point = com.example.sandesh.model.SharedLocation(22.7, 75.8)
        var sent = false
        val gateway = MediaSendGateway { owner, conversationId, text, _, replyId, ids, location ->
            assertEquals(session, owner)
            assertEquals(selected.conversationId, conversationId)
            assertEquals("", text)
            assertNull(replyId)
            assertTrue(ids.isEmpty())
            assertEquals(point, location)
            sent = true
            MessageSendResult.Accepted
        }

        assertFalse(vm.sendDirectLocation(session, selected, invalidPoint, gateway) { true })
        assertFalse(sent)
        assertNull(vm.locationSendState)
        assertTrue(vm.sendDirectLocation(session, selected, point, gateway) { true })
        assertTrue(sent)
        assertNull(vm.locationSendState)
        assertEquals(draft, vm.composer)
    }

    @Test
    fun mediaDeletion_removesAttachmentsAndCoordinatesFromTombstone() {
        val item = com.example.sandesh.model.Attachment("aabbccdd-1111-2222-3333-444455556666", "photo.png", "image/png", 100)
        val own = message(2, outgoing = true).copy(attachments = listOf(item), location = com.example.sandesh.model.SharedLocation(0.0, 0.0))
        val vm = readyVm(listOf(own))
        vm.requestDelete(own, true)
        vm.confirmDelete(gateway(delete = MessageMutationResult.Deleted))
        assertTrue(vm.history.messages.single().attachments.isEmpty())
        assertNull(vm.history.messages.single().location)
    }

    private fun readyVm(messages: List<ChatMessage>, connected: Boolean = true): ChatViewModel {
        val vm = ChatViewModel(
            scopeOverride = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            nowMillis = { now },
        )
        if (connected) vm.onConnectionStateChanged(SessionSignalRConnectionState.Connected)
        vm.openConversation(session, conversation(), MessageHistoryGateway { _, _, _, _ ->
            MessageHistoryResult.Success(messages)
        })
        return vm
    }

    private fun gateway(
        edit: MessageMutationResult = MessageMutationResult.Disconnected,
        delete: MessageMutationResult = MessageMutationResult.Disconnected,
    ) = MessageMutationGateway(
        edit = { _, _, _ -> edit },
        delete = { _, _, _, _ -> delete },
    )

    private fun noSend() = MessageSendGateway { _, _, _, _, _ -> MessageSendResult.Disconnected }

    private fun conversation() = ConversationSummary(
        1,
        "22222222-2222-2222-2222-222222222222",
        "Other user",
        "+919123456789",
        null,
        null,
        null,
        0,
        false,
        false,
    )

    private fun message(id: Int, outgoing: Boolean = false) = ChatMessage(
        id = id,
        conversationId = 1,
        senderId = if (outgoing) session.userId else "22222222-2222-2222-2222-222222222222",
        senderName = if (outgoing) "Me" else "Other user",
        receiverId = if (outgoing) "22222222-2222-2222-2222-222222222222" else session.userId,
        text = "Message $id",
        sentAt = sentAt,
        type = 0,
        isDeletedForEveryone = false,
    )
}
