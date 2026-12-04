package com.example.sandesh.ui.chats

import java.util.Locale

internal data class EmojiEntry(val emoji: String, val alias: String, val name: String,
                               val category: String, val aliases: List<String>, val terms: List<String>, val variant: Boolean)
internal data class EmojiToken(val start: Int, val end: Int, val query: String)

private fun unifiedKey(emoji: String): String {
    val parts = mutableListOf<String>()
    var index = 0
    while (index < emoji.length) {
        val cp = emoji.codePointAt(index)
        parts.add(cp.toString(16).padStart(4, '0'))
        index += Character.charCount(cp)
    }
    return parts.joinToString("-")
}

internal class EmojiCatalog(val entries: List<EmojiEntry>) {
    private val aliases = entries.flatMap { entry -> entry.aliases.map { it to entry } }.toMap()
    fun resolve(query: String): EmojiEntry? = aliases[query.lowercase(Locale.ROOT).replace('-', '_')]
    fun suggestions(query: String): List<EmojiEntry> {
        if (query.isBlank()) return emptyList()
        val q = query.lowercase(Locale.ROOT).replace('-', '_')
        val exact = resolve(q)
        val preferred = listOf("smile", "heart", "fire")
        val candidates = entries.mapNotNull { entry ->
            val rank = when {
                entry == exact -> 0
                preferred.any { it.startsWith(q) && resolve(it) == entry } -> 1
                entry.variant && entry.alias.startsWith(q) &&
                        (q.contains("_tone") || q.contains("_variant") || exact != null) -> 5
                entry.variant -> return@mapNotNull null
                entry.alias.startsWith(q) -> 2
                q in entry.terms -> 3
                entry.terms.any { it.startsWith(q) } -> 4
                else -> return@mapNotNull null
            }
            entry to rank
        }
        return candidates.sortedWith(compareBy<Pair<EmojiEntry, Int>> { it.second }.thenBy { unifiedKey(it.first.emoji) })
            .map { it.first }.distinctBy { it.emoji }.take(8)
    }
    companion object {
        fun read(lines: Sequence<String>): EmojiCatalog = EmojiCatalog(lines.mapNotNull { line ->
            val p = line.split('\t')
            if (p.size != 7) null else EmojiEntry(p[0], p[1], p[2], p[3], p[4].split('|'), p[5].split('|'), p[6] == "1")
        }.toList())
    }
}

internal fun findEmojiToken(text: String, caret: Int, closed: Boolean = false): EmojiToken? {
    if (caret !in 0..text.length || (closed && (caret == 0 || text[caret - 1] != ':'))) return null
    val end = if (closed) caret - 1 else caret
    val match = Regex(":([a-z0-9_+\\-]*)$", RegexOption.IGNORE_CASE)
        .find(text.substring((end - 257).coerceAtLeast(0), end)) ?: return null
    val start = end - match.value.length
    val before = text.substring(0, start)
    if (before.isNotEmpty()) {
        val cp = before.codePointBefore(before.length)
        if (!(Character.isWhitespace(cp) || cp.toChar() in "([{\"'“‘,!?;" || cp >= 0x1F000 || cp == 0xFE0F || cp == 0x20E3 || cp in 0x2600..0x27BF)) return null
        if (Regex("(?:[a-z][a-z\\d+.-]*://|www\\.)\\S*$", RegexOption.IGNORE_CASE).containsMatchIn(before)) return null
    }
    val query = match.groupValues[1].lowercase(Locale.ROOT).replace('-', '_')
    if (closed && query.isEmpty()) return null
    return EmojiToken(start, caret, query)
}

internal fun emojiReplacementEnd(text: String, token: EmojiToken, catalog: EmojiCatalog): Int {
    val suffix = Regex("^[a-z0-9_+\\-]*:", RegexOption.IGNORE_CASE).find(text.substring(token.end)) ?: return token.end
    val complete = findEmojiToken(text, token.end + suffix.value.length, true)
    return if (complete != null && catalog.resolve(complete.query) != null) complete.end else token.end
}
