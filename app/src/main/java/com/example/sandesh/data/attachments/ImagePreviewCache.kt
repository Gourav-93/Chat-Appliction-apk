// Loads encrypted inline thumbnails separately from fullscreen previews and shares authorized image work.
package com.example.sandesh.data.attachments

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.os.Trace
import android.util.LruCache
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.graphics.scale
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.messages.ImagePreviewWriteOutcome
import com.example.sandesh.data.messages.MaxImagePreviewBytes
import com.example.sandesh.data.messages.MaxImageThumbnailBytes
import com.example.sandesh.data.messages.MessageHistoryCacheRevision
import com.example.sandesh.data.messages.OfflineChatCache
import com.example.sandesh.model.Attachment
import com.example.sandesh.model.ChatMessage
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLongArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal data class ImagePreviewKey(
    val conversationId: Int,
    val messageId: Int,
    val attachmentId: String,
    val fileName: String,
    val contentType: String,
    val fileSize: Long,
) {
    constructor(conversationId: Int, messageId: Int, item: Attachment) :
        this(conversationId, messageId, item.id, item.fileName, item.contentType, item.fileSize)

    fun matches(message: ChatMessage): Boolean =
        message.id == messageId && message.conversationId == conversationId && !message.isDeletedForEveryone &&
            message.attachments.any { it.isImage && it.isAvailable != false && this == ImagePreviewKey(conversationId, messageId, it) }
}

internal enum class ImagePreviewRendition { Inline, Full }

internal object ImagePreviewMetrics {
    enum class Counter(val label: String) {
        ThumbnailRamHits("Sandesh thumbnail RAM hits"),
        FullRamHits("Sandesh full preview RAM hits"),
        ThumbnailDiskHits("Sandesh thumbnail disk hits"),
        FullDiskHits("Sandesh full preview disk hits"),
        ThumbnailRamEvictions("Sandesh thumbnail RAM evictions"),
        FullRamEvictions("Sandesh full preview RAM evictions"),
        ThumbnailDiskEvictions("Sandesh thumbnail disk evictions"),
        FullDiskEvictions("Sandesh full preview disk evictions"),
    }

    private val counts = AtomicLongArray(Counter.entries.size)
    fun increment(counter: Counter) {
        if (Build.VERSION.SDK_INT >= 29 && Trace.isEnabled()) {
            Trace.setCounter(counter.label, counts.incrementAndGet(counter.ordinal))
        }
    }

    fun memory(thumbnailBytes: Int, fullBytes: Int) {
        if (Build.VERSION.SDK_INT >= 29 && Trace.isEnabled()) {
            Trace.setCounter("Sandesh thumbnail cache bytes", thumbnailBytes.toLong())
            Trace.setCounter("Sandesh full preview cache bytes", fullBytes.toLong())
        }
    }

    fun startRender(): Long =
        if (Build.VERSION.SDK_INT >= 29 && Trace.isEnabled()) SystemClock.elapsedRealtimeNanos() else 0L

    fun previewCommitted(started: Long) {
        if (started != 0L && Build.VERSION.SDK_INT >= 29 && Trace.isEnabled()) {
            Trace.setCounter("Sandesh image preview commit us", (SystemClock.elapsedRealtimeNanos() - started) / 1_000)
        }
    }
}

internal enum class ImagePreviewSize(val edgeLimit: Int, val pixelLimit: Long = Long.MAX_VALUE) {
    Tile(240), Shared(512), Inline(1536, 1_048_576L), Full(2048),
}

private val previewWork = Semaphore(2)
private val localPreviewWork = Semaphore(2)
private val thumbnailBuildWork = Semaphore(2)

private fun ImagePreviewSize.sample(width: Int, height: Int): Int {
    var sample = 1
    while (width / sample > edgeLimit || height / sample > edgeLimit ||
        (width / sample).toLong() * (height / sample) > pixelLimit
    ) sample *= 2
    return sample
}

private suspend fun decodePreview(bytes: ByteArray, size: ImagePreviewSize): Bitmap =
    withContext(Dispatchers.Default) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw AttachmentFailure("Invalid image.")
        val options = BitmapFactory.Options().apply { inSampleSize = size.sample(bounds.outWidth, bounds.outHeight) }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: throw AttachmentFailure("Invalid image.")
    }

