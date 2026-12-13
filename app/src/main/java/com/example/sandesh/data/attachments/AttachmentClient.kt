// Retrieves and validates authenticated attachment payloads without an HTTP response cache.
package com.example.sandesh.data.attachments

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.Attachment
import com.example.sandesh.model.validAttachmentId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

internal data class AttachmentCapabilities(val enabled: Boolean, val maxImageBytes: Long, val maxDocumentBytes: Long,
                                           val maxAttachments: Int, val maxTotalBytes: Long)
internal class AttachmentFailure(message: String, val httpStatus: Int? = null) : IOException(message)
internal object AttachmentClient {
    private const val LocalMax = 25L * 1024 * 1024
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).build()
    private val types = mapOf("jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
        "pdf" to "application/pdf", "txt" to "text/plain",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation")
    private fun request(session: SessionRecord, suffix: String): Request.Builder {
        val origin = session.backendOrigin.toHttpUrlOrNull() ?: throw AttachmentFailure("Invalid backend.")
        if (origin.username.isNotEmpty() || origin.password.isNotEmpty() || origin.encodedPath != "/" || origin.query != null || origin.fragment != null ||
            (origin.scheme != "https" && !(origin.scheme == "http" && origin.host == "localhost" && origin.port == 5261))) throw AttachmentFailure("Invalid backend.")
        if (session.expiresAtMillis <= System.currentTimeMillis()) throw AttachmentFailure("Session expired.")
        return Request.Builder().url(origin.newBuilder().addPathSegments("api/attachments/$suffix").build())
            .header("Authorization", "Bearer ${session.token}").header("Cache-Control", "no-store")
            .apply { com.example.sandesh.data.privacy.PrivacyMemory.get(session)?.let { header("X-Privacy-Token", it.token) } }
    }
    private suspend fun <T> execute(request: Request, parse: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use(parse) }
                    if (continuation.isActive) continuation.resumeWith(result)
                    else (result.getOrNull() as? ByteArray)?.fill(0)
                }
            })
        }
    private fun check(response: Response) {
        if (response.isSuccessful) return
        throw AttachmentFailure(when(response.code) {
            401 -> "Session no longer authorized."
            403, 404 -> "Attachment unavailable or access denied."
            413 -> "File is too large."
            429 -> "Too many uploads. Try later."
            503 -> "Attachments disabled or storage unavailable."
            else -> "Attachment request rejected (HTTP ${response.code})."
        }, response.code)
    }
    private fun json(response: Response): JSONObject {
        check(response)
        val input = response.body?.byteStream() ?: throw AttachmentFailure("Missing server response.")
        return JSONObject(input.use { readLimited(it, 64 * 1024L).toString(Charsets.UTF_8) })
    }
    private fun readLimited(input: java.io.InputStream, max: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size().toLong() + n > max) throw AttachmentFailure("File exceeds supported size.")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
    suspend fun capabilities(session: SessionRecord): AttachmentCapabilities = withContext(Dispatchers.IO) {
        execute(request(session, "capabilities").get().build()) { response ->
            val j = json(response)
            AttachmentCapabilities(j.getBoolean("enabled"), j.getLong("maxImageBytes"), j.getLong("maxDocumentBytes"),
                j.getInt("maxAttachments"), j.getLong("maxTotalBytes"))
        }
    }
    suspend fun inspect(context: Context, uri: Uri, limits: AttachmentCapabilities,
                        currentCount: Int, currentBytes: Long): AttachmentDraft = withContext(Dispatchers.IO) {
        if (!limits.enabled || uri.scheme != "content") throw AttachmentFailure("Attachments are unavailable.")
        if (currentCount >= limits.maxAttachments) throw AttachmentFailure("Maximum attachment count reached.")
        val resolver = context.contentResolver
        val metadata = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) null else {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                Pair(if (nameIndex >= 0) cursor.getString(nameIndex) else null,
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else null)
            }
        } ?: throw AttachmentFailure("Selected file is unavailable.")
        val original = metadata.first ?: throw AttachmentFailure("File name unavailable.")
        val name = original.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\p{Cntrl}]"), "_").take(180)
        val mime = types[name.substringAfterLast('.', "").lowercase(Locale.ROOT)]
            ?: throw AttachmentFailure("$name: unsupported file type.")
        val providerMime = resolver.getType(uri)?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (providerMime != null && providerMime != mime) throw AttachmentFailure("$name: unsupported file type.")
        val size = metadata.second ?: resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { value -> value >= 0 } }
            ?: throw AttachmentFailure("$name: file size unavailable.")
        if (size <= 0) throw AttachmentFailure("$name is empty.")
        val perFile = if (mime.startsWith("image/")) limits.maxImageBytes else limits.maxDocumentBytes
        if (size > minOf(LocalMax, perFile)) throw AttachmentFailure("$name exceeds the file size limit.")
        if (currentBytes + size > limits.maxTotalBytes) throw AttachmentFailure("Combined attachment size limit reached.")
        val normalized = uri.normalizeScheme().toString()
        AttachmentDraft(
            key = "$name:$size:$normalized", uri = normalized, fileName = name,
            contentType = mime, fileSize = size, isImage = mime.startsWith("image/")
        )
    }

    suspend fun upload(context: Context, session: SessionRecord, conversationId: Int, draft: AttachmentDraft,
                       limits: AttachmentCapabilities, remainingBytes: Long): Attachment =
        upload(context, session, conversationId, draft.localUri, limits, remainingBytes)

    suspend fun upload(context: Context, session: SessionRecord, conversationId: Int, uri: Uri,
                       limits: AttachmentCapabilities, remainingBytes: Long): Attachment = withContext(Dispatchers.IO) {
        if (!limits.enabled || conversationId <= 0 || uri.scheme != "content") throw AttachmentFailure("Attachment uploads unavailable.")
        val resolver = context.contentResolver
        val original = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: throw AttachmentFailure("File name unavailable.")
        val name = original.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\p{Cntrl}]"), "_").take(180)
        val mime = types[name.substringAfterLast('.', "").lowercase(Locale.ROOT)] ?: throw AttachmentFailure("Unsupported file type.")
        val limit = minOf(LocalMax, remainingBytes, if (mime.startsWith("image/")) limits.maxImageBytes else limits.maxDocumentBytes)
        if (limit <= 0) throw AttachmentFailure("Attachment size limit reached.")
        val bytes = resolver.openInputStream(uri)?.use { readLimited(it, limit) } ?: throw AttachmentFailure("Cannot open selected file.")
        run {
            ensureActive()
            if (bytes.isEmpty()) throw AttachmentFailure("Empty file.")
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("conversationId", conversationId.toString())
                .addFormDataPart("file", name, bytes.toRequestBody(mime.toMediaType())).build()
            execute(request(session, "upload").post(body).build()) { response ->
                val j = json(response)
                val item = Attachment(j.getString("id"), j.getString("fileName"), j.getString("contentType"), j.getLong("fileSize"),
                    if (j.isNull("isAvailable")) null else j.optBoolean("isAvailable"))
                if (!validAttachmentId(item.id) || item.fileSize != bytes.size.toLong() || item.isAvailable == false) throw AttachmentFailure("Invalid attachment response.")
                item
            }
        }
    }
    suspend fun cancel(session: SessionRecord, id: String): Unit = withContext(Dispatchers.IO) {
        require(validAttachmentId(id))
        execute(request(session, id).delete().build()) { check(it) }
    }
    suspend fun download(session: SessionRecord, item: Attachment): ByteArray = withContext(Dispatchers.IO) {
        if (!validAttachmentId(item.id) || item.isAvailable == false || item.fileSize !in 1..LocalMax) throw AttachmentFailure("Attachment unavailable.")
        execute(request(session, item.id).get().build()) { response ->
            check(response)
            val body = response.body ?: throw AttachmentFailure("Empty download.")
            val bytes = body.byteStream().use { readLimited(it, item.fileSize) }
            if (bytes.size.toLong() != item.fileSize) { bytes.fill(0); throw AttachmentFailure("Incomplete download.") }
            bytes
        }
    }
}
