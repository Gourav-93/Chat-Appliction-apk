// Verifies encrypted offline cache restoration and authorization boundaries.
package com.example.sandesh

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.messages.OfflineChatCache
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.ReplyPreview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class OfflineChatCacheInstrumentedTest {
    @Test
    fun encryptedSnapshots_surviveReopenAndAreInvalidated() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Isolate the test from real user data and the production cache key.
        val name = "offline-test-${UUID.randomUUID()}"
        val userId = "11111111-1111-1111-1111-111111111111"
        val peerId = "22222222-2222-2222-2222-222222222222"
        fun session(token: String) = SessionRecord(token, userId, "Test", null, Long.MAX_VALUE, "https://example.test")
        val first = session("test-session-a")
        val conversation = ConversationSummary(42, peerId, "Peer", null, "Saved preview", null, null, 1, false, false)
        val message = ChatMessage(
            7, 42, peerId, "Peer", userId, "private-test-message", "2026-12-03T00:00:00Z", 0, false,
            deliveredAt = "2026-12-03T00:00:01Z", readAt = "2026-12-03T00:00:02Z",
            editedAt = "2026-12-03T00:00:03Z", replyToMessageId = 6,
            replyPreview = ReplyPreview(peerId, "Peer", "quoted secret", null, "2026-12-02T23:59:00Z"),
        )
        val cache = OfflineChatCache(context, name)
        val reopened = OfflineChatCache(context, name)
        try {
            cache.bind(first, 0)
            val ticket = requireNotNull(cache.ticket(first))
            cache.saveConversations(ticket, listOf(listOf(conversation))) { true }
            cache.saveHistory(ticket, 42, 1, listOf(message))
            assertEquals(listOf(message), cache.readHistory(ticket, 42))
            val files = File(context.noBackupFilesDir, name).walkTopDown().filter { it.isFile }.toList()
            assertTrue(files.isNotEmpty())
            assertTrue(files.none { bytes ->
                val raw = String(bytes.readBytes(), Charsets.ISO_8859_1)
                raw.contains("private-test-message") || raw.contains("quoted secret")
            })

            val restored = session("test-session-a")
            reopened.bind(restored, 0)
            val restoredTicket = requireNotNull(reopened.ticket(restored))
            assertEquals(listOf(conversation), reopened.readConversations(restoredTicket, 1))
            assertEquals(listOf(message), reopened.readHistory(restoredTicket, 42))
            val edited = message.copy(text = "edited secret", editedAt = "2026-12-03T00:01:00Z")
            reopened.updateEditedMessage(restoredTicket, edited)
            assertEquals("edited secret", reopened.readHistory(restoredTicket, 42)?.single()?.text)
            reopened.applyMessageDeletion(restoredTicket, 42, message.id, forEveryone = true)
            val tombstone = requireNotNull(reopened.readHistory(restoredTicket, 42)?.single())
            assertTrue(tombstone.isDeletedForEveryone)
            assertEquals("", tombstone.text)
            assertNull(tombstone.editedAt)
            reopened.applyMessageDeletion(restoredTicket, 42, message.id, forEveryone = false)
            assertEquals(emptyList<ChatMessage>(), reopened.readHistory(restoredTicket, 42))
            // An empty successful page must replace old content, not resurrect it offline.
            reopened.saveHistory(restoredTicket, 42, 1, emptyList())
            assertEquals(emptyList<ChatMessage>(), reopened.readHistory(restoredTicket, 42))
            reopened.observeSensitiveRevision(1)
            reopened.flushInvalidation()
            assertNull(reopened.readHistory(restoredTicket, 42))
            val current = requireNotNull(reopened.ticket(restored))
            assertNull(reopened.readConversations(current, 1))
            reopened.saveConversations(current, listOf(listOf(conversation.copy(isLocked = true)))) { true }
            assertNull(reopened.readConversations(current, 1))
            reopened.retire()
            reopened.flushInvalidation()
            assertNull(reopened.ticket(restored))
            val next = session("test-session-b")
            reopened.bind(next, 1)
            assertNull(reopened.readHistory(requireNotNull(reopened.ticket(next)), 42))
        } finally {
            reopened.retire()
            reopened.flushInvalidation()
        }
    }
}
