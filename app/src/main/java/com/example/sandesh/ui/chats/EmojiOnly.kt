package com.example.sandesh.ui.chats

internal fun isEmojiOnlyMessage(value: String): Boolean {
    val text = value.trim()
    if (text.isEmpty()) return false
    var index = 0
    var found = false
    var previousEmoji = false
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        index += Character.charCount(codePoint)
        if (Character.isWhitespace(codePoint)) {
            previousEmoji = false
            continue
        }
        if (codePoint == 0x200D) {
            if (!previousEmoji || index >= text.length) return false
            previousEmoji = false
            continue
        }
        if (codePoint in 0x1F3FB..0x1F3FF) {
            if (!previousEmoji) return false
            continue
        }
        if (codePoint == '#'.code || codePoint == '*'.code || codePoint in '0'.code..'9'.code) {
            if (index < text.length && text.codePointAt(index) == 0xFE0F) index += 1
            if (index >= text.length || text.codePointAt(index) != 0x20E3) return false
            index += 1
            found = true
            previousEmoji = true
            continue
        }
        val hasEmojiVariation = index < text.length && text.codePointAt(index) == 0xFE0F
        if (hasEmojiVariation) index += 1
        if (!isEmojiPresentation(codePoint) && !(hasEmojiVariation && isEmojiCapableSymbol(codePoint))) return false
        found = true
        previousEmoji = true
    }
    return found && previousEmoji
}

private fun isEmojiPresentation(codePoint: Int): Boolean =
    codePoint in 0x1F000..0x1FAFF ||
        codePoint in 0x231A..0x231B || codePoint in 0x23E9..0x23EC ||
        codePoint == 0x23F0 || codePoint == 0x23F3 ||
        codePoint in 0x25FD..0x25FE || codePoint in 0x2648..0x2653 ||
        codePoint in setOf(0x2614, 0x2615, 0x267F, 0x2693, 0x26A1, 0x26AA, 0x26AB,
            0x26BD, 0x26BE, 0x26C4, 0x26C5, 0x26CE, 0x26D4, 0x26EA, 0x26F2, 0x26F3,
            0x26F5, 0x26FA, 0x26FD, 0x2705, 0x270A, 0x270B, 0x2728, 0x274C, 0x274E,
            0x2753, 0x2754, 0x2755, 0x2757, 0x2795, 0x2796, 0x2797, 0x27B0, 0x27BF)

private fun isEmojiCapableSymbol(codePoint: Int): Boolean =
    codePoint in 0x2190..0x21FF || codePoint in 0x2300..0x23FF ||
        codePoint in 0x25A0..0x27FF || codePoint in setOf(0x00A9, 0x00AE, 0x203C, 0x2049, 0x2122, 0x3030, 0x303D, 0x3297, 0x3299)
