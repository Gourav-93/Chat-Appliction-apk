package com.example.sandesh.ui.chats

import android.content.Intent
import android.net.Uri
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.attachments.AttachmentClient
import com.example.sandesh.data.attachments.AttachmentFailure
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.Attachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MediaMessageContent(message: ChatMessage, session: SessionRecord, connected: Boolean, authorized: () -> Boolean) {
    if (message.isDeletedForEveryone) return
    val context = LocalContext.current
    message.location?.let { point ->
        Text("Shared location", style = MaterialTheme.typography.titleSmall)
        Text("${point.latitude}, ${point.longitude}", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = {
            val uri = Uri.parse("geo:${point.latitude},${point.longitude}?q=${point.latitude},${point.longitude}")
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                .onFailure { android.widget.Toast.makeText(context, "No Maps app available", android.widget.Toast.LENGTH_SHORT).show() }
        }) { Text("Open in Maps") }
    }
    message.attachments.forEach { item ->
        key(item.id) { AttachmentRow(item, session, connected, authorized) }
    }
}
@Composable
private fun AttachmentRow(item: Attachment, session: SessionRecord, connected: Boolean, authorized: () -> Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permitted by rememberUpdatedState(authorized)
    val online by rememberUpdatedState(connected)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null && online && permitted() && !busy) {
            busy = true; error = null
            scope.launch {
                try {
                    val bytes = AttachmentClient.download(session, item)
                    try {
                        if (!online || !permitted()) throw AttachmentFailure("Access changed.")
                        withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
                            ?: throw AttachmentFailure("Unable to save file.") }
                        error = "File saved to selected location."
                    } finally { bytes.fill(0) }
                } catch (c: CancellationException) { throw c }
                catch (e: Exception) { error = (e as? AttachmentFailure)?.message ?: "Download failed." }
                finally { busy = false }
            }
        }
    }
    Text((if (item.isImage) "Photo: " else "Document: ") + item.fileName, style = MaterialTheme.typography.titleSmall)
    Text("${item.fileSize / 1024} KB", style = MaterialTheme.typography.bodySmall)
    bitmap?.let { Image(it.asImageBitmap(), contentDescription = "Attachment preview", modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp)) }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (item.isAvailable == false) Text("Attachment unavailable") else {
        Row {
            if (item.isImage) TextButton(enabled = connected && !busy, onClick = {
                if (!permitted()) return@TextButton
                busy = true; error = null
                scope.launch {
                    try {
                        val bytes = AttachmentClient.download(session, item)
                        try {
                            val result = withContext(Dispatchers.Default) {
                                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw AttachmentFailure("Invalid image.")
                                var sample = 1
                                while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
                                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                            }
                            if (online && permitted()) bitmap = result
                        } finally { bytes.fill(0) }
                    } catch (c: CancellationException) { throw c }
                    catch (e: Exception) { error = (e as? AttachmentFailure)?.message ?: "Preview failed." }
                    finally { busy = false }
                }
            }) { Text("Preview") }
            TextButton(enabled = connected && !busy, onClick = { if (permitted()) confirm = true }) { Text("Save file") }
        }
    }
    LaunchedEffect(connected) { if (!connected) { bitmap = null; confirm = false } }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Export attachment?") },
        text = { Text("This saves a separate copy outside Sandesh. Chat deletion or logout cannot remove that copy.") },
        confirmButton = { TextButton(onClick = { confirm = false; if (online && permitted()) save.launch(item.fileName.substringAfterLast('/').substringAfterLast('\\')) }) { Text("Choose destination") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}
