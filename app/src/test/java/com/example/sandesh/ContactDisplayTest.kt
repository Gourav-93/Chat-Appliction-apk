package com.example.sandesh

import com.example.sandesh.model.*
import org.junit.Assert.*
import org.junit.Test

class ContactDisplayTest {
    private val chat = ConversationSummary(1, "id", "Original Name", "+911234567890", null, null, null, 0, false, false)
    @Test fun searchMatchesOriginalAliasAndMobile() {
        assertTrue(chat.matchesContactQuery(" original ", "Friend"))
        assertTrue(chat.matchesContactQuery("FRIEND", "Friend"))
        assertTrue(chat.matchesContactQuery("4567", null))
        assertTrue(chat.matchesContactQuery(" ", null))
        assertFalse(chat.matchesContactQuery("missing", "Friend"))
    }
    @Test fun localAliasDoesNotChangeOriginalIdentity() {
        assertEquals("Friend", contactDisplayName(chat.otherUserName, chat.otherUserMobileNumber, "Friend"))
        assertEquals("Original Name", contactDisplayName(chat.otherUserName, chat.otherUserMobileNumber, null))
        assertEquals("Original Name", chat.otherUserName)
    }
    @Test fun normalizeAndFallback() {
        assertEquals("Friend", normalizeContactAlias(" Friend "))
        assertNull(normalizeContactAlias("   "))
        assertNull(normalizeContactAlias("a".repeat(81)))
        assertEquals("123", contactDisplayName("", "123", null))
        assertEquals("Unknown user", contactDisplayName("", null, null))
    }
}
