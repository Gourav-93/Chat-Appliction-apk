// Hosts the full-screen contact page and the current chat's search and shared content.
package com.example.sandesh.ui.chats

import android.content.Intent
import android.net.Uri
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.attachments.AttachmentClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.contactDisplayName
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal

private enum class ContactInfoView { Details, Search, Shared, Edit }

@Composable
internal fun ContactDetailsPage(
    selection: ChatSelection, alias: String?, session: SessionRecord, history: ChatHistoryState,
    connected: Boolean, ownsContact: () -> Boolean, authorized: () -> Boolean,
    onSave: (String) -> Boolean, onDismiss: () -> Unit, onJump: (Int) -> Unit,
    onLoadOlder: () -> Unit, onRetry: () -> Unit,
    actionsEnabled: Boolean, onAction: (ConversationActionRequest) -> Unit, onPrivacy: (() -> Unit)?,
    blocked: Boolean?, blockEnabled: Boolean, onBlock: () -> Unit,
) {
    // Private queries and page state belong to this open contact, in memory only.
    var view by remember(session, selection.conversationId) { mutableStateOf(ContactInfoView.Details) }
    var filter by remember(session, selection.conversationId) { mutableStateOf(SharedContentType.Media) }
    var query by remember(session, selection.conversationId) { mutableStateOf("") }
    val overviewScroll = remember { ScrollState(0) }
    val previewScroll = remember { LazyListState() }
    val context = LocalContext.current
    val name = contactDisplayName(selection.participantName, selection.participantMobileNumber, alias)
    val media = remember(history.messages) { ChatContentIndex.attachments(history.messages, SharedContentType.Media) }
    val docs = remember(history.messages) { ChatContentIndex.attachments(history.messages, SharedContentType.Docs) }
    val links = remember(history.messages) { ChatContentIndex.links(history.messages) }
    val matches = remember(history.messages, query) { ChatContentIndex.search(history.messages, query) }
    val previews = remember(history.messages) { ChatContentIndex.previews(history.messages) }
    val busy = history.isLoading || history.isLoadingOlder
    val securePolicy = if (selection.isLocked) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit

    fun showDetails() {
        query = ""
        view = ContactInfoView.Details
    }

    val stillOwnsContact by rememberUpdatedState(ownsContact)
    val stillAuthorized by rememberUpdatedState(authorized)
    val canAccessMedia = { stillOwnsContact() && stillAuthorized() }
    val historyDialog: @Composable () -> Unit = {
        val shared = view == ContactInfoView.Shared
        AlertDialog(
            onDismissRequest = ::showDetails,
            title = { Text(if (shared) stringResource(R.string.contact_info_shared) else "Search chat") },
            text = {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 480.dp),
                    state = remember(view) { LazyListState() },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (shared) {
                        item { Row { SharedContentType.entries.forEach { type ->
                            FilterChip(selected = filter == type, onClick = { filter = type }, label = { Text(type.name) }, modifier = Modifier.weight(1f).padding(horizontal = 2.dp))
                        } } }
                        if (filter == SharedContentType.Links) {
                            items(links, key = { it }) { link ->
                                TextButton(onClick = {
                                    if (stillOwnsContact() && (!selection.isLocked || canAccessMedia())) {
                                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
                                            .onFailure { android.widget.Toast.makeText(context, "No browser available", android.widget.Toast.LENGTH_SHORT).show() }
                                    }
                                }) { Text(link) }
                            }
                        } else {
                            items(if (filter == SharedContentType.Media) media else docs, key = { it.attachment.id }) { entry ->
                                MediaMessageContent(entry.message.copy(attachments = listOf(entry.attachment), location = null), session, connected, canAccessMedia)
                            }
                        }
                        if ((when (filter) { SharedContentType.Media -> media.isEmpty(); SharedContentType.Docs -> docs.isEmpty(); SharedContentType.Links -> links.isEmpty() }) && !busy && history.error == null) {
                            item { Text(if (history.hasMore) "No items on loaded pages." else "No shared items in this category.") }
                        }
                    } else {
                        item { OutlinedTextField(query, { query = it }, label = { Text("Search messages") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
                        items(matches, key = { it.id }) { message ->
                            TextButton(onClick = { if (stillOwnsContact()) onJump(message.id) }) { Text(message.text, maxLines = 3) }
                        }
                        if (query.isNotBlank() && matches.isEmpty() && !busy && history.error == null) {
                            item { Text(if (history.hasMore) "No matches on loaded pages." else "No matching messages.") }
                        }
                    }
                    if (shared || query.isNotBlank()) {
                        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        if (history.error != null) item {
                            Text(history.error, color = MaterialTheme.colorScheme.error)
                            TextButton(enabled = connected && !busy, onClick = { if (stillOwnsContact()) onRetry() }) { Text("Retry history") }
                        } else if (history.hasMore) item {
                            TextButton(enabled = connected && !busy, onClick = { if (stillOwnsContact()) onLoadOlder() }) {
                                Text("Load older ${if (shared) "shared items" else "messages"}")
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.privacy_close_dialog)) } },
            dismissButton = { TextButton(onClick = ::showDetails) { Text(stringResource(R.string.chat_back)) } },
            properties = DialogProperties(securePolicy = securePolicy),
        )
    }

    if (view == ContactInfoView.Search) {
        historyDialog()
        return
    }

    val scheme = MaterialTheme.colorScheme
    val darkTheme = scheme.surface.luminance() < 0.5f
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val pageColor = if (darkTheme) ChatsCharcoal else Color.White
    val supportingColor = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint
    val title = stringResource(R.string.contact_info_title)
    val count = stringResource(
        if (history.hasMore) R.string.contact_info_shared_partial_count else R.string.contact_info_shared_count,
        media.size + docs.size + links.size,
    )

    fun request(action: ConversationAction) {
        if (!actionsEnabled || !stillOwnsContact()) return
        val summary = ConversationSummary(
            selection.conversationId, selection.participantId, selection.participantName,
            selection.participantMobileNumber, null, null, null, 0, selection.isLocked, selection.isArchived,
        )
        onAction(ConversationActionRequest(summary, action, name))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
            securePolicy = securePolicy,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().semantics { paneTitle = title },
            color = pageColor,
            contentColor = if (darkTheme) scheme.onSurface else ChatsCharcoal,
        ) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                ChatsSectionHeader(
                    title = title,
                    accent = accent,
                    backLabel = stringResource(R.string.chat_back),
                    onBack = onDismiss,
                    backTint = accent,
                ) {
                    ContactInfoMenu(pageColor, accent, actionsEnabled) { request(ConversationAction.DeleteForMe) }
                }
                HorizontalDivider(color = scheme.outlineVariant)
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(overviewScroll)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ParticipantAvatar(name, darkTheme, lightContentColor = accent, large = true)
                            Text(name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                            selection.participantMobileNumber?.takeIf { it.isNotBlank() }?.let {
                                Text(it, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ContactQuickAction(
                                stringResource(R.string.contact_info_search), accent, supportingColor, Modifier.weight(1f),
                                onClick = { if (stillOwnsContact()) view = ContactInfoView.Search },
                            ) { ChatsIcon(ChatsGlyph.Search) }
                            ContactQuickAction(
                                stringResource(R.string.contact_info_edit_name), accent, supportingColor, Modifier.weight(1f),
                                onClick = { if (stillOwnsContact()) view = ContactInfoView.Edit },
                            ) { ContactDetailIcon(ContactDetailGlyph.Pencil) }
                        }
                        HorizontalDivider(color = scheme.outlineVariant)
                        Row(
                            Modifier.fillMaxWidth().clickable(role = Role.Button) {
                                if (stillOwnsContact()) {
                                    filter = SharedContentType.Media
                                    view = ContactInfoView.Shared
                                }
                            }.heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.contact_info_shared), Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(count, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                            CompositionLocalProvider(LocalContentColor provides accent) {
                                ContactDetailIcon(ContactDetailGlyph.Chevron)
                            }
                        }
                        if (previews.isNotEmpty()) {
                            LazyRow(
                                Modifier.padding(bottom = 12.dp),
                                state = previewScroll,
                                contentPadding = PaddingValues(horizontal = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(previews, key = { preview ->
                                    when (preview) {
                                        is SharedPreview.File -> "file:${preview.item.attachment.id}"
                                        is SharedPreview.Link -> "link:${preview.href}"
                                    }
                                }) { preview ->
                                    SharedPreviewCard(preview, session, connected, canAccessMedia, Modifier.width(112.dp)) {
                                        if (stillOwnsContact()) {
                                            filter = preview.type
                                            view = ContactInfoView.Shared
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = scheme.outlineVariant)
                        val archiveAction = if (selection.isArchived) ConversationAction.Unarchive else ConversationAction.Archive
                        ContactInfoAction(
                            stringResource(if (selection.isArchived) R.string.chats_archive_unarchive else R.string.contact_info_archive),
                            if (selection.isArchived) ChatsGlyph.Unarchive else ChatsGlyph.Archive, accent, actionsEnabled,
                        ) { request(archiveAction) }
                        onPrivacy?.let { openPrivacy ->
                            ContactInfoAction(
                                stringResource(if (selection.isLocked) R.string.contact_info_remove_lock else R.string.contact_info_lock),
                                if (selection.isLocked) ChatsGlyph.Unlock else ChatsGlyph.Lock, accent, actionsEnabled,
                            ) { if (stillOwnsContact()) openPrivacy() }
                        }
                        HorizontalDivider(color = scheme.outlineVariant)
                        ContactInfoAction(
                            stringResource(R.string.confirm_clear_messages_action), ChatsGlyph.ClearMessages,
                            scheme.error, actionsEnabled, accentLabel = true,
                        ) { request(ConversationAction.ClearMessages) }
                        ContactInfoAction(
                            stringResource(R.string.confirm_clear_media_action), ChatsGlyph.ClearMedia,
                            scheme.error, actionsEnabled, accentLabel = true,
                        ) { request(ConversationAction.ClearMedia) }
                        val blockLabel = when (blocked) {
                            true -> stringResource(R.string.contact_info_unblock, name)
                            false -> stringResource(R.string.contact_info_block, name)
                            null -> stringResource(R.string.contact_info_block_contact)
                        }
                        ContactInfoAction(
                            blockLabel, ChatsGlyph.Blocked, if (blocked == true) accent else scheme.error,
                            enabled = blockEnabled && blocked != null, accentLabel = true,
                        ) { if (stillOwnsContact()) onBlock() }
                    }
                }
            }
        }

        when (view) {
            ContactInfoView.Edit -> ContactInfoDialog(selection, alias, onSave, onDismiss = ::showDetails)
            ContactInfoView.Shared -> historyDialog()
            else -> Unit
        }
    }
}

@Composable
private fun ContactInfoMenu(pageColor: Color, accent: Color, enabled: Boolean, onDelete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val label = stringResource(R.string.contact_info_options)
    val error = MaterialTheme.colorScheme.error
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(48.dp).semantics { contentDescription = label },
            colors = IconButtonDefaults.iconButtonColors(contentColor = accent),
        ) { ChatsIcon(ChatsGlyph.More) }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(12.dp),
            containerColor = pageColor,
            tonalElevation = 0.dp,
            shadowElevation = 4.dp,
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.contact_info_delete)) },
                leadingIcon = { ChatsIcon(ChatsGlyph.Delete) },
                enabled = enabled,
                colors = MenuDefaults.itemColors(textColor = error, leadingIconColor = error),
                onClick = { expanded = false; onDelete() },
            )
        }
    }
}

