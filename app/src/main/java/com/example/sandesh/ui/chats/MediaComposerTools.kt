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
import androidx.compose.ui.unit.dp
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.attachments.AttachmentClient
import com.example.sandesh.data.attachments.AttachmentFailure
import com.example.sandesh.data.attachments.AttachmentDraft
import com.example.sandesh.data.attachments.AttachmentDraftStatus
import com.example.sandesh.model.SharedLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

@Composable
internal fun MediaComposerTools(session: SessionRecord, conversationId: Int, composer: ComposerState,
                                enabled: Boolean, busy: Boolean, onBusy: (Boolean) -> Unit, authorized: () -> Boolean,
                                onAttachment: (AttachmentDraft) -> Unit, onRemove: (String) -> Unit, onLocation: (SharedLocation?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(composer)
    val permitted by rememberUpdatedState(authorized)
    val allowed by rememberUpdatedState(enabled)
    var error by remember(session, conversationId) { mutableStateOf<String?>(null) }
    var job by remember(session, conversationId) { mutableStateOf<Job?>(null) }
    var locationDialog by remember(session, conversationId) { mutableStateOf(false) }
    var lat by remember(session, conversationId) { mutableStateOf("") }
    var lon by remember(session, conversationId) { mutableStateOf("") }
    val draftPreviews = remember(session, conversationId) { mutableStateMapOf<String, Bitmap>() }
    LaunchedEffect(composer.attachments.map { it.key }) {
        val keys = composer.attachments.map { it.key }.toSet()
        draftPreviews.keys.toList().filterNot { it in keys }.forEach { draftPreviews.remove(it) }
        val retainedUris = composer.attachments.map { it.uri }
        withContext(Dispatchers.IO) {
            java.io.File(context.cacheDir, "phase7-camera").listFiles()
                ?.filter { file -> file.name.startsWith("capture-") && retainedUris.none { it.contains(file.name) } }
                ?.forEach { it.delete() }
        }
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
    fun selectFiles(uris: List<android.net.Uri>) {
        if (uris.isEmpty() || !allowed || !permitted() || latest.sending || latest.uncertain || job?.isActive == true) return
        onBusy(true); error = null
        job = scope.launch {
            try {
                val limits = AttachmentClient.capabilities(session)
                if (!limits.enabled) throw AttachmentFailure("Attachments are disabled on the backend.")
                var count = latest.attachments.size
                var total = latest.attachments.sumOf { it.fileSize }
                val keys = latest.attachments.mapTo(mutableSetOf()) { it.key }
                for (uri in uris.distinctBy { it.normalizeScheme().toString() }) {
                    if (!permitted() || !allowed) break
                    val item = AttachmentClient.inspect(context.applicationContext, uri, limits, count, total)
                    if (!keys.add(item.key)) {
                        error = "${item.fileName} is already selected."
                        continue
                    }
                    if (item.isImage) {
                        val thumbnail = withContext(Dispatchers.IO) { readDraftThumbnail(context.applicationContext, uri) }
                        if (!permitted() || !allowed) break
                        if (thumbnail != null) draftPreviews[item.key] = thumbnail
                    }
                    onAttachment(item)
                    count++
                    total += item.fileSize
                }
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { error = (e as? AttachmentFailure)?.message ?: "Unable to select this file." }
            finally { onBusy(false) }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        selectFiles(uris)
    }
    var cameraFile by remember(session, conversationId) { mutableStateOf<java.io.File?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = cameraFile
        cameraFile = null
        if (success && file != null && file.exists() && file.length() > 0 && allowed && permitted()) {
            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".mediafiles", file)
            selectFiles(listOf(uri))
        } else file?.delete()
    }
    LaunchedEffect(enabled) { if (!enabled) { locationDialog = false; job?.cancel() } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        if (composer.attachments.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${composer.attachments.size} files · ${composer.attachments.sumOf { it.fileSize } / 1024} KB", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = enabled && !busy && !composer.uncertain, onClick = {
                    if (!permitted()) return@TextButton
                    latest.attachments.forEach { onRemove(it.key) }
                    draftPreviews.clear()
                    error = null
                }) { Text("Remove all") }
            }
        }
        composer.attachments.forEach { item ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (enabled && permitted()) draftPreviews[item.key]?.let { preview ->
                    Image(preview.asImageBitmap(), contentDescription = item.fileName,
                        modifier = Modifier.size(48.dp).padding(end = 4.dp), contentScale = ContentScale.Crop)
                }
                Column(Modifier.weight(1f)) {
                    Text(item.fileName, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                    if (item.status != AttachmentDraftStatus.Selected) {
                        Text(
                            item.error ?: item.status.name.replaceFirstChar { it.lowercase() },
                            color = if (item.status == AttachmentDraftStatus.Failed) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
                TextButton(enabled = enabled && !busy && !composer.uncertain, onClick = {
                    if (!permitted()) return@TextButton
                    val uploadedId = item.uploaded?.id
                    onRemove(item.key)
                    draftPreviews.remove(item.key)
                    if (uploadedId != null) {
                        job = scope.launch {
                            try { AttachmentClient.cancel(session, uploadedId) }
                            catch (c: CancellationException) { throw c }
                            catch (_: Exception) { Unit }
                        }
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
        Row {
            TextButton(enabled = enabled && !busy && cameraFile == null && composer.location == null && !composer.uncertain, onClick = {
                picker.launch(arrayOf("image/jpeg", "image/png", "image/webp", "application/pdf", "text/plain",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation"))
            }) { Text("Attach files") }
            TextButton(enabled = enabled && !busy && cameraFile == null && composer.location == null && !composer.uncertain, onClick = {
                if (!permitted()) return@TextButton
                runCatching {
                    val directory = java.io.File(context.cacheDir, "phase7-camera").apply { mkdirs() }
                    // Remove abandoned captures from previous process sessions.
                    val retainedUris = latest.attachments.map { it.uri }
                    directory.listFiles()?.filter { file ->
                        file.name.startsWith("capture-") && retainedUris.none { it.contains(file.name) }
                    }?.forEach { it.delete() }
                    val file = java.io.File.createTempFile("capture-", ".jpg", directory)
                    cameraFile = file
                    camera.launch(androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".mediafiles", file))
                }.onFailure { cameraFile?.delete(); cameraFile = null; error = "Camera unavailable." }
            }) { Text("Camera") }
            TextButton(enabled = enabled && !busy && composer.attachments.isEmpty() && !composer.uncertain, onClick = {
                lat = composer.location?.latitude?.toString().orEmpty(); lon = composer.location?.longitude?.toString().orEmpty(); locationRequest = 0; error = null; locationDialog = true
            }) { Text("Location") }
        }
    }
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