private suspend fun decodeStoredPreview(bytes: ByteArray, rendition: ImagePreviewRendition): Bitmap? =
    withContext(Dispatchers.Default) {
        // These authenticated records contain only renditions encoded from our own bounded bitmaps.
        val limit = if (rendition == ImagePreviewRendition.Inline) ImagePreviewSize.Inline else ImagePreviewSize.Full
        val maxEdge = limit.edgeLimit + 1
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.takeIf {
            it.width <= maxEdge && it.height <= maxEdge && it.width.toLong() * it.height <= limit.pixelLimit
        }
    }

private suspend fun downloadPreview(session: SessionRecord, item: Attachment, size: ImagePreviewSize): Bitmap {
    val bytes = AttachmentClient.download(session, item)
    return try { decodePreview(bytes, size) } finally { bytes.fill(0) }
}

internal suspend fun loadLiveImagePreview(
    session: SessionRecord, item: Attachment, size: ImagePreviewSize, authorized: () -> Boolean,
): Bitmap? = previewWork.withPermit {
    if (!authorized()) return@withPermit null
    downloadPreview(session, item, size).takeIf { authorized() }
}

// The caller owns the current message and network authorization. The store owns cache lifetime and work sharing.
internal class ImagePreviewAccess(
    private val cache: ImagePreviewCache,
    internal val session: SessionRecord,
    internal val revision: MessageHistoryCacheRevision,
    private val scopeValid: () -> Boolean,
    private val readable: (ImagePreviewKey) -> Boolean,
    private val downloadable: () -> Boolean,
) {
    internal fun canPersist(key: ImagePreviewKey): Boolean = scopeValid() && cache.accepts(this, key)

    fun canRead(key: ImagePreviewKey): Boolean = canPersist(key) && readable(key)

    internal fun canDownload(key: ImagePreviewKey): Boolean = canRead(key) && downloadable()

    fun peek(key: ImagePreviewKey, size: ImagePreviewSize): Bitmap? = cache.peek(this, key, size)

    fun recordRamHit(size: ImagePreviewSize) = cache.recordRamHit(size)

    fun recoverPersistence(key: ImagePreviewKey, size: ImagePreviewSize) = cache.recoverPersistence(this, key, size)

    fun drawingFallback(key: ImagePreviewKey, size: ImagePreviewSize): Bitmap? = when (size) {
        ImagePreviewSize.Inline -> peek(key, ImagePreviewSize.Full)
        ImagePreviewSize.Full -> peek(key, ImagePreviewSize.Inline) ?: peek(key, ImagePreviewSize.Shared) ?: peek(key, ImagePreviewSize.Tile)
        else -> null
    }

    suspend fun preloadInline(key: ImagePreviewKey, item: Attachment): Boolean = try {
        cache.load(this, key, item, ImagePreviewSize.Inline, cacheOnly = true) != null
    } catch (cancelled: CancellationException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (_: Exception) {
        false
    }

    suspend fun load(key: ImagePreviewKey, item: Attachment, size: ImagePreviewSize): Bitmap? =
        cache.load(this, key, item, size)
}

internal class ImagePreviewCache(
    private val scope: CoroutineScope,
    private val disk: OfflineChatCache?,
    private val dashboardMembershipWrite: (SessionRecord, MessageHistoryCacheRevision) -> Job?,
    private val onUnauthorized: (SessionRecord) -> Unit,
    private val onInvalidationRequired: (SessionRecord) -> Unit,
) {
    private data class Variant(val key: ImagePreviewKey, val size: ImagePreviewSize)
    private data class Request(val key: ImagePreviewKey, val rendition: ImagePreviewRendition)
    private class Reader(val visible: Boolean, val mayDownload: () -> Boolean)
    private class Flight(
        val access: ImagePreviewAccess,
        val startedSpeculatively: Boolean,
        val result: CompletableDeferred<Bitmap?>,
        val work: Job,
    ) {
        val readers = mutableListOf<Reader>()
        var finishLocalRead = false

        fun cancel() {
            result.cancel()
            work.cancel()
        }
    }

    private class CachedPreview(val bitmap: Bitmap, var needsPersistence: Boolean) {
        var writing = false
        var checkedMembership = false
        var membershipWrite: Job? = null
        var remainingWriteAttempts = 2

        fun canAttemptPersistence(writer: Job?): Boolean =
            needsPersistence && !writing && remainingWriteAttempts > 0 &&
                (!checkedMembership || membershipWrite !== writer)
    }

    private class BitmapCache(limitMiB: Int, private val eviction: ImagePreviewMetrics.Counter) :
        LruCache<Variant, CachedPreview>(limitMiB * 1024 * 1024) {
        override fun sizeOf(key: Variant, value: CachedPreview) = value.bitmap.allocationByteCount

        override fun entryRemoved(evicted: Boolean, key: Variant, oldValue: CachedPreview, newValue: CachedPreview?) {
            if (evicted) ImagePreviewMetrics.increment(eviction)
        }
    }

    private val thumbnails = BitmapCache(12, ImagePreviewMetrics.Counter.ThumbnailRamEvictions)
    private val fullPreviews = BitmapCache(20, ImagePreviewMetrics.Counter.FullRamEvictions)
    private val flights = mutableMapOf<Request, Flight>()
    private val deleted = mutableStateMapOf<Pair<Int, Int>, Unit>()
    private val deniedConversations = mutableStateMapOf<Int, Unit>()
    private val unavailable = mutableStateMapOf<ImagePreviewKey, Unit>()
    private var owner: SessionRecord? = null
    private var revision: MessageHistoryCacheRevision? = null
    private var generation = 0L

    fun reset() {
        retireWork()
        deleted.clear()
        deniedConversations.clear()
        unavailable.clear()
        owner = null
        revision = null
    }

    private fun retireWork() {
        generation++
        flights.values.forEach(Flight::cancel)
        flights.clear()
        thumbnails.evictAll()
        fullPreviews.evictAll()
        recordMemory()
    }

    private fun bind(access: ImagePreviewAccess) {
        if (owner === access.session && revision == access.revision) return
        if (owner === access.session) retireWork() else reset()
        owner = access.session
        revision = access.revision
    }

    fun accepts(access: ImagePreviewAccess, key: ImagePreviewKey): Boolean =
        owner !== access.session || (
            (key.conversationId to key.messageId) !in deleted &&
                key.conversationId !in deniedConversations && key !in unavailable
        )

    private fun ram(size: ImagePreviewSize) = if (size == ImagePreviewSize.Full) fullPreviews else thumbnails

    fun peek(access: ImagePreviewAccess, key: ImagePreviewKey, size: ImagePreviewSize): Bitmap? =
        if (owner === access.session && revision == access.revision && access.canRead(key)) {
            ram(size)[Variant(key, size)]?.bitmap
        } else null

    fun recordRamHit(size: ImagePreviewSize) {
        ImagePreviewMetrics.increment(
            if (size == ImagePreviewSize.Full) ImagePreviewMetrics.Counter.FullRamHits
            else ImagePreviewMetrics.Counter.ThumbnailRamHits,
        )
    }

    private fun recordMemory() = ImagePreviewMetrics.memory(thumbnails.size(), fullPreviews.size())

    private fun retain(
        key: ImagePreviewKey, size: ImagePreviewSize, bitmap: Bitmap, needsPersistence: Boolean = false,
    ): CachedPreview {
        val entry = CachedPreview(bitmap, needsPersistence)
        ram(size).put(Variant(key, size), entry)
        recordMemory()
        return entry
    }

    fun recoverPersistence(access: ImagePreviewAccess, key: ImagePreviewKey, size: ImagePreviewSize) {
        if (owner !== access.session || revision != access.revision || !access.canRead(key)) return
        val full = size == ImagePreviewSize.Full
        val canonical = if (full) ImagePreviewSize.Full else ImagePreviewSize.Inline
        val entry = ram(canonical)[Variant(key, canonical)] ?: return
        val writer = dashboardMembershipWrite(access.session, access.revision)
        if (!entry.canAttemptPersistence(writer)) return
        val request = Request(key, if (full) ImagePreviewRendition.Full else ImagePreviewRendition.Inline)
        val permits = if (full) previewWork else thumbnailBuildWork
        val version = generation
        scope.launch {
            if (version != generation || !access.canRead(key) || !permits.tryAcquire()) return@launch
            try {
                persist(access, request, entry)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A background cache write must not interrupt an image already on screen.
            } finally {
                permits.release()
            }
        }
    }

    fun discardMessage(session: SessionRecord, conversationId: Int, messageId: Int) {
        bindRevocation(session)
        rememberRevocation(deleted, conversationId to messageId)
        discard { it.conversationId == conversationId && it.messageId == messageId }
    }

    fun discardConversation(session: SessionRecord, conversationId: Int) {
        bindRevocation(session)
        rememberRevocation(deniedConversations, conversationId)
        discard { it.conversationId == conversationId }
    }

    private fun bindRevocation(session: SessionRecord) {
        if (owner === session) return
        reset()
        owner = session
    }

    private fun <T> rememberRevocation(entries: MutableMap<T, Unit>, key: T) {
        if (entries.size >= 512 && key !in entries) entries.remove(entries.keys.first())
        entries[key] = Unit
    }

    private fun discard(matches: (ImagePreviewKey) -> Boolean) {
        flights.keys.filter { matches(it.key) }.forEach { flights.remove(it)?.cancel() }
        removeFromRam(matches)
    }

    private fun removeFromRam(matches: (ImagePreviewKey) -> Boolean) {
        for (cache in listOf(thumbnails, fullPreviews)) {
            cache.snapshot().keys.filter { matches(it.key) }.forEach(cache::remove)
        }
        recordMemory()
    }

    fun reconcile(session: SessionRecord, conversationId: Int, messages: List<ChatMessage>) {
        if (owner !== session) return
        deniedConversations.remove(conversationId)
        if (messages.isEmpty()) return
        val rows = messages.associateBy { it.id }
        fun authoritativeRow(key: ImagePreviewKey) = rows[key.messageId]?.takeIf { it.conversationId == key.conversationId }

        unavailable.keys.filter { key -> authoritativeRow(key)?.let(key::matches) == true }
            .forEach(unavailable::remove)
        discard { key ->
            val invalid = authoritativeRow(key)?.let { !key.matches(it) } == true
            if (invalid) rememberRevocation(unavailable, key)
            invalid
        }
    }

    suspend fun load(
        access: ImagePreviewAccess,
        key: ImagePreviewKey,
        item: Attachment,
        size: ImagePreviewSize,
        cacheOnly: Boolean = false,
    ): Bitmap? {
        if (!access.canRead(key)) return null
        bind(access)
        val version = generation
        fun current() = version == generation && access.canRead(key)
        peek(access, key, size)?.let {
            if (!cacheOnly) {
                recordRamHit(size)
                recoverPersistence(access, key, size)
            }
            return it
        }

        val rendition = if (size == ImagePreviewSize.Full) ImagePreviewRendition.Full else ImagePreviewRendition.Inline
        val bitmap = loadRendition(access, key, item, rendition, ::current, Reader(!cacheOnly) { !cacheOnly })
        if (bitmap == null) {
            if (size == ImagePreviewSize.Full && current() && !access.canDownload(key)) {
                // Seed the existing viewer fallback without publishing a thumbnail as a Full hit.
                loadRendition(access, key, item, ImagePreviewRendition.Inline, ::current, Reader(true) { false })
            }
            return null
        }
        if (!current()) return null
        if (size == ImagePreviewSize.Inline || size == ImagePreviewSize.Full) return bitmap

        val smaller = resize(bitmap, size)
        if (!current()) return null
        return peek(access, key, size) ?: smaller.also { retain(key, size, it) }
    }

    private suspend fun loadRendition(
        access: ImagePreviewAccess, key: ImagePreviewKey, item: Attachment, rendition: ImagePreviewRendition,
        current: () -> Boolean, reader: Reader,
    ): Bitmap? {
        val size = if (rendition == ImagePreviewRendition.Full) ImagePreviewSize.Full else ImagePreviewSize.Inline
        val request = Request(key, rendition)
        repeat(if (reader.visible) 2 else 1) {
            if (!current()) return null
            peek(access, key, size)?.let {
                if (reader.visible) recoverPersistence(access, key, size)
                return it
            }

            val previous = flights[request]
            if (previous != null && previous.access !== access) {
                // RAM and disk keep the same keys across openings; unfinished reads belong to one opening.
                flights.remove(request)
                if (!previous.result.isCompleted) previous.cancel()
            }
            val flight = flights.getOrPut(request) { startFlight(access, request, item, size, current, !reader.visible) }
            flight.readers.add(reader)
            flight.work.start()
            var workerCancelled = false
            val bitmap = try {
                flight.result.await()
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                workerCancelled = true
                null
            } finally {
                flight.readers.remove(reader)
                if (flight.readers.isEmpty() && !flight.finishLocalRead && !flight.result.isCompleted &&
                    flights[request] === flight
                ) {
                    flights.remove(request)
                    flight.cancel()
                }
            }
            // A visible reader can recover once from a speculative miss or a retired worker.
            if (bitmap != null || !reader.visible || (!workerCancelled && !flight.startedSpeculatively)) return bitmap
        }
        return null
    }

    private fun startFlight(
        access: ImagePreviewAccess, request: Request, item: Attachment, size: ImagePreviewSize,
        current: () -> Boolean, startedSpeculatively: Boolean,
    ): Flight {
        val result = CompletableDeferred<Bitmap?>()
        val work = scope.launch(start = CoroutineStart.LAZY) {
            val flight = flights[request]?.takeIf { it.result === result } ?: return@launch
            fun mayDownload() = flight.readers.any { it.mayDownload() }
            fun publish(bitmap: Bitmap, needsPersistence: Boolean = false): CachedPreview {
                val entry = retain(request.key, size, bitmap, needsPersistence)
                result.complete(bitmap)
                return entry
            }
            try {
                val store = disk
                val ticket = withContext(Dispatchers.IO) { store?.ticket(access.session) }
                val residentMaster = if (request.rendition == ImagePreviewRendition.Inline) {
                    peek(access, request.key, ImagePreviewSize.Full)
                } else null
                val restored = if (store != null && ticket != null && residentMaster == null) {
                    readStored(store, ticket, request, flight, current)
                } else null
                if (!current()) return@launch
                if (restored != null) {
                    publish(restored)
                } else if (request.rendition == ImagePreviewRendition.Inline) {
                    // A speculative miss yields to visible rows. Only visible rows migrate a disk-only master.
                    if (flight.readers.isNotEmpty() && (residentMaster != null || flight.readers.any { it.visible })) {
                        thumbnailBuildWork.withPermit {
                            if (!current() || flight.readers.isEmpty()) return@withPermit
                            if (residentMaster != null && flight.readers.any { it.visible }) {
                                recoverPersistence(access, request.key, ImagePreviewSize.Full)
                            }
                            val full = residentMaster ?: loadRendition(
                                access, request.key, item, ImagePreviewRendition.Full, current, Reader(true, ::mayDownload),
                            ) ?: return@withPermit
                            val thumbnail = resize(full, ImagePreviewSize.Inline)
                            if (!current()) return@withPermit
                            val entry = publish(thumbnail, needsPersistence = true)
                            persist(access, request, entry, ticket)
                        }
                    }
                } else if (mayDownload() && access.canDownload(request.key)) {
                    previewWork.withPermit {
                        if (!current() || !mayDownload() || !access.canDownload(request.key)) return@withPermit
                        val full = try {
                            downloadPreview(access.session, item, ImagePreviewSize.Full)
                        } catch (failure: AttachmentFailure) {
                            // Keep an authoritative denial's disk cleanup alive after the row stops waiting.
                            result.completeExceptionally(failure)
                            if (current()) revokeOnDenial(failure, access, request.key, store, ticket)
                            throw failure
                        }
                        if (!current()) return@withPermit
                        val entry = publish(full, needsPersistence = true)
                        persist(access, request, entry, ticket)
                    }
                }
            } catch (cancelled: CancellationException) {
                result.cancel(cancelled)
                throw cancelled
            } catch (failure: Exception) {
                result.completeExceptionally(failure)
            } finally {
                if (flights[request]?.result === result) flights.remove(request)
                result.complete(null)
            }
        }
        return Flight(access, startedSpeculatively, result, work)
    }

    private suspend fun readStored(
        store: OfflineChatCache, ticket: OfflineChatCache.Ticket, request: Request, flight: Flight,
        current: () -> Boolean,
    ): Bitmap? {
        suspend fun read(): Bitmap? {
            if (!current() || flight.readers.isEmpty()) return null
            flight.finishLocalRead = request.rendition == ImagePreviewRendition.Inline
            try {
                val bytes = store.readImagePreview(ticket, request.key, request.rendition) ?: return null
                val bitmap = try { decodeStoredPreview(bytes, request.rendition) } finally { bytes.fill(0) }
                if (bitmap == null) {
                    if (current()) store.removeImagePreview(ticket, request.key, request.rendition)
                    return null
                }
                if (!current() || !store.isCurrent(ticket)) return null
                ImagePreviewMetrics.increment(
                    if (request.rendition == ImagePreviewRendition.Inline) ImagePreviewMetrics.Counter.ThumbnailDiskHits
                    else ImagePreviewMetrics.Counter.FullDiskHits,
                )
                return bitmap
            } finally {
                flight.finishLocalRead = false
            }
        }

        if (flight.readers.any { it.visible }) return localPreviewWork.withPermit { read() }
        // Speculative work can use a spare slot but cannot queue ahead of visible reads.
        if (!localPreviewWork.tryAcquire()) return null
        return try { read() } finally { localPreviewWork.release() }
    }

    private suspend fun revokeOnDenial(
        failure: AttachmentFailure, access: ImagePreviewAccess, key: ImagePreviewKey,
        store: OfflineChatCache?, ticket: OfflineChatCache.Ticket?,
    ) {
        when (failure.httpStatus) {
            401 -> onUnauthorized(access.session)
            403 -> {
                rememberRevocation(deniedConversations, key.conversationId)
                discard { it.conversationId == key.conversationId && it != key }
                flights.remove(Request(key, ImagePreviewRendition.Inline))?.cancel()
                removeFromRam { it == key }
                if (store != null && ticket != null &&
                    !store.removeMessageImages(ticket, key.conversationId) && store.isCurrent(ticket)
                ) onInvalidationRequired(access.session)
            }
            404 -> {
                rememberRevocation(unavailable, key)
                flights.remove(Request(key, ImagePreviewRendition.Inline))?.cancel()
                removeFromRam { it == key }
                if (store != null && ticket != null &&
                    !store.removeImagePreview(ticket, key) && store.isCurrent(ticket)
                ) onInvalidationRequired(access.session)
            }
        }
    }

    private suspend fun resize(bitmap: Bitmap, size: ImagePreviewSize): Bitmap {
        val sample = size.sample(bitmap.width, bitmap.height)
        if (sample == 1) return bitmap
        return withContext(Dispatchers.Default) {
            bitmap.scale((bitmap.width / sample).coerceAtLeast(1), (bitmap.height / sample).coerceAtLeast(1))
        }
    }

    private suspend fun persist(
        access: ImagePreviewAccess, request: Request, entry: CachedPreview,
        readTicket: OfflineChatCache.Ticket? = null,
    ) {
        val store = disk ?: return
        if (!access.canPersist(request.key)) return
        var writer = dashboardMembershipWrite(access.session, access.revision)
        if (!entry.canAttemptPersistence(writer)) return
        entry.writing = true
        val version = generation
        try {
            val ticket = readTicket ?: withContext(Dispatchers.IO) { store.ticket(access.session) } ?: return
            fun canPersist() = generation == version && store.isCurrent(ticket) && access.canPersist(request.key)
            if (!canPersist()) return
            entry.checkedMembership = true
            entry.membershipWrite = writer
            val writerWasPending = writer?.isCompleted == false
            if (!store.hasImagePreviewMembership(ticket, request.key.conversationId)) {
                val pending = dashboardMembershipWrite(access.session, access.revision)
                if (!canPersist() || pending == null || (pending === writer && !writerWasPending)) return
                writer = pending
                entry.membershipWrite = pending
                // Join the existing dashboard write outside the disk lock. A miss stays recoverable in RAM.
                pending.join()
                if (!canPersist() || !store.hasImagePreviewMembership(ticket, request.key.conversationId)) return
            }
            if (!canPersist()) return
            entry.remainingWriteAttempts--
            val rendered = withContext(Dispatchers.Default) {
                val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.PNG
                val limit = if (request.rendition == ImagePreviewRendition.Inline) MaxImageThumbnailBytes else MaxImagePreviewBytes
                val output = ByteArrayOutputStream()
                if (entry.bitmap.compress(format, 65, output) && output.size() <= limit) output.toByteArray() else null
            } ?: run {
                entry.remainingWriteAttempts = 0
                return
            }
            try {
                var outcome = store.saveImagePreview(ticket, request.key, request.rendition, rendered, ::canPersist)
                if (outcome == ImagePreviewWriteOutcome.MembershipUnavailable &&
                    entry.remainingWriteAttempts > 0 && canPersist()
                ) {
                    val pending = dashboardMembershipWrite(access.session, access.revision)
                    if (pending != null && (pending !== writer || !pending.isCompleted)) {
                        // If membership changed during encoding, retry the same bytes once.
                        entry.membershipWrite = pending
                        pending.join()
                        if (canPersist()) {
                            entry.remainingWriteAttempts--
                            outcome = store.saveImagePreview(ticket, request.key, request.rendition, rendered, ::canPersist)
                        }
                    }
                }
                when (outcome) {
                    ImagePreviewWriteOutcome.Committed -> entry.needsPersistence = false
                    ImagePreviewWriteOutcome.MembershipUnavailable -> Unit
                    ImagePreviewWriteOutcome.Rejected -> entry.remainingWriteAttempts = 0
                    // A transient storage failure can retry from RAM even under the same membership write.
                    ImagePreviewWriteOutcome.Failed -> entry.checkedMembership = false
                }
            } finally {
                rendered.fill(0)
            }
        } finally {
            entry.writing = false
        }
    }
}
