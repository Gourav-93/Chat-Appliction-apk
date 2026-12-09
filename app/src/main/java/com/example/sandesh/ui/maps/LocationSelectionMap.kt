// Renders the optional location basemap, marker, accuracy area, and map controls.
package com.example.sandesh.ui.maps

import android.view.ViewGroup
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.example.sandesh.R
import com.example.sandesh.model.SharedLocation
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.*

private const val StreetZoom = 16.0
private const val MinimumRecenterZoom = 13.0
private const val NeutralZoom = 1.0
private const val MaxMercatorLatitude = 85.05112878
private const val EarthRadiusMeters = 6_371_008.8

private class PickerCamera {
    var viewport: CameraPosition? = null
    var initialCenterHandled = false
}

private class RenderedLocationMap(
    val map: MapLibreMap,
    val marker: GeoJsonSource,
    val accuracy: GeoJsonSource,
)

@Composable
internal fun LocationSelectionMap(
    point: SharedLocation?,
    accuracyMeters: Float?,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    val provider = OpenFreeMapProvider
    val context = LocalContext.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    val scheme = MaterialTheme.colorScheme
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val chrome = if (darkTheme) scheme.surfaceVariant else Color.White
    val pickerCamera = remember { PickerCamera() }
    val latestPoint by rememberUpdatedState(point)
    val latestAccuracy by rememberUpdatedState(accuracyMeters)
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember(darkTheme, retry) { mutableStateOf(false) }
    var view by remember(darkTheme, retry) { mutableStateOf<MapView?>(null) }
    var rendered by remember(darkTheme, retry) { mutableStateOf<RenderedLocationMap?>(null) }

    if (!failed) {
        LaunchedEffect(context, lifecycle, darkTheme, retry) {
            if (lifecycle == null || MapLibreEnvironment.prepare(context, provider) != MapAvailability.Ready) {
                failed = true
                return@LaunchedEffect
            }
            var host: MapView? = null
            var controller: MapLibreMap? = null
            var cameraListener: MapLibreMap.OnCameraMoveStartedListener? = null
            var observer: LifecycleEventObserver? = null
            var started = false
            var resumed = false
            try {
                val nativeView = MapView(
                    context,
                    MapLibreMapOptions().textureMode(true).setPrefetchZoomDelta(0),
                ).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
                host = nativeView
                nativeView.onCreate(null)
                val lifecycleObserver = LifecycleEventObserver { _, event ->
                    if (!withMapSdk {
                        when (event) {
                            Lifecycle.Event.ON_START -> {
                                nativeView.onStart()
                                started = true
                            }
                            Lifecycle.Event.ON_RESUME -> {
                                nativeView.onResume()
                                resumed = true
                            }
                            Lifecycle.Event.ON_PAUSE -> if (resumed) {
                                resumed = false
                                nativeView.onPause()
                            }
                            Lifecycle.Event.ON_STOP -> if (started) {
                                started = false
                                nativeView.onStop()
                            }
                            else -> Unit
                        }
                    }) failed = true
                }
                observer = lifecycleObserver
                lifecycle.addObserver(lifecycleObserver)
                view = nativeView
                val waiting = CompletableDeferred<MapLibreMap>()
                nativeView.getMapAsync { waiting.complete(it) }
                val map = withTimeoutOrNull(15_000L) { waiting.await() }
                if (map == null) {
                    failed = true
                    return@LaunchedEffect
                }
                controller = map
                val viewport = pickerCamera.viewport
                val fixAtStartup = latestPoint
                when {
                    viewport != null -> map.moveCamera(CameraUpdateFactory.newCameraPosition(viewport))
                    fixAtStartup != null && !pickerCamera.initialCenterHandled -> {
                        pickerCamera.initialCenterHandled = true
                        map.moveCamera(currentLocationCamera(fixAtStartup, latestAccuracy))
                    }
                    else -> map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(0.0, 0.0), NeutralZoom))
                }
                val listener = MapLibreMap.OnCameraMoveStartedListener { reason ->
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                        pickerCamera.initialCenterHandled = true
                    }
                }
                cameraListener = listener
                map.addOnCameraMoveStartedListener(listener)
                if (MapLibreEnvironment.loadStyle(nativeView, map, darkTheme) != MapAvailability.Ready) {
                    failed = true
                    return@LaunchedEffect
                }
                val style = map.style
                if (style == null) {
                    failed = true
                    return@LaunchedEffect
                }
                val accuracySource = GeoJsonSource("sandesh-location-accuracy")
                val markerSource = GeoJsonSource("sandesh-current-location")
                style.addSource(accuracySource)
                style.addSource(markerSource)
                style.addLayer(FillLayer("sandesh-location-accuracy", accuracySource.id).withProperties(
                    PropertyFactory.fillColor(accent.toArgb()),
                    PropertyFactory.fillOpacity(0.22f),
                    PropertyFactory.fillOutlineColor(accent.toArgb()),
                ))
                style.addLayer(CircleLayer("sandesh-current-location", markerSource.id).withProperties(
                    PropertyFactory.circleRadius(7f),
                    PropertyFactory.circleColor(accent.toArgb()),
                    PropertyFactory.circleStrokeColor(Color.White.toArgb()),
                    PropertyFactory.circleStrokeWidth(2f),
                ))
                rendered = RenderedLocationMap(map, markerSource, accuracySource)
                awaitCancellation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                failed = true
            } catch (_: LinkageError) {
                failed = true
            } finally {
                observer?.let(lifecycle::removeObserver)
                controller?.let { map ->
                    withMapSdk {
                        cameraListener?.let(map::removeOnCameraMoveStartedListener)
                        pickerCamera.viewport = map.cameraPosition
                    }
                }
                // Stop the style wait before releasing the native surface on close or retry.
                host?.let { nativeView ->
                    if (resumed) withMapSdk { nativeView.onPause() }
                    if (started) withMapSdk { nativeView.onStop() }
                    withMapSdk { nativeView.onDestroy() }
                }
                rendered = null
                view = null
            }
        }
    }
    LaunchedEffect(rendered, point, accuracyMeters) {
        val current = rendered ?: return@LaunchedEffect
        if (!withMapSdk {
            val empty = FeatureCollection.fromFeatures(emptyList<Feature>())
            if (point == null) current.marker.setGeoJson(empty)
            else current.marker.setGeoJson(Point.fromLngLat(point.longitude, point.mapPosition().latitude))
            val accuracy = accuracyMeters?.takeIf { it.isFinite() && it > 0f }
            val area = if (point != null && accuracy != null) point.accuracyArea(accuracy.toDouble()) else null
            current.accuracy.setGeoJson(
                if (area == null) empty else FeatureCollection.fromFeature(Feature.fromGeometry(area)),
            )
            // Later fixes update the overlays without taking the camera away from the user.
            if (point != null && !pickerCamera.initialCenterHandled) {
                pickerCamera.initialCenterHandled = true
                current.map.moveCamera(currentLocationCamera(point, accuracy))
            }
        }) failed = true
    }

    Box(modifier.background(if (darkTheme) scheme.surfaceVariant else ChatsMint)) {
        val nativeView = view
        val map = rendered?.map
        if (!failed && nativeView != null) {
            val mapDescription = stringResource(R.string.chat_location_map_description)
            Column(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    key(nativeView) {
                        AndroidView(factory = { nativeView }, modifier = Modifier.fillMaxSize()
                            .semantics { contentDescription = mapDescription })
                    }
                    if (map != null) {
                        fun updateCamera(action: () -> Unit) {
                            if (!withMapSdk(action)) failed = true
                        }
                        val controls: @Composable () -> Unit = {
                            LocationMapButton(
                                LocationControl.Recenter, R.string.chat_location_recenter, accent, chrome,
                                enabled = point != null,
                            ) {
                                point?.let { location ->
                                    pickerCamera.initialCenterHandled = true
                                    updateCamera { map.animateCamera(currentLocationCamera(location, accuracyMeters)) }
                                }
                            }
                            LocationMapButton(LocationControl.ZoomIn, R.string.chat_location_zoom_in, accent, chrome) {
                                pickerCamera.initialCenterHandled = true
                                updateCamera { map.animateCamera(CameraUpdateFactory.zoomIn()) }
                            }
                            LocationMapButton(LocationControl.ZoomOut, R.string.chat_location_zoom_out, accent, chrome) {
                                pickerCamera.initialCenterHandled = true
                                updateCamera { map.animateCamera(CameraUpdateFactory.zoomOut()) }
                            }
                        }
                        if (maxHeight >= 164.dp) {
                            Column(Modifier.align(Alignment.CenterEnd).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                controls()
                            }
                        } else {
                            Row(Modifier.align(Alignment.TopEnd).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                controls()
                            }
                        }
                    }
                }
                MapCredits(provider, chrome)
            }
        }
        if (map == null || failed) {
            Column(
                modifier = Modifier.align(Alignment.Center).background(chrome, MaterialTheme.shapes.medium).padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!failed) CircularProgressIndicator(Modifier.size(24.dp), color = accent)
                Text(
                    stringResource(if (failed) R.string.chat_location_map_unavailable else R.string.chat_location_map_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (darkTheme) scheme.onSurface else ChatsCharcoal,
                )
                if (failed) TextButton(onClick = { retry++ }) {
                    Text(stringResource(R.string.chat_retry), color = accent)
                }
            }
        }
    }
}

