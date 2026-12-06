// Shows contact details, conversation actions, and shared content for the current chat.
package com.example.sandesh.ui.chats

import android.content.Intent
import android.net.Uri
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.attachments.AttachmentClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.data.conversations.ConversationSection
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.contactDisplayName
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsTeal

@Composable
internal fun ContactDetailsDialog(
    selection: ChatSelection, alias: String?, session: SessionRecord, history: ChatHistoryState,
    connected: Boolean, authorized: () -> Boolean, onSave: (String) -> Boolean, onDismiss: () -> Unit,
    onJump: (Int) -> Unit, onLoadOlder: () -> Unit, onRetry: () -> Unit,
    actionsEnabled: Boolean, onAction: (ConversationActionRequest) -> Unit, onPrivacy: (() -> Unit)?,
    blocked: Boolean?, blockEnabled: Boolean, onBlock: () -> Unit,
) {
    // Never save private query/results into Android saved instance state.
    var view by remember(session, selection) { mutableStateOf("details") }
    var filter by remember(session, selection) { mutableStateOf(SharedContentType.Media) }
    var query by remember(session, selection) { mutableStateOf("") }
    val context = LocalContext.current
    val name = contactDisplayName(selection.participantName, selection.participantMobileNumber, alias)
    val media = remember(history.messages) { ChatContentIndex.attachments(history.messages, SharedContentType.Media) }
    val docs = remember(history.messages) { ChatContentIndex.attachments(history.messages, SharedContentType.Docs) }
    val links = remember(history.messages) { ChatContentIndex.links(history.messages) }
    val matches = remember(history.messages, query) { ChatContentIndex.search(history.messages, query) }
    val previews = remember(history.messages) { ChatContentIndex.previews(history.messages) }
    val busy = history.isLoading || history.isLoadingOlder
    val archiveAccent = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) ChatsDarkAccent else ChatsTeal
    if (view == "edit") {
        ContactInfoDialog(selection, alias, onSave, onDismiss = { view = "details" })
        return
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(when(view) { "search" -> "Search chat"; "shared" -> "Media, links and docs"; else -> "Contact info" }) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when(view) {
                    "details" -> {
                        item { Text(name, style = MaterialTheme.typography.titleLarge); Text(selection.participantMobileNumber.orEmpty()) }
                        item { TextButton(onClick = { view = "edit" }) { Text("Edit contact name") } }
                        item { TextButton(onClick = { view = "search" }) { Text("Search chat") } }
                        item { TextButton(onClick = { view = "shared" }) { Text("Media, links and docs (${media.size + docs.size + links.size}${if (history.hasMore) "+" else ""})") } }
                        if (previews.isNotEmpty()) item {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                previews.forEach { preview ->
                                    SharedPreviewCard(
                                        preview = preview,
                                        session = session,
                                        connected = connected,
                                        authorized = authorized,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            filter = preview.type
                                            view = "shared"
                                        },
                                    )
                                }
                            }
                        }
                        val section = if (selection.isArchived) ConversationSection.Archived else ConversationSection.Normal
                        val summary = ConversationSummary(selection.conversationId, selection.participantId, selection.participantName,
                            selection.participantMobileNumber, null, null, null, 0, selection.isLocked, selection.isArchived)
                        items(ConversationAction.entries.filter { it.allowedIn(section) }) { action ->
                            val colors = when (action) {
                                ConversationAction.Archive, ConversationAction.Unarchive ->
                                    ButtonDefaults.textButtonColors(contentColor = archiveAccent)
                                else -> ButtonDefaults.textButtonColors()
                            }
                            TextButton(
                                enabled = actionsEnabled,
                                onClick = { onAction(ConversationActionRequest(summary, action, name)) },
                                colors = colors,
                            ) { Text(action.label) }
                        }
                        if (onPrivacy != null) item { TextButton(enabled = actionsEnabled, onClick = { onPrivacy() }) { Text(if (selection.isLocked) "Remove chat lock" else "Lock chat") } }
                        item { TextButton(enabled = blockEnabled && blocked != null, onClick = onBlock) { Text(if (blocked == true) "Unblock user" else "Block user") } }
                    }
                    "search" -> {
                        item { OutlinedTextField(query, { query = it }, label = { Text("Search messages") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
                        items(matches, key = { it.id }) { message ->
                            TextButton(onClick = { onJump(message.id) }) { Text(message.text, maxLines = 3) }
                        }
                        if (query.isNotBlank() && matches.isEmpty() && !busy && history.error == null) item { Text(if (history.hasMore) "No matches on loaded pages." else "No matching messages.") }
                    }
                    "shared" -> {
                        item { Row { SharedContentType.entries.forEach { type ->
                            FilterChip(selected = filter == type, onClick = { filter = type }, label = { Text(type.name) }, modifier = Modifier.weight(1f).padding(horizontal = 2.dp))
                        } } }
                        if (filter == SharedContentType.Links) {
                            items(links, key = { it }) { link ->
                                TextButton(onClick = {
                                    if (!selection.isLocked || authorized()) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
                                        .onFailure { android.widget.Toast.makeText(context, "No browser available", android.widget.Toast.LENGTH_SHORT).show() }
                                }) { Text(link) }
                            }
                        } else {
                            items(if (filter == SharedContentType.Media) media else docs, key = { it.attachment.id }) { entry ->
                                MediaMessageContent(entry.message.copy(attachments = listOf(entry.attachment), location = null), session, connected, authorized)
                            }
                        }
                        if ((when(filter) { SharedContentType.Media -> media.isEmpty(); SharedContentType.Docs -> docs.isEmpty(); SharedContentType.Links -> links.isEmpty() }) && !busy && history.error == null) item { Text(if (history.hasMore) "No items on loaded pages." else "No shared items in this category.") }
                    }
                }
                if (view == "shared" || (view == "search" && query.isNotBlank())) {
                    if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    if (history.error != null) item { Text(history.error, color = MaterialTheme.colorScheme.error); TextButton(enabled = connected && !busy, onClick = onRetry) { Text("Retry history") } }
                    else if (history.hasMore) item { TextButton(enabled = connected && !busy, onClick = onLoadOlder) { Text("Load older ${if (view == "shared") "shared items" else "messages"}") } }
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { if (view != "details") TextButton(onClick = { view = "details" }) { Text("Back") } })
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
    val canLoadImage = preview.type == SharedContentType.Media && file?.isImage == true &&
        file.isAvailable != false && connected && authorized()
    var bitmap by remember(session, file?.id) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(session, file?.id, canLoadImage) {
        if (!canLoadImage) {
            bitmap = null
            return@LaunchedEffect
        }
        val imageFile = requireNotNull(file)
        try {
            val bytes = AttachmentClient.download(session, imageFile)
            try {
                bitmap = withContext(Dispatchers.Default) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 240 || bounds.outHeight / sample > 240) sample *= 2
                    BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )
                }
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
            bitmap?.let {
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
                Text(label, maxLines = 2, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
