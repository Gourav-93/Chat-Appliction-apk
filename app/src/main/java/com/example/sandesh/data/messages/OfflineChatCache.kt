// Stores encrypted chat history and image renditions for the current authorized session.
package com.example.sandesh.data.messages

import com.example.sandesh.data.attachments.ImagePreviewKey
import com.example.sandesh.data.attachments.ImagePreviewRendition
import com.example.sandesh.data.attachments.ImagePreviewMetrics
import com.example.sandesh.model.Attachment
import com.example.sandesh.model.SharedLocation


import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.conversations.ConversationClient.PAGE_SIZE
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.ReplyPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val CacheAlias = "com.example.sandesh.offline.history.v1"
private const val CacheVersion: Byte = 1
private const val MaxPages = 10
private const val ConversationsRecord = "conversations"
private const val MaxMessages = 300
private const val MaxRecordBytes = 8 * 1024 * 1024
private const val MaxCacheBytes = 64L * 1024 * 1024
private const val MaxHistories = 100
internal const val MaxImagePreviewBytes = 18 * 1024 * 1024
private const val MaxPreviewDiskBytes = 64L * 1024 * 1024
private const val MaxPreviewDiskEntries = 96
internal const val MaxImageThumbnailBytes = 5 * 1024 * 1024
private const val MaxThumbnailDiskBytes = 16L * 1024 * 1024
private const val MaxThumbnailDiskEntries = 256
private val diskLock = Any()

internal data class MessageHistoryCacheRevision(val sensitiveRevision: Long, val cacheRevision: Long)

internal enum class ImagePreviewWriteOutcome { Committed, MembershipUnavailable, Rejected, Failed }

internal val MessageHistoryResult.rejectsCachedHistory: Boolean
    get() = this is MessageHistoryResult.InvalidRequest ||
        (this is MessageHistoryResult.Failure && !allowCached)

/** Encrypted, bounded snapshots of normal chats already fetched from the server. */
internal class OfflineChatCache(context: Context, storageName: String = "sandesh-offline-v1") {
    init { require(storageName.matches(Regex("[a-zA-Z0-9-]{1,80}"))) }
    private val root = File(context.applicationContext.noBackupFilesDir, storageName)
    private val keyAlias = "$CacheAlias.$storageName"
    private val stateLock = Any()
    private var owner: SessionRecord? = null
    private var generation = 0L
    private var purgeRequired = false
    private var sensitiveRevision = 0L

    internal class Ticket internal constructor(
        internal val session: SessionRecord,
        internal val generation: Long,
        internal val namespace: String,
    )

    fun bind(session: SessionRecord, revision: Long) = synchronized(stateLock) {
        if (owner !== session) {
            if (owner != null) purgeRequired = true
            owner = session
            generation++
        }
        sensitiveRevision = revision
    }

    fun observeSensitiveRevision(revision: Long): Boolean = synchronized(stateLock) {
        if (revision <= sensitiveRevision) return@synchronized false
        sensitiveRevision = revision
        if (owner == null) return@synchronized false
        generation++
        purgeRequired = true
        true
    }

    fun invalidateContents() = synchronized(stateLock) {
        generation++
        purgeRequired = true
    }

    fun retire() = synchronized(stateLock) {
        owner = null
        generation++
        purgeRequired = true
    }

    fun ticket(session: SessionRecord): Ticket? = synchronized(stateLock) {
        if (owner !== session || session.expiresAtMillis <= System.currentTimeMillis()) return@synchronized null
        Ticket(session, generation, sha256(session.backendOrigin + "\u0000" + session.userId + "\u0000" + session.token))
    }

    fun isCurrent(ticket: Ticket): Boolean = synchronized(stateLock) {
        owner === ticket.session && generation == ticket.generation &&
            ticket.session.expiresAtMillis > System.currentTimeMillis()
    }

    // Called after marking the generation retired; never allow reads/writes from an old ticket.
    suspend fun flushInvalidation() = withContext(Dispatchers.IO) {
        synchronized(diskLock) { purgeIfRequired() }
    }

    suspend fun readConversations(ticket: Ticket, page: Int): List<ConversationSummary>? =
        readDashboardConversations(ticket)?.getOrNull(page - 1)

