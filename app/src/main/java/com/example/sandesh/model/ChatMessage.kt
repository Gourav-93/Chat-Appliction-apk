package com.example.sandesh.model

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
)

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
        text = text.orEmpty(),
        sentAt = safeSentAt,
        type = type,
        isDeletedForEveryone = isDeletedForEveryone,
        deliveredAt = deliveredAt,
        readAt = readAt,
    )
}
