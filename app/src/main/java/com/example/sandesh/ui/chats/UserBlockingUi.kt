// Presents blocked-contact settings, confirmation, list, and conversation controls.
package com.example.sandesh.ui.chats

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.users.BlockResult
import com.example.sandesh.data.users.BlockedContact
import com.example.sandesh.data.users.canComposeForBlockStatus
import com.example.sandesh.model.contactDisplayName
import com.example.sandesh.ui.auth.SendOtpViewModel
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class ChatBlockControl {
    var blocked by mutableStateOf<Boolean?>(null)
    var blockedAt by mutableStateOf<String?>(null)
    var accessDenied by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var pending by mutableStateOf<Boolean?>(null)
    var refresh by mutableIntStateOf(0)
    val canCompose: Boolean get() = canComposeForBlockStatus(blocked, busy)
}

@Composable
internal fun rememberChatBlockControl(sendOtp: SendOtpViewModel, session: SessionRecord,
                                      selection: ChatSelection, available: Boolean, foreground: Boolean, connected: Boolean,
                                      authorized: Boolean, sensitiveRevision: Long, revision: Long,
                                      ownsVerification: () -> Boolean): Pair<ChatBlockControl, () -> Boolean> {
    val control = remember(session, selection, authorized, sensitiveRevision) { ChatBlockControl() }
    // Keep the last confirmed block UI, but require a fresh check after access or connection changes.
    val verified = remember(control, available, foreground, connected, revision, control.refresh, control.busy) {
        mutableStateOf(false)
    }
    val latestVerification by rememberUpdatedState(verified)
    LaunchedEffect(verified) {
        if (!authorized || !available || !foreground || control.busy || !ownsVerification()) return@LaunchedEffect
        val refresh = control.refresh
        do {
            val result = sendOtp.getBlockStatus(session, selection.participantId)
            if (verified !== latestVerification || control.busy || control.refresh != refresh || !ownsVerification()) {
                return@LaunchedEffect
            }
            when (result) {
                is BlockResult.Success -> {
                    control.blocked = result.value
                    control.accessDenied = false
                    control.error = null
                    verified.value = true
                }
                is BlockResult.Failure -> {
                    verified.value = false
                    if (control.blocked != true) control.blocked = null
                    if (result.accessDenied) control.accessDenied = true
                    control.error = result.message
                }
                BlockResult.Unauthorized -> {
                    verified.value = false
                    control.accessDenied = true
                    control.blocked = null
                    return@LaunchedEffect
                }
            }
            delay(30_000L)
        } while (connected)
    }

    // Load the block event once when confirmed, after a mutation refresh, or on reconnect.
    LaunchedEffect(control, control.blocked, control.refresh, available, foreground, connected, control.busy) {
        if (control.blocked != true) {
            control.blockedAt = null
            return@LaunchedEffect
        }
        if (!available || !foreground || !connected || control.busy) return@LaunchedEffect
        val result = sendOtp.loadBlockedUsers(session)
        if (control.blocked == true && !control.busy && ownsVerification() && result is BlockResult.Success) {
            control.blockedAt = result.value.firstOrNull {
                it.userId.equals(selection.participantId, ignoreCase = true)
            }?.blockedAt
        }
    }
    return control to { latestVerification.value }
}

@Composable
internal fun BlockConfirmation(name: String, blocked: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onCancel,
        title = { Text(if (blocked) "Block contact?" else "Unblock contact?") },
        text = { Text(if (blocked) "Block $name? You cannot send new messages until you unblock this contact. Existing history stays visible."
        else "Unblock $name? New messages can be sent again. Previously suppressed messages will not be restored.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text(if (blocked) "Block" else "Unblock") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } })
}

@Composable
internal fun BlockedComposer(
    control: ChatBlockControl,
    connected: Boolean,
    darkTheme: Boolean,
    canDelete: Boolean,
    canUnblock: Boolean,
    onDelete: () -> Unit,
    onUnblock: () -> Unit,
) {
    if (!control.busy && control.blocked != true && control.error == null) return
    val scheme = MaterialTheme.colorScheme
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val barColor = if (darkTheme) ChatsCharcoal else Color.White
    Surface(
        color = barColor,
        contentColor = if (darkTheme) scheme.onSurface else ChatsCharcoal,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (control.busy) Text("Updating block settings…")
            if (control.blocked == true) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BlockedChatAction(
                        R.string.blocked_chat_delete, ChatsGlyph.Delete, scheme.error,
                        scheme.error.copy(alpha = 0.12f).compositeOver(barColor), canDelete, onDelete, Modifier.weight(1f),
                    )
                    BlockedChatAction(
                        R.string.blocked_chat_unblock, ChatsGlyph.Blocked, accent,
                        if (darkTheme) scheme.surfaceContainerHighest else ChatsMint,
                        canUnblock, onUnblock, Modifier.weight(1f),
                    )
                }
            }
            if (!control.busy) BlockStatusError(control, connected, darkTheme)
        }
    }
}