    suspend fun readDashboardConversations(ticket: Ticket): List<List<ConversationSummary>>? =
        access(ticket) { dir -> readConversationPages(dir, ticket) }

    suspend fun saveConversations(
        ticket: Ticket, pages: List<List<ConversationSummary>>, isLatest: () -> Boolean,
    ) {
        val context = kotlin.coroutines.coroutineContext
        val canCommit = { context.isActive && isLatest() && isCurrent(ticket) }
        access(ticket) { dir ->
            val prefix = pages.take(MaxPages)
            if (!canCommit() || !validConversationPages(prefix)) return@access null
            val serialized = encodeConversationPages(prefix)
            if (read(dir, ticket, ConversationsRecord) != serialized &&
                !write(dir, ticket, ConversationsRecord, serialized, canCommit)
            ) return@access null
            if (!canCommit()) return@access null
            deleteLegacyConversationPages(dir)
            // A complete Normal list can retire missing histories. A bounded prefix cannot.
            if (pages.size <= MaxPages && prefix.last().size < PAGE_SIZE) {
                val present = prefix.flatten().mapTo(mutableSetOf()) { it.conversationId }
                dir.listFiles().orEmpty().forEach { file ->
                    if (!file.name.startsWith("history-") || !file.name.endsWith(".cache")) return@forEach
                    val id = file.name.removePrefix("history-").removeSuffix(".cache").toIntOrNull()
                    if (id != null && id !in present && canCommit()) atomic(dir, "history-$id").delete()
                }
                val images = File(dir, "images")
                imageFiles(images).forEach { file ->
                    val id = file.name.removePrefix("image-").substringBefore('-').toIntOrNull()
                    if (id != null && id !in present && canCommit()) {
                        atomic(images, file.name.removeSuffix(".cache")).delete()
                    }
                }
            }
            pruneHistories(dir)
            Unit
        }
    }

    suspend fun readHistory(ticket: Ticket, conversationId: Int): List<ChatMessage>? = access(ticket) { dir ->
        if (!knownNormalConversation(dir, ticket, conversationId)) return@access null
        readObject(dir, ticket, "history-$conversationId")?.getJSONArray("messages")
            ?.let { decodeMessages(it, conversationId, ticket.session.userId) }
    }

    suspend fun saveHistory(
        ticket: Ticket, conversationId: Int, page: Int, messages: List<ChatMessage>,
        isLatest: () -> Boolean = { true },
    ) {
        val context = kotlin.coroutines.coroutineContext
        val canCommit = { context.isActive && isLatest() }
        access(ticket) { dir ->
            if (!canCommit() || page !in 1..MaxPages || !knownNormalConversation(dir, ticket, conversationId)) {
                return@access null
            }
            if (messages.any { it.conversationId != conversationId || !belongsTo(it, ticket.session.userId) }) return@access null
            val name = "history-$conversationId"
            // A successful first page is authoritative. Do not retain deleted/cleared older content.
            val old = if (page == 1) null else readObject(dir, ticket, name)
            if (page > 1 && (old == null || page > old.getInt("page") + 1)) return@access null
            val prior = old?.getJSONArray("messages")?.let { decodeMessages(it, conversationId, ticket.session.userId) }.orEmpty()
            val combined = (prior + messages).associateBy { it.id }.values
                .sortedWith(compareBy<ChatMessage> { it.sentAt }.thenBy { it.id }).takeLast(MaxMessages)
            val values = JSONArray()
            combined.forEach { values.put(encodeMessage(it)) }
            val snapshot = JSONObject().put("page", maxOf(old?.optInt("page") ?: 0, page)).put("messages", values)
            if (write(dir, ticket, name, snapshot.toString(), canCommit)) {
                pruneHistories(dir)
                // Reconcile only messages the server returned; absence from a page proves nothing.
                val rows = messages.associateBy { it.id }
                val acceptedNames = mutableMapOf<Int, Set<String>>()
                val images = File(dir, "images")
                imageFiles(images).forEach { file ->
                    val nameParts = file.name.removePrefix("image-").split('-', limit = 3)
                    if (nameParts.firstOrNull()?.toIntOrNull() != conversationId) return@forEach
                    val row = rows[nameParts.getOrNull(1)?.toIntOrNull()] ?: return@forEach
                    if (!canCommit()) return@forEach
                    val accepted = acceptedNames.getOrPut(row.id) {
                        if (row.isDeletedForEveryone) emptySet() else row.attachments.asSequence()
                            .filter { it.isImage && it.isAvailable != false }
                            .map { imageName(ImagePreviewKey(conversationId, row.id, it), ImagePreviewRendition.Full) }
                            .toSet()
                    }
                    val name = file.name.removeSuffix(".cache")
                    if (name.removeSuffix("-inline") !in accepted) atomic(images, name).delete()
                }
            }
            Unit
        }
    }

