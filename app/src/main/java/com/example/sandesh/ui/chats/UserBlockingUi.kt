package com.example.sandesh.ui.chats

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.users.BlockResult
import com.example.sandesh.data.users.BlockedContact
import com.example.sandesh.data.users.canComposeForBlockStatus
import com.example.sandesh.model.contactDisplayName
import com.example.sandesh.ui.auth.SendOtpViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class ChatBlockControl {
    var blocked by mutableStateOf<Boolean?>(null)
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var pending by mutableStateOf<Boolean?>(null)
    var refresh by mutableIntStateOf(0)
    val canCompose: Boolean get() = canComposeForBlockStatus(blocked, busy)
}

@Composable
internal fun rememberChatBlockControl(sendOtp: SendOtpViewModel, session: SessionRecord,
                                      selection: ChatSelection, available: Boolean, foreground: Boolean, connected: Boolean,
                                      revision: Long): ChatBlockControl {
    val control = remember(session, selection, available) { ChatBlockControl() }
    LaunchedEffect(session, selection, available, foreground, connected, revision, control.refresh, control.busy) {
        if (!available || !foreground || control.busy) return@LaunchedEffect
        do {
            when (val result = sendOtp.getBlockStatus(session, selection.participantId)) {
                is BlockResult.Success -> { control.blocked = result.value; control.error = null }
                is BlockResult.Failure -> { control.blocked = null; control.error = result.message }
                BlockResult.Unauthorized -> { control.blocked = null; return@LaunchedEffect }
            }
            delay(30_000L)
        } while (connected)
    }
    return control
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
internal fun BlockedComposer(control: ChatBlockControl, connected: Boolean, onUnblock: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            control.busy -> Text("Updating block settings…")
            control.blocked == true -> {
                Text("You blocked this contact.")
                TextButton(onClick = onUnblock, enabled = connected) { Text("Unblock user") }
            }
            else -> {
                Text(control.error ?: "Checking contact settings…", style = MaterialTheme.typography.bodySmall)
                if (control.error != null) TextButton(onClick = { control.refresh++ }, enabled = connected) { Text("Retry") }
            }
        }
        if (control.blocked == true) control.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BlockedUsersScreen(contentPadding: PaddingValues, session: SessionRecord,
                                sendOtp: SendOtpViewModel, revision: Long, foreground: Boolean, connected: Boolean,
                                contactAlias: (String) -> String?, onBack: () -> Unit) {
    var users by remember(session) { mutableStateOf<List<BlockedContact>?>(null) }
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
    Scaffold(modifier = Modifier.fillMaxSize().padding(contentPadding).navigationBarsPadding(),
        topBar = { TopAppBar(title = { Text("Blocked users") }, navigationIcon = {
            TextButton(onClick = onBack, enabled = !busy) { Text("Back") }
        }, actions = { TextButton(onClick = { refresh++ }, enabled = !busy) { Text("Refresh") } }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            if (busy || (users == null && error == null)) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error); TextButton(onClick = { refresh++ }, enabled = !busy) { Text("Retry") } }
            if (users?.isEmpty() == true) Text("No blocked users.")
            LazyColumn(Modifier.weight(1f)) {
                items(users.orEmpty(), key = { it.userId }) { contact ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(contactDisplayName(contact.userName, contact.mobileNumber, contactAlias(contact.userId)), style = MaterialTheme.typography.titleMedium)
                            contact.mobileNumber?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        }
                        TextButton(onClick = { pending = contact }, enabled = !busy) { Text("Unblock") }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
    pending?.let { contact ->
        BlockConfirmation(contactDisplayName(contact.userName, contact.mobileNumber, contactAlias(contact.userId)), false,
            onCancel = { pending = null }, onConfirm = {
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
