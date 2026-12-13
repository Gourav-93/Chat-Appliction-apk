// Owns composer media launchers, attachment controls, and pre-send previews.
package com.example.sandesh.ui.chats

import android.content.Context
import android.net.Uri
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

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

private data class DraftAttachmentSelection(
    val selectedKey: String,
    val batchKeys: Set<String>,
    val ownsSelection: () -> Boolean,
)

private const val MediaSelectionExpiryMillis = 5 * 60_000L

private sealed interface MediaPickerSource {
    class Documents(val mimeTypes: Array<String>) : MediaPickerSource
    class Camera(val file: File, val uri: Uri) : MediaPickerSource
}

private class MediaPickerLaunch(val source: MediaPickerSource, val ownsSelection: () -> Boolean) {
    val expiresAt = SystemClock.elapsedRealtime() + MediaSelectionExpiryMillis
    var result by mutableStateOf<List<Uri>?>(null)
    var cameraAccepted = false

    fun releaseCamera() {
        if (!cameraAccepted) (source as? MediaPickerSource.Camera)?.file?.delete()
    }
}

@Composable
internal fun MediaComposerTools(
    session: SessionRecord,
    conversationId: Int,
    composer: ComposerState,
    enabled: Boolean,
    busy: Boolean,
    onBusy: (Boolean) -> Unit,
    authorized: () -> Boolean,
    ownsSelection: () -> Boolean,
    onAttachment: (AttachmentDraft) -> Boolean,
    onRemove: (String) -> Unit,
    locationSendPending: Boolean,
    onSendLocation: (SharedLocation) -> Boolean,
    recipientName: String,
    darkTheme: Boolean,
    content: @Composable (ComposerMediaActions, @Composable () -> Unit, DraftAttachmentPreview) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle?.currentState == Lifecycle.State.RESUMED) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { owner, _ ->
            resumed = owner.lifecycle.currentState == Lifecycle.State.RESUMED
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(composer)
    val permitted by rememberUpdatedState(authorized)
    val allowed by rememberUpdatedState(enabled)
    val latestBusy by rememberUpdatedState(busy)
    val currentOwner by rememberUpdatedState(ownsSelection)
    val acceptAttachment by rememberUpdatedState(onAttachment)
    val updateBusy by rememberUpdatedState(onBusy)
    var error by remember(session, conversationId) { mutableStateOf<String?>(null) }
    var job by remember(session, conversationId) { mutableStateOf<Job?>(null) }
    var pickerLaunch by remember(session, conversationId) { mutableStateOf<MediaPickerLaunch?>(null) }
    var locationOwner by remember(session, conversationId) { mutableStateOf<(() -> Boolean)?>(null) }
    val draftPreviews = remember(session, conversationId) { mutableStateMapOf<String, Bitmap>() }
    var preview by remember(session, conversationId) { mutableStateOf<DraftAttachmentSelection?>(null) }
    val cameraDirectory = java.io.File(context.cacheDir, "phase7-camera")
    val mediaAuthority = context.packageName + ".mediafiles"
    val observedCameraDrafts = remember(session, conversationId) { mutableSetOf<String>() }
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

    fun ownsLaunch(launch: MediaPickerLaunch) =
        pickerLaunch === launch && launch.ownsSelection() && currentOwner()

    fun finishPicker(launch: MediaPickerLaunch) {
        if (pickerLaunch !== launch) return
        pickerLaunch = null
        launch.releaseCamera()
        updateBusy(false)
    }

    fun beginPicker(source: MediaPickerSource) {
        error = null
        // Capture the launch's ownership fence before Android can pause this activity.
        pickerLaunch = MediaPickerLaunch(source, currentOwner)
        updateBusy(true)
    }

    fun recordResult(launch: MediaPickerLaunch, uris: List<Uri>) {
        if (!ownsLaunch(launch) || launch.result != null || SystemClock.elapsedRealtime() >= launch.expiresAt) return
        // Result delivery can precede onResume and the new contact verification.
        launch.result = uris
    }

    // The result callback can run before Compose sees the activity's resume.
    fun isResumed() = resumed && lifecycle?.currentState == Lifecycle.State.RESUMED

    suspend fun awaitDraftAccess(launch: MediaPickerLaunch): Boolean = snapshotFlow {
        when {
            !ownsLaunch(launch) || SystemClock.elapsedRealtime() >= launch.expiresAt -> false
            isResumed() && allowed && permitted() && !latest.sending && !latest.uncertain -> true
            else -> null
        }
    }.filterNotNull().first()

    suspend fun selectFiles(launch: MediaPickerLaunch, uris: List<Uri>) {
        val batchKeys = linkedSetOf<String>()
        try {
            if (!awaitDraftAccess(launch)) return
            val limits = AttachmentClient.capabilities(session)
            if (!limits.enabled) throw AttachmentFailure("Attachments are disabled on the backend.")
            var count = latest.attachments.size
            var total = latest.attachments.sumOf { it.fileSize }
            val keys = latest.attachments.mapTo(mutableSetOf()) { it.key }
            for (uri in uris.distinctBy { it.normalizeScheme().toString() }) {
                if (!awaitDraftAccess(launch)) break
                val item = AttachmentClient.inspect(context.applicationContext, uri, limits, count, total)
                if (item.key in keys) {
                    error = "${item.fileName} is already selected."
                    continue
                }
                val thumbnail = if (item.isImage) withContext(Dispatchers.IO) {
                    readDraftThumbnail(context.applicationContext, uri)
                } else null

                if (!awaitDraftAccess(launch)) break
                if (!acceptAttachment(item)) {
                    if (ownsLaunch(launch)) error = "Unable to add this file. Select it again."
                    break
                }
                keys.add(item.key)
                batchKeys.add(item.key)
                if (thumbnail != null) draftPreviews[item.key] = thumbnail
                if (launch.source is MediaPickerSource.Camera) {
                    launch.cameraAccepted = true
                } else {
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                count++
                total += item.fileSize
            }
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (ownsLaunch(launch)) error = (e as? AttachmentFailure)?.message ?: "Unable to select this file."
        } finally {
            // Only drafts acknowledged by the ViewModel can own the preview or camera file.
            val firstKey = batchKeys.firstOrNull()
            if (currentCoroutineContext().isActive && firstKey != null && ownsLaunch(launch)) {
                preview = DraftAttachmentSelection(firstKey, batchKeys.toSet(), launch.ownsSelection)
            }
        }
    }

    val launch = pickerLaunch
    if (launch != null) key(launch) {
        // Each request has its own registry key, so a result from a retired launch cannot fill a new batch.
        val openPicker: () -> Unit = when (val source = launch.source) {
            is MediaPickerSource.Documents -> {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    recordResult(launch, uris)
                }
                val open = { picker.launch(source.mimeTypes) }
                open
            }
            is MediaPickerSource.Camera -> {
                val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
                    val captured = success && source.file.isFile && source.file.length() > 0L
                    if (success && !captured && ownsLaunch(launch)) error = "Camera returned no image. Try again."
                    recordResult(launch, if (captured) listOf(source.uri) else emptyList())
                }
                val open = { camera.launch(source.uri) }
                open
            }
        }
        val owned = ownsLaunch(launch)
        LaunchedEffect(launch, owned) { if (!owned) finishPicker(launch) }
        LaunchedEffect(launch) {
            try {
                val completed = withTimeoutOrNull((launch.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)) {
                    if (awaitDraftAccess(launch)) {
                        openPicker()
                        val uris = snapshotFlow { launch.result }.filterNotNull().first()
                        if (uris.isNotEmpty()) selectFiles(launch, uris)
                    }
                    true
                }
                if ((completed == null || SystemClock.elapsedRealtime() >= launch.expiresAt) && ownsLaunch(launch)) {
                    error = "Attachment selection expired. Select the files again."
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                if (ownsLaunch(launch)) {
                    error = if (launch.source is MediaPickerSource.Camera) "Camera unavailable." else "Unable to open the file picker."
                }
            } finally {
                finishPicker(launch)
            }
        }
    }

    DisposableEffect(session, conversationId) {
        onDispose {
            pickerLaunch?.let(::finishPicker)
        }
    }
    LaunchedEffect(enabled) { if (!enabled) job?.cancel() }
    val ownerValid = currentOwner()
    LaunchedEffect(ownerValid) { if (!ownerValid) draftPreviews.clear() }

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
                        preview = DraftAttachmentSelection(retained.first().key, retained.map { it.key }.toSet(), currentOwner)
                    }
                }
            }
            documents.takeIf { it.isNotEmpty() }?.let { drafts ->
                RetainedAttachmentNotice(drafts, false, composer.sending, canRemoveDrafts()) {
                    val retained = latest.attachments.filterNot { it.isImage }
                    if (canRemoveDrafts() && retained.isNotEmpty()) {
                        preview = DraftAttachmentSelection(retained.first().key, retained.map { it.key }.toSet(), currentOwner)
                    }
                }
            }
        }
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if (pickerLaunch != null) {
                Text("Preparing attachments…", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { pickerLaunch?.let(::finishPicker) }) { Text("Cancel selection") }
            } else {
                Text("Uploading or cancelling…", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { job?.cancel(); error = "Transfer cancelled. Unclaimed uploads expire on the server." }) { Text("Cancel transfer") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }

    // Location retains its existing attachment eligibility and has its own pending send.
    fun canPickOrCapture() = isResumed() && allowed && !latestBusy && pickerLaunch == null && !latest.uncertain
    fun canShareLocation() = isResumed() && allowed && !latestBusy && pickerLaunch == null && latest.attachments.isEmpty() &&
        !latest.uncertain && !locationSendPending

    // Keep launchers here and recheck the current eligibility when a panel action is invoked.
    fun launchPicker(mimeTypes: Array<String>) {
        if (canPickOrCapture() && permitted()) beginPicker(MediaPickerSource.Documents(mimeTypes))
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
                error = null
                locationOwner = currentOwner
            },
            onCamera = capture@{
                if (!canPickOrCapture() || !permitted()) return@capture
                val file = runCatching {
                    cameraDirectory.mkdirs()
                    File.createTempFile("capture-", ".jpg", cameraDirectory)
                }.getOrElse {
                    error = "Camera unavailable."
                    return@capture
                }
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, mediaAuthority, file)
                    beginPicker(MediaPickerSource.Camera(file, uri))
                }.onFailure { file.delete(); error = "Camera unavailable." }
            },
        ),
        draftControls,
    ) { caption, sendButton ->
        val selection = preview
        val selected = composer.attachments.firstOrNull { it.key == selection?.selectedKey }
        val owned = ownerValid && selection?.ownsSelection?.invoke() == true
        val access = owned && enabled && !composer.uncertain && permitted()
        LaunchedEffect(owned, selection, selected?.key, composer.uncertain) {
            if ((!owned || selected == null || composer.uncertain) && preview == selection) preview = null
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
    val location = locationOwner
    // Keep the location screen mounted while Android's permission or GPS activity is on top.
    val locationOwned = ownerValid && location?.invoke() == true
    LaunchedEffect(location, locationOwned) {
        if (!locationOwned && locationOwner === location) locationOwner = null
    }
    if (location != null && locationOwned) {
        val dismiss = { locationOwner = null }
        DraftAttachmentPreviewWindow(
            title = stringResource(R.string.chat_location_title),
            lightBars = !darkTheme,
            onCancel = dismiss,
        ) {
            LocationSelectionScreen(
                darkTheme = darkTheme,
                sendEnabled = canShareLocation() && permitted(),
                onBack = dismiss,
            ) { point ->
                if (locationOwner === location && location() && currentOwner() &&
                    canShareLocation() && permitted() && onSendLocation(point)
                ) dismiss()
            }
        }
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
