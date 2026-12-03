package com.example.sandesh.ui.chats

import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.MessageReceipt
import com.example.sandesh.model.ReceiptLevel
import com.example.sandesh.model.receiptLevel
import androidx.compose.ui.graphics.Color
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatScreen(
    contentPadding: PaddingValues,
    session: SessionRecord,
    selection: ChatSelection,
    history: ChatHistoryState,
    composer: ComposerState,
    participantActivity: ParticipantActivity,
    receipts: Map<Int, MessageReceipt>,
    connected: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onDiscardDraft: () -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onLoadOlder: () -> Unit,
) {
    val listState = rememberLazyListState()
    var initialScrollComplete by rememberSaveable(selection.conversationId) {
        mutableStateOf(false)
    }
    var previousLastId by rememberSaveable(selection.conversationId) { mutableStateOf<Int?>(null) }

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

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .navigationBarsPadding()
            .imePadding(),
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ParticipantAvatar(selection.participantName)
                        Column(modifier = Modifier.padding(start = 12.dp)) {
                            Text(
                                text = selection.participantName.ifBlank {
                                    selection.participantMobileNumber
                                        ?: stringResource(R.string.chat_unknown_participant)
                                },
                                maxLines = 1,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val presence = participantActivity.presence
                            val subtitle = when {
                                history.restricted || selection.isLocked -> null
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
        },
        bottomBar = {
            if (!history.restricted && !selection.isLocked) {
                MessageComposer(
                    state = composer,
                    canSend = connected && !history.fromCache && history.loadedPage > 0 && !composer.sending && composer.text.isNotBlank(),
                    connected = connected,
                    onValueChange = onDraftChange,
                    onSend = onSend,
                    onDiscardDraft = onDiscardDraft,
                )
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
                                receipt = receipts[message.id],
                                outgoing = message.senderId.equals(currentUserId, ignoreCase = true),
                            )
                        }
                    }
                }
            }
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
private fun MessageBubble(message: ChatMessage, outgoing: Boolean, receipt: MessageReceipt?) {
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
            modifier = Modifier.widthIn(max = 320.dp),
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (outgoing) 18.dp else 4.dp,
                bottomEnd = if (outgoing) 4.dp else 18.dp,
            ),
            color = if (outgoing) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(
                    text = displayText,
                    style = MaterialTheme.typography.bodyLarge,
                )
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
) {
    Surface(tonalElevation = 3.dp) {
        Column {
            if (!connected) Text("Live connection unavailable", modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
            state.error?.let { Text(it, modifier = Modifier.padding(8.dp), color = MaterialTheme.colorScheme.error) }
            if (state.uncertain && !state.sending) {
                Text("Message may already have been sent. Retry safely or discard this draft.", modifier = Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
                androidx.compose.material3.TextButton(onClick = onDiscardDraft) { Text("Discard draft") }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = state.text,
                    onValueChange = onValueChange,
                    enabled = !state.sending && !state.uncertain,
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
        }
    }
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
    return DateFormat.getDateInstance(DateFormat.MEDIUM).format(date)
}

private fun messageTimeLabel(value: String): String {
    val date = parseServerDate(value) ?: return ""
    return DateFormat.getTimeInstance(DateFormat.SHORT).format(date)
}
