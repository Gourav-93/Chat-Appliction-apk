package com.example.sandesh.data.messages

import com.example.sandesh.model.ChatMessage

internal sealed interface MessageMutationResult {
    data class Edited(val message: ChatMessage) : MessageMutationResult
    data object Deleted : MessageMutationResult
    data object Disconnected : MessageMutationResult
    data object Restricted : MessageMutationResult
    data class Rejected(val message: String) : MessageMutationResult
    data class Unconfirmed(val message: String) : MessageMutationResult
}
