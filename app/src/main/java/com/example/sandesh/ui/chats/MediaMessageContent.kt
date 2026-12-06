// Renders chat attachments and locations, including image viewing and file export.
package com.example.sandesh.ui.chats

import android.content.Intent
import android.net.Uri
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private val previewDownloads = Semaphore(2)

@Composable
internal fun MediaMessageContent(
    message: ChatMessage,
    session: SessionRecord,
    connected: Boolean,
    authorized: () -> Boolean,
    inlineCardColor: Color? = null,
) {
    if (message.isDeletedForEveryone) return
    val context = LocalContext.current
    message.location?.let { point ->
        InlineMediaCard(inlineCardColor) {
            Text("Shared location", style = MaterialTheme.typography.titleSmall)
            Text("${point.latitude}, ${point.longitude}", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                val uri = Uri.parse("geo:${point.latitude},${point.longitude}?q=${point.latitude},${point.longitude}")
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    .onFailure { android.widget.Toast.makeText(context, "No Maps app available", android.widget.Toast.LENGTH_SHORT).show() }
            }) { Text("Open in Maps") }
        }
    }
    val images = message.attachments.filter { it.isImage && it.isAvailable != false }
    var activeImage by remember(message.id, session) { mutableStateOf<String?>(null) }
    val index = images.indexOfFirst { it.id == activeImage }
    message.attachments.forEach { item ->
        key(session, item.id) {
            InlineMediaCard(inlineCardColor) {
                AttachmentRow(item, session, connected, authorized, inlineCard = inlineCardColor != null,
                    onOpenImage = { activeImage = item.id })
            }
        }
    }
    if (index >= 0 && connected && authorized()) {
        Dialog(onDismissRequest = { activeImage = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(images[index].fileName, Modifier.weight(1f), maxLines = 1)
                        TextButton(onClick = { activeImage = null }) { Text("Close") }
                    }
                    key(session, images[index].id) {
                        AttachmentRow(images[index], session, connected, authorized, viewer = true)
                    }
                    if (images.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = index > 0, onClick = { activeImage = images[index - 1].id }) { Text("Previous") }
                        Text("${index + 1} / ${images.size}")
                        TextButton(enabled = index < images.lastIndex, onClick = { activeImage = images[index + 1].id }) { Text("Next") }
                    }
                }
            }
        }
    }
    LaunchedEffect(connected, index) { if (!connected || index < 0 || !authorized()) activeImage = null }
}
@Composable
private fun InlineMediaCard(color: Color?, content: @Composable () -> Unit) {
    // Only message bubbles supply a card color. Contact Details uses the existing layout.
    if (color == null) {
        content()
        return
    }
    Surface(shape = RoundedCornerShape(10.dp), color = color, contentColor = LocalContentColor.current) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun AttachmentRow(item: Attachment, session: SessionRecord, connected: Boolean, authorized: () -> Boolean,
                          viewer: Boolean = false, inlineCard: Boolean = false, onOpenImage: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permitted by rememberUpdatedState(authorized)
    val online by rememberUpdatedState(connected)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var bitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var retryPreview by remember { mutableIntStateOf(0) }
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
    val canPreview = connected && item.isImage && item.isAvailable != false && authorized()
    LaunchedEffect(item.id, canPreview, retryPreview, viewer) {
        if (!canPreview) { bitmap = null; return@LaunchedEffect }
        busy = true; error = null
        try {
            previewDownloads.withPermit {
                if (!online || !permitted()) return@withPermit
                val bytes = AttachmentClient.download(session, item)
                try {
                    val result = withContext(Dispatchers.Default) {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw AttachmentFailure("Invalid image.")
                        var sample = 1
                        val limit = if (viewer) 2048 else 512
                        while (bounds.outWidth / sample > limit || bounds.outHeight / sample > limit) sample *= 2
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                            ?: throw AttachmentFailure("Invalid image.")
                    }
                    if (online && permitted()) bitmap = result
                } finally { bytes.fill(0) }
            }
        } catch (c: CancellationException) { throw c }
        catch (e: Exception) { error = (e as? AttachmentFailure)?.message ?: "Preview failed." }
        finally { busy = false }
    }
    if (canPreview) bitmap?.let {
        val maxHeight = if (viewer) 420.dp else 200.dp
        // Narrow the inline frame when the height cap limits a portrait image.
        val frame = if (inlineCard) Modifier.widthIn(max = maxHeight * (it.width.toFloat() / it.height))
        else Modifier
        Image(it.asImageBitmap(), contentDescription = item.fileName,
            modifier = frame.fillMaxWidth().heightIn(max = maxHeight)
                .then(if (inlineCard) Modifier.clip(RoundedCornerShape(8.dp)) else Modifier)
                .then(if (viewer) Modifier else Modifier.clickable { if (online && permitted()) onOpenImage() }),
            contentScale = ContentScale.Fit)
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (item.isAvailable == false) Text("Attachment unavailable") else {
        val actions: @Composable () -> Unit = {
            if (item.isImage && !viewer) TextButton(enabled = canPreview && !busy, onClick = {
                if (bitmap == null) retryPreview++ else if (permitted()) onOpenImage()
            }) { Text(if (bitmap == null) "Retry preview" else "Open image") }
            if (viewer && bitmap == null && error != null) TextButton(enabled = canPreview && !busy, onClick = { retryPreview++ }) { Text("Retry") }
            TextButton(enabled = connected && !busy, onClick = { if (permitted()) confirm = true }) { Text("Save file") }
        }
        if (inlineCard) FlowRow { actions() }
        else Row { actions() }
    }
    LaunchedEffect(connected, canPreview) { if (!connected || !permitted()) { bitmap = null; confirm = false } }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Export attachment?") },
        text = { Text("This saves a separate copy outside Sandesh. Chat deletion or logout cannot remove that copy.") },
        confirmButton = { TextButton(onClick = { confirm = false; if (online && permitted()) save.launch(item.fileName.substringAfterLast('/').substringAfterLast('\\')) }) { Text("Choose destination") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}
