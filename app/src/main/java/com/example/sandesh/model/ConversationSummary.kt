package com.example.sandesh.model

internal data class ConversationSummary(
    val conversationId: Int,
    val otherUserId: String,
    val otherUserName: String,
    val otherUserMobileNumber: String?,
    val lastMessage: String?,
    val lastMessageAt: String?,
    val lastMessageSenderId: String?,
    val unreadCount: Int,
    val isLocked: Boolean,
    val isArchived: Boolean
)