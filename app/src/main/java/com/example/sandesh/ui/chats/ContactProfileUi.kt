package com.example.sandesh.ui.chats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.contactDisplayName

@Composable
internal fun DashboardProfileMenu(session: SessionRecord, darkTheme: Boolean,
                                  onToggleTheme: () -> Unit, onLogout: () -> Unit, onBlockedUsers: () -> Unit, onPrivacySettings: () -> Unit = {}) {
    var expanded by remember(session) { mutableStateOf(false) }
    val name = session.userName.ifBlank { session.mobileNumber.orEmpty().ifBlank { "User" } }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.semantics { contentDescription = "Your profile" }) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(36.dp)) {
                Box(contentAlignment = Alignment.Center) { Text(name.take(1).uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer) }
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Signed in as", style = MaterialTheme.typography.labelSmall)
                Text(name, style = MaterialTheme.typography.titleMedium)
                session.mobileNumber?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text(if (darkTheme) "Switch to light theme" else "Switch to dark theme") },
                onClick = { expanded = false; onToggleTheme() })
            DropdownMenuItem(text = { Text("Privacy PIN / Chat Lock settings") }, onClick = { expanded = false; onPrivacySettings() })
            DropdownMenuItem(text = { Text("Blocked users") }, onClick = { expanded = false; onBlockedUsers() })
            DropdownMenuItem(text = { Text("Logout", color = MaterialTheme.colorScheme.error) },
                onClick = { expanded = false; onLogout() })
        }
    }
}

@Composable
internal fun ContactInfoDialog(selection: ChatSelection, alias: String?, onSave: (String) -> Boolean, onDismiss: () -> Unit) {
    var value by remember(selection.conversationId, alias) { mutableStateOf(alias.orEmpty()) }
    var failed by remember(selection.conversationId) { mutableStateOf(false) }
    val displayName = contactDisplayName(selection.participantName, selection.participantMobileNumber, alias)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Contact info") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(72.dp)) {
                    Box(contentAlignment = Alignment.Center) { Text(displayName.take(1).uppercase(), style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                }
                Text(displayName, style = MaterialTheme.typography.titleLarge)
                selection.participantMobileNumber?.takeIf { it.isNotBlank() }?.let { Text(it) }
                HorizontalDivider()
                Text("Original name: ${selection.participantName.ifBlank { "Unavailable" }}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = value, onValueChange = { if (it.length <= 80) { value = it; failed = false } },
                    modifier = Modifier.fillMaxWidth(), label = { Text("Contact name") }, singleLine = true,
                    supportingText = { Text("Saved on this device for your account. Clear to restore original name. ${value.length}/80") },
                    isError = failed)
                if (failed) Text("Unable to save contact name. Try again.", color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = { TextButton(onClick = { if (onSave(value)) onDismiss() else failed = true }) { Text("Save name") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