    suspend fun readImagePreview(
        ticket: Ticket, key: ImagePreviewKey, rendition: ImagePreviewRendition,
    ): ByteArray? = access(ticket) { dir ->
        val images = File(dir, "images")
        val name = imageName(key, rendition)
        val base = atomic(images, name).baseFile
        // Skip decrypting the Normal membership snapshot on a definite image miss. AtomicFile can recover a backup.
        if (!base.isFile && !File(images, "${base.name}.bak").isFile) return@access null
        if (!knownNormalConversation(dir, ticket, key.conversationId)) return@access null
        readBytes(images, ticket, name, imageRecordLimit(rendition))?.also {
            base.setLastModified(System.currentTimeMillis())
        }
    }

    // Check disk membership before encoding so a deferred RAM entry can recover without recompressing.
    suspend fun hasImagePreviewMembership(ticket: Ticket, conversationId: Int): Boolean =
        access(ticket) { dir -> knownNormalConversation(dir, ticket, conversationId) } == true

    suspend fun saveImagePreview(
        ticket: Ticket, key: ImagePreviewKey, rendition: ImagePreviewRendition, bytes: ByteArray, isLatest: () -> Boolean,
    ): ImagePreviewWriteOutcome {
        val context = kotlin.coroutines.coroutineContext
        fun canCommit() = context.isActive && isLatest() && isCurrent(ticket)
        val outcome = access(ticket) { dir ->
            if (!canCommit()) return@access ImagePreviewWriteOutcome.Rejected
            if (!knownNormalConversation(dir, ticket, key.conversationId)) {
                return@access ImagePreviewWriteOutcome.MembershipUnavailable
            }
            val images = File(dir, "images")
            if (!images.isDirectory && !images.mkdir()) return@access ImagePreviewWriteOutcome.Failed
            if (!writeBytes(images, ticket, imageName(key, rendition), bytes, imageRecordLimit(rendition), ::canCommit)) {
                return@access if (canCommit()) ImagePreviewWriteOutcome.Failed else ImagePreviewWriteOutcome.Rejected
            }
            pruneImagePreviews(images, rendition)
            ImagePreviewWriteOutcome.Committed
        }
        return outcome ?: if (canCommit()) ImagePreviewWriteOutcome.Failed else ImagePreviewWriteOutcome.Rejected
    }

    suspend fun removeImagePreview(
        ticket: Ticket, key: ImagePreviewKey, rendition: ImagePreviewRendition? = null,
    ): Boolean = access(ticket) { dir ->
        val images = File(dir, "images")
        val names = if (rendition == null) ImagePreviewRendition.entries.map { imageName(key, it) }
            else listOf(imageName(key, rendition))
        names.forEach { atomic(images, it).delete() }
        images.listFiles().orEmpty().none { file -> names.any { file.name.startsWith("$it.cache") } }
    } == true

    suspend fun removeMessageImages(ticket: Ticket, conversationId: Int, messageId: Int? = null): Boolean =
        access(ticket) { dir -> deleteImagePreviews(File(dir, "images"), conversationId, messageId) } == true

    // Keep the Full name unchanged so earlier encrypted previews remain valid for local migration.
    private fun imageName(key: ImagePreviewKey, rendition: ImagePreviewRendition): String =
        "image-${key.conversationId}-${key.messageId}-" +
            sha256("${key.attachmentId}\u0000${key.fileSize}\u0000${key.contentType}\u0000${key.fileName}") +
            if (rendition == ImagePreviewRendition.Inline) "-inline" else ""

    private fun imageRecordLimit(rendition: ImagePreviewRendition): Int =
        (if (rendition == ImagePreviewRendition.Inline) MaxImageThumbnailBytes else MaxImagePreviewBytes) + 29

