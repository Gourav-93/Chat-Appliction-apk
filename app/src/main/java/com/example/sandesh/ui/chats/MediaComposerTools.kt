package com.example.sandesh.ui.chats

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.attachments.AttachmentClient
import com.example.sandesh.data.attachments.AttachmentFailure
import com.example.sandesh.model.Attachment
import com.example.sandesh.model.SharedLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

@Composable
internal fun MediaComposerTools(session: SessionRecord, conversationId: Int, composer: ComposerState,
    enabled: Boolean, busy: Boolean, onBusy: (Boolean) -> Unit, authorized: () -> Boolean,
    onAttachment: (Attachment) -> Unit, onRemove: (String) -> Unit, onLocation: (SharedLocation?) -> Unit) {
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
    fun useRecentLocation() {
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val fix = runCatching { manager.getProviders(true).mapNotNull { provider ->
            runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
        }.filter { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) in 0..120_000_000_000L }
            .maxByOrNull { it.elapsedRealtimeNanos } }.getOrNull()
        if (fix == null) error = "No recent location fix. Open Maps or enter coordinates manually."
        else { lat = fix.latitude.toString(); lon = fix.longitude.toString(); error = null }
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
    LaunchedEffect(enabled) { if (!enabled) { locationDialog = false; job?.cancel() } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        composer.attachments.forEach { item ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(item.fileName, modifier = Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodySmall)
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
                    directory.listFiles()?.filter { it.name.startsWith("capture-") }?.forEach { it.delete() }
                    val file = java.io.File.createTempFile("capture-", ".jpg", directory)
                    cameraFile = file
                    camera.launch(androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".mediafiles", file))
                }.onFailure { cameraFile?.delete(); cameraFile = null; error = "Camera unavailable." }
            }) { Text("Camera") }
            TextButton(enabled = enabled && !busy && composer.attachments.isEmpty() && !composer.uncertain, onClick = {
                lat = composer.location?.latitude?.toString().orEmpty(); lon = composer.location?.longitude?.toString().orEmpty(); locationDialog = true
            }) { Text("Location") }
        }
    }
    if (locationDialog) {
        val point = lat.toDoubleOrNull()?.let { a -> lon.toDoubleOrNull()?.let { b -> SharedLocation(a,b) } }?.takeIf { it.isValid() }
        AlertDialog(onDismissRequest = { locationDialog = false }, title = { Text("Share static location") },
            text = { Column {
                Text("Confirm coordinates before sharing. This is not live tracking.")
                TextButton(onClick = {
                    if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) useRecentLocation()
                    else permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                }) { Text("Use recent device location") }
                OutlinedTextField(lat, { lat = it }, label = { Text("Latitude") }, singleLine = true)
                OutlinedTextField(lon, { lon = it }, label = { Text("Longitude") }, singleLine = true)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } }, confirmButton = { TextButton(enabled = point != null && enabled, onClick = {
                if (permitted()) onLocation(point); locationDialog = false
            }) { Text("Attach location") } }, dismissButton = { TextButton(onClick = { locationDialog = false }) { Text("Cancel") } })
    }
}
