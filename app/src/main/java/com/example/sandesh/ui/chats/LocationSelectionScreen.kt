// Presents the location picker and owns its one-shot device location requests.
package com.example.sandesh.ui.chats

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.sandesh.R
import com.example.sandesh.model.SharedLocation
import com.example.sandesh.ui.maps.LocationSelectionMap
import com.example.sandesh.ui.maps.LocationControl
import com.example.sandesh.ui.maps.LocationControlIcon
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsTeal
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private enum class LocationStatus {
    PermissionNeeded, PermissionDenied, ServicesDisabled, Finding, Timeout, Unavailable, Ready
}

private class DeviceFix(
    val point: SharedLocation,
    val accuracyMeters: Float?,
    val approximate: Boolean,
)

@Composable
internal fun LocationSelectionScreen(
    darkTheme: Boolean,
    sendEnabled: Boolean,
    onBack: () -> Unit,
    onSelect: (SharedLocation) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    val manager = remember(context) { context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager }
    var status by remember { mutableStateOf(LocationStatus.PermissionNeeded) }
    var fix by remember { mutableStateOf<DeviceFix?>(null) }
    var request by remember { mutableIntStateOf(0) }
    var permissionDenied by remember { mutableStateOf(false) }
    var requireNewFix by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var enablingLocation by remember { mutableStateOf(false) }
    fun isDeviceLocationOn() = manager?.let(LocationManagerCompat::isLocationEnabled) == true
    var deviceLocationEnabled by remember(manager) { mutableStateOf(isDeviceLocationOn()) }
    fun updateDeviceLocationState() {
        val enabled = isDeviceLocationOn()
        if (deviceLocationEnabled != enabled) {
            requireNewFix = false
            if (!enabled) fix = null
            deviceLocationEnabled = enabled
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionDenied = !context.hasLocationPermission()
        requireNewFix = false
        request++
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        updateDeviceLocationState()
        requireNewFix = false
        request++
    }
    val refresh: () -> Unit = {
        if (status != LocationStatus.Finding) {
            if (context.hasLocationPermission()) {
                requireNewFix = true
                status = LocationStatus.Finding
                request++
            } else permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
        }
    }
    fun openSettings(action: String, data: Uri? = null) {
        try {
            settings.launch(Intent(action, data))
        } catch (_: RuntimeException) {
            status = LocationStatus.Unavailable
        }
    }

    val settingsResolution = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        enablingLocation = false
        updateDeviceLocationState()
        if (result.data?.hasExtra(ActivityResultContracts.StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION) == true) {
            openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        }
    }
    fun enableLocation() {
        if (enablingLocation) return
        if (!context.hasLocationPermission()) {
            refresh()
            return
        }
        if (isDeviceLocationOn()) {
            updateDeviceLocationState()
            return
        }
        enablingLocation = true
        scope.launch {
            var launchedConfirmation = false
            try {
                val outcome = context.checkLocationEnablement()
                if (lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != true ||
                    !context.hasLocationPermission()
                ) return@launch
                if (isDeviceLocationOn()) {
                    updateDeviceLocationState()
                    return@launch
                }
                when (outcome) {
                    is LocationEnablement.Confirm -> {
                        try {
                            settingsResolution.launch(IntentSenderRequest.Builder(outcome.sender).build())
                            launchedConfirmation = true
                        } catch (_: RuntimeException) {
                            openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                        }
                    }
                    LocationEnablement.Ready, LocationEnablement.Unavailable ->
                        openSettings(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                }
            } finally {
                if (!launchedConfirmation) enablingLocation = false
            }
        }
    }

    DisposableEffect(context, manager) {
        val locationMode = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                updateDeviceLocationState()
            }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(
                context, locationMode, IntentFilter(LocationManager.MODE_CHANGED_ACTION),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.isSuccess
        onDispose { if (registered) context.unregisterReceiver(locationMode) }
    }
    LaunchedEffect(Unit) {
        if (!context.hasLocationPermission()) refresh()
    }
    LaunchedEffect(context, lifecycle, manager, request, deviceLocationEnabled) {
        if (lifecycle == null || manager == null) {
            status = LocationStatus.Unavailable
            return@LaunchedEffect
        }
        // Stop provider callbacks when the picker leaves the foreground or closes.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (isDeviceLocationOn() != deviceLocationEnabled) {
                updateDeviceLocationState()
                return@repeatOnLifecycle
            }
            if (!context.hasLocationPermission()) {
                fix = null
                status = if (permissionDenied) LocationStatus.PermissionDenied else LocationStatus.PermissionNeeded
                return@repeatOnLifecycle
            }
            if (!LocationManagerCompat.isLocationEnabled(manager)) {
                fix = null
                status = LocationStatus.ServicesDisabled
                return@repeatOnLifecycle
            }
            status = LocationStatus.Finding
            val location = try {
                awaitDeviceLocation(manager, allowRecentFix = !requireNewFix)
            } catch (_: SecurityException) {
                fix = null
                status = LocationStatus.PermissionDenied
                return@repeatOnLifecycle
            } catch (_: IllegalArgumentException) {
                fix = null
                status = LocationStatus.Unavailable
                return@repeatOnLifecycle
            }
            val canReadLocation = context.hasLocationPermission()
            val servicesEnabled = LocationManagerCompat.isLocationEnabled(manager)
            val point = location?.let { SharedLocation(it.latitude, it.longitude) }
            val newFix = if (canReadLocation && servicesEnabled && point?.isValid() == true) {
                DeviceFix(
                    point,
                    location.accuracy.takeIf { location.hasAccuracy() && it.isFinite() && it > 0f },
                    approximate = !context.hasPreciseLocationPermission(),
                )
            } else null
            fix = newFix
            status = when {
                !canReadLocation -> LocationStatus.PermissionDenied
                !servicesEnabled -> LocationStatus.ServicesDisabled
                newFix != null -> LocationStatus.Ready
                else -> LocationStatus.Timeout
            }
        }
    }

    val scheme = MaterialTheme.colorScheme
    val surface = if (darkTheme) scheme.surface else Color.White
    val foreground = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val currentFix = fix.takeIf { deviceLocationEnabled && context.hasLocationPermission() }
    val statusLabel = when (status) {
        LocationStatus.PermissionNeeded -> R.string.chat_location_permission_needed
        LocationStatus.PermissionDenied -> R.string.chat_location_permission_denied
        LocationStatus.ServicesDisabled -> R.string.chat_location_services_disabled
        LocationStatus.Finding -> R.string.chat_location_finding
        LocationStatus.Timeout -> R.string.chat_location_timeout
        LocationStatus.Unavailable -> R.string.chat_location_unavailable
        LocationStatus.Ready -> null
    }

    Column(Modifier.fillMaxSize().background(surface).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val back = stringResource(R.string.chat_back)
            val refreshLabel = stringResource(R.string.chat_location_refresh)
            IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = back }) {
                val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
                Canvas(Modifier.size(24.dp)) {
                    val from = Offset(center.x - 7.dp.toPx() * direction, center.y)
                    val stroke = 2.dp.toPx()
                    drawLine(foreground, from, Offset(center.x + 7.dp.toPx() * direction, center.y), stroke, StrokeCap.Round)
                    drawLine(foreground, from, Offset(center.x, center.y - 7.dp.toPx()), stroke, StrokeCap.Round)
                    drawLine(foreground, from, Offset(center.x, center.y + 7.dp.toPx()), stroke, StrokeCap.Round)
                }
            }
            Text(
                stringResource(R.string.chat_location_title),
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                color = foreground,
                style = MaterialTheme.typography.titleLarge,
            )
            IconButton(
                onClick = refresh,
                enabled = status != LocationStatus.Finding,
                modifier = Modifier.semantics { contentDescription = refreshLabel },
            ) {
                LocationControlIcon(LocationControl.Refresh, if (status == LocationStatus.Finding) scheme.onSurfaceVariant else accent)
            }
        }

        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            val controlsMaxHeight = maxHeight * 0.52f
            Column(
                modifier = Modifier.widthIn(max = 840.dp).fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // The native map owns its gestures. Only the controls below it can scroll.
                LocationSelectionMap(
                    point = currentFix?.point,
                    accuracyMeters = currentFix?.accuracyMeters,
                    darkTheme = darkTheme,
                    modifier = Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(16.dp)),
                )
                Column(
                    Modifier.fillMaxWidth().heightIn(max = controlsMaxHeight).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    statusLabel?.let { label ->
                        Row(
                            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (status == LocationStatus.Finding) {
                                CircularProgressIndicator(Modifier.size(18.dp), color = accent, strokeWidth = 2.dp)
                            }
                            Text(stringResource(label), color = foreground, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    when (status) {
                        LocationStatus.PermissionNeeded -> TextButton(onClick = refresh) {
                            Text(stringResource(R.string.chat_location_allow), color = accent)
                        }
                        LocationStatus.PermissionDenied -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = refresh) { Text(stringResource(R.string.chat_retry), color = accent) }
                            TextButton(onClick = {
                                openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                            }) { Text(stringResource(R.string.chat_location_open_settings), color = accent) }
                        }
                        LocationStatus.ServicesDisabled -> TextButton(onClick = ::enableLocation, enabled = !enablingLocation) {
                            Text(stringResource(R.string.chat_location_enable),
                                color = if (enablingLocation) scheme.onSurfaceVariant else accent)
                        }
                        LocationStatus.Timeout, LocationStatus.Unavailable -> TextButton(onClick = refresh) {
                            Text(stringResource(R.string.chat_retry), color = accent)
                        }
                        LocationStatus.Finding, LocationStatus.Ready -> Unit
                    }

                    Button(
                        onClick = {
                            if (sendEnabled && status == LocationStatus.Ready && currentFix != null) {
                                // Recheck device settings and the Android grant before handing off to chat.
                                if (context.hasLocationPermission() && isDeviceLocationOn()) {
                                    onSelect(currentFix.point)
                                } else {
                                    fix = null
                                    updateDeviceLocationState()
                                    status = if (context.hasLocationPermission()) LocationStatus.ServicesDisabled
                                        else LocationStatus.PermissionNeeded
                                }
                            }
                        },
                        enabled = sendEnabled && currentFix != null && status == LocationStatus.Ready,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = if (darkTheme) ChatsCharcoal else Color.White,
                        ),
                    ) {
                        LocationControlIcon(LocationControl.Pin, LocalContentColor.current)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(stringResource(R.string.chat_location_send_current))
                            val meters = currentFix?.accuracyMeters?.roundToInt()?.coerceAtLeast(1)
                            val detail = when {
                                currentFix?.approximate == true && meters != null ->
                                    stringResource(R.string.chat_location_approximate_accuracy, meters)
                                currentFix?.approximate == true -> stringResource(R.string.chat_location_approximate)
                                meters != null -> pluralStringResource(R.plurals.chat_location_accuracy, meters, meters)
                                else -> null
                            }
                            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        }
    }
}

