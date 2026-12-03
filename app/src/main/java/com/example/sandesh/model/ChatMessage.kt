package com.example.sandesh.model

internal data class ReplyPreview(
    val senderId: String? = null,
    val senderName: String? = null,
    val text: String,
    val kind: String? = null,
    val sentAt: String? = null,
)

internal data class ChatMessage(
    val id: Int,
    val conversationId: Int,
    val senderId: String,
    val senderName: String,
    val receiverId: String,
    val text: String,
    val sentAt: String,
    val type: Int,
    val isDeletedForEveryone: Boolean,
    val deliveredAt: String? = null,
    val readAt: String? = null,
    val editedAt: String? = null,
    val replyToMessageId: Int? = null,
    val replyPreview: ReplyPreview? = null,
    val attachments: List<Attachment> = emptyList(),
    val location: SharedLocation? = null,
)

internal class SignalRReplyPreviewPayload {
    var senderId: String? = null
    var senderName: String? = null
    var text: String? = null
    var kind: String? = null
    var sentAt: String? = null
}

internal class SignalRMessagePayload {
    var id: Int = 0
    var conversationId: Int = 0
    var senderId: String? = null
    var senderName: String? = null
    var receiverId: String? = null
    var text: String? = null
    var sentAt: String? = null
    var type: Int = 0
    var isDeletedForEveryone: Boolean = false
    var deliveredAt: String? = null
    var readAt: String? = null
    var editedAt: String? = null
    var replyToMessageId: Int? = null
    var replyPreview: SignalRReplyPreviewPayload? = null
    var attachments: Array<SignalRAttachmentPayload>? = null
    var location: SignalRLocationPayload? = null
}

internal fun SignalRMessagePayload.toChatMessage(expectedConversationId: Int): ChatMessage? {
    val safeSenderId = senderId?.takeIf(String::isNotBlank) ?: return null
    val safeReceiverId = receiverId?.takeIf(String::isNotBlank) ?: return null
    val safeSentAt = sentAt?.takeIf(String::isNotBlank) ?: return null
    if (id < 1 || conversationId != expectedConversationId) return null

    return ChatMessage(
        id = id,
        conversationId = conversationId,
        senderId = safeSenderId,
        senderName = senderName.orEmpty(),
        receiverId = safeReceiverId,
        text = if (isDeletedForEveryone) "" else text.orEmpty(),
        attachments = if (isDeletedForEveryone) emptyList() else attachments.orEmpty().mapNotNull { it.toAttachment() },
        location = if (isDeletedForEveryone) null else location?.toLocation(),
        sentAt = safeSentAt,
        type = type,
        isDeletedForEveryone = isDeletedForEveryone,
        deliveredAt = deliveredAt,
        readAt = readAt,
        editedAt = editedAt,
        replyToMessageId = if (isDeletedForEveryone) null else replyToMessageId?.takeIf { it > 0 },
        replyPreview = replyPreview?.takeUnless { isDeletedForEveryone }?.let { preview ->
            ReplyPreview(
                senderId = preview.senderId?.takeIf(String::isNotBlank),
                senderName = preview.senderName?.takeIf(String::isNotBlank),
                text = preview.text.orEmpty(),
                kind = preview.kind?.takeIf(String::isNotBlank),
                sentAt = preview.sentAt?.takeIf(String::isNotBlank),
            )
        },
    )
}
