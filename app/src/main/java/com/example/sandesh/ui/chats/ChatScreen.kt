package com.example.sandesh.ui.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.example.sandesh.model.contactDisplayName
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.users.BlockResult
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.MessageReceipt
import com.example.sandesh.model.ReceiptLevel
import com.example.sandesh.model.receiptLevel
import androidx.compose.ui.graphics.Color
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

internal fun shouldAutoLoadOlder(
    firstVisibleItemIndex: Int,
    initialScrollComplete: Boolean,
    hasMore: Boolean,
    loading: Boolean,
    error: String?,
): Boolean = initialScrollComplete && firstVisibleItemIndex <= 2 && hasMore && !loading && error == null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    session: SessionRecord,
    selection: ChatSelection,
    blockControl: ChatBlockControl,
    setBlocked: suspend (Boolean) -> BlockResult<Boolean>,
    history: ChatHistoryState,
    composer: ComposerState,
    actions: MessageActionState,
    participantActivity: ParticipantActivity,
    receipts: Map<Int, MessageReceipt>,
    connected: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onDiscardDraft: () -> Unit,
    onSelectMessage: (ChatMessage) -> Unit,
    onDismissActions: () -> Unit,
    onReply: (ChatMessage) -> Unit,
    onCancelReply: () -> Unit,
    onEdit: (ChatMessage) -> Unit,
    onCancelEdit: () -> Unit,
    onMessageInfo: (ChatMessage) -> Unit,
    onRequestDelete: (ChatMessage, Boolean) -> Unit,
    onCancelDelete: () -> Unit,
    onConfirmDelete: () -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onLoadOlder: () -> Unit,
    mediaAuthorized: () -> Boolean,
    onAttachment: (com.example.sandesh.data.attachments.AttachmentDraft) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onLocation: (com.example.sandesh.model.SharedLocation?) -> Unit,
    privacyAuthorized: Boolean = false,
    contactAlias: String? = null,
    onSaveContactAlias: (String) -> Boolean = { false },
    onConversationAction: (ConversationActionRequest) -> Unit = {},
    onPrivacyAction: (() -> Unit)? = null,
    conversationActionBusy: Boolean = false,
) {
    val canShowContactInfo = !history.restricted && (!selection.isLocked || privacyAuthorized) && !history.isLoading && (history.loadedPage > 0 || history.fromCache)
    var showContactInfo by remember(session, selection.conversationId, canShowContactInfo) { mutableStateOf(false) }
    var showChatMenu by remember(session, selection.conversationId, canShowContactInfo) { mutableStateOf(false) }
    val displayName = contactDisplayName(selection.participantName, selection.participantMobileNumber, contactAlias)
    var mediaBusy by remember(session, selection.conversationId) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val canChangeBlock = canShowContactInfo && connected && !history.fromCache &&
            blockControl.blocked != null && !blockControl.busy && !composer.sending && !mediaBusy && !actions.busy
    blockControl.pending?.takeIf { canChangeBlock }?.let { desired ->
        BlockConfirmation(displayName, desired, onCancel = { blockControl.pending = null }, onConfirm = {
            blockControl.pending = null
            blockControl.busy = true
            blockControl.error = null
            coroutineScope.launch {
                try {
                    when (val result = setBlocked(desired)) {
                        is BlockResult.Success -> blockControl.blocked = result.value
                        is BlockResult.Failure -> { blockControl.blocked = null; blockControl.error = result.message }
                        BlockResult.Unauthorized -> blockControl.blocked = null
                    }
                } finally { blockControl.busy = false; blockControl.refresh++ }
            }
        })
    }
    LaunchedEffect(canChangeBlock) { if (!canChangeBlock) blockControl.pending = null }
    LaunchedEffect(blockControl.canCompose) { if (!blockControl.canCompose) mediaBusy = false }
    val context = LocalContext.current
    val clipboard = remember(context) {
        context.getSystemService(android.content.ClipboardManager::class.java)
    }
    val scrollCompleteState = if (selection.isLocked) remember(selection.conversationId) { mutableStateOf(false) }
    else rememberSaveable(selection.conversationId) { mutableStateOf(false) }
    var initialScrollComplete by scrollCompleteState
    val previousIdState = if (selection.isLocked) remember(selection.conversationId) { mutableStateOf<Int?>(null) }
    else rememberSaveable(selection.conversationId) { mutableStateOf<Int?>(null) }
    var previousLastId by previousIdState
    var pendingJumpId by remember(session, selection.conversationId) { mutableStateOf<Int?>(null) }
    var highlightedMessageId by remember(session, selection.conversationId) { mutableStateOf<Int?>(null) }

    LaunchedEffect(history.messages.lastOrNull()?.id, history.isLoading) {
        val last = history.messages.lastOrNull()
        if (!history.isLoading && last != null) {
            val nearBottom = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let {
                it >= listState.layoutInfo.totalItemsCount - 3
            } ?: true
            val shouldScroll = !initialScrollComplete || (previousLastId != last.id &&
                    (nearBottom || last.senderId.equals(session.userId, ignoreCase = true)))
            previousLastId = last.id
            if (shouldScroll) {
                val prefixItems =
                    (if (history.hasMore || history.isLoadingOlder) 1 else 0) +
                            (if (history.error != null) 1 else 0)
                listState.scrollToItem(prefixItems + history.messages.lastIndex)
                initialScrollComplete = true
            }
        }
    }

    fun jumpToMessage(id: Int) {
        val index = history.messages.indexOfFirst { it.id == id }
        if (index < 0) {
            if (history.hasMore && !history.isLoadingOlder) {
                pendingJumpId = id
                onLoadOlder()
            } else {
                android.widget.Toast.makeText(context, "Original message is unavailable.", android.widget.Toast.LENGTH_SHORT).show()
            }
            return
        }
        val prefix = (if (history.hasMore || history.isLoadingOlder) 1 else 0) + (if (history.error != null) 1 else 0)
        coroutineScope.launch {
            listState.animateScrollToItem(prefix + index)
            highlightedMessageId = id
            delay(1_400L)
            if (highlightedMessageId == id) highlightedMessageId = null
        }
    }

    LaunchedEffect(history.messages.map { it.id }, history.hasMore, history.isLoadingOlder, pendingJumpId) {
        val target = pendingJumpId ?: return@LaunchedEffect
        if (history.messages.any { it.id == target }) {
            pendingJumpId = null
            jumpToMessage(target)
        } else if (history.hasMore && !history.isLoadingOlder && history.error == null) {
            onLoadOlder()
        } else if (!history.hasMore && !history.isLoadingOlder) {
            pendingJumpId = null
            android.widget.Toast.makeText(context, "Original message is unavailable.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(listState, history.hasMore, history.isLoadingOlder, history.isLoading, initialScrollComplete) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { first ->
                if (shouldAutoLoadOlder(
                        first, initialScrollComplete, history.hasMore,
                        history.isLoadingOlder || history.isLoading, history.error,
                    )
                ) onLoadOlder()
            }
    }
    if (showContactInfo && canShowContactInfo) {
        ContactDetailsDialog(selection, contactAlias, session, history, connected, mediaAuthorized,
            onSaveContactAlias, onDismiss = { showContactInfo = false },
            onJump = { id -> showContactInfo = false; jumpToMessage(id) },
            onLoadOlder = onLoadOlder, onRetry = onRetry,
            actionsEnabled = connected && !history.fromCache && !history.isLoading && !history.isLoadingOlder &&
                    !conversationActionBusy && !composer.sending && !mediaBusy && !actions.busy && !blockControl.busy,
            onAction = { request -> showContactInfo = false; onConversationAction(request) },
            onPrivacy = onPrivacyAction?.let { action -> { showContactInfo = false; action() } },
            blocked = blockControl.blocked, blockEnabled = canChangeBlock,
            onBlock = { showContactInfo = false; blockControl.pending = blockControl.blocked != true })
    }
    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .padding(contentPadding)
            .navigationBarsPadding()
            .imePadding(),
        topBar = {
            Column {
                TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable(enabled = canShowContactInfo, onClickLabel = "Open contact info") { showContactInfo = true }) {
                        ParticipantAvatar(displayName)
                        Column(modifier = Modifier.padding(start = 12.dp)) {
                            Text(
                                text = displayName,
                                maxLines = 1,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val presence = participantActivity.presence
                            val subtitle = when {
                                history.restricted || (selection.isLocked && !privacyAuthorized) -> null
                                history.fromCache -> "Offline - saved history"
                                !connected -> "Live connection unavailable"
                                participantActivity.typing -> "Typing…"
                                presence?.isOnline == true -> "Online"
                                presence?.isOnline == false -> presence.lastSeenAt?.let { raw ->
                                    parseServerDate(raw)?.let { date ->
                                        "Last seen " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(date)
                                    }
                                } ?: "Offline"
                                else -> null // null means unavailable or hidden by backend privacy
                            }
                            (subtitle ?: selection.participantMobileNumber)?.let {
                                Text(
                                    text = it,
                                    maxLines = 1,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (canShowContactInfo) Box {
                        IconButton(onClick = { showChatMenu = true }, modifier = Modifier.semantics { contentDescription = "Chat options" }) { Text("⋮", style = MaterialTheme.typography.headlineSmall) }
                        DropdownMenu(expanded = showChatMenu, onDismissRequest = { showChatMenu = false }) {
                            DropdownMenuItem(text = { Text("Contact info") }, onClick = { showChatMenu = false; showContactInfo = true })
                            DropdownMenuItem(text = { Text(if (blockControl.blocked == true) "Unblock user" else "Block user") },
                                enabled = canChangeBlock, onClick = { showChatMenu = false; blockControl.pending = blockControl.blocked == false })
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.semantics {
                            contentDescription = "Back"
                        },
                    ) {
                        Text("←", style = MaterialTheme.typography.headlineSmall)
                    }
                },
            )
            participantActivity.error?.takeIf { connected && !history.fromCache }?.let { error ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        error,
                        modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = participantActivity.retry) {
                        Text("Retry activity updates")
                    }
                }
            }
            }
        },
        bottomBar = {
            if (!history.restricted && (!selection.isLocked || privacyAuthorized)) {
                if (!blockControl.canCompose) {
                    BlockedComposer(blockControl, connected && !history.fromCache, onUnblock = {
                        if (canChangeBlock) blockControl.pending = false
                    })
                } else Column {
                    MediaComposerTools(session, selection.conversationId, composer,
                        enabled = connected && !history.fromCache && history.loadedPage > 0 && !composer.sending && composer.editingMessageId == null,
                        busy = mediaBusy, onBusy = { mediaBusy = it }, authorized = { blockControl.canCompose && mediaAuthorized() },
                        onAttachment = onAttachment, onRemove = onRemoveAttachment, onLocation = onLocation)
                    MessageComposer(
                        state = composer,
                        canSend = connected && !history.fromCache && history.loadedPage > 0 && !composer.sending && !mediaBusy && (composer.text.isNotBlank() || composer.attachments.isNotEmpty() || composer.location != null),
                        connected = connected,
                        onValueChange = onDraftChange,
                        onSend = onSend,
                        onDiscardDraft = onDiscardDraft,
                        onCancelReply = onCancelReply,
                        onCancelEdit = onCancelEdit,
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when {
                history.isLoading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                )
                history.restricted -> ChatStatus(
                    message = history.error
                        ?: stringResource(R.string.chat_restricted),
                    action = null,
                    modifier = Modifier.align(Alignment.Center),
                )
                history.error != null && history.messages.isEmpty() -> ChatStatus(
                    message = history.error,
                    action = onRetry,
                    modifier = Modifier.align(Alignment.Center),
                )
                history.messages.isEmpty() -> ChatStatus(
                    message = stringResource(R.string.chat_empty),
                    action = null,
                    modifier = Modifier.align(Alignment.Center),
                )
                else -> {
                    val currentUserId = session.userId
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (history.hasMore || history.isLoadingOlder) {
                            item(key = "load-older") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (history.isLoadingOlder) {
                                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                    } else {
                                        Button(onClick = onLoadOlder) {
                                            Text(stringResource(R.string.chat_load_older))
                                        }
                                    }
                                }
                            }
                        }

                        if (history.error != null) {
                            item(key = "history-error") {
                                ChatStatus(
                                    message = history.error,
                                    action = onRetry,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }

                        itemsIndexed(
                            items = history.messages,
                            key = { _, message -> message.id },
                        ) { index, message ->
                            val date = messageDateLabel(message.sentAt)
                            val previousDate = history.messages
                                .getOrNull(index - 1)
                                ?.sentAt
                                ?.let(::messageDateLabel)
                            if (date != previousDate) {
                                DateSeparator(date)
                            }
                            MessageBubble(
                                message = message,
                                highlighted = highlightedMessageId == message.id,
                                receipt = receipts[message.id],
                                outgoing = message.senderId.equals(currentUserId, ignoreCase = true),
                                onLongClick = { if (!mediaBusy) onSelectMessage(message) },
                                session = session, connected = connected, mediaAuthorized = mediaAuthorized,
                                onReplyClick = message.replyToMessageId?.let { replyId ->
                                    ({ jumpToMessage(replyId) })
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    actions.selected?.let { message ->
        MessageActionsDialog(
            message = message,
            currentUserId = session.userId,
            connected = connected,
            onDismiss = onDismissActions,
            composerAllowed = blockControl.canCompose,
            onReply = { if (blockControl.canCompose) onReply(message) },
            onCopy = {
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Message", message.text))
                android.widget.Toast.makeText(context, "Message copied", android.widget.Toast.LENGTH_SHORT).show()
                onDismissActions()
            },
            onEdit = { if (blockControl.canCompose) onEdit(message) },
            onInfo = { onMessageInfo(message) },
            onDeleteForMe = { onRequestDelete(message, false) },
            onDeleteForEveryone = { onRequestDelete(message, true) },
        )
    }
    actions.deleteConfirmation?.let { confirmation ->
        DeleteMessageDialog(confirmation, actions.busy, actions.error, onCancelDelete, onConfirmDelete)
    }
    actions.infoMessageId?.let { id ->
        history.messages.firstOrNull { it.id == id }?.let { message ->
            MessageInfoDialog(message, receipts[id], onDismissActions)
        }
    }
}

@Composable
private fun ParticipantAvatar(name: String) {
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun DateSeparator(label: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Text(
                text = label,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    highlighted: Boolean,
    outgoing: Boolean,
    receipt: MessageReceipt?,
    onLongClick: () -> Unit,
    onReplyClick: (() -> Unit)?,
    session: SessionRecord,
    connected: Boolean,
    mediaAuthorized: () -> Boolean,
) {
    val displayText = when {
        message.isDeletedForEveryone -> stringResource(R.string.chat_message_deleted)
        message.text.isNotBlank() -> message.text
        else -> stringResource(R.string.chat_message_unsupported)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .combinedClickable(
                    onClick = {},
                    onLongClick = { if (!message.isDeletedForEveryone) onLongClick() },
                ),
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (outgoing) 18.dp else 4.dp,
                bottomEnd = if (outgoing) 4.dp else 18.dp,
            ),
            color = when {
                highlighted -> MaterialTheme.colorScheme.tertiaryContainer
                outgoing -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            },
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                message.replyPreview?.takeIf { !message.isDeletedForEveryone }?.let { preview ->
                    Surface(
                        onClick = { onReplyClick?.invoke() },
                        enabled = onReplyClick != null,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    ) {
                        Column(Modifier.padding(8.dp)) {
                            preview.senderName?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
                            Text(
                                preview.text.ifBlank { preview.kind ?: "Message unavailable" },
                                maxLines = 2,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                MediaMessageContent(message, session, connected, mediaAuthorized)
                if (message.isDeletedForEveryone || message.text.isNotBlank() || (message.attachments.isEmpty() && message.location == null)) Text(
                    text = displayText,
                    style = if (!message.isDeletedForEveryone && isEmojiOnlyMessage(message.text)) {
                        MaterialTheme.typography.headlineLarge
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                )
                if (!message.editedAt.isNullOrBlank() && !message.isDeletedForEveryone) {
                    Text("Edited", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(2.dp))
                Row(modifier = Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = messageTimeLabel(message.sentAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (outgoing && !message.isDeletedForEveryone) {
                        val level = message.receiptLevel(receipt)
                        val label = when (level) {
                            ReceiptLevel.Sent -> "Sent"
                            ReceiptLevel.Delivered -> "Delivered"
                            ReceiptLevel.Read -> "Read"
                        }
                        Text(
                            text = if (level == ReceiptLevel.Sent) "✓" else "✓✓",
                            color = if (level == ReceiptLevel.Read) Color(0xFF087BCD)
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.semantics { contentDescription = label },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageComposer(
    state: ComposerState,
    canSend: Boolean,
    connected: Boolean,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onDiscardDraft: () -> Unit,
    onCancelReply: () -> Unit,
    onCancelEdit: () -> Unit,
) {
    var emojiVisible by remember { mutableStateOf(false) }
    val catalog = rememberEmojiCatalog()
    var editingValue by remember { mutableStateOf(TextFieldValue(state.text, TextRange(state.text.length))) }
    val field = if (editingValue.text == state.text) editingValue else TextFieldValue(state.text, TextRange(state.text.length))
    val inputEnabled = !state.sending && !state.uncertain
    val token = if (field.selection.collapsed && field.composition == null && inputEnabled)
        findEmojiToken(field.text, field.selection.end) else null
    val suggestions = remember(catalog, token?.query) { token?.let { catalog?.suggestions(it.query) }.orEmpty() }
    fun applyValue(value: TextFieldValue) {
        if (value.text.length > 5000 || !inputEnabled) return
        editingValue = value
        if (value.text != state.text) onValueChange(value.text)
    }
    fun insertEmoji(emoji: String, start: Int = field.selection.min, end: Int = field.selection.max) {
        val text = field.text.replaceRange(start, end, emoji)
        applyValue(TextFieldValue(text, TextRange(start + emoji.length)))
    }
    LaunchedEffect(inputEnabled) { if (!inputEnabled) emojiVisible = false }
    Surface(tonalElevation = 3.dp) {
        Column {
            if (state.editingMessageId != null) {
                ComposerContextRow("Editing message", state.text.take(80), onCancelEdit)
            } else state.replyPreview?.let { preview ->
                ComposerContextRow("Replying to " + (preview.senderName ?: "message"), preview.text, onCancelReply)
            }
            if (!connected) Text("Live connection unavailable", modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
            state.error?.let { Text(it, modifier = Modifier.padding(8.dp), color = MaterialTheme.colorScheme.error) }
            if (state.uncertain && !state.sending) {
                Text("Message may already have been sent. Retry safely or discard this draft.", modifier = Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onDiscardDraft) { Text("Discard draft") }
            }
            EmojiSuggestionRow(suggestions) { entry ->
                if (token != null && catalog != null) insertEmoji(entry.emoji, token.start, emojiReplacementEnd(field.text, token, catalog))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { emojiVisible = !emojiVisible },
                    enabled = inputEnabled,
                    modifier = Modifier.semantics { contentDescription = "Choose emoji" },
                ) { Text("☺", style = MaterialTheme.typography.titleLarge) }
                OutlinedTextField(
                    value = field,
                    onValueChange = { value ->
                        val closed = if (value.text != field.text && value.composition == null && value.selection.collapsed)
                            findEmojiToken(value.text, value.selection.end, closed = true) else null
                        val emoji = closed?.let { catalog?.resolve(it.query)?.emoji }
                        if (closed != null && emoji != null) {
                            applyValue(TextFieldValue(value.text.replaceRange(closed.start, closed.end, emoji), TextRange(closed.start + emoji.length)))
                        } else applyValue(value)
                    },
                    enabled = inputEnabled,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.chat_composer_hint)) },
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                )
                FilledIconButton(
                    onClick = onSend,
                    enabled = canSend,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .semantics {
                            contentDescription = if (state.uncertain) "Retry message" else "Send message"
                        },
                ) {
                    if (state.sending) CircularProgressIndicator(modifier = Modifier.size(20.dp))
                    else Text("➤", style = MaterialTheme.typography.titleLarge)
                }
            }
            if (emojiVisible && inputEnabled) {
                EmojiPickerDialog(catalog, onEmoji = { insertEmoji(it); emojiVisible = false }, onDismiss = { emojiVisible = false })
            }
        }
    }
}

@Composable
private fun ComposerContextRow(title: String, preview: String, onCancel: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(preview.ifBlank { "Message" }, maxLines = 1, style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onClick = onCancel, modifier = Modifier.semantics { contentDescription = "Cancel" }) { Text("×") }
    }
}

@Composable
private fun MessageActionsDialog(
    message: ChatMessage,
    currentUserId: String,
    connected: Boolean,
    onDismiss: () -> Unit,
    composerAllowed: Boolean,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onInfo: () -> Unit,
    onDeleteForMe: () -> Unit,
    onDeleteForEveryone: () -> Unit,
) {
    val now = System.currentTimeMillis()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Message actions") },
        text = {
            Column {
                if (composerAllowed && message.canReply(connected)) TextButton(onClick = onReply) { Text("↩  Reply") }
                if (message.canCopy()) TextButton(onClick = onCopy) { Text("⧉  Copy") }
                if (composerAllowed && message.canEdit(currentUserId, connected, now)) TextButton(onClick = onEdit) { Text("✎  Edit") }
                if (message.canShowInfo(currentUserId)) TextButton(onClick = onInfo) { Text("ⓘ  Message info") }
                if (message.canDeleteForMe(connected)) TextButton(onClick = onDeleteForMe) { Text("⌫  Delete for me") }
                if (message.canDeleteForEveryone(currentUserId, connected, now)) {
                    TextButton(onClick = onDeleteForEveryone) { Text("⌫  Delete for everyone") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun DeleteMessageDialog(
    confirmation: DeleteConfirmation,
    busy: Boolean,
    error: String?,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text(if (confirmation.forEveryone) "Delete for everyone?" else "Delete for me?") },
        text = {
            Column {
                Text(
                    if (confirmation.forEveryone) {
                        "This message will be replaced by a deletion notice for both participants."
                    } else {
                        "This message will disappear from your view only."
                    },
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp)) else Text("Delete")
            }
        },
    )
}

@Composable
private fun MessageInfoDialog(message: ChatMessage, receipt: MessageReceipt?, onDismiss: () -> Unit) {
    val matching = receipt?.takeIf { it.matches(message) }
    val delivered = matching?.deliveredAt ?: message.deliveredAt
    val read = matching?.readAt ?: message.readAt
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Message info") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(message.text.ifBlank { if (message.location != null) "Location" else if (message.attachments.isNotEmpty()) "Attachment" else "Message" }, maxLines = 4, modifier = Modifier.padding(12.dp))
                }
                InfoRow("Sent", fullDateTime(message.sentAt) ?: "Pending")
                InfoRow("Delivered", delivered?.let(::fullDateTime) ?: "Not yet delivered")
                InfoRow("Read", read?.let(::fullDateTime) ?: "Not yet read")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun fullDateTime(value: String): String? = parseServerDate(value)?.let {
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(it)
}

@Composable
private fun ChatStatus(
    message: String,
    action: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = action) {
                Text(stringResource(R.string.chat_retry))
            }
        }
    }
}

private fun parseServerDate(value: String): Date? {
    val match = Regex(
        """^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$"""
    ).matchEntire(value.trim()) ?: return null
    val base = match.groupValues[1]
    val fraction = match.groupValues[2].padEnd(3, '0').take(3)
    val zone = match.groupValues[3].ifBlank { "Z" }.let {
        if (it.length == 5 && (it.startsWith("+") || it.startsWith("-"))) {
            it.substring(0, 3) + ":" + it.substring(3)
        } else {
            it
        }
    }
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).apply {
            isLenient = false
        }.parse("$base.$fraction$zone")
    }.getOrNull()
}

private fun messageDateLabel(value: String): String {
    val date = parseServerDate(value) ?: return value.take(10)
    val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val today = java.util.Calendar.getInstance()
    if (day.format(date) == day.format(today.time)) return "Today"
    today.add(java.util.Calendar.DAY_OF_YEAR, -1)
    if (day.format(date) == day.format(today.time)) return "Yesterday"
    return DateFormat.getDateInstance(DateFormat.LONG).format(date)
}

private fun messageTimeLabel(value: String): String {
    val date = parseServerDate(value) ?: return ""
    return DateFormat.getTimeInstance(DateFormat.SHORT).format(date)
}
