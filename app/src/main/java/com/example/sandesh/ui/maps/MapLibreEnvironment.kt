// Prepares MapLibre on demand and isolates basemap requests from Sandesh networking.
package com.example.sandesh.ui.maps

import android.content.Context
import com.example.sandesh.BuildConfig
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.log.Logger
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager

internal enum class MapAvailability { Ready, Unavailable }

internal object MapLibreEnvironment {
    private const val AmbientCacheBytes = 24L * 1024 * 1024
    private const val MapTimeoutMillis = 15_000L
    private val setupLock = Mutex()
    private var activeProvider: MapProviderConfig? = null

    // The map screen calls this before creating a MapView. The application does not initialize maps at startup.
    suspend fun prepare(
        context: Context,
        provider: MapProviderConfig = OpenFreeMapProvider,
    ): MapAvailability = withContext(Dispatchers.Main.immediate) {
        setupLock.withLock {
            val configured = activeProvider
            if (configured != null) {
                // MapLibre's HTTP factory is process-wide. Keep the provider stable while maps may be open.
                return@withLock if (configured == provider) MapAvailability.Ready else MapAvailability.Unavailable
            }
            if (provider.styleUrl(false) == null || provider.styleUrl(true) == null) {
                return@withLock MapAvailability.Unavailable
            }
            mapResult {
                Logger.setVerbosity(Logger.NONE)
                val app = context.applicationContext
                // The HTTP utilities read MapLibre's application context during initialization.
                MapLibre.getInstance(app)
                HttpRequestUtil.setLogEnabled(false)
                HttpRequestUtil.setPrintRequestUrlOnFailure(false)
                HttpRequestUtil.setOkHttpClient(createMapClient(provider))

                val cacheResult = CompletableDeferred<MapAvailability>()
                // Use the SDK's bounded ambient cache, with the provider's freshness headers.
                OfflineManager.getInstance(app).setMaximumAmbientCacheSize(
                    AmbientCacheBytes,
                    object : OfflineManager.FileSourceCallback {
                        override fun onSuccess() {
                            cacheResult.complete(MapAvailability.Ready)
                        }

                        override fun onError(message: String) {
                            cacheResult.complete(MapAvailability.Unavailable)
                        }
                    },
                )
                val result = withTimeoutOrNull(MapTimeoutMillis) { cacheResult.await() } ?: MapAvailability.Unavailable
                if (result == MapAvailability.Ready) activeProvider = provider
                result
            }
        }
    }

    // Load one style at a time per view. The caller owns the view lifecycle and can show a fallback.
    suspend fun loadStyle(
        view: MapView,
        map: MapLibreMap,
        darkTheme: Boolean,
    ): MapAvailability = withContext(Dispatchers.Main.immediate) {
        val styleUrl = activeProvider?.styleUrl(darkTheme) ?: return@withContext MapAvailability.Unavailable
        mapResult {
            val result = CompletableDeferred<MapAvailability>()
            val loaded = MapView.OnDidFinishLoadingMapListener { result.complete(MapAvailability.Ready) }
            val failed = MapView.OnDidFailLoadingMapListener { result.complete(MapAvailability.Unavailable) }
            try {
                view.addOnDidFinishLoadingMapListener(loaded)
                view.addOnDidFailLoadingMapListener(failed)
                map.setPrefetchZoomDelta(0)
                map.uiSettings.isAttributionEnabled = true
                map.setStyle(Style.Builder().fromUri(styleUrl.toString()))
                withTimeoutOrNull(MapTimeoutMillis) { result.await() } ?: MapAvailability.Unavailable
            } finally {
                view.removeOnDidFinishLoadingMapListener(loaded)
                view.removeOnDidFailLoadingMapListener(failed)
            }
        }
    }

    private fun createMapClient(provider: MapProviderConfig): OkHttpClient = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(MapTimeoutMillis, TimeUnit.MILLISECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            // Apply the same boundary to the style and every resource it names.
            if (!provider.allows(request.url)) throw IOException("Map resource origin is unavailable.")
            chain.proceed(
                request.newBuilder()
                    .removeHeader("Authorization")
                    .removeHeader("Proxy-Authorization")
                    .removeHeader("Cookie")
                    .header("User-Agent", "SandeshAndroid/${BuildConfig.VERSION_NAME}")
                    .build(),
            )
        }
        .build()

    private suspend fun mapResult(load: suspend () -> MapAvailability): MapAvailability = try {
        load()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        MapAvailability.Unavailable
    } catch (_: LinkageError) {
        MapAvailability.Unavailable
    }
}
