// Stores encrypted, session-scoped conversation and message snapshots for offline use.
package com.example.sandesh.data.messages

import com.example.sandesh.model.Attachment
import com.example.sandesh.model.SharedLocation


import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.ReplyPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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
private const val MaxMessages = 300
private const val MaxRecordBytes = 8 * 1024 * 1024
private const val MaxCacheBytes = 64L * 1024 * 1024
private const val MaxHistories = 100
private val diskLock = Any()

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

    suspend fun readConversations(ticket: Ticket, page: Int): List<ConversationSummary>? = access(ticket) { dir ->
        if (page !in 1..MaxPages) return@access null
        readArray(dir, ticket, "page-$page")?.let(::decodeConversations)
    }

    suspend fun saveConversations(ticket: Ticket, page: Int, conversations: List<ConversationSummary>) {
        access(ticket) { dir ->
            if (page !in 1..MaxPages || conversations.any { it.isLocked || it.isArchived }) return@access null
            val name = "page-$page"
            val previousPage = readArray(dir, ticket, name)
            val previous = previousPage?.let(::decodeConversations).orEmpty()
            val retained = conversations.map { it.conversationId }.toSet()
            // A removed row may have become locked/deleted/archived. Discard its old history.
            previous.filter { it.conversationId !in retained }.forEach {
                atomic(dir, "history-${it.conversationId}").delete()
            }
            // The server's short page ends the normal-chat list. Later cached pages
            // are no longer authoritative and may contain conversations now hidden.
            if (conversations.size < 30) {
                for (laterPage in (page + 1)..MaxPages) {
                    readArray(dir, ticket, "page-$laterPage")?.let(::decodeConversations).orEmpty()
                        .filter { it.conversationId !in retained }.forEach {
                            atomic(dir, "history-${it.conversationId}").delete()
                        }
                    atomic(dir, "page-$laterPage").delete()
                }
            }
            val values = JSONArray()
            conversations.forEach { values.put(encodeConversation(it)) }
            val serialized = values.toString()
            // Finish pruning before deciding whether the committed page already matches.
            if (previousPage?.toString() != serialized) write(dir, ticket, name, serialized)
            Unit
        }
    }

    suspend fun readHistory(ticket: Ticket, conversationId: Int): List<ChatMessage>? = access(ticket) { dir ->
        if (!knownNormalConversation(dir, ticket, conversationId)) return@access null
        readObject(dir, ticket, "history-$conversationId")?.getJSONArray("messages")
            ?.let { decodeMessages(it, conversationId, ticket.session.userId) }
    }

    suspend fun saveHistory(ticket: Ticket, conversationId: Int, page: Int, messages: List<ChatMessage>) {
        access(ticket) { dir ->
            if (page !in 1..MaxPages || !knownNormalConversation(dir, ticket, conversationId)) return@access null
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
            write(dir, ticket, name, snapshot.toString())
            pruneHistories(dir)
            Unit
        }
    }

    suspend fun removeHistory(ticket: Ticket, conversationId: Int) {
        access(ticket) { dir -> atomic(dir, "history-$conversationId").delete(); Unit }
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
                result.takeIf { isCurrent(ticket) }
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
        val file = atomic(dir, name)
        return try {
            val raw = file.openRead().use { input ->
                if (input.channel.size() !in 29L..MaxRecordBytes.toLong()) return null
                input.readBytes()
            }
            if (raw[0] != CacheVersion) return null
            val key = encryptionKey(false) ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, raw.copyOfRange(1, 13)))
            cipher.updateAAD(aad(ticket, name))
            val plain = cipher.doFinal(raw, 13, raw.size - 13)
            try { String(plain, Charsets.UTF_8) } finally { plain.fill(0) }
        } catch (_: Exception) { null }
    }

    private fun write(dir: File, ticket: Ticket, name: String, value: String) {
        if (!isCurrent(ticket)) return
        val plain = value.toByteArray(Charsets.UTF_8)
        try {
            if (plain.size > MaxRecordBytes - 29) return
            val key = encryptionKey(true) ?: return
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            if (cipher.iv.size != 12) return
            cipher.updateAAD(aad(ticket, name))
            val raw = byteArrayOf(CacheVersion) + cipher.iv + cipher.doFinal(plain)
            val file = atomic(dir, name)
            val stream = file.startWrite()
            try {
                stream.write(raw)
                file.finishWrite(stream)
            } catch (failure: Exception) {
                file.failWrite(stream)
                throw failure
            }
        } finally { plain.fill(0) }
    }

    private fun readArray(dir: File, ticket: Ticket, name: String) = read(dir, ticket, name)?.let(::JSONArray)
    private fun readObject(dir: File, ticket: Ticket, name: String) = read(dir, ticket, name)?.let(::JSONObject)

    private fun knownNormalConversation(dir: File, ticket: Ticket, id: Int): Boolean =
        id > 0 && (1..MaxPages).any { page ->
            readArray(dir, ticket, "page-$page")?.let(::decodeConversations)?.any { it.conversationId == id } == true
        }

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

    private fun decodeConversations(array: JSONArray): List<ConversationSummary> = (0 until array.length()).map { index ->
        val c = array.getJSONObject(index)
        ConversationSummary(c.getInt("id"), c.getString("user"), c.getString("name"), c.stringOrNull("mobile"),
            c.stringOrNull("last"), c.stringOrNull("lastAt"), c.stringOrNull("lastSender"), c.getInt("unread"), false, false)
    }.filter { it.conversationId > 0 && it.otherUserId.isNotBlank() }.take(30)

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