    private fun deleteImagePreviews(images: File, conversationId: Int, messageId: Int?): Boolean {
        val prefix = if (messageId == null) "image-$conversationId-" else "image-$conversationId-$messageId-"
        // AtomicFile can leave a base, a backup or a pending file after interrupted writes.
        val matching = images.listFiles().orEmpty().filter { it.name.startsWith(prefix) }
        matching.map { it.name.substringBefore(".cache") }.distinct().forEach { atomic(images, it).delete() }
        return matching.none(File::exists)
    }

    private fun imageFiles(images: File): List<File> =
        images.listFiles().orEmpty().filter { it.name.startsWith("image-") && it.name.endsWith(".cache") }

    private fun pruneImagePreviews(images: File, rendition: ImagePreviewRendition) {
        val inline = rendition == ImagePreviewRendition.Inline
        val byteLimit = if (inline) MaxThumbnailDiskBytes else MaxPreviewDiskBytes
        val entryLimit = if (inline) MaxThumbnailDiskEntries else MaxPreviewDiskEntries
        val files = imageFiles(images).filter { it.name.endsWith("-inline.cache") == inline }.sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        var count = files.size
        for (file in files) {
            if (count <= entryLimit && total <= byteLimit) break
            val bytes = file.length()
            atomic(images, file.name.removeSuffix(".cache")).delete()
            ImagePreviewMetrics.increment(
                if (inline) ImagePreviewMetrics.Counter.ThumbnailDiskEvictions else ImagePreviewMetrics.Counter.FullDiskEvictions,
            )
            total -= bytes
            count--
        }
    }

    suspend fun removeHistory(ticket: Ticket, conversationId: Int, isLatest: () -> Boolean) {
        val context = kotlin.coroutines.coroutineContext
        access(ticket) { dir ->
            if (context.isActive && isLatest() && isCurrent(ticket)) {
                atomic(dir, "history-$conversationId").delete()
                deleteImagePreviews(File(dir, "images"), conversationId, null)
            }
        }
    }

    suspend fun updateEditedMessage(ticket: Ticket, edited: ChatMessage) {
        access(ticket) { dir ->
            val name = "history-${edited.conversationId}"
            if (!knownNormalConversation(dir, ticket, edited.conversationId)) return@access null
            val snapshot = readObject(dir, ticket, name) ?: return@access null
            val messages = decodeMessages(snapshot.getJSONArray("messages"), edited.conversationId, ticket.session.userId)
                .map { message ->
                    when {
                        message.id == edited.id && !message.isDeletedForEveryone -> edited
                        message.replyToMessageId == edited.id -> message.copy(
                            replyPreview = ReplyPreview(
                                senderId = edited.senderId,
                                senderName = edited.senderName,
                                text = edited.text.take(120).let { if (edited.text.length > 120) "$it…" else it },
                                sentAt = edited.sentAt,
                            ),
                        )
                        else -> message
                    }
                }
            writeHistorySnapshot(dir, ticket, name, snapshot.optInt("page", 1), messages)
            Unit
        }
    }

    suspend fun applyMessageDeletion(
        ticket: Ticket,
        conversationId: Int,
        messageId: Int,
        forEveryone: Boolean,
    ) {
        access(ticket) { dir ->
            val name = "history-$conversationId"
            if (!knownNormalConversation(dir, ticket, conversationId)) return@access null
            val snapshot = readObject(dir, ticket, name) ?: return@access null
            val messages = decodeMessages(snapshot.getJSONArray("messages"), conversationId, ticket.session.userId)
                .mapNotNull { message ->
                    when {
                        message.id == messageId && !forEveryone -> null
                        message.id == messageId -> message.copy(
                            text = "", type = 0, isDeletedForEveryone = true, editedAt = null,
                            replyToMessageId = null, replyPreview = null, attachments = emptyList(), location = null,
                        )
                        message.replyToMessageId == messageId -> message.copy(
                            replyPreview = ReplyPreview(
                                text = if (forEveryone) "This message was deleted" else "Message unavailable",
                            ),
                        )
                        else -> message
                    }
                }
            writeHistorySnapshot(dir, ticket, name, snapshot.optInt("page", 1), messages)
            Unit
        }
    }

