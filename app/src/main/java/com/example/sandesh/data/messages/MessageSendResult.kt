package com.example.sandesh.data.messages

internal sealed interface MessageSendResult {
    data object Accepted : MessageSendResult
    data object Disconnected : MessageSendResult
    data object Restricted : MessageSendResult
    data object PendingAttachmentsUnavailable : MessageSendResult
    data class InvalidRequest(val message: String) : MessageSendResult
    data class Unconfirmed(val message: String) : MessageSendResult
}