@Composable
private fun ContactQuickAction(
    label: String, accent: Color, supportingColor: Color, modifier: Modifier,
    onClick: () -> Unit, icon: @Composable () -> Unit,
) {
    Column(
        modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(Modifier.size(48.dp), shape = CircleShape, color = supportingColor, contentColor = accent) {
            Box(contentAlignment = Alignment.Center) { icon() }
        }
        Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ContactInfoAction(
    label: String, glyph: ChatsGlyph, accent: Color, enabled: Boolean,
    accentLabel: Boolean = false, onClick: () -> Unit,
) {
    val content = LocalContentColor.current
    val iconColor = if (enabled) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides iconColor) { ChatsIcon(glyph) }
        Text(
            label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
            color = if (!enabled || accentLabel) iconColor else content,
        )
    }
}

private enum class ContactDetailGlyph { Pencil, Chevron }

@Composable
private fun ContactDetailIcon(glyph: ContactDetailGlyph) {
    val color = LocalContentColor.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.size(24.dp)) {
        val unit = size.width / 24f
        val stroke = 1.8f * unit
        when (glyph) {
            ContactDetailGlyph.Pencil -> {
                val outline = Path().apply {
                    moveTo(4f * unit, 20f * unit)
                    lineTo(5f * unit, 15f * unit)
                    lineTo(16f * unit, 4f * unit)
                    lineTo(20f * unit, 8f * unit)
                    lineTo(9f * unit, 19f * unit)
                    close()
                }
                drawPath(outline, color, style = Stroke(stroke))
                drawLine(color, Offset(13.5f * unit, 6.5f * unit), Offset(17.5f * unit, 10.5f * unit), stroke)
            }
            ContactDetailGlyph.Chevron -> {
                val base = (if (rtl) 14f else 10f) * unit
                val tip = (if (rtl) 8f else 16f) * unit
                drawLine(color, Offset(base, 6f * unit), Offset(tip, 12f * unit), stroke, StrokeCap.Round)
                drawLine(color, Offset(tip, 12f * unit), Offset(base, 18f * unit), stroke, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun SharedPreviewCard(
    preview: SharedPreview,
    session: SessionRecord,
    connected: Boolean,
    authorized: () -> Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val file = (preview as? SharedPreview.File)?.item?.attachment
    val mayLoad by rememberUpdatedState(newValue = { connected && authorized() })
    val canLoadImage = preview.type == SharedContentType.Media && file?.isImage == true &&
        file.isAvailable != false && connected && authorized()
    var bitmap by remember(session, file?.id) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(session, file?.id, canLoadImage) {
        if (!canLoadImage || !mayLoad()) {
            bitmap = null
            return@LaunchedEffect
        }
        val imageFile = requireNotNull(file)
        try {
            val bytes = AttachmentClient.download(session, imageFile)
            try {
                val decoded = withContext(Dispatchers.Default) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 240 || bounds.outHeight / sample > 240) sample *= 2
                    BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )
                }
                bitmap = decoded.takeIf { mayLoad() }
            } finally {
                bytes.fill(0)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            bitmap = null
        }
    }
    val label = when (preview) {
        is SharedPreview.File -> preview.item.attachment.fileName
        is SharedPreview.Link -> preview.href
    }
    Surface(
        onClick = onClick,
        modifier = modifier.height(96.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            bitmap?.takeIf { canLoadImage }?.let {
                Image(
                    it.asImageBitmap(),
                    contentDescription = label,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } ?: Column(
                Modifier.padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    when (preview.type) {
                        SharedContentType.Media -> "Media"
                        SharedContentType.Docs -> "Document"
                        SharedContentType.Links -> "Link"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(label, maxLines = 2, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
            }
        }
    }
}