@Composable
private fun MapCredits(provider: MapProviderConfig, surface: Color) {
    val uriHandler = LocalUriHandler.current
    val linkColor = MaterialTheme.colorScheme.onSurface
    Text(
        buildAnnotatedString {
            provider.attributions.forEachIndexed { index, attribution ->
                if (index > 0) append(" · ")
                withLink(LinkAnnotation.Url(
                    attribution.url,
                    TextLinkStyles(style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)),
                    linkInteractionListener = { runCatching { uriHandler.openUri(attribution.url) } },
                )) { append(attribution.label) }
            }
        },
        modifier = Modifier.fillMaxWidth().background(surface).padding(horizontal = 8.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall,
    )
}

@Composable
private fun LocationMapButton(
    control: LocationControl,
    label: Int,
    tint: Color,
    surface: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val description = stringResource(label)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).background(surface, CircleShape).semantics { contentDescription = description },
    ) { LocationControlIcon(control, if (enabled) tint else tint.copy(alpha = 0.38f)) }
}

internal enum class LocationControl { Pin, Refresh, Recenter, ZoomIn, ZoomOut }

@Composable
internal fun LocationControlIcon(control: LocationControl, tint: Color) {
    Canvas(Modifier.size(24.dp)) {
        val unit = size.minDimension / 24f
        fun point(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun line(x: Float, y: Float, endX: Float, endY: Float) {
            drawLine(tint, point(x, y), point(endX, endY), 2f * unit, StrokeCap.Round)
        }
        when (control) {
            LocationControl.ZoomIn, LocationControl.ZoomOut -> {
                line(6f, 12f, 18f, 12f)
                if (control == LocationControl.ZoomIn) line(12f, 6f, 12f, 18f)
            }
            LocationControl.Refresh -> {
                drawArc(tint, 42f, 283f, false, point(4f, 4f), Size(16f * unit, 16f * unit), style = Stroke(2f * unit))
                line(18f, 4f, 18f, 9f)
                line(18f, 9f, 13f, 9f)
            }
            LocationControl.Recenter -> {
                drawCircle(tint, 6f * unit, center, style = Stroke(2f * unit))
                drawCircle(tint, 2f * unit)
                line(12f, 2f, 12f, 6f)
                line(12f, 18f, 12f, 22f)
                line(2f, 12f, 6f, 12f)
                line(18f, 12f, 22f, 12f)
            }
            LocationControl.Pin -> {
                val outline = Path().apply {
                    moveTo(12f * unit, 21f * unit)
                    cubicTo(10f * unit, 19f * unit, 5f * unit, 14f * unit, 5f * unit, 10f * unit)
                    cubicTo(5f * unit, 1f * unit, 19f * unit, 1f * unit, 19f * unit, 10f * unit)
                    cubicTo(19f * unit, 14f * unit, 14f * unit, 19f * unit, 12f * unit, 21f * unit)
                    close()
                }
                drawPath(outline, tint, style = Stroke(2f * unit))
                drawCircle(tint, 2f * unit, point(12f, 10f))
            }
        }
    }
}

private fun currentLocationCamera(point: SharedLocation, accuracyMeters: Float?): org.maplibre.android.camera.CameraUpdate {
    val position = point.mapPosition()
    val zoom = accuracyMeters?.takeIf { it.isFinite() && it > 0f }?.let {
        val metersPerPixel = 2 * PI * EarthRadiusMeters * cos(Math.toRadians(position.latitude)) / 512
        log2(metersPerPixel * 64 / it).coerceIn(MinimumRecenterZoom, StreetZoom)
    } ?: StreetZoom
    return CameraUpdateFactory.newLatLngZoom(position, zoom)
}

private fun SharedLocation.mapPosition() = LatLng(latitude.coerceIn(-MaxMercatorLatitude, MaxMercatorLatitude), longitude)

private fun SharedLocation.accuracyArea(radius: Double): Polygon {
    val center = mapPosition()
    val latitudeRadians = Math.toRadians(center.latitude)
    val longitudeRadians = Math.toRadians(center.longitude)
    val distance = radius / EarthRadiusMeters
    // A geographic polygon keeps accuracy in meters as the user changes zoom.
    val ring = (0 until 48).map { index ->
        val bearing = index * 2 * PI / 48
        val latitude = asin(sin(latitudeRadians) * cos(distance) + cos(latitudeRadians) * sin(distance) * cos(bearing))
        val longitude = longitudeRadians + atan2(
            sin(bearing) * sin(distance) * cos(latitudeRadians),
            cos(distance) - sin(latitudeRadians) * sin(latitude),
        )
        Point.fromLngLat(Math.toDegrees(longitude), Math.toDegrees(latitude).coerceIn(-MaxMercatorLatitude, MaxMercatorLatitude))
    }
    return Polygon.fromLngLats(listOf(ring + ring.first()))
}

private inline fun withMapSdk(action: () -> Unit): Boolean = try {
    action()
    true
} catch (_: RuntimeException) {
    false
} catch (_: LinkageError) {
    false
}
