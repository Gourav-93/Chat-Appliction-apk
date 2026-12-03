package com.example.sandesh.data.messages

import com.example.sandesh.model.ChatMessage

internal sealed interface MessageHistoryResult {
    data class Success(val messages: List<ChatMessage>) : MessageHistoryResult
    data class Cached(val messages: List<ChatMessage>) : MessageHistoryResult
    data object Disconnected : MessageHistoryResult
    data object Restricted : MessageHistoryResult
    data class InvalidRequest(val message: String) : MessageHistoryResult
    data class Failure(val message: String, val allowCached: Boolean = false) : MessageHistoryResult
}
