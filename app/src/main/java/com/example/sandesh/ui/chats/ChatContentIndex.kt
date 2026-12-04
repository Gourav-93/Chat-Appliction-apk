package com.example.sandesh.ui.chats

import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.Attachment
import java.net.URI

internal enum class SharedContentType { Media, Links, Docs }
internal data class SharedAttachment(val message: ChatMessage, val attachment: Attachment)

internal object ChatContentIndex {
    private val linkPattern = Regex("https?://[^\\s<>\"']+", RegexOption.IGNORE_CASE)

    fun search(messages: List<ChatMessage>, query: String): List<ChatMessage> {
        val term = query.trim()
        if (term.isEmpty()) return emptyList()
        return messages.asReversed().filter { !it.isDeletedForEveryone && it.text.contains(term, ignoreCase = true) }
    }
    fun links(messages: List<ChatMessage>): List<String> = messages.asReversed().asSequence()
        .filterNot { it.isDeletedForEveryone }.flatMap { linkPattern.findAll(it.text) }
        .map { it.value.trimEnd('.', ',', ';', '!', '?', ')', ']') }
        .mapNotNull { raw -> runCatching {
            val uri = URI(raw)
            raw.takeIf { uri.scheme.equals("https", true) || uri.scheme.equals("http", true) }
                ?.takeIf { !uri.host.isNullOrBlank() }
        }.getOrNull() }.distinct().toList()

    fun attachments(messages: List<ChatMessage>, type: SharedContentType): List<SharedAttachment> {
        if (type == SharedContentType.Links) return emptyList()
        return messages.asReversed().asSequence().filterNot { it.isDeletedForEveryone }
            .flatMap { message -> message.attachments.asSequence().map { SharedAttachment(message, it) } }
            .filter { entry ->
                val media = listOf("image/", "audio/", "video/").any { entry.attachment.contentType.startsWith(it, true) }
                media == (type == SharedContentType.Media)
            }.distinctBy { it.attachment.id }.toList()
    }
}
