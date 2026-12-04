package com.example.sandesh.ui.chats

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class EmojiCatalogTest {
    private val catalog by lazy {
        val file = listOf(File("src/main/assets/emoji-catalog.tsv"), File("app/src/main/assets/emoji-catalog.tsv"))
            .first { it.isFile }
        file.bufferedReader().useLines(EmojiCatalog::read)
    }
    @Test fun catalogMatchesReactSnapshot() {
        assertEquals(3931, catalog.entries.size)
        assertEquals(2025, catalog.entries.count { it.variant })
        assertEquals("😄", catalog.resolve("smile")?.emoji)
        assertEquals("❤️", catalog.resolve("heart")?.emoji)
        assertEquals("🔥", catalog.resolve("FIRE")?.emoji)
    }
    @Test fun suggestionsAndBoundaries() {
        assertEquals("😄", catalog.suggestions("smi").first().emoji)
        assertTrue(catalog.suggestions("fire").size <= 8)
        assertTrue(catalog.suggestions("zqxzqx").isEmpty())
        assertEquals("smi", findEmojiToken("hello :smi", 10)?.query)
        assertEquals("smile", findEmojiToken(":smile:", 7, true)?.query)
        for (text in listOf("http://test/:smile:", "word:smile:", "https://test?q=:smile:")) {
            assertNull(findEmojiToken(text, text.length, true))
        }
        assertNull(findEmojiToken("12:30", 5))
        assertEquals(7, emojiReplacementEnd(":smile: hi", findEmojiToken(":smile: hi", 4)!!, catalog))
        assertEquals(4, emojiReplacementEnd(":smilxxx: hi", findEmojiToken(":smilxxx: hi", 4)!!, catalog))
    }
}
