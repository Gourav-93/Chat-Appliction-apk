package com.example.sandesh.ui.chats

import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.Attachment
import java.net.URI

internal enum class SharedContentType { Media, Links, Docs }
internal data class SharedAttachment(val message: ChatMessage, val attachment: Attachment)
internal sealed interface SharedPreview {
    val type: SharedContentType
    data class File(override val type: SharedContentType, val item: SharedAttachment) : SharedPreview
    data class Link(val href: String) : SharedPreview { override val type = SharedContentType.Links }
}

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
        .mapNotNull(::normalizeSharedLink)
        .distinct()
        .toList()

    fun normalizeSharedLink(raw: String): String? = runCatching {
        val source = URI(raw)
        val scheme = source.scheme?.lowercase().takeIf { it == "https" || it == "http" } ?: return null
        val host = source.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val port = if ((scheme == "https" && source.port == 443) ||
            (scheme == "http" && source.port == 80)) -1 else source.port
        URI(
            scheme,
            source.userInfo,
            host,
            port,
            source.rawPath?.ifEmpty { "/" } ?: "/",
            source.rawQuery,
            source.rawFragment,
        ).normalize().toASCIIString()
    }.getOrNull()

    fun previews(messages: List<ChatMessage>): List<SharedPreview> {
        val media = attachments(messages, SharedContentType.Media).take(3)
            .map { SharedPreview.File(SharedContentType.Media, it) }
        val docs = attachments(messages, SharedContentType.Docs).take(3)
            .map { SharedPreview.File(SharedContentType.Docs, it) }
        val links = links(messages).take(3).map(SharedPreview::Link)
        return (media + docs + links).take(3)
    }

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
