package com.example.sandesh.ui.chats

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmojiOnlyTest {
    @Test fun recognizesWhitespaceModifiersZwjsAndFlags() {
        listOf("😀", "😀 😄", "👍🏽", "👨‍👩‍👧‍👦", "🇮🇳", "❤️", "1️⃣").forEach {
            assertTrue(it, isEmojiOnlyMessage(it))
        }
    }

    @Test fun rejectsEmptyMixedTextAndTextDefaultSymbols() {
        listOf("", "   ", "hello 😀", "©", "❤", "12:30").forEach {
            assertFalse(it, isEmojiOnlyMessage(it))
        }
    }
}
