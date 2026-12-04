package com.example.sandesh.ui.chats

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.data.conversations.ConversationSection
import com.example.sandesh.model.ConversationSummary

internal data class ConversationActionRequest(
    val conversation: ConversationSummary,
    val action: ConversationAction,
    val contactName: String,
)

internal val ConversationAction.label: String
    get() = when (this) {
        ConversationAction.Archive -> "Archive chat"
        ConversationAction.Unarchive -> "Unarchive chat"
        ConversationAction.ClearMessages -> "Clear messages"
        ConversationAction.ClearMedia -> "Clear media"
        ConversationAction.DeleteForMe -> "Delete chat for me"
    }

internal val ConversationAction.successMessage: String
    get() = when (this) {
        ConversationAction.Archive -> "Chat archived."
        ConversationAction.Unarchive -> "Chat unarchived."
        ConversationAction.ClearMessages -> "Messages cleared for you."
        ConversationAction.ClearMedia -> "Media cleared for you."
        ConversationAction.DeleteForMe -> "Chat deleted for you."
    }

@Composable
internal fun ConversationActionsMenu(
    conversation: ConversationSummary,
    contactName: String,
    enabled: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onAction: (ConversationActionRequest) -> Unit,
    onPrivacyAction: (() -> Unit)? = null,
) {
    val section = if (conversation.isArchived) ConversationSection.Archived else ConversationSection.Normal
    Box {
        IconButton(
            enabled = enabled,
            onClick = { onExpandedChange(true) },
            modifier = Modifier.semantics { contentDescription = "Chat actions for $contactName" },
        ) { Text("⋮", style = MaterialTheme.typography.headlineSmall) }
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { onExpandedChange(false) }) {
            if (onPrivacyAction != null) DropdownMenuItem(text = { Text(if (conversation.isLocked) "Remove chat lock" else "Lock chat") },
                onClick = { onExpandedChange(false); onPrivacyAction() })
            ConversationAction.entries.filter { it.allowedIn(section) }.forEach { action ->
                DropdownMenuItem(
                    text = {
                        Text(action.label, color = if (action == ConversationAction.DeleteForMe)
                            MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                    },
                    onClick = {
                        onExpandedChange(false)
                        onAction(ConversationActionRequest(conversation, action, contactName))
                    },
                )
            }
        }
    }
}

@Composable
internal fun ConversationActionDialog(
    request: ConversationActionRequest,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val action = request.action
    val detail = when (action) {
        ConversationAction.Archive -> "Move this chat to Archived Chats. Messages will not be deleted."
        ConversationAction.Unarchive -> "Move this chat back to your main chat list."
        ConversationAction.ClearMessages -> "Clear the existing messages from your view. The other participant's chat is not affected. This cannot be undone."
        ConversationAction.ClearMedia -> "Clear existing media from your view. Other messages remain according to the server's rules. This cannot be undone."
        ConversationAction.DeleteForMe -> "Remove this conversation and its existing history from your chat list. The other participant's chat is not affected. This cannot be undone."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(action.label) },
        text = { Text("${request.contactName}\n\n$detail") },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Confirm") } },
    )
}
