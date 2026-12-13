// Defines the chat activity events, wire payloads, and current session snapshot.
package com.example.sandesh.model

// Wire DTOs intentionally contain only the fields required by this phase.
internal class UserPresencePayload {
    var userId: String? = null
    var isOnline: Boolean? = null
    var lastSeenAt: String? = null
}

internal class MessageReceiptPayload {
    var messageId: Int = 0
    var conversationId: Int = 0
    var senderId: String? = null
    var receiverId: String? = null
    var deliveredAt: String? = null
    var readAt: String? = null
}

internal class TypingPayload {
    var conversationId: Int = 0
    var userId: String? = null
    var isTyping: Boolean = false
}

internal class PrivateDeliveryPayload {
    var acknowledgement: String? = null
}

internal class MessageDeletionPayload {
    var messageId: Int = 0
    var conversationId: Int = 0
}

internal data class MessageReceipt(
    val messageId: Int, val conversationId: Int, val senderId: String,
    val receiverId: String, val deliveredAt: String?, val readAt: String?,
) {
    fun matches(message: ChatMessage): Boolean = messageId == message.id &&
            conversationId == message.conversationId && senderId.equals(message.senderId, true) &&
            receiverId.equals(message.receiverId, true)
}

internal fun MessageReceiptPayload.toReceipt(): MessageReceipt? {
    val sender = senderId?.takeIf { it.isNotBlank() } ?: return null
    val receiver = receiverId?.takeIf { it.isNotBlank() } ?: return null
    if (messageId < 1 || conversationId < 1) return null
    return MessageReceipt(messageId, conversationId, sender, receiver,
        deliveredAt?.takeIf { it.isNotBlank() }, readAt?.takeIf { it.isNotBlank() })
}

internal enum class ReceiptLevel { Sent, Delivered, Read }

internal fun ChatMessage.receiptLevel(receipt: MessageReceipt?): ReceiptLevel {
    val matching = receipt?.takeIf { it.matches(this) }
    return when {
        !readAt.isNullOrBlank() || !matching?.readAt.isNullOrBlank() -> ReceiptLevel.Read
        !deliveredAt.isNullOrBlank() || !matching?.deliveredAt.isNullOrBlank() -> ReceiptLevel.Delivered
        else -> ReceiptLevel.Sent
    }
}

internal fun ChatMessage.needsReadBy(userId: String): Boolean =
    !isDeletedForEveryone && receiverId.equals(userId, true) &&
            !senderId.equals(userId, true) && readAt.isNullOrBlank()

internal data class TypingNotice(val conversationId: Int, val userId: String,
                                 val isTyping: Boolean, val receivedAtNanos: Long)

internal data class ChatActivitySnapshot(
    val presenceRevision: Long = 0L,
    val receipts: Map<Int, MessageReceipt> = emptyMap(),
    val typing: Map<Int, TypingNotice> = emptyMap(),
    val receiptError: String? = null,
    val presenceInvalidationRevision: Long = 0L,
    val participantPresenceRevisions: Map<String, Long> = emptyMap(),
) {
    fun presenceRevisionFor(userId: String): Long? = participantPresenceRevisions[userId.lowercase()]
}

internal sealed interface ChatActivityEvent {
    data class Incoming(val messages: List<SignalRMessagePayload>) : ChatActivityEvent
    data class Edited(val message: SignalRMessagePayload) : ChatActivityEvent
    data class DeletedForMe(val messageId: Int, val conversationId: Int) : ChatActivityEvent
    data class DeletedForEveryone(val messageId: Int, val conversationId: Int) : ChatActivityEvent
    data class PrivateDelivery(val token: String) : ChatActivityEvent
    data class Receipt(val receipt: MessageReceipt) : ChatActivityEvent
    data class Typing(val notice: TypingNotice) : ChatActivityEvent
    data class ParticipantPresenceChanged(val userId: String) : ChatActivityEvent
    data object PresenceChanged : ChatActivityEvent
}