@Composable
internal fun BlockStatusError(control: ChatBlockControl, connected: Boolean, darkTheme: Boolean) {
    val error = control.error ?: return
    Text(
        error,
        color = if (control.blocked == true) MaterialTheme.colorScheme.error else LocalContentColor.current,
        style = MaterialTheme.typography.bodySmall,
    )
    TextButton(
        onClick = { control.refresh++ },
        enabled = connected,
        colors = ButtonDefaults.textButtonColors(contentColor = if (darkTheme) ChatsDarkAccent else ChatsTeal),
    ) { Text(stringResource(R.string.blocked_users_retry)) }
}

@Composable
private fun BlockedChatAction(
    label: Int,
    glyph: ChatsGlyph,
    foreground: Color,
    background: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = foreground),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
    ) {
        ChatsIcon(glyph)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(label), textAlign = TextAlign.Center)
    }
}

@Composable
internal fun BlockedChatNotice(darkTheme: Boolean, enabled: Boolean, onUnblock: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Surface(
            onClick = onUnblock,
            enabled = enabled,
            modifier = Modifier.widthIn(max = 360.dp),
            shape = CircleShape,
            color = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint,
            contentColor = if (darkTheme) scheme.onSurfaceVariant else ChatsCharcoal,
        ) {
            Box(
                Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.blocked_chat_notice),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
internal fun BlockedUsersScreen(contentPadding: PaddingValues, session: SessionRecord,
                                sendOtp: SendOtpViewModel, revision: Long, foreground: Boolean, connected: Boolean,
                                contactAlias: (String) -> String?, onBack: () -> Unit) {
    var users by remember(session) { mutableStateOf<List<BlockedContact>?>(null) }
    var query by remember(session) { mutableStateOf("") }
    var error by remember(session) { mutableStateOf<String?>(null) }
    var busy by remember(session) { mutableStateOf(false) }
    var refresh by remember(session) { mutableIntStateOf(0) }
    var pending by remember(session) { mutableStateOf<BlockedContact?>(null) }
    val scope = rememberCoroutineScope()
    BackHandler { if (!busy) onBack() }
    LaunchedEffect(session, revision, foreground, connected, refresh, busy) {
        if (!foreground || busy) return@LaunchedEffect
        when (val result = sendOtp.loadBlockedUsers(session)) {
            is BlockResult.Success -> { users = result.value; error = null }
            is BlockResult.Failure -> { users = null; error = result.message }
            BlockResult.Unauthorized -> { users = null }
        }
    }
    val scheme = MaterialTheme.colorScheme
    val darkTheme = scheme.surface.luminance() < 0.5f
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val term = query.trim()
    val phoneTerm = term.takeIf { text -> text.all { it.isDigit() || it.isWhitespace() || it in "+-()" } }
        ?.filter(Char::isDigit)?.takeIf { it.isNotEmpty() }
    val filtered = users.orEmpty().filter { contact ->
        term.isEmpty() || listOfNotNull(contactAlias(contact.userId), contact.userName, contact.mobileNumber)
            .any { it.contains(term, ignoreCase = true) } ||
            (phoneTerm != null && contact.mobileNumber?.filter(Char::isDigit)?.contains(phoneTerm) == true)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = if (darkTheme) ChatsCharcoal else Color.White,
        contentColor = if (darkTheme) scheme.onSurface else ChatsCharcoal,
    ) {
        Box(
            Modifier.fillMaxSize().padding(contentPadding).consumeWindowInsets(contentPadding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                ChatsSectionHeader(
                    title = stringResource(R.string.chats_blocked_users),
                    accent = accent,
                    backLabel = stringResource(R.string.chat_back),
                    onBack = onBack,
                    backEnabled = !busy,
                    backTint = accent,
                ) {}
                BlockedUsersSearch(query, { query = it }, darkTheme, accent)
                if (busy || (users == null && error == null)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent)
                }

                error?.let { message ->
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Text(message, color = scheme.error)
                        TextButton(
                            onClick = { refresh++ },
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = accent),
                        ) { Text(stringResource(R.string.blocked_users_retry)) }
                    }
                }

                when {
                    users?.isEmpty() == true || (users != null && filtered.isEmpty()) -> {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            BlockedUsersEmpty(searchEmpty = users?.isNotEmpty() == true, darkTheme, accent)
                        }
                    }
                    else -> LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        items(filtered, key = { it.userId }) { contact ->
                            BlockedUserRow(
                                name = contactDisplayName(contact.userName, contact.mobileNumber, contactAlias(contact.userId)),
                                mobileNumber = contact.mobileNumber,
                                darkTheme = darkTheme,
                                accent = accent,
                                enabled = !busy,
                                onUnblock = { pending = contact },
                            )
                            HorizontalDivider(color = scheme.outlineVariant)
                        }
                    }
                }
            }
        }
    }
    pending?.let { contact ->
        BlockConfirmation(contactDisplayName(contact.userName, contact.mobileNumber, contactAlias(contact.userId)), false,
            onCancel = { pending = null }, onConfirm = confirm@{
                if (busy || pending?.userId != contact.userId) return@confirm
                pending = null; busy = true; error = null
                scope.launch {
                    try {
                        when (val result = sendOtp.setUserBlocked(session, contact.userId, false)) {
                            is BlockResult.Success -> users = users.orEmpty().filterNot { it.userId == contact.userId }
                            is BlockResult.Failure -> { error = result.message; users = null }
                            BlockResult.Unauthorized -> users = null
                        }
                    } finally { busy = false; refresh++ }
                }
            })
    }
}

