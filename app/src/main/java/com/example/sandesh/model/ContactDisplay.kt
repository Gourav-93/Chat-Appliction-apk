package com.example.sandesh.model

internal fun normalizeContactAlias(value: String): String? = value.trim().takeIf { it.isNotEmpty() && it.length <= 80 }

internal fun contactDisplayName(original: String, mobile: String?, alias: String?): String =
    alias?.takeIf { it.isNotBlank() } ?: original.trim().ifBlank { mobile?.takeIf { it.isNotBlank() } ?: "Unknown user" }

/** Local filtering only; callers retain the existing server paging controls. */
internal fun ConversationSummary.matchesContactQuery(query: String, alias: String?): Boolean {
    val term = query.trim()
    return term.isEmpty() || listOfNotNull(alias, otherUserName, otherUserMobileNumber)
        .any { it.contains(term, ignoreCase = true) }
}
