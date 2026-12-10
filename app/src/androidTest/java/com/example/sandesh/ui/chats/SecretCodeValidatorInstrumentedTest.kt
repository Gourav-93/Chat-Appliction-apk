// Covers Secret Code length and Unicode rules against the bundled emoji catalog.
package com.example.sandesh.ui.chats

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecretCodeValidatorInstrumentedTest {
    private val validator by lazy {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val catalog = assets.open("emoji-catalog.tsv").bufferedReader().useLines(EmojiCatalog::read)
        SecretCodeValidator(catalog)
    }

    @Test
    fun requiresFourMeaningfulCharactersOrACompleteEmoji() {
        listOf("", "    ", "12", "abc", "a   ", "ééé", "🏽", "🇮", "👍‍😀").forEach {
            assertNotNull(it, validator.error(it))
        }
        listOf("1234", "abcd", "a@12", "éééé", "你好世界", "😊", "🔒", "👍🏽", "🇮🇳", "👨‍👩‍👧‍👦", "1️⃣", "a😊", "😊🔒").forEach {
            assertNull(it, validator.error(it))
        }
    }

    @Test
    fun normalizesBeforeEnforcingTheCodePointLimitAndPreservesWhitespace() {
        val decomposed = "e\u0301"
        assertNull(validator.error(decomposed.repeat(100)))
        assertEquals(SecretCodeError.TooLong, validator.error(decomposed.repeat(101)))
        assertEquals(SecretCodeError.Malformed, validator.error("\uD800"))
        assertEquals(" é123 ", normalizeSecretCode(" ${decomposed}123 "))
    }
}