@Composable
private fun BlockedUsersSearch(query: String, onQueryChange: (String) -> Unit, darkTheme: Boolean, accent: Color) {
    val scheme = MaterialTheme.colorScheme
    val container = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint
    val foreground = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val focusManager = LocalFocusManager.current
    val searchLabel = stringResource(R.string.blocked_users_search_label)
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics { contentDescription = searchLabel },
        singleLine = true,
        shape = CircleShape,
        placeholder = { Text(stringResource(R.string.chats_search_hint)) },
        leadingIcon = { ChatsIcon(ChatsGlyph.Search) },
        trailingIcon = {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (query.isNotEmpty()) {
                    val clear = stringResource(R.string.chats_clear_search)
                    IconButton(
                        onClick = { onQueryChange("") },
                        modifier = Modifier.size(48.dp).semantics { contentDescription = clear },
                        colors = IconButtonDefaults.iconButtonColors(contentColor = accent),
                    ) { ChatsIcon(ChatsGlyph.Close) }
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = container,
            unfocusedContainerColor = container,
            focusedTextColor = foreground,
            unfocusedTextColor = foreground,
            focusedLeadingIconColor = accent,
            unfocusedLeadingIconColor = accent,
            focusedPlaceholderColor = scheme.onSurfaceVariant,
            unfocusedPlaceholderColor = scheme.onSurfaceVariant,
            cursorColor = accent,
            selectionColors = TextSelectionColors(accent, accent.copy(alpha = 0.32f)),
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun BlockedUsersEmpty(searchEmpty: Boolean, darkTheme: Boolean, accent: Color) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!searchEmpty) {
            Surface(
                modifier = Modifier.size(64.dp),
                shape = CircleShape,
                color = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint,
                contentColor = accent,
            ) {
                Box(contentAlignment = Alignment.Center) { ChatsIcon(ChatsGlyph.BlockedUser) }
            }
        }
        Text(
            stringResource(if (searchEmpty) R.string.blocked_users_no_matches else R.string.blocked_users_empty_title),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        if (!searchEmpty) {
            Text(
                stringResource(R.string.blocked_users_empty_description),
                color = scheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun BlockedUserRow(
    name: String,
    mobileNumber: String?,
    darkTheme: Boolean,
    accent: Color,
    enabled: Boolean,
    onUnblock: () -> Unit,
) {
    val action: @Composable () -> Unit = {
        OutlinedButton(
            onClick = onUnblock,
            enabled = enabled,
            modifier = Modifier.heightIn(min = 48.dp),
            shape = CircleShape,
            border = BorderStroke(1.dp, if (enabled) accent else accent.copy(alpha = 0.3f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = accent),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) { Text(stringResource(R.string.blocked_chat_unblock)) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (maxWidth < 280.dp || LocalDensity.current.fontScale > 1.4f) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BlockedContactIdentity(name, mobileNumber, darkTheme, accent, Modifier.fillMaxWidth())
                Box(Modifier.align(Alignment.End)) { action() }
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BlockedContactIdentity(name, mobileNumber, darkTheme, accent, Modifier.weight(1f))
                action()
            }
        }
    }
}

@Composable
private fun BlockedContactIdentity(
    name: String, mobileNumber: String?, darkTheme: Boolean, accent: Color, modifier: Modifier,
) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ParticipantAvatar(name, darkTheme, lightContentColor = accent)
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            mobileNumber?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
