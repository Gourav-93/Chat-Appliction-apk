// Validates newly entered Secret Codes without changing the existing unlock policy.
package com.example.sandesh.ui.chats

import android.icu.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

internal enum class SecretCodeError { Blank, TooShort, TooLong, Malformed }

internal class SecretCodeValidator(catalog: EmojiCatalog?) {
    private val emoji = catalog?.entries?.mapTo(mutableSetOf()) { it.emoji }.orEmpty()
    private val maxEmojiLength = emoji.maxOfOrNull { it.length } ?: 0

    fun error(value: String): SecretCodeError? {
        var offset = 0
        while (offset < value.length) {
            val point = value.codePointAt(offset)
            if (point in 0xD800..0xDFFF) return SecretCodeError.Malformed
            offset += Character.charCount(point)
        }
        val normalized = normalizeSecretCode(value)
        if (normalized.codePointCount(0, normalized.length) > 100) return SecretCodeError.TooLong
        if (normalized.isBlank()) return SecretCodeError.Blank

        val characters = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(normalized) }
        var start = characters.first()
        var end = characters.next()
        var meaningfulCount = 0
        while (end != BreakIterator.DONE) {
            if (containsWholeEmoji(normalized, start, end)) return null
            if (hasMeaningfulCharacter(normalized, start, end)) meaningfulCount++
            start = end
            end = characters.next()
        }
        return when {
            meaningfulCount >= 4 -> null
            meaningfulCount == 0 -> SecretCodeError.Blank
            else -> SecretCodeError.TooShort
        }
    }

    private fun containsWholeEmoji(text: String, start: Int, firstEnd: Int): Boolean {
        // Match complete picker entries even when an older ICU splits a newer emoji sequence.
        if (start > 0 && text.codePointBefore(start) == 0x200D) return false
        var end = firstEnd
        while (end - start <= maxEmojiLength) {
            val continues = end < text.length && isEmojiContinuation(text.codePointAt(end))
            if (!continues && text.substring(start, end) in emoji) return true
            if (end == text.length) break
            end += Character.charCount(text.codePointAt(end))
        }
        return false
    }

    private fun hasMeaningfulCharacter(text: String, start: Int, end: Int): Boolean {
        var offset = start
        while (offset < end) {
            val point = text.codePointAt(offset)
            val kind = Character.getType(point)
            if (!Character.isWhitespace(point) && !Character.isSpaceChar(point) &&
                !isEmojiContinuation(point) && point !in 0x1F1E6..0x1F1FF &&
                kind != Character.CONTROL.toInt() && kind != Character.FORMAT.toInt() &&
                kind != Character.UNASSIGNED.toInt()
            ) return true
            offset += Character.charCount(point)
        }
        return false
    }

    private fun isEmojiContinuation(point: Int): Boolean {
        val kind = Character.getType(point)
        return point == 0x200D || point in 0x1F3FB..0x1F3FF || point in 0xE0020..0xE007F ||
            kind == Character.NON_SPACING_MARK.toInt() ||
            kind == Character.COMBINING_SPACING_MARK.toInt() ||
            kind == Character.ENCLOSING_MARK.toInt()
    }
}

internal fun normalizeSecretCode(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)
