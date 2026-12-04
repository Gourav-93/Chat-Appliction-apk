package com.example.sandesh.ui.chats

import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.Attachment
import org.junit.Assert.*
import org.junit.Test

class ChatContentIndexTest {
    private fun message(id: Int, text: String, deleted: Boolean = false, attachments: List<Attachment> = emptyList()) =
        ChatMessage(id, 1, "a", "A", "b", text, "2026-12-04T00:00:00Z", 0, deleted, attachments = attachments)
    @Test fun searchUsesLoadedVisibleMessagesNewestFirst() {
        val input = listOf(message(1,"Hello"), message(2,"hello",true), message(3,"HELLO again"))
        assertEquals(listOf(3,1), ChatContentIndex.search(input," hello ").map { it.id })
        assertTrue(ChatContentIndex.search(input," ").isEmpty())
    }
    @Test fun linksAreFilteredAndDeduplicated() {
        val input = listOf(message(1,"https://example.com/a. http://example.com/b!"), message(2,"https://example.com/a"), message(3,"https://hidden.example.com",true), message(4,"ftp://example.com javascript:alert(1) https://"))
        assertEquals(listOf("https://example.com/a","http://example.com/b"), ChatContentIndex.links(input))
    }
    @Test fun attachmentsAreCategorizedAndDeletedItemsExcluded() {
        val image = Attachment("i","image.png","image/png",10)
        val pdf = Attachment("d","file.pdf","application/pdf",20)
        val hidden = Attachment("h","hidden.png","image/png",10)
        val input = listOf(message(1,"",attachments=listOf(image,pdf)),message(2,"",attachments=listOf(image)),message(3,"",true,listOf(hidden)))
        assertEquals(listOf("i"),ChatContentIndex.attachments(input,SharedContentType.Media).map { it.attachment.id })
        assertEquals(listOf("d"),ChatContentIndex.attachments(input,SharedContentType.Docs).map { it.attachment.id })
        assertTrue(ChatContentIndex.attachments(input,SharedContentType.Links).isEmpty())
    }
}