    private fun writeHistorySnapshot(
        dir: File,
        ticket: Ticket,
        name: String,
        page: Int,
        messages: List<ChatMessage>,
    ) {
        val values = JSONArray()
        messages.takeLast(MaxMessages).forEach { values.put(encodeMessage(it)) }
        write(dir, ticket, name, JSONObject().put("page", page.coerceIn(1, MaxPages)).put("messages", values).toString())
    }

    private suspend fun <T> access(ticket: Ticket, block: (File) -> T?): T? = withContext(Dispatchers.IO) {
        synchronized(diskLock) {
            coroutineContext.ensureActive()
            if (!isCurrent(ticket) || !purgeIfRequired() || !isCurrent(ticket)) return@synchronized null
            try {
                val dir = File(root, ticket.namespace)
                if (!dir.isDirectory && !dir.mkdirs()) return@synchronized null
                // No other session's snapshots may be reused.
                root.listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() }
                val result = block(dir)
                if (isCurrent(ticket)) result else {
                    (result as? ByteArray)?.fill(0)
                    null
                }
            } catch (_: Exception) {
                // Storage failure must not break online messaging or expose plaintext.
                null
            }
        }
    }

    private fun purgeIfRequired(): Boolean {
        val targetGeneration = synchronized(stateLock) {
            if (!purgeRequired) return true
            generation
        }
        return try {
            // Retire the key first; failed file deletion cannot make old ciphertext readable.
            val store = keyStore()
            if (store.containsAlias(keyAlias)) store.deleteEntry(keyAlias)
            if (root.exists() && !root.deleteRecursively()) return false
            synchronized(stateLock) {
                if (generation == targetGeneration) purgeRequired = false
                !purgeRequired
            }
        } catch (_: Exception) { false }
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun encryptionKey(create: Boolean): SecretKey? {
        val store = keyStore()
        if (store.containsAlias(keyAlias)) return store.getKey(keyAlias, null) as? SecretKey
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build())
        }.generateKey()
    }

    private fun atomic(dir: File, name: String) = AtomicFile(File(dir, "$name.cache"))
    private fun aad(ticket: Ticket, name: String) = "sandesh-offline-v1:${ticket.namespace}:$name".toByteArray(Charsets.UTF_8)

    private fun read(dir: File, ticket: Ticket, name: String): String? {
        val plain = readBytes(dir, ticket, name, MaxRecordBytes) ?: return null
        return try { String(plain, Charsets.UTF_8) } finally { plain.fill(0) }
    }

    private fun readBytes(dir: File, ticket: Ticket, name: String, sizeLimit: Int): ByteArray? {
        return try {
            val raw = atomic(dir, name).openRead().use { input ->
                if (input.channel.size() !in 29L..sizeLimit.toLong()) return null
                input.readBytes()
            }
            if (raw[0] != CacheVersion) return null
            val key = encryptionKey(false) ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw.copyOfRange(1, 13)))
            cipher.updateAAD(aad(ticket, name))
            cipher.doFinal(raw, 13, raw.size - 13)
        } catch (_: Exception) { null }
    }

    private fun write(
        dir: File, ticket: Ticket, name: String, value: String, canCommit: () -> Boolean = { true },
    ): Boolean {
        val plain = value.toByteArray(Charsets.UTF_8)
        return try { writeBytes(dir, ticket, name, plain, MaxRecordBytes, canCommit) } finally { plain.fill(0) }
    }

    private fun writeBytes(
        dir: File, ticket: Ticket, name: String, plain: ByteArray, sizeLimit: Int, canCommit: () -> Boolean,
    ): Boolean {
        if (!isCurrent(ticket) || !canCommit() || plain.size > sizeLimit - 29) return false
        val key = encryptionKey(true) ?: return false
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        if (cipher.iv.size != 12) return false
        cipher.updateAAD(aad(ticket, name))
        val raw = byteArrayOf(CacheVersion) + cipher.iv + cipher.doFinal(plain)
        val file = atomic(dir, name)
        val stream = file.startWrite()
        try {
            stream.write(raw)
            if (!isCurrent(ticket) || !canCommit()) {
                file.failWrite(stream)
                return false
            }
            file.finishWrite(stream)
            return true
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    private fun readArray(dir: File, ticket: Ticket, name: String) = read(dir, ticket, name)?.let(::JSONArray)
    private fun readObject(dir: File, ticket: Ticket, name: String) = read(dir, ticket, name)?.let(::JSONObject)

    private fun readConversationPages(dir: File, ticket: Ticket): List<List<ConversationSummary>>? {
        val stored = readObject(dir, ticket, ConversationsRecord)
        if (stored != null) {
            val rows = stored.getJSONObject("rows")
            val order = stored.getJSONArray("pages")
            if (order.length() !in 1..MaxPages) return null
            val pages = List(order.length()) { page ->
                val ids = order.getJSONArray(page)
                if (ids.length() > PAGE_SIZE) return null
                List(ids.length()) { index ->
                    val id = ids.getInt(index)
                    decodeConversation(rows.getJSONObject(id.toString())).also {
                        if (it.conversationId != id) return null
                    }
                }
            }
            return pages.takeIf { validConversationPages(it) && rows.length() == it.sumOf { page -> page.size } }
        }
        if (atomic(dir, ConversationsRecord).baseFile.exists()) return null

        // Old pages were written independently. Import only their contiguous, unambiguous prefix.
        val seen = mutableSetOf<Int>()
        val legacy = mutableListOf<List<ConversationSummary>>()
        for (page in 1..MaxPages) {
            val rows = try {
                readArray(dir, ticket, "page-$page")?.let { values ->
                    if (values.length() > PAGE_SIZE) return@let null
                    List(values.length()) { decodeConversation(values.getJSONObject(it)) }
                }
            } catch (_: org.json.JSONException) { null } ?: break
            if (!rows.all { validNormalConversation(it) && seen.add(it.conversationId) }) break
            legacy.add(rows)
            if (rows.size < PAGE_SIZE) break
        }
        if (legacy.isEmpty()) return null
        if (write(dir, ticket, ConversationsRecord, encodeConversationPages(legacy))) {
            deleteLegacyConversationPages(dir)
            pruneHistories(dir)
        }
        return legacy
    }

    private fun validConversationPages(pages: List<List<ConversationSummary>>): Boolean {
        if (pages.isEmpty() || pages.last().size > PAGE_SIZE || pages.dropLast(1).any { it.size != PAGE_SIZE }) return false
        val seen = mutableSetOf<Int>()
        return pages.all { page -> page.all { validNormalConversation(it) && seen.add(it.conversationId) } }
    }

    private fun validNormalConversation(row: ConversationSummary): Boolean =
        row.conversationId > 0 && row.otherUserId.isNotBlank() && !row.isLocked && !row.isArchived

    private fun encodeConversationPages(pages: List<List<ConversationSummary>>): String {
        val rows = JSONObject()
        val order = JSONArray()
        for (page in pages) {
            val ids = JSONArray()
            for (row in page) {
                rows.put(row.conversationId.toString(), encodeConversation(row))
                ids.put(row.conversationId)
            }
            order.put(ids)
        }
        return JSONObject().put("rows", rows).put("pages", order).toString()
    }

    private fun deleteLegacyConversationPages(dir: File) {
        for (page in 1..MaxPages) atomic(dir, "page-$page").delete()
    }

    private fun knownNormalConversation(dir: File, ticket: Ticket, id: Int): Boolean =
        id > 0 && readConversationPages(dir, ticket)?.any { page -> page.any { it.conversationId == id } } == true

    private fun pruneHistories(dir: File) {
        val histories = dir.listFiles()?.filter { it.name.startsWith("history-") && it.name.endsWith(".cache") }
            ?.sortedBy { it.lastModified() }.orEmpty()
        var total = dir.listFiles()?.sumOf { it.length() } ?: 0L
        var count = histories.size
        for (file in histories) {
            if (count <= MaxHistories && total <= MaxCacheBytes) break
            val size = file.length()
            atomic(dir, file.name.removeSuffix(".cache")).delete()
            total -= size
            count--
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun encodeConversation(c: ConversationSummary) = JSONObject()
        .put("id", c.conversationId).put("user", c.otherUserId).put("name", c.otherUserName)
        .put("mobile", c.otherUserMobileNumber ?: JSONObject.NULL).put("last", c.lastMessage ?: JSONObject.NULL)
        .put("lastAt", c.lastMessageAt ?: JSONObject.NULL).put("lastSender", c.lastMessageSenderId ?: JSONObject.NULL)
        .put("unread", c.unreadCount)

    private fun decodeConversation(c: JSONObject) =
        ConversationSummary(c.getInt("id"), c.getString("user"), c.getString("name"), c.stringOrNull("mobile"),
            c.stringOrNull("last"), c.stringOrNull("lastAt"), c.stringOrNull("lastSender"), c.getInt("unread"), false, false)

    private fun encodeMessage(m: ChatMessage) = JSONObject()
        .put("id", m.id).put("conversation", m.conversationId).put("sender", m.senderId).put("name", m.senderName)
        .put("receiver", m.receiverId).put("text", m.text).put("sent", m.sentAt).put("type", m.type)
        .put("deleted", m.isDeletedForEveryone).put("delivered", m.deliveredAt ?: JSONObject.NULL)
        .put("read", m.readAt ?: JSONObject.NULL).put("edited", m.editedAt ?: JSONObject.NULL)
        .put("replyId", m.replyToMessageId ?: JSONObject.NULL)
        .put("reply", m.replyPreview?.let(::encodeReplyPreview) ?: JSONObject.NULL)
        .put("attachments", JSONArray().apply { if (!m.isDeletedForEveryone) m.attachments.forEach { a ->
            put(JSONObject().put("id", a.id).put("name", a.fileName).put("mime", a.contentType)
                .put("size", a.fileSize).put("available", a.isAvailable ?: JSONObject.NULL))
        } })
        .put("location", m.location?.takeUnless { m.isDeletedForEveryone }?.let {
            JSONObject().put("lat", it.latitude).put("lon", it.longitude)
        } ?: JSONObject.NULL)

    private fun encodeReplyPreview(preview: ReplyPreview) = JSONObject()
        .put("sender", preview.senderId ?: JSONObject.NULL)
        .put("name", preview.senderName ?: JSONObject.NULL)
        .put("text", preview.text)
        .put("kind", preview.kind ?: JSONObject.NULL)
        .put("sent", preview.sentAt ?: JSONObject.NULL)

    private fun decodeMessages(array: JSONArray, conversationId: Int, userId: String): List<ChatMessage> =
        (0 until array.length()).map { index ->
            val m = array.getJSONObject(index)
            ChatMessage(m.getInt("id"), m.getInt("conversation"), m.getString("sender"), m.getString("name"),
                m.getString("receiver"), m.getString("text"), m.getString("sent"), m.getInt("type"),
                m.getBoolean("deleted"), m.stringOrNull("delivered"), m.stringOrNull("read"),
                m.stringOrNull("edited"), m.optInt("replyId").takeIf { it > 0 },
                m.optJSONObject("reply")?.let { preview ->
                    ReplyPreview(preview.stringOrNull("sender"), preview.stringOrNull("name"),
                        preview.optString("text"), preview.stringOrNull("kind"), preview.stringOrNull("sent"))
                },
                attachments = if (m.getBoolean("deleted")) emptyList() else m.optJSONArray("attachments")?.let { items ->
                    (0 until items.length()).mapNotNull { i -> items.optJSONObject(i)?.let { a ->
                        Attachment(a.optString("id"), a.optString("name"), a.optString("mime"), a.optLong("size"),
                            if (a.isNull("available")) null else a.optBoolean("available"))
                            .takeIf { com.example.sandesh.model.validAttachmentId(it.id) && it.fileSize > 0 }
                    } }
                }.orEmpty(),
                location = if (m.getBoolean("deleted")) null else m.optJSONObject("location")?.let {
                    SharedLocation(it.optDouble("lat"), it.optDouble("lon")).takeIf { point -> point.isValid() }
                })
        }.filter { it.id > 0 && it.conversationId == conversationId && belongsTo(it, userId) }
            .distinctBy { it.id }.takeLast(MaxMessages)

    private fun belongsTo(m: ChatMessage, userId: String) =
        m.senderId.equals(userId, true) || m.receiverId.equals(userId, true)

    private fun JSONObject.stringOrNull(name: String): String? = if (isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }
}
