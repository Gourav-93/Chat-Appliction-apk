// Renders chat attachments, cached image previews, fullscreen viewing, and file export.
package com.example.sandesh.ui.chats

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.attachments.AttachmentClient
import com.example.sandesh.data.attachments.AttachmentFailure
import com.example.sandesh.data.attachments.ImagePreviewAccess
import com.example.sandesh.data.attachments.ImagePreviewKey
import com.example.sandesh.data.attachments.ImagePreviewMetrics
import com.example.sandesh.data.attachments.ImagePreviewSize
import com.example.sandesh.data.attachments.loadLiveImagePreview
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.Attachment
import com.example.sandesh.ui.maps.LocationMapSnapshots
import com.example.sandesh.ui.maps.LocationMessageCard
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsTeal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal data class ImagePreviewState(val bitmap: Bitmap?, val loading: Boolean, val error: String?)

private class PreviewTiming(val started: Long = ImagePreviewMetrics.startRender()) {
    var initialRamHit = false
    var reported = false
}

@Composable
internal fun rememberImagePreview(
    key: ImagePreviewKey, item: Attachment, session: SessionRecord, size: ImagePreviewSize,
    cache: ImagePreviewAccess?, connected: Boolean, authorized: () -> Boolean, retry: Int = 0,
): ImagePreviewState {
    val latestAuthorized by rememberUpdatedState(authorized)
    val latestConnected by rememberUpdatedState(connected)
    val liveAllowed = connected && authorized()
    val latestLiveAllowed by rememberUpdatedState(liveAllowed)
    val allowed = item.isAvailable != false && (cache?.canRead(key) ?: liveAllowed)
    val timing = remember(session, key, size, cache) { PreviewTiming() }
    var bitmap by remember(session, key, size, cache) {
        mutableStateOf(cache?.peek(key, size).also { timing.initialRamHit = it != null })
    }
    var loading by remember(session, key, size, cache) { mutableStateOf(true) }
    var error by remember(session, key, size, cache) { mutableStateOf<String?>(null) }

    LaunchedEffect(session, key, size, cache, allowed, retry) {
        if (!allowed) {
            bitmap = null
            loading = false
            error = null
            return@LaunchedEffect
        }
        if (bitmap != null) {
            loading = false
            cache?.recoverPersistence(key, size)
            return@LaunchedEffect
        }

        do {
            val startedOnline = latestLiveAllowed
            loading = true
            error = null
            try {
                bitmap = if (cache != null) cache.load(key, item, size)
                    else loadLiveImagePreview(session, item, size) { latestConnected && latestAuthorized() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = (failure as? AttachmentFailure)?.message ?: "Preview failed."
            } finally {
                loading = false
            }
            if (bitmap != null || cache == null) break
            if (startedOnline && latestLiveAllowed && error == null) {
                // A completed miss can be retried; it must not leave an idle Loading image label.
                error = "Preview failed."
            }

            // Only a miss waits for a reconnect. A connectivity change never cancels a local read.
            var sawUnavailable = !startedOnline && error == null
            snapshotFlow { latestLiveAllowed }.first { available ->
                if (!available) sawUnavailable = true
                available && sawUnavailable
            }
        } while (true)
    }
    val ready = if (allowed) bitmap ?: cache?.peek(key, size) else null
    // Draw a resident rendition while the exact preview size is prepared.
    val visible = ready ?: if (allowed) cache?.drawingFallback(key, size) else null
    if (visible != null && !timing.reported) {
        SideEffect {
            timing.reported = true
            if (timing.initialRamHit) cache?.recordRamHit(size)
            ImagePreviewMetrics.previewCommitted(timing.started)
        }
    }
    return ImagePreviewState(visible, allowed && loading && ready == null, error)
}

@Composable
internal fun MediaMessageContent(
    message: ChatMessage,
    session: SessionRecord,
    connected: Boolean,
    authorized: () -> Boolean,
    inlineCardColor: Color? = null,
    darkTheme: Boolean = false,
    onMessageLongClick: (() -> Unit)? = null,
    imageMetadata: (@Composable (Boolean) -> Unit)? = null,
    imagePreviewWidth: Dp = Dp.Infinity,
    locationSnapshots: LocationMapSnapshots? = null,
    requestLocationSnapshot: Boolean = false,
    locationAuthorized: () -> Boolean = { false },
    imageCache: ImagePreviewAccess? = null,
) {
    if (message.isDeletedForEveryone) return
    message.location?.let { point ->
        LocationMessageCard(
            point = point,
            darkTheme = darkTheme,
            cardColor = inlineCardColor,
            snapshots = locationSnapshots,
            requestSnapshot = requestLocationSnapshot,
            authorized = locationAuthorized,
            onMessageLongClick = onMessageLongClick,
        )
    }
    val images = message.attachments.filter { it.isImage && it.isAvailable != false }
    fun imageKey(item: Attachment) = ImagePreviewKey(message.conversationId, message.id, item)
    fun canOpen(item: Attachment) = imageCache?.canRead(imageKey(item)) ?: (connected && authorized())
    val previewAllowed = images.any(::canOpen)
    // Changing the authorization scope also drops the active fullscreen selection.
    var activeImage by remember(message.id, session, imageCache, previewAllowed) { mutableStateOf<String?>(null) }
    val selectedImage = activeImage
    val index = images.indexOfFirst { it.id == selectedImage && canOpen(it) }
    message.attachments.forEach { item ->
        key(session, item.id) {
            AttachmentRow(
                item, session, connected, authorized,
                imageKey = imageKey(item),
                imageCache = imageCache,
                cardColor = inlineCardColor,
                darkTheme = darkTheme,
                onMessageLongClick = onMessageLongClick,
                imageMetadata = imageMetadata,
                imagePreviewWidth = imagePreviewWidth,
            ) {
                if (canOpen(item)) activeImage = item.id
            }

        }
    }
    if (index >= 0 && inlineCardColor != null) {
        val image = images[index]
        val closeViewer = { activeImage = null }
        ChatImageViewerWindow(onDismiss = closeViewer) {
            key(session, image.id) {
                AttachmentRow(image, session, connected, authorized,
                    imageKey = imageKey(image), imageCache = imageCache, viewer = true, onCloseViewer = closeViewer)
            }
        }
    } else if (index >= 0) {
        // Keep the shared media viewer in Contact Details on its existing presentation.
        Dialog(onDismissRequest = { activeImage = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(images[index].fileName, Modifier.weight(1f), maxLines = 1)
                        TextButton(onClick = { activeImage = null }) { Text("Close") }
                    }
                    key(session, images[index].id) {
                        AttachmentRow(images[index], session, connected, authorized,
                            imageKey = imageKey(images[index]), imageCache = imageCache, viewer = true)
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
    LaunchedEffect(selectedImage, index) {
        if (selectedImage != null && index < 0 && activeImage == selectedImage) activeImage = null
    }
}

@Composable
private fun AttachmentRow(
    item: Attachment,
    session: SessionRecord,
    connected: Boolean,
    authorized: () -> Boolean,
    imageKey: ImagePreviewKey,
    imageCache: ImagePreviewAccess?,
    viewer: Boolean = false,
    onCloseViewer: (() -> Unit)? = null,
    cardColor: Color? = null,
    darkTheme: Boolean = false,
    onMessageLongClick: (() -> Unit)? = null,
    imageMetadata: (@Composable (Boolean) -> Unit)? = null,
    imagePreviewWidth: Dp = Dp.Infinity,
    onOpenImage: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permitted by rememberUpdatedState(authorized)
    val online by rememberUpdatedState(connected)
    var exporting by remember { mutableStateOf(false) }
    val status = remember { mutableStateOf<String?>(null) }
    var error by status
    val saveStatus = if (onCloseViewer == null) status else remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var retryPreview by remember { mutableIntStateOf(0) }
    fun mayExport() = online && permitted() && (!item.isImage || imageCache?.canRead(imageKey) != false)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null && mayExport() && !exporting) {
            exporting = true; saveStatus.value = null
            scope.launch {
                try {
                    val bytes = AttachmentClient.download(session, item)
                    try {
                        if (!mayExport()) throw AttachmentFailure("Access changed.")
                        withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
                            ?: throw AttachmentFailure("Unable to save file.") }
                        saveStatus.value = "File saved to selected location."
                    } finally { bytes.fill(0) }
                } catch (c: CancellationException) { throw c }
                catch (e: Exception) { saveStatus.value = (e as? AttachmentFailure)?.message ?: "Download failed." }
                finally { exporting = false }
            }
        }
    }
    val accessAllowed = connected && authorized()
    val previewSize = when {
        viewer -> ImagePreviewSize.Full
        cardColor != null -> ImagePreviewSize.Inline
        else -> ImagePreviewSize.Shared
    }
    val previewState = if (item.isImage) {
        rememberImagePreview(imageKey, item, session, previewSize, imageCache, connected, authorized, retryPreview)
    } else ImagePreviewState(null, false, null)
    val bitmap = previewState.bitmap
    val busy = previewState.loading || exporting
    val canPreview = item.isImage && item.isAvailable != false && (imageCache?.canRead(imageKey) ?: accessAllowed)
    when {
        onCloseViewer != null -> ChatImageViewerContent(
            bitmap = bitmap,
            previewError = previewState.error ?: if (!previewState.loading && bitmap == null) {
                stringResource(if (connected) R.string.chat_attachment_unavailable else R.string.chats_connection_offline)
            } else null,
            saveNotice = saveStatus.value,
            busy = busy,
            canSave = mayExport() && item.isAvailable != false && !busy,
            canRetry = accessAllowed && canPreview,
            onBack = onCloseViewer,
            onSave = { if (mayExport() && !busy) confirm = true },
        ) {
            if (online && permitted() && !busy) retryPreview++
        }
        cardColor != null && item.isImage -> {
            if (bitmap != null || (previewState.loading && imageCache != null)) {
                MessageImage(
                    bitmap = bitmap,
                    fileName = item.fileName,
                    preferredWidth = imagePreviewWidth,
                    onOpen = { if (canPreview && (imageCache != null || (online && permitted()))) onOpenImage() },
                    onLongClick = onMessageLongClick,
                    metadata = imageMetadata,
                )
            } else {
                Column(horizontalAlignment = Alignment.End) {
                    val status = when {
                        item.isAvailable == false -> stringResource(R.string.chat_attachment_unavailable)
                        previewState.error != null -> previewState.error
                        !connected -> stringResource(R.string.chats_connection_offline)
                        !accessAllowed || !canPreview -> stringResource(R.string.chat_attachment_unavailable)
                        else -> stringResource(R.string.chat_image_loading)
                    }
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                        Text(status, style = MaterialTheme.typography.bodySmall)
                        if (previewState.loading && canPreview) LinearProgressIndicator(Modifier.width(96.dp))
                        if (accessAllowed && canPreview && !busy && previewState.error != null) {
                            FlowRow {
                                TextButton(onClick = { if (online && permitted()) retryPreview++ }) {
                                    Text(stringResource(R.string.chat_image_retry))
                                }
                                // Keep viewer export reachable when the inline preview cannot decode.
                                TextButton(onClick = { if (online && permitted()) onOpenImage() }) {
                                    Text(stringResource(R.string.chat_image_open))
                                }
                            }
                        }
                    }
                    imageMetadata?.invoke(false)
                }
            }
        }
        cardColor != null -> DocumentMessage(
            item = item,
            cardColor = cardColor,
            darkTheme = darkTheme,
            connected = connected,
            accessAllowed = accessAllowed,
            busy = busy,
            error = error,
            onSave = { if (online && permitted() && !busy) confirm = true },
            onLongClick = onMessageLongClick,
        )
        else -> {
            Text((if (item.isImage) "Photo: " else "Document: ") + item.fileName, style = MaterialTheme.typography.titleSmall)
            Text("${item.fileSize / 1024} KB", style = MaterialTheme.typography.bodySmall)
            if (canPreview) bitmap?.let {
                val maxHeight = if (viewer) 420.dp else 200.dp
                Image(it.asImageBitmap(), contentDescription = item.fileName,
                    modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight)
                        .then(if (viewer) Modifier else Modifier.clickable { if (canPreview) onOpenImage() }),
                    contentScale = ContentScale.Fit)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (item.isAvailable == false) Text("Attachment unavailable") else {
                Row {
                    if (item.isImage && !viewer) TextButton(enabled = canPreview && !busy && (connected || bitmap != null), onClick = {
                        if (bitmap == null) retryPreview++ else if (canPreview) onOpenImage()
                    }) { Text(if (bitmap == null) "Retry preview" else "Open image") }
                    if (viewer && bitmap == null && previewState.error != null) TextButton(enabled = accessAllowed && canPreview && !busy, onClick = { retryPreview++ }) { Text("Retry") }
                    TextButton(enabled = connected && !busy, onClick = { if (permitted()) confirm = true }) { Text("Save file") }
                }
            }
            (previewState.error ?: error)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    LaunchedEffect(accessAllowed) {
        if (!accessAllowed) confirm = false
    }
    if (confirm && accessAllowed) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Export attachment?") },
        text = { Text("This saves a separate copy outside Sandesh. Chat deletion or logout cannot remove that copy.") },
        confirmButton = { TextButton(onClick = { confirm = false; if (mayExport()) save.launch(item.fileName.substringAfterLast('/').substringAfterLast('\\')) }) { Text("Choose destination") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable
private fun ChatImageViewerWindow(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            securePolicy = SecureFlagPolicy.Inherit,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            windowTitle = stringResource(R.string.chat_image_viewer_title),
        ),
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            // Style only this dialog window. The chat window keeps its existing system bars.
            dialogWindow?.let { window ->
                @Suppress("DEPRECATION")
                window.statusBarColor = Color.Transparent.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = Color.Transparent.toArgb()
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
        content()
    }
}

@Composable
private fun ChatImageViewerContent(
    bitmap: Bitmap?,
    previewError: String?,
    saveNotice: String?,
    busy: Boolean,
    canSave: Boolean,
    canRetry: Boolean,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onRetry: () -> Unit,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    val notices = remember { SnackbarHostState() }
    LaunchedEffect(saveNotice) {
        saveNotice?.let { notices.showSnackbar(it) }
    }

    Box(
        Modifier.fillMaxSize()
            .background(ChatsCharcoal)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        if (bitmap != null) {
            val image = remember(bitmap) { bitmap.asImageBitmap() }
            val toggleLabel = stringResource(
                if (controlsVisible) R.string.chat_image_hide_controls else R.string.chat_image_show_controls,
            )
            // Measure the image against the full safe viewport. The toolbar never participates in that measurement.
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val ratio = bitmap.width.toFloat() / bitmap.height
                val width = minOf(maxWidth, maxHeight * ratio)
                val height = minOf(maxHeight, width / ratio)
                Image(
                    bitmap = image,
                    contentDescription = stringResource(R.string.chat_image_viewer_photo),
                    modifier = Modifier.size(width, height).clickable(
                        interactionSource = null,
                        indication = null,
                        onClickLabel = toggleLabel,
                        onClick = { controlsVisible = !controlsVisible },
                    ),
                    contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.Medium,
                )
            }
        } else {
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (previewError == null) {
                    val loading = stringResource(R.string.chat_image_loading)
                    CircularProgressIndicator(
                        Modifier.semantics { contentDescription = loading },
                        color = ChatsDarkAccent,
                    )
                } else {
                    Text(previewError, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    TextButton(
                        enabled = canRetry && !busy,
                        onClick = onRetry,
                        colors = ButtonDefaults.textButtonColors(contentColor = ChatsDarkAccent),
                    ) { Text(stringResource(R.string.chat_image_retry)) }
                }
            }
        }

        if (controlsVisible || bitmap == null) {
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Row(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                ImageViewerAction(stringResource(R.string.chat_back), onClick = onBack) { color ->
                    scale(if (rtl) -1f else 1f, 1f, pivot = Offset(12f, 12f)) {
                        drawViewerLine(color, 20f, 12f, 4f, 12f)
                        drawViewerLine(color, 4f, 12f, 11f, 5f)
                        drawViewerLine(color, 4f, 12f, 11f, 19f)
                    }
                }
                ImageViewerAction(stringResource(R.string.chat_image_save), canSave, onSave) { color ->
                    drawViewerLine(color, 12f, 4f, 12f, 15f)
                    drawViewerLine(color, 7f, 10f, 12f, 15f)
                    drawViewerLine(color, 12f, 15f, 17f, 10f)
                    drawViewerLine(color, 5f, 20f, 19f, 20f)
                }
            }
        }
        if (busy && (bitmap != null || previewError != null)) {
            LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), color = ChatsDarkAccent)
        }
        SnackbarHost(notices, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun ImageViewerAction(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    glyph: DrawScope.(Color) -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = ChatsCharcoal,
            contentColor = Color.White,
            disabledContainerColor = ChatsCharcoal,
            disabledContentColor = Color.White.copy(alpha = 0.45f),
        ),
    ) {
        val color = LocalContentColor.current
        Canvas(Modifier.size(24.dp)) {
            val unit = size.width / 24f
            scale(unit, unit, pivot = Offset.Zero) { glyph(color) }
        }
    }
}

private fun DrawScope.drawViewerLine(color: Color, x1: Float, y1: Float, x2: Float, y2: Float) =
    drawLine(color, Offset(x1, y1), Offset(x2, y2), strokeWidth = 2f, cap = StrokeCap.Round)

private enum class MessageImageSlot { Preview, Overlay, Footer }

@Composable
private fun MessageImage(
    bitmap: Bitmap?,
    fileName: String,
    preferredWidth: Dp,
    onOpen: () -> Unit,
    onLongClick: (() -> Unit)?,
    metadata: (@Composable (Boolean) -> Unit)?,
) {
    val openLabel = stringResource(R.string.chat_image_open)
    val windowHeight = LocalWindowInfo.current.containerSize.height
    SubcomposeLayout { constraints ->
        val imageWidth = minOf(constraints.maxWidth, preferredWidth.roundToPx())
        // Match the reference's portrait frame and leave room for landscape images and panoramas.
        // Reserve the common portrait crop while the encrypted preview is being read.
        val frameRatio = bitmap?.let { (it.width.toFloat() / it.height).coerceIn(5f / 7f, 2f) } ?: (5f / 7f)
        // In shallow windows, shorten the crop while keeping the pane-based width.
        val windowBudget = if (windowHeight > 0) (windowHeight * 0.60f).roundToInt() else Constraints.Infinity
        val frameHeight = minOf((imageWidth / frameRatio).roundToInt(), constraints.maxHeight, windowBudget)
        val inset = 4.dp.roundToPx()
        // Measure the entire chip without wrapping. Use a wrapping footer when it cannot fit.
        val overlay = metadata?.let { content ->
            subcompose(MessageImageSlot.Overlay) { content(true) }.single().measure(Constraints())
        }?.takeIf { it.width + 2 * inset <= imageWidth && it.height + 2 * inset <= frameHeight / 2 }
        val footer = if (metadata != null && overlay == null) {
            subcompose(MessageImageSlot.Footer) { metadata(false) }.single().measure(
                constraints.copy(minWidth = 0, minHeight = 0),
            )
        } else null

        val imageHeight = if (footer != null && constraints.hasBoundedHeight) {
            minOf(frameHeight, constraints.maxHeight - footer.height)
        } else frameHeight
        val image = subcompose(MessageImageSlot.Preview) {
            if (bitmap == null) {
                Box(Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
            } else Image(
                remember(bitmap) { bitmap.asImageBitmap() },
                contentDescription = fileName,
                modifier = Modifier.clip(RoundedCornerShape(10.dp))
                    .combinedClickable(
                        role = Role.Button, onClickLabel = openLabel, onClick = onOpen, onLongClick = onLongClick,
                    ),
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
            )
        }.single().measure(Constraints.fixed(imageWidth, imageHeight))
        val width = constraints.constrainWidth(maxOf(image.width, footer?.width ?: 0))
        val height = constraints.constrainHeight(image.height + (footer?.height ?: 0))
        layout(width, height) {
            image.placeRelative(width - image.width, 0)
            overlay?.placeRelative(width - overlay.width - inset, image.height - overlay.height - inset)
            footer?.placeRelative(width - footer.width, image.height)
        }
    }
}

@Composable
private fun DocumentMessage(
    item: Attachment,
    cardColor: Color,
    darkTheme: Boolean,
    connected: Boolean,
    accessAllowed: Boolean,
    busy: Boolean,
    error: String?,
    onSave: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    val context = LocalContext.current
    val saveLabel = stringResource(R.string.chat_document_save)
    val canSave = accessAllowed && item.isAvailable != false && !busy
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val kind = documentKind(item.fileName, item.contentType)
    val fileType = kind.label ?: item.contentType
    // Without an export tap target, the enclosing message bubble still owns long press.
    Surface(
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).then(if (canSave) {
            Modifier.combinedClickable(
                role = Role.Button, onClickLabel = saveLabel, onClick = onSave, onLongClick = onLongClick,
            )
        } else Modifier),
        color = cardColor,
        contentColor = LocalContentColor.current,
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier.heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DocumentTypeIcon(kind, accent)
                Column(Modifier.weight(1f, fill = false)) {
                    Text(item.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(R.string.chat_document_metadata, Formatter.formatShortFileSize(context, item.fileSize), fileType),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val status = when {
                item.isAvailable == false -> stringResource(R.string.chat_attachment_unavailable)
                !connected -> stringResource(R.string.chats_connection_offline)
                !accessAllowed -> stringResource(R.string.chat_attachment_unavailable)
                else -> error
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

internal enum class DocumentKind(val label: String?) {
    Pdf("PDF"), Word("DOCX"), Excel("XLSX"), PowerPoint("PPTX"), Text("TXT"), Generic(null),
}

internal fun documentKind(fileName: String, contentType: String): DocumentKind =
    when (contentType.substringBefore(';').trim().lowercase()) {
        "application/pdf" -> DocumentKind.Pdf
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> DocumentKind.Word
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> DocumentKind.Excel
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> DocumentKind.PowerPoint
        "text/plain" -> DocumentKind.Text
        else -> when (fileName.substringAfterLast('.', "").lowercase()) {
            "pdf" -> DocumentKind.Pdf
            "docx" -> DocumentKind.Word
            "xlsx" -> DocumentKind.Excel
            "pptx" -> DocumentKind.PowerPoint
            "txt" -> DocumentKind.Text
            else -> DocumentKind.Generic
        }
    }

@Composable
internal fun DocumentTypeIcon(kind: DocumentKind, color: Color, iconSize: Dp = 24.dp) {
    Canvas(Modifier.size(iconSize)) {
        val unit = size.width / 24
        val strokeWidth = 1.5f * unit
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun line(x1: Int, y1: Int, x2: Int, y2: Int) =
            drawLine(color, point(x1, y1), point(x2, y2), strokeWidth)

        val outline = Path().apply {
            moveTo(4 * unit, 2 * unit)
            lineTo(14 * unit, 2 * unit)
            lineTo(20 * unit, 8 * unit)
            lineTo(20 * unit, 22 * unit)
            lineTo(4 * unit, 22 * unit)
            close()
            moveTo(14 * unit, 2 * unit)
            lineTo(14 * unit, 8 * unit)
            lineTo(20 * unit, 8 * unit)
        }
        drawPath(outline, color, style = Stroke(strokeWidth))
        when (kind) {
            DocumentKind.Pdf -> {
                // A stylized page mark distinguishes PDFs from editable text documents.
                line(7, 18, 12, 11)
                line(12, 11, 17, 18)
                line(7, 16, 17, 16)
            }
            DocumentKind.Word -> {
                line(7, 11, 9, 18)
                line(9, 18, 12, 13)
                line(12, 13, 15, 18)
                line(15, 18, 17, 11)
            }
            DocumentKind.Excel -> {
                drawRect(color, topLeft = point(7, 11), size = Size(10 * unit, 7 * unit),
                    style = Stroke(strokeWidth))
                line(7, 14, 17, 14)
                line(12, 11, 12, 18)
            }
            DocumentKind.PowerPoint -> {
                drawCircle(color, radius = 4 * unit, center = point(12, 15), style = Stroke(strokeWidth))
                line(12, 11, 12, 15)
                line(12, 15, 16, 15)
            }
            DocumentKind.Text -> {
                line(7, 11, 17, 11)
                line(7, 15, 17, 15)
                line(7, 19, 13, 19)
            }
            DocumentKind.Generic -> Unit
        }
    }
}
