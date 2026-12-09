// Defines replaceable basemap styles, network boundaries, and visible provider credits.
package com.example.sandesh.ui.maps

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class MapAttribution(val label: String, val url: String)

internal data class MapProviderConfig(
    val lightStyleUrl: String,
    val darkStyleUrl: String,
    val resourceHosts: Set<String>,
    val attributions: List<MapAttribution>,
) {
    fun styleUrl(darkTheme: Boolean): HttpUrl? =
        (if (darkTheme) darkStyleUrl else lightStyleUrl).toHttpUrlOrNull()?.takeIf(::allows)

    fun allows(url: HttpUrl): Boolean =
        url.isHttps && url.port == 443 && url.host in resourceHosts &&
            url.username.isEmpty() && url.password.isEmpty()
}

// Hosted styles select the tiles, glyphs, and sprites, including versioned TileJSON resources.
internal val OpenFreeMapProvider = MapProviderConfig(
    lightStyleUrl = "https://tiles.openfreemap.org/styles/liberty",
    darkStyleUrl = "https://tiles.openfreemap.org/styles/dark",
    resourceHosts = setOf("tiles.openfreemap.org"),
    attributions = listOf(
        MapAttribution("OpenFreeMap", "https://openfreemap.org/"),
        MapAttribution("© OpenMapTiles", "https://openmaptiles.org/"),
        MapAttribution("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright"),
    ),
)
