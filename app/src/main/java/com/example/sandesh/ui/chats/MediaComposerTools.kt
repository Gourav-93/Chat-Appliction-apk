// Owns composer media launchers, attachment controls, and pre-send previews.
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
import android.text.format.Formatter
import android.view.Window
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.sandesh.R
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.attachments.AttachmentClient
import com.example.sandesh.data.attachments.AttachmentFailure
import com.example.sandesh.data.attachments.AttachmentDraft
import com.example.sandesh.model.SharedLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive

internal class ComposerMediaActions(
    val canPickOrCapture: Boolean,
    val canShareLocation: Boolean,
    val onGallery: () -> Unit,
    val onDocument: () -> Unit,
    val onLocation: () -> Unit,
    val onCamera: () -> Unit,
)

internal typealias DraftAttachmentPreview = @Composable (
    caption: @Composable () -> Unit,
    sendButton: @Composable (() -> Unit) -> Unit,
) -> Unit

private data class DraftAttachmentSelection(val selectedKey: String, val batchKeys: Set<String>)

@Composable
internal fun MediaComposerTools(
    session: SessionRecord,
    conversationId: Int,
    composer: ComposerState,
    enabled: Boolean,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
    authorized: () -> Boolean,
    onAttachment: (AttachmentDraft) -> Unit,
    onRemove: (String) -> Unit,
    onLocation: (SharedLocation?) -> Unit,
    recipientName: String,
    darkTheme: Boolean,
    content: @Composable (ComposerMediaActions, @Composable () -> Unit, DraftAttachmentPreview) -> Unit,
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
    var preview by remember(session, conversationId) { mutableStateOf<DraftAttachmentSelection?>(null) }
    val cameraDirectory = java.io.File(context.cacheDir, "phase7-camera")
    val mediaAuthority = context.packageName + ".mediafiles"
    val observedCameraDrafts = remember(session, conversationId) { mutableSetOf<String>() }
    var cameraFile by remember(session, conversationId) { mutableStateOf<java.io.File?>(null) }
    LaunchedEffect(session, conversationId, composer.attachments.map { it.key }) {
        val keys = composer.attachments.map { it.key }.toSet()
        draftPreviews.keys.toList().filterNot { it in keys }.forEach { draftPreviews.remove(it) }
        val retained = composer.attachments.mapNotNull { draft ->
            val uri = draft.localUri
            val path = uri.pathSegments
            path.lastOrNull()?.takeIf {
                uri.authority == mediaAuthority && path.size == 2 && path.first() == "camera_capture" &&
                    it.startsWith("capture-") && java.io.File(it).name == it
            }
        }.toSet()
        // Clean only drafts observed in this conversation. Other chats may still need their captures.
        val removed = observedCameraDrafts - retained
        observedCameraDrafts.clear()
        observedCameraDrafts.addAll(retained)
        if (removed.isNotEmpty()) withContext(Dispatchers.IO) {
            removed.forEach { java.io.File(cameraDirectory, it).delete() }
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
    fun selectFiles(uris: List<android.net.Uri>, capture: java.io.File? = null) {
        if (uris.isEmpty() || !allowed || !permitted() || latest.sending || latest.uncertain || job?.isActive == true) {
            if (capture != null) {
                cameraFile = null
                capture.delete()
            }
            return
        }
        onBusy(true); error = null
        job = scope.launch {
            var captureHandedOff = false
            val batchKeys = linkedSetOf<String>()
            try {
                val limits = AttachmentClient.capabilities(session)
                if (!limits.enabled) throw AttachmentFailure("Attachments are disabled on the backend.")
                var count = latest.attachments.size
                var total = latest.attachments.sumOf { it.fileSize }
                val keys = latest.attachments.mapTo(mutableSetOf()) { it.key }
                for (uri in uris.distinctBy { it.normalizeScheme().toString() }) {
                    if (!permitted() || !allowed) break
                    val item = AttachmentClient.inspect(context.applicationContext, uri, limits, count, total)
                    if (!permitted() || !allowed) break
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
                    batchKeys.add(item.key)
                    if (capture != null) captureHandedOff = true
                    count++
                    total += item.fileSize
                }
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { error = (e as? AttachmentFailure)?.message ?: "Unable to select this file." }
            finally {
                if (capture != null) {
                    if (!captureHandedOff) capture.delete()
                    if (cameraFile === capture) cameraFile = null
                }
                // Open one preview after validation has finished, including an accepted prefix of a batch.
                val firstKey = batchKeys.firstOrNull()
                if (isActive && firstKey != null && allowed && permitted()) {
                    preview = DraftAttachmentSelection(firstKey, batchKeys.toSet())
                }
                onBusy(false)
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        selectFiles(uris)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = cameraFile
        if (success && file != null && file.exists() && file.length() > 0 && allowed && permitted()) {
            val uri = androidx.core.content.FileProvider.getUriForFile(context, mediaAuthority, file)
            // The launcher owns the file until validation hands it off to a deferred draft.
            selectFiles(listOf(uri), file)
        } else {
            cameraFile = null
            file?.delete()
        }
    }
    DisposableEffect(session, conversationId) {
        // Only an in-progress capture is owned by this launcher on disposal.
        onDispose { cameraFile?.delete() }
    }
    LaunchedEffect(enabled) {
        if (!enabled) {
            locationDialog = false
            preview = null
            job?.cancel()
            if (!permitted()) draftPreviews.clear()
        }
    }
    fun canRemoveDrafts() = allowed && !latestBusy && !latest.uncertain && permitted()
    fun removeAllDrafts() {
        if (!canRemoveDrafts()) return
        latest.attachments.forEach { onRemove(it.key) }
        draftPreviews.clear()
        preview = null
        error = null
    }
    fun removeDrafts(items: List<AttachmentDraft>) {
        if (!canRemoveDrafts()) return
        items.forEach { item ->
            onRemove(item.key)
            draftPreviews.remove(item.key)
        }
        val uploadedIds = items.mapNotNull { it.uploaded?.id }
        if (uploadedIds.isNotEmpty()) {
            job = scope.launch {
                uploadedIds.forEach { id ->
                    try { AttachmentClient.cancel(session, id) }
                    catch (c: CancellationException) { throw c }
                    catch (_: Exception) { Unit }
                }
            }
        }
    }
    val images = composer.attachments.filter { it.isImage }
    val documents = composer.attachments.filterNot { it.isImage }
    val draftControls: @Composable () -> Unit = {
        if (preview == null && !busy) {
            // Keep retained drafts discoverable after a failed send, without restoring inline file rows.
            images.takeIf { it.isNotEmpty() }?.let { drafts ->
                RetainedAttachmentNotice(drafts, true, composer.sending, canRemoveDrafts()) {
                    val retained = latest.attachments.filter { it.isImage }
                    if (canRemoveDrafts() && retained.isNotEmpty()) {
                        preview = DraftAttachmentSelection(retained.first().key, retained.map { it.key }.toSet())
                    }
                }
            }
            documents.takeIf { it.isNotEmpty() }?.let { drafts ->
                RetainedAttachmentNotice(drafts, false, composer.sending, canRemoveDrafts()) {
                    val retained = latest.attachments.filterNot { it.isImage }
                    if (canRemoveDrafts() && retained.isNotEmpty()) {
                        preview = DraftAttachmentSelection(retained.first().key, retained.map { it.key }.toSet())
                    }
                }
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
                    cameraDirectory.mkdirs()
                    val file = java.io.File.createTempFile("capture-", ".jpg", cameraDirectory)
                    cameraFile = file
                    camera.launch(androidx.core.content.FileProvider.getUriForFile(context, mediaAuthority, file))
                }.onFailure { cameraFile?.delete(); cameraFile = null; error = "Camera unavailable." }
            },
        ),
        draftControls,
    ) { caption, sendButton ->
        val selection = preview
        val selected = composer.attachments.firstOrNull { it.key == selection?.selectedKey }
        val access = enabled && !composer.uncertain && permitted()
        LaunchedEffect(access, selection, selected?.key) {
            if ((!access || selected == null) && preview == selection) preview = null
        }
        if (selection != null && selected != null && access) {
            val items = if (selected.isImage) images else documents
            val selectedIndex = items.indexOfFirst { it.key == selected.key }
            val select: (AttachmentDraft) -> Unit = { item ->
                if (allowed && permitted()) preview = preview?.copy(selectedKey = item.key)
            }
            val cancel: () -> Unit = {
                if (canRemoveDrafts()) {
                    // Switching attachment types does not change which picker batch Back cancels.
                    val batchKeys = preview?.batchKeys.orEmpty()
                    removeDrafts(latest.attachments.filter { it.key in batchKeys })
                    preview = null
                }
            }
            val remove: () -> Unit = {
                if (canRemoveDrafts() && preview == selection) {
                    val next = items.getOrNull(selectedIndex + 1) ?: items.getOrNull(selectedIndex - 1)
                    removeDrafts(listOf(selected))
                    preview = next?.let { selection.copy(selectedKey = it.key) }
                }
            }
            val send: @Composable () -> Unit = { sendButton { preview = null } }
            if (selected.isImage) {
                DraftImagePreviewDialog(
                    images = images,
                    selectedIndex = selectedIndex,
                    thumbnails = draftPreviews,
                    recipientName = recipientName,
                    documentCount = documents.size,
                    selectionError = error,
                    darkTheme = darkTheme,
                    canRemove = !busy,
                    onSelect = select,
                    onDismiss = cancel,
                    onRemove = remove,
                    onRemoveAll = ::removeAllDrafts,
                    onReviewDocuments = { documents.firstOrNull()?.let(select) },
                    caption = caption,
                    sendButton = send,
                )
            } else {
                DraftDocumentPreviewDialog(
                    documents = documents,
                    selectedIndex = selectedIndex,
                    recipientName = recipientName,
                    imageCount = images.size,
                    selectionError = error,
                    darkTheme = darkTheme,
                    canRemove = !busy,
                    onSelect = select,
                    onCancel = cancel,
                    onRemove = remove,
                    onRemoveAll = ::removeAllDrafts,
                    onReviewImages = { images.firstOrNull()?.let(select) },
                    caption = caption,
                    sendButton = send,
                )
            }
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

@Composable
private fun RetainedAttachmentNotice(
    drafts: List<AttachmentDraft>,
    images: Boolean,
    sending: Boolean,
    canReview: Boolean,
    onReview: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val notice = if (sending) {
            stringResource(
                if (images) R.string.chat_image_upload_progress else R.string.chat_document_upload_progress,
                drafts.count { it.uploaded != null },
                drafts.size,
            )
        } else pluralStringResource(
            if (images) R.plurals.chat_image_drafts else R.plurals.chat_document_drafts, drafts.size, drafts.size,
        )
        Text(notice, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        if (canReview) TextButton(onClick = onReview) {
            Text(stringResource(if (images) R.string.chat_image_review else R.string.chat_document_review))
        }
    }
}

@Composable
private fun DraftAttachmentPreviewWindow(
    title: String,
    lightBars: Boolean,
    onCancel: () -> Unit,
    content: @Composable () -> Unit,
) {
    var dialogWindow by remember { mutableStateOf<Window?>(null) }
    Dialog(
        onDismissRequest = {
            val window = dialogWindow
            val ime = WindowInsetsCompat.Type.ime()
            // If Back reaches the dialog while the keyboard is visible, handle only the IME.
            if (window != null && ViewCompat.getRootWindowInsets(window.decorView)?.isVisible(ime) == true) {
                WindowCompat.getInsetsController(window, window.decorView).hide(ime)
            } else onCancel()
        },
        properties = DialogProperties(
            dismissOnClickOutside = false,
            securePolicy = SecureFlagPolicy.Inherit,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            windowTitle = title,
        ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow = window
            window?.let {
                @Suppress("DEPRECATION")
                it.statusBarColor = Color.Transparent.toArgb()
                @Suppress("DEPRECATION")
                it.navigationBarColor = Color.Transparent.toArgb()
                WindowCompat.getInsetsController(it, it.decorView).apply {
                    isAppearanceLightStatusBars = lightBars
                    isAppearanceLightNavigationBars = lightBars
                }
            }
        }
        content()
    }
}

@Composable
private fun DraftDocumentPreviewDialog(
    documents: List<AttachmentDraft>,
    selectedIndex: Int,
    recipientName: String,
    imageCount: Int,
    selectionError: String?,
    darkTheme: Boolean,
    canRemove: Boolean,
    onSelect: (AttachmentDraft) -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
    onRemoveAll: () -> Unit,
    onReviewImages: () -> Unit,
    caption: @Composable () -> Unit,
    sendButton: @Composable () -> Unit,
) {
    val document = documents[selectedIndex]
    val scheme = MaterialTheme.colorScheme
    val background = if (darkTheme) ChatsCharcoal else Color.White
    val foreground = if (darkTheme) Color.White else ChatsCharcoal
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val kind = documentKind(document.fileName, document.contentType)
    val fileSize = Formatter.formatShortFileSize(LocalContext.current, document.fileSize)
    val meta = stringResource(R.string.chat_document_metadata, fileSize, kind.label ?: document.contentType)
    DraftAttachmentPreviewWindow(
        title = stringResource(R.string.chat_document_preview_title),
        lightBars = !darkTheme,
        onCancel = onCancel,
    ) {
        Column(
            Modifier.fillMaxSize().background(background)
                .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime)),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val back = stringResource(R.string.chat_back)
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                IconButton(
                    enabled = canRemove,
                    onClick = onCancel,
                    modifier = Modifier.size(48.dp).semantics { contentDescription = back },
                    colors = IconButtonDefaults.iconButtonColors(contentColor = foreground),
                ) {
                    val color = LocalContentColor.current
                    Canvas(Modifier.size(24.dp)) {
                        fun point(x: Float, y: Float): Offset =
                            Offset(size.width * (if (rtl) 1f - x else x), size.height * y)
                        drawLine(color, point(0.83f, 0.5f), point(0.19f, 0.5f), 2.dp.toPx(), StrokeCap.Round)
                        drawLine(color, point(0.19f, 0.5f), point(0.47f, 0.22f), 2.dp.toPx(), StrokeCap.Round)
                        drawLine(color, point(0.19f, 0.5f), point(0.47f, 0.78f), 2.dp.toPx(), StrokeCap.Round)
                    }
                }
                Text(
                    document.fileName, color = foreground, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }

            BoxWithConstraints(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                val iconSize = minOf(96.dp, maxHeight * 0.40f)
                Column(
                    Modifier.widthIn(max = 480.dp).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DocumentTypeIcon(kind, accent, iconSize)
                    Text(
                        document.fileName,
                        modifier = Modifier.fillMaxWidth(),
                        color = foreground,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                    )
                    Text(meta, color = foreground, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    if (documents.size > 1) {
                        LazyRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        ) {
                            itemsIndexed(documents, key = { _, item -> item.key }) { index, item ->
                                val label = stringResource(R.string.chat_document_preview_position, index + 1, documents.size)
                                val shape = RoundedCornerShape(6.dp)
                                val active = index == selectedIndex
                                Row(
                                    Modifier.heightIn(min = 48.dp).clip(shape)
                                        .border(1.dp, if (active) accent else Color.Transparent, shape)
                                        .clickable(role = Role.Button) { onSelect(item) }
                                        .semantics { contentDescription = label; selected = active }
                                        .padding(horizontal = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    DocumentTypeIcon(documentKind(item.fileName, item.contentType), accent)
                                    Text((index + 1).toString(), color = foreground)
                                }
                            }
                        }
                    }
                    if (documents.size + imageCount > 1) {
                        FlowRow(horizontalArrangement = Arrangement.Center) {
                            TextButton(enabled = canRemove, onClick = onRemove) {
                                Text(stringResource(R.string.chat_document_remove), color = accent)
                            }
                            TextButton(enabled = canRemove, onClick = onRemoveAll) {
                                Text(stringResource(R.string.chat_image_remove_all), color = accent)
                            }
                        }
                    }
                }
            }

            Column(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Reserve the recipient and Send row when the keyboard leaves little vertical space.
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())) {
                    selectionError?.let {
                        Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (imageCount > 0) TextButton(onClick = onReviewImages) {
                        Text(
                            pluralStringResource(R.plurals.chat_document_preview_images, imageCount, imageCount),
                            color = accent,
                        )
                    }
                    caption()
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        modifier = Modifier.weight(1f, fill = false),
                        shape = CircleShape,
                        color = if (darkTheme) scheme.surfaceVariant else ChatsMint,
                        contentColor = foreground,
                    ) {
                        Text(
                            recipientName, Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    sendButton()
                }
            }
        }
    }
}

@Composable
private fun DraftImagePreviewDialog(
    images: List<AttachmentDraft>,
    selectedIndex: Int,
    thumbnails: Map<String, Bitmap>,
    recipientName: String,
    documentCount: Int,
    selectionError: String?,
    darkTheme: Boolean,
    canRemove: Boolean,
    onSelect: (AttachmentDraft) -> Unit,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
    onRemoveAll: () -> Unit,
    onReviewDocuments: () -> Unit,
    caption: @Composable () -> Unit,
    sendButton: @Composable () -> Unit,
) {
    DraftAttachmentPreviewWindow(
        title = stringResource(R.string.chat_image_preview_title),
        lightBars = false,
        onCancel = onDismiss,
    ) {
        Column(
            Modifier.fillMaxSize().background(ChatsCharcoal)
                .windowInsetsPadding(WindowInsets.safeDrawing.union(WindowInsets.ime)),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val removeLabel = stringResource(R.string.chat_image_remove)
                IconButton(
                    enabled = canRemove,
                    onClick = onRemove,
                    modifier = Modifier.size(48.dp).semantics { contentDescription = removeLabel },
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = Color.White,
                        disabledContentColor = Color.White.copy(alpha = 0.45f),
                    ),
                ) {
                    val color = LocalContentColor.current
                    Canvas(Modifier.size(24.dp)) {
                        val inset = 5.dp.toPx()
                        val end = size.width - inset
                        drawLine(color, Offset(inset, inset), Offset(end, end), 2.dp.toPx(), StrokeCap.Round)
                        drawLine(color, Offset(inset, end), Offset(end, inset), 2.dp.toPx(), StrokeCap.Round)
                    }
                }

                if (images.size > 1) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        itemsIndexed(images, key = { _, draft -> draft.key }) { index, draft ->
                            val label = stringResource(R.string.chat_image_preview_position, index + 1, images.size)
                            val shape = RoundedCornerShape(6.dp)
                            Box(
                                Modifier.size(48.dp).clip(shape)
                                    .border(
                                        2.dp,
                                        if (index == selectedIndex) ChatsDarkAccent else Color.Transparent,
                                        shape,
                                    )
                                    .clickable(role = Role.Button) { onSelect(draft) }
                                    .semantics { contentDescription = label },
                                contentAlignment = Alignment.Center,
                            ) {
                                val thumbnail = thumbnails[draft.key]
                                if (thumbnail != null) Image(
                                    thumbnail.asImageBitmap(), contentDescription = null,
                                    modifier = Modifier.fillMaxSize().padding(2.dp), contentScale = ContentScale.Fit,
                                ) else Text((index + 1).toString(), color = Color.White)
                            }
                        }
                    }
                } else Spacer(Modifier.weight(1f))

                if (images.size + documentCount > 1) {
                    TextButton(
                        enabled = canRemove,
                        onClick = onRemoveAll,
                        modifier = Modifier.widthIn(max = 140.dp),
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = Color.White,
                            disabledContentColor = Color.White.copy(alpha = 0.45f),
                        ),
                    ) {
                        Text(stringResource(R.string.chat_image_remove_all), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val selected = images[selectedIndex]
                key(selected.key) {
                    val context = LocalContext.current.applicationContext
                    var complete by remember { mutableStateOf(false) }
                    val bitmap by produceState<Bitmap?>(null, selected.localUri) {
                        value = withContext(Dispatchers.IO) { readDraftThumbnail(context, selected.localUri, limit = 2048) }
                        complete = true
                    }
                    val preview = bitmap ?: thumbnails[selected.key]
                    if (preview != null) {
                        Image(
                            bitmap = remember(preview) { preview.asImageBitmap() },
                            contentDescription = stringResource(R.string.chat_image_preview_position, selectedIndex + 1, images.size),
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    } else if (complete) {
                        Text(stringResource(R.string.chat_attachment_unavailable), color = Color.White)
                    } else {
                        val loading = stringResource(R.string.chat_image_loading)
                        CircularProgressIndicator(
                            Modifier.semantics { contentDescription = loading },
                            color = ChatsDarkAccent,
                        )
                    }
                }
            }

            val scheme = MaterialTheme.colorScheme
            Surface(color = if (darkTheme) scheme.surface else Color.White) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    // Keep Send outside the scrollable caption area on short IME viewports.
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        selectionError?.let {
                            Text(it, color = scheme.error, style = MaterialTheme.typography.labelSmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        caption()
                        Text(recipientName, style = MaterialTheme.typography.labelLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (documentCount > 0) Text(
                            pluralStringResource(R.plurals.chat_image_preview_documents, documentCount, documentCount),
                            modifier = Modifier.clickable(
                                role = Role.Button, onClickLabel = stringResource(R.string.chat_document_review),
                                onClick = onReviewDocuments,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    sendButton()
                }
            }
        }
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

// Read a bounded preview from the selected content URI without changing the upload source.
private fun readDraftThumbnail(context: Context, uri: android.net.Uri, limit: Int = 160): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > limit || bounds.outHeight / sample > limit) sample *= 2
    context.contentResolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}.getOrNull()
