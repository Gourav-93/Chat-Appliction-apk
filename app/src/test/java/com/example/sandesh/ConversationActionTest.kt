package com.example.sandesh

import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.data.conversations.ConversationSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationActionTest {
    @Test fun routesMatchBackend() {
        val expected = mapOf(
            ConversationAction.Archive to ("PUT" to "archive"),
            ConversationAction.Unarchive to ("DELETE" to "archive"),
            ConversationAction.ClearMessages to ("POST" to "clear-messages"),
            ConversationAction.ClearMedia to ("POST" to "clear-media"),
            ConversationAction.DeleteForMe to ("POST" to "delete-for-me"),
        )
        expected.forEach { (action, route) ->
            assertEquals(route.first, action.method)
            assertEquals("/api/conversations/42/${route.second}", action.path(42))
        }
    }

    @Test fun publicSectionsRejectLockedAndWrongSection() {
        for (section in listOf(ConversationSection.Normal, ConversationSection.Archived)) {
            assertFalse(section.accepts(true, false))
            assertFalse(section.accepts(true, true))
        }
        assertTrue(ConversationSection.Normal.accepts(false, false))
        assertFalse(ConversationSection.Normal.accepts(false, true))
        assertTrue(ConversationSection.Archived.accepts(false, true))
        assertFalse(ConversationSection.Archived.accepts(false, false))
    }

    @Test fun lockedSectionAcceptsOnlyLockedChatsRegardlessOfArchive() {
        assertTrue(ConversationSection.Locked.accepts(true, false))
        assertTrue(ConversationSection.Locked.accepts(true, true))
        assertFalse(ConversationSection.Locked.accepts(false, false))
        assertFalse(ConversationSection.Locked.accepts(false, true))
    }

    @Test fun menuActionsMatchSection() {
        assertTrue(ConversationAction.Archive.allowedIn(ConversationSection.Normal))
        assertFalse(ConversationAction.Archive.allowedIn(ConversationSection.Archived))
        assertTrue(ConversationAction.Unarchive.allowedIn(ConversationSection.Archived))
        assertFalse(ConversationAction.Unarchive.allowedIn(ConversationSection.Normal))
        for (action in ConversationAction.entries.filter { it != ConversationAction.Archive && it != ConversationAction.Unarchive }) {
            assertTrue(action.allowedIn(ConversationSection.Normal))
            assertTrue(action.allowedIn(ConversationSection.Archived))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidConversationIdRejected() {
        ConversationAction.DeleteForMe.path(0)
    }
}