private sealed interface LocationEnablement {
    data object Ready : LocationEnablement
    data class Confirm(val sender: IntentSender) : LocationEnablement
    data object Unavailable : LocationEnablement
}

private suspend fun Context.checkLocationEnablement(): LocationEnablement = withTimeoutOrNull(8_000L) {
    suspendCancellableCoroutine { continuation ->
        val priority = if (hasPreciseLocationPermission()) Priority.PRIORITY_HIGH_ACCURACY
            else Priority.PRIORITY_BALANCED_POWER_ACCURACY
        val request = LocationSettingsRequest.Builder()
            .addLocationRequest(LocationRequest.Builder(priority, 1_000L).build())
            .setAlwaysShow(true)
            .build()
        // This checks device settings only. LocationManager still obtains the actual fix.
        try {
            LocationServices.getSettingsClient(this@checkLocationEnablement).checkLocationSettings(request)
                .addOnCompleteListener { task ->
                    if (!continuation.isActive) return@addOnCompleteListener
                    val outcome = when (val failure = task.exception) {
                        is ResolvableApiException -> LocationEnablement.Confirm(failure.resolution.intentSender)
                        else -> if (task.isSuccessful) LocationEnablement.Ready else LocationEnablement.Unavailable
                    }
                    continuation.resume(outcome)
                }
        } catch (_: RuntimeException) {
            if (continuation.isActive) continuation.resume(LocationEnablement.Unavailable)
        }
    }
} ?: LocationEnablement.Unavailable

private fun Context.hasLocationPermission(): Boolean =
    hasPreciseLocationPermission() || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun Context.hasPreciseLocationPermission(): Boolean =
    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

@Suppress("MissingPermission", "DEPRECATION")
private suspend fun awaitDeviceLocation(manager: LocationManager, allowRecentFix: Boolean): Location? {
    val providers = manager.getProviders(true).filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
    if (allowRecentFix) {
        val recent = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) in 0..30_000_000_000L }
            .maxByOrNull { it.elapsedRealtimeNanos }
        if (recent != null) return recent
    }
    return withTimeoutOrNull(15_000L) {
        suspendCancellableCoroutine { continuation ->
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    runCatching { manager.removeUpdates(this) }
                    if (continuation.isActive) continuation.resume(location)
                }

                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) {
                    if (!LocationManagerCompat.isLocationEnabled(manager)) {
                        runCatching { manager.removeUpdates(this) }
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            var registered = false
            continuation.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
            for (provider in providers) {
                if (!continuation.isActive) break
                if (runCatching { manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper()) }.isSuccess) registered = true
            }
            if (!continuation.isActive) runCatching { manager.removeUpdates(listener) }
            else if (!registered) continuation.resume(null)
        }
    }
}
