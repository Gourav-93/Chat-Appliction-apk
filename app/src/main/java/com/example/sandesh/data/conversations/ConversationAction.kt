package com.example.sandesh.data.conversations

/** Locked chats take precedence over archive status and require a privacy grant. */
internal enum class ConversationSection(val wireName: String) {
    Normal("normal"), Archived("archived"), Locked("locked");

    fun accepts(isLocked: Boolean, isArchived: Boolean): Boolean =
        if (this == Locked) isLocked else !isLocked && isArchived == (this == Archived)
}

internal enum class ConversationAction(val method: String, val endpoint: String) {
    Archive("PUT", "archive"),
    Unarchive("DELETE", "archive"),
    ClearMessages("POST", "clear-messages"),
    ClearMedia("POST", "clear-media"),
    DeleteForMe("POST", "delete-for-me");

    fun path(conversationId: Int): String {
        require(conversationId > 0)
        return "/api/conversations/$conversationId/$endpoint"
    }

    fun allowedIn(section: ConversationSection): Boolean = when (this) {
        Archive -> section == ConversationSection.Normal
        Unarchive -> section == ConversationSection.Archived
        else -> true
    }
}

internal sealed interface ConversationActionResult {
    data object Success : ConversationActionResult
    data object Unauthorized : ConversationActionResult
    data class Failure(val message: String) : ConversationActionResult
}
