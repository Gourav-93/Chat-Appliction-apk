// Renders and caches small, on-demand basemap snapshots for an authorized conversation.
package com.example.sandesh.ui.maps

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.LruCache
import com.example.sandesh.model.SharedLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

internal const val LocationSnapshotAspectRatio = 1.6f
private const val SnapshotCacheBytes = 4 * 1024 * 1024
private val snapshotTimeout = 8.seconds
private const val SnapshotFailureBackoffMillis = 30_000L
private const val MaxMercatorLatitude = 85.05112878
private val snapshotRenderer = Mutex()

internal class LocationMapSnapshots {
    private data class Key(val point: SharedLocation, val darkTheme: Boolean)

    private val images = object : LruCache<Key, Bitmap>(SnapshotCacheBytes) {
        override fun sizeOf(key: Key, value: Bitmap) = value.allocationByteCount
    }
    private val failedUntil = LruCache<Key, Long>(32)
    private var closed = false

    fun cached(point: SharedLocation, darkTheme: Boolean): Bitmap? = images.get(Key(point, darkTheme))

    suspend fun load(
        context: Context,
        point: SharedLocation,
        darkTheme: Boolean,
        allowed: () -> Boolean,
    ): Bitmap? = withContext(Dispatchers.Main) {
        snapshotRenderer.withLock {
            if (closed || !allowed() || !point.isValid() || abs(point.latitude) > MaxMercatorLatitude) return@withLock null
            val key = Key(point, darkTheme)
            // Recheck after the renderer slot opens so matching cards share the completed image.
            images.get(key)?.let { return@withLock it }
            if ((failedUntil.get(key) ?: 0L) > SystemClock.elapsedRealtime()) return@withLock null
            val provider = OpenFreeMapProvider
            val style = provider.styleUrl(darkTheme) ?: return@withLock null
            val result = if (MapLibreEnvironment.prepare(context, provider) == MapAvailability.Ready &&
                !closed && allowed()
            ) {
                currentCoroutineContext().ensureActive()
                renderLocationSnapshot(context, point, style.toString())
            } else null

            if (closed || !allowed()) return@withLock null
            if (result != null) images.put(key, result)
            else failedUntil.put(key, SystemClock.elapsedRealtime() + SnapshotFailureBackoffMillis)
            result
        }
    }

    fun close() {
        closed = true
        // Visible Image composables may still reference evicted bitmaps during disposal.
        images.evictAll()
        failedUntil.evictAll()
    }
}

private suspend fun renderLocationSnapshot(context: Context, point: SharedLocation, styleUrl: String): Bitmap? {
    var snapshotter: MapSnapshotter? = null
    return try {
        val camera = CameraPosition.Builder()
            .target(LatLng(point.latitude, point.longitude))
            .zoom(15.5)
            .build()
        val options = MapSnapshotter.Options(256, 160)
            .withPixelRatio(1.5f)
            .withCameraPosition(camera)
            .withStyleBuilder(Style.Builder().fromUri(styleUrl))
            .withLogo(false)
            // Compose displays the provider credits below the image, including at larger font sizes.
            .withAttribution(false)
        val renderer = MapSnapshotter(context.applicationContext, options)
        snapshotter = renderer
        val result = CompletableDeferred<Bitmap?>()
        renderer.start({ result.complete(it.bitmap) }, { result.complete(null) })
        withTimeoutOrNull(snapshotTimeout) { result.await() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    } finally {
        try {
            snapshotter?.cancel()
        } catch (_: RuntimeException) {
            // The card still has its external-map fallback when the native renderer is unavailable.
        } catch (_: LinkageError) {
            // Native setup can fail before a snapshot has finished.
        }
    }
}
