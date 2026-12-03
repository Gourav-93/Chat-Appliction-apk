package com.example.sandesh.ui.chats

import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.messages.MessageMutationResult
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.ReplyPreview
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal data class MessageActionState(
    val selected: ChatMessage? = null,
    val deleteConfirmation: DeleteConfirmation? = null,
    val infoMessageId: Int? = null,
    val busy: Boolean = false,
    val error: String? = null,
)

internal data class DeleteConfirmation(val message: ChatMessage, val forEveryone: Boolean)

internal class MessageMutationGateway(
    val edit: suspend (SessionRecord, Int, String) -> MessageMutationResult,
    val delete: suspend (SessionRecord, Int, Int, Boolean) -> MessageMutationResult,
)

internal fun ChatMessage.replyPreviewForComposer(currentUserId: String): ReplyPreview = ReplyPreview(
    senderId = senderId,
    senderName = if (senderId.equals(currentUserId, true)) "You" else senderName,
    text = text.ifBlank { if (location != null) "Location" else if (attachments.isNotEmpty()) "Attachment" else "Message unavailable" }.take(120),
    sentAt = sentAt,
)

internal fun ChatMessage.canCopy(): Boolean =
    !isDeletedForEveryone && type == 0 && text.isNotBlank()

internal fun ChatMessage.canReply(connected: Boolean): Boolean =
    connected && !isDeletedForEveryone

internal fun ChatMessage.canDeleteForMe(connected: Boolean): Boolean =
    connected && !isDeletedForEveryone

internal fun ChatMessage.canEdit(currentUserId: String, connected: Boolean, nowMillis: Long): Boolean =
    connected && senderId.equals(currentUserId, true) && !isDeletedForEveryone &&
        type == 0 && text.isNotBlank() && sentAtMillis()?.let { nowMillis <= it + 15 * 60_000L } == true

internal fun ChatMessage.canDeleteForEveryone(
    currentUserId: String,
    connected: Boolean,
    nowMillis: Long,
): Boolean = connected && senderId.equals(currentUserId, true) && !isDeletedForEveryone &&
    sentAtMillis()?.let { nowMillis <= it + 48 * 60 * 60_000L } == true

internal fun ChatMessage.canShowInfo(currentUserId: String): Boolean =
    senderId.equals(currentUserId, true) && !isDeletedForEveryone

private fun ChatMessage.sentAtMillis(): Long? {
    val match = Regex(
        """^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$"""
    ).matchEntire(sentAt.trim()) ?: return null
    val fraction = match.groupValues[2].padEnd(3, '0').take(3)
    val zone = match.groupValues[3].ifBlank { "Z" }.let {
        if (it.length == 5 && (it.startsWith("+") || it.startsWith("-"))) {
            it.substring(0, 3) + ":" + it.substring(3)
        } else it
    }
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone("UTC")
        }.parse(match.groupValues[1] + "." + fraction + zone)?.time
    }.getOrNull()
}
