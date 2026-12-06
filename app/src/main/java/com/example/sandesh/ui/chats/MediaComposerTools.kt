// Owns composer media launchers, attachment drafts, and location controls.
package com.example.sandesh.ui.chats

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.location.Location
import android.location.LocationListener
import android.os.Bundle
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.attachments.AttachmentClient
import com.example.sandesh.data.attachments.AttachmentFailure
import com.example.sandesh.model.Attachment
import com.example.sandesh.model.SharedLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

internal class ComposerMediaActions(
    val canPickOrCapture: Boolean,
    val canShareLocation: Boolean,
    val onGallery: () -> Unit,
    val onDocument: () -> Unit,
    val onLocation: () -> Unit,
    val onCamera: () -> Unit,
)

@Composable
internal fun MediaComposerTools(
    session: SessionRecord,
    conversationId: Int,
    composer: ComposerState,
    enabled: Boolean,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
    authorized: () -> Boolean,
    onAttachment: (Attachment) -> Unit,
    onRemove: (String) -> Unit,
    onLocation: (SharedLocation?) -> Unit,
    content: @Composable (mediaActions: ComposerMediaActions, draftControls: @Composable () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(composer)
    val permitted by rememberUpdatedState(authorized)
    val allowed by rememberUpdatedState(enabled)
    val latestBusy by rememberUpdatedState(busy)
    var error by remember(session, conversationId) { mutableStateOf<String?>(null) }
    var job by remember(session, conversationId) { mutableStateOf<Job?>(null) }
    var locationDialog by remember(session, conversationId) { mutableStateOf(false) }
    var lat by remember(session, conversationId) { mutableStateOf("") }
    var lon by remember(session, conversationId) { mutableStateOf("") }
    val draftPreviews = remember(session, conversationId) { mutableStateMapOf<String, Bitmap>() }
    LaunchedEffect(composer.attachments.map { it.id }) {
        val ids = composer.attachments.map { it.id }.toSet()
        draftPreviews.keys.toList().filterNot { it in ids }.forEach { draftPreviews.remove(it) }
    }
    var locationRequest by remember(session, conversationId) { mutableStateOf(0) }
    var locating by remember(session, conversationId) { mutableStateOf(false) }
    LaunchedEffect(locationDialog, locationRequest, enabled) {
        if (!locationDialog || !enabled || locationRequest == 0) return@LaunchedEffect
        locating = true; error = null
        try {
            val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val fix = awaitDeviceLocation(manager)
            if (fix == null) error = "Location unavailable or timed out. Enable device location and retry."
            else if (permitted() && allowed) { lat = fix.latitude.toString(); lon = fix.longitude.toString() }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { error = "Unable to access device location." }
        finally { locating = false }
    }
    fun useRecentLocation() {
        if (!locating && locationDialog && allowed && permitted()) locationRequest++
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.any { it }) useRecentLocation() else error = "Location permission denied. Enter coordinates manually."
    }
    fun uploadSelected(uris: List<android.net.Uri>, cleanup: () -> Unit = {}) {
        if (uris.isNotEmpty() && allowed && permitted() && !latest.sending && !latest.uncertain && job?.isActive != true) {
            onBusy(true); error = null
            job = scope.launch {
                try {
                    val limits = AttachmentClient.capabilities(session)
                    if (!limits.enabled) throw AttachmentFailure("Attachments are disabled on the backend.")
                    var count = latest.attachments.size
                    var total = latest.attachments.sumOf { it.fileSize }
                    for (uri in uris.distinct()) {
                        if (!permitted() || !allowed) break
                        if (count >= limits.maxAttachments) throw AttachmentFailure("Maximum attachment count reached.")
                        val item = AttachmentClient.upload(context.applicationContext, session, conversationId, uri, limits, limits.maxTotalBytes - total)
                        if (!permitted() || !allowed) break
                        if (item.isImage) {
                            val thumbnail = withContext(Dispatchers.IO) { readDraftThumbnail(context.applicationContext, uri) }
                            if (!permitted() || !allowed) break
                            if (thumbnail != null) draftPreviews[item.id] = thumbnail
                        }
                        onAttachment(item); count++; total += item.fileSize
                    }
                } catch (c: CancellationException) { throw c }
                catch (e: Exception) { error = (e as? AttachmentFailure)?.message ?: "Upload failed. Check backend and try again." }
                finally { cleanup(); onBusy(false) }
            }
        } else cleanup()
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> uploadSelected(uris) }
    var cameraFile by remember(session, conversationId) { mutableStateOf<java.io.File?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = cameraFile
        cameraFile = null
        if (success && file != null && file.exists() && file.length() > 0 && allowed && permitted()) {
            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".mediafiles", file)
            uploadSelected(listOf(uri)) { file.delete() }
        } else file?.delete()
    }
    DisposableEffect(session, conversationId) {
        onDispose { cameraFile?.delete() }
    }
    LaunchedEffect(enabled) { if (!enabled) { locationDialog = false; job?.cancel(); draftPreviews.clear() } }
    val draftControls: @Composable () -> Unit = {
        if (composer.attachments.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${composer.attachments.size} files · ${composer.attachments.sumOf { it.fileSize } / 1024} KB", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = enabled && !busy && !composer.uncertain, onClick = {
                    if (!permitted()) return@TextButton
                    onBusy(true); error = null
                    job = scope.launch {
                        try {
                            for (item in latest.attachments.toList()) {
                                if (!allowed || !permitted()) break
                                AttachmentClient.cancel(session, item.id)
                                if (permitted()) onRemove(item.id)
                            }
                        } catch (c: CancellationException) { throw c }
                        catch (_: Exception) { error = "Some uploads could not be removed. Retry remaining files." }
                        finally { onBusy(false) }
                    }
                }) { Text("Remove all") }
            }
        }
        composer.attachments.forEach { item ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (enabled && permitted()) draftPreviews[item.id]?.let { preview ->
                    Image(preview.asImageBitmap(), contentDescription = item.fileName,
                        modifier = Modifier.size(48.dp).padding(end = 4.dp), contentScale = ContentScale.Crop)
                }
                Text(
                    text = item.fileName,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(enabled = enabled && !busy && !composer.uncertain, onClick = {
                    if (!permitted()) return@TextButton
                    onBusy(true); error = null
                    job = scope.launch {
                        try { AttachmentClient.cancel(session, item.id); if (permitted()) onRemove(item.id) }
                        catch (c: CancellationException) { throw c }
                        catch (_: Exception) { error = "Unable to cancel upload. Retry or discard the draft." }
                        finally { onBusy(false) }
                    }
                }) { Text("Remove") }
            }
        }
        composer.location?.let { point ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Location selected", style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !busy && !composer.sending && !composer.uncertain, onClick = { onLocation(null) }) { Text("Remove") }
            }
        }
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Uploading or cancelling…", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { job?.cancel(); error = "Transfer cancelled. Unclaimed uploads expire on the server." }) { Text("Cancel transfer") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }

    // Location can replace an existing location draft and does not share the camera-file guard.
    fun canPickOrCapture() = allowed && !latestBusy && cameraFile == null && latest.location == null && !latest.uncertain
    fun canShareLocation() = allowed && !latestBusy && latest.attachments.isEmpty() && !latest.uncertain

    // Keep launchers here and recheck the current eligibility when a panel action is invoked.
    fun launchPicker(mimeTypes: Array<String>) {
        if (canPickOrCapture() && permitted()) picker.launch(mimeTypes)
    }
    content(
        ComposerMediaActions(
            canPickOrCapture = canPickOrCapture(),
            canShareLocation = canShareLocation(),
            onGallery = { launchPicker(arrayOf("image/jpeg", "image/png", "image/webp")) },
            onDocument = {
                launchPicker(arrayOf(
                    "application/pdf",
                    "text/plain",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                ))
            },
            onLocation = openLocation@{
                if (!canShareLocation() || !permitted()) return@openLocation
                lat = latest.location?.latitude?.toString().orEmpty()
                lon = latest.location?.longitude?.toString().orEmpty()
                locationRequest = 0
                error = null
                locationDialog = true
            },
            onCamera = capture@{
                if (!canPickOrCapture() || !permitted()) return@capture
                runCatching {
                    val directory = java.io.File(context.cacheDir, "phase7-camera").apply { mkdirs() }
                    // Remove abandoned captures from previous process sessions.
                    directory.listFiles()?.filter { it.name.startsWith("capture-") }?.forEach { it.delete() }
                    val file = java.io.File.createTempFile("capture-", ".jpg", directory)
                    cameraFile = file
                    camera.launch(androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".mediafiles", file))
                }.onFailure { cameraFile?.delete(); cameraFile = null; error = "Camera unavailable." }
            },
        ),
        draftControls,
    )
    if (locationDialog) {
        val point = lat.toDoubleOrNull()?.let { a -> lon.toDoubleOrNull()?.let { b -> SharedLocation(a,b) } }?.takeIf { it.isValid() }
        AlertDialog(onDismissRequest = { locationDialog = false }, title = { Text("Share static location") },
            text = { Column {
                Text("Confirm coordinates before sharing. This is not live tracking.")
                TextButton(enabled = !locating, onClick = {
                    if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) useRecentLocation()
                    else permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                }) { Text(if (locating) "Finding location…" else "Use current device location") }
                if (locating) LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedTextField(lat, { lat = it }, label = { Text("Latitude") }, singleLine = true)
                OutlinedTextField(lon, { lon = it }, label = { Text("Longitude") }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } }, confirmButton = { TextButton(enabled = point != null && enabled && !locating, onClick = {
                if (permitted()) onLocation(point); locationDialog = false
            }) { Text("Attach location") } }, dismissButton = { TextButton(onClick = { locationDialog = false }) { Text("Cancel") } })
    }
}

@Suppress("MissingPermission", "DEPRECATION")
private suspend fun awaitDeviceLocation(manager: LocationManager): Location? {
    val providers = manager.getProviders(true).filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
    val recent = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
        .filter { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) in 0..30_000_000_000L }
        .maxByOrNull { it.elapsedRealtimeNanos }
    if (recent != null) return recent
    return withTimeoutOrNull(15_000L) {
        suspendCancellableCoroutine<Location?> { continuation ->
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    runCatching { manager.removeUpdates(this) }
                    if (continuation.isActive) continuation.resume(location)
                }
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            var registered = false
            continuation.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
            for (provider in providers) {
                if (!continuation.isActive) break
                if (runCatching { manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper()) }.isSuccess) registered = true
            }
            if (!registered && continuation.isActive) continuation.resume(null)
        }
    }
}

// Decode only small previews from the user-selected content URI, never write draft images to disk.
private fun readDraftThumbnail(context: Context, uri: android.net.Uri): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 160 || bounds.outHeight / sample > 160) sample *= 2
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}.getOrNull()
