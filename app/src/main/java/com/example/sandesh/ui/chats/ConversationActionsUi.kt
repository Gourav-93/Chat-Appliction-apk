// Defines conversation action labels and presents their menus and confirmation dialogs.
package com.example.sandesh.ui.chats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.example.sandesh.R
import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.data.conversations.ConversationSection
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal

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

internal val ConversationAction.successMessage: String?
    get() = when (this) {
        ConversationAction.Archive,
        ConversationAction.Unarchive,
        ConversationAction.ClearMessages,
        ConversationAction.ClearMedia,
        ConversationAction.DeleteForMe -> null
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
    val destructive = when (action) {
        ConversationAction.ClearMessages -> DestructiveConfirmation(
            ChatsGlyph.ClearMessages, R.string.confirm_clear_messages_title,
            R.string.confirm_clear_messages_description, R.string.confirm_clear_messages_action,
        )
        ConversationAction.DeleteForMe -> DestructiveConfirmation(
            ChatsGlyph.Delete, R.string.confirm_delete_chat_title,
            R.string.confirm_delete_chat_description, R.string.blocked_chat_delete,
        )
        ConversationAction.ClearMedia -> DestructiveConfirmation(
            ChatsGlyph.ClearMedia, R.string.confirm_clear_media_title,
            R.string.confirm_clear_media_description, R.string.confirm_clear_media_action,
        )
        ConversationAction.Archive, ConversationAction.Unarchive -> null
    }
    if (destructive != null) {
        DestructiveConversationDialog(request, destructive, onDismiss, onConfirm)
        return
    }

    val scheme = MaterialTheme.colorScheme
    val darkTheme = scheme.surface.luminance() < 0.5f
    val foreground = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val detail = if (action == ConversationAction.Archive) {
        "Move this chat to Archived Chats. Messages will not be deleted."
    } else {
        "Move this chat back to your main chat list."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (darkTheme) scheme.surfaceVariant else Color.White,
        titleContentColor = foreground,
        textContentColor = scheme.onSurfaceVariant,
        title = { Text(action.label) },
        text = { Text("${request.contactName}\n\n$detail") },
        dismissButton = {
            TextButton(onClick = onDismiss, colors = ButtonDefaults.textButtonColors(contentColor = foreground)) {
                Text(stringResource(R.string.chats_archive_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, colors = ButtonDefaults.textButtonColors(contentColor = accent)) {
                Text(stringResource(R.string.chats_archive_confirm))
            }
        },
    )
}

private data class DestructiveConfirmation(
    val glyph: ChatsGlyph,
    val title: Int,
    val description: Int,
    val actionLabel: Int,
)

@Composable
private fun DestructiveConversationDialog(
    request: ConversationActionRequest,
    copy: DestructiveConfirmation,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val darkTheme = scheme.surface.luminance() < 0.5f
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    var submitted by remember(request) { mutableStateOf(false) }
    ConversationConfirmationModal(
        title = stringResource(copy.title),
        glyph = copy.glyph,
        actionLabel = stringResource(copy.actionLabel),
        onDismiss = { if (!submitted) onDismiss() },
        onConfirm = {
            if (!submitted) {
                submitted = true
                onConfirm()
            }
        },
        busy = submitted,
        showCancel = true,
        destructive = true,
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint,
            contentColor = if (darkTheme) scheme.onSurface else ChatsCharcoal,
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ParticipantAvatar(request.contactName, darkTheme, lightContentColor = accent)
                Text(
                    request.contactName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        Text(
            stringResource(copy.description),
            color = scheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        CompositionLocalProvider(LocalContentColor provides scheme.error) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChatsIcon(ChatsGlyph.Warning)
                Text(
                    stringResource(R.string.confirm_conversation_irreversible),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
internal fun ConversationConfirmationModal(
    title: String,
    glyph: ChatsGlyph,
    actionLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    busy: Boolean = false,
    showCancel: Boolean = false,
    destructive: Boolean = false,
    scrollKey: Boolean = false,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val darkTheme = scheme.surface.luminance() < 0.5f
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val foreground = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val surface = if (darkTheme) ChatsCharcoal else Color.White
    val iconContainer = when {
        destructive -> scheme.error.copy(alpha = 0.12f).compositeOver(surface)
        darkTheme -> scheme.surfaceContainerHighest
        else -> ChatsMint
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(decorFitsSystemWindows = false, securePolicy = securePolicy),
    ) {
        Box(Modifier.safeDrawingPadding().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Surface(
                modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = surface,
                contentColor = foreground,
            ) {
                val scroll = key(scrollKey) { rememberScrollState() }
                Column(
                    modifier = Modifier.verticalScroll(scroll).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Surface(
                            modifier = Modifier.size(48.dp),
                            shape = RoundedCornerShape(16.dp),
                            color = iconContainer,
                            contentColor = if (destructive) scheme.error else accent,
                        ) {
                            Box(contentAlignment = Alignment.Center) { ChatsIcon(glyph) }
                        }
                        val closeLabel = stringResource(R.string.privacy_close_dialog)
                        IconButton(
                            onClick = onDismiss,
                            enabled = !busy,
                            modifier = Modifier.size(48.dp).semantics { contentDescription = closeLabel },
                            colors = IconButtonDefaults.iconButtonColors(contentColor = accent),
                        ) { ChatsIcon(ChatsGlyph.Close) }
                    }
                    Text(
                        title,
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    content()
                    Button(
                        onClick = onConfirm,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (destructive) scheme.error else accent,
                            contentColor = if (destructive) scheme.onError else if (darkTheme) ChatsCharcoal else Color.White,
                        ),
                    ) { Text(actionLabel) }
                    if (showCancel) {
                        TextButton(
                            onClick = onDismiss,
                            enabled = !busy,
                            modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = accent),
                        ) { Text(stringResource(R.string.chats_archive_cancel)) }
                    }
                }
            }
        }
    }
}
