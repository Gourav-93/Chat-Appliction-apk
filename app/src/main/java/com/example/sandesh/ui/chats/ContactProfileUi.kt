// Presents the Chats profile menu and the conversation contact information dialog.
package com.example.sandesh.ui.chats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.contactDisplayName
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun DashboardProfileMenu(
    session: SessionRecord,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onLogout: () -> Unit,
    onBlockedUsers: () -> Unit,
    privacy: PrivacyUiState?,
) {
    var expanded by remember(session) { mutableStateOf(false) }
    val fallbackName = stringResource(R.string.chats_account_fallback)
    val name = session.userName.ifBlank { session.mobileNumber.orEmpty().ifBlank { fallbackName } }
    val menuLabel = stringResource(R.string.chats_account_menu)
    val themeAction = stringResource(if (darkTheme) R.string.chats_use_light_theme else R.string.chats_use_dark_theme)
    val scheme = MaterialTheme.colorScheme
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val menuText = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val settings = privacy?.settings
    val profileButtonSize = 48.dp
    val preferredWidth = 232.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.25f)
    BoxWithConstraints {
        val menuWidth = minOf(maxWidth, preferredWidth)
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(profileButtonSize).semantics { contentDescription = menuLabel },
        ) {
            Surface(
                shape = CircleShape,
                color = if (darkTheme) scheme.surfaceVariant else ChatsMint,
                modifier = Modifier.size(36.dp),
            ) {
                Box(contentAlignment = Alignment.Center) { Text(name.take(1).uppercase(), color = accent) }
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            // Align the menu's trailing edge with the avatar button, including in the tablet list pane.
            offset = DpOffset(x = minOf(profileButtonSize, maxWidth) - menuWidth, y = 0.dp),
            modifier = Modifier.width(menuWidth),
            shape = RoundedCornerShape(12.dp),
            containerColor = if (darkTheme) ChatsCharcoal else Color.White,
            tonalElevation = 0.dp,
            shadowElevation = 4.dp,
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.chats_signed_in_as), color = menuText, style = MaterialTheme.typography.labelSmall)
                Text(name, color = menuText, style = MaterialTheme.typography.titleMedium)
                session.mobileNumber?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = menuText, style = MaterialTheme.typography.bodySmall)
                }
            }
            HorizontalDivider(color = scheme.outlineVariant)
            val itemColors = MenuDefaults.itemColors(textColor = menuText, leadingIconColor = accent)
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chats_theme)) },
                colors = itemColors,
                leadingIcon = {
                    DashboardMenuIcon(
                        glyph = if (darkTheme) DashboardMenuGlyph.Sun else DashboardMenuGlyph.Moon,
                        modifier = Modifier.semantics { contentDescription = themeAction },
                    )
                },
                onClick = {
                    expanded = false
                    onToggleTheme()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chats_blocked_users)) },
                colors = itemColors,
                leadingIcon = { DashboardMenuIcon(DashboardMenuGlyph.Blocked) },
                onClick = {
                    expanded = false
                    onBlockedUsers()
                },
            )
            DropdownMenuItem(
                text = {
                    Text(stringResource(if (settings?.pinConfigured == false) R.string.privacy_set_pin else R.string.privacy_change_pin))
                },
                colors = itemColors,
                leadingIcon = { Box(Modifier.size(20.dp)) { ChatsIcon(ChatsGlyph.Lock) } },
                enabled = settings != null,
                onClick = {
                    expanded = false
                    when (privacy?.settings?.pinConfigured) {
                        true -> privacy.ask(PrivacyOperation.Change)
                        false -> privacy.ask(PrivacyOperation.Setup)
                        null -> Unit
                    }
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.privacy_reset_code)) },
                colors = itemColors,
                leadingIcon = { DashboardMenuIcon(DashboardMenuGlyph.Reset) },
                enabled = settings?.pinConfigured == true && settings.secretCodeConfigured,
                onClick = {
                    expanded = false
                    val current = privacy?.settings
                    if (current?.pinConfigured == true && current.secretCodeConfigured) {
                        privacy.ask(PrivacyOperation.Disable)
                    }
                },
            )
            HorizontalDivider(color = scheme.outlineVariant)
            DropdownMenuItem(
                text = { Text(stringResource(R.string.login_logout_action)) },
                colors = MenuDefaults.itemColors(textColor = scheme.error, leadingIconColor = scheme.error),
                leadingIcon = { DashboardMenuIcon(DashboardMenuGlyph.Logout) },
                onClick = {
                    expanded = false
                    onLogout()
                },
            )
        }
    }
}

private enum class DashboardMenuGlyph { Moon, Sun, Blocked, Reset, Logout }

@Composable
private fun DashboardMenuIcon(glyph: DashboardMenuGlyph, modifier: Modifier = Modifier) {
    val color = LocalContentColor.current
    Canvas(modifier.size(20.dp)) {
        val unit = size.width / 24f
        val stroke = 1.8f * unit
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(color, Offset(x1 * unit, y1 * unit), Offset(x2 * unit, y2 * unit), stroke, StrokeCap.Round)
        }
        when (glyph) {
            DashboardMenuGlyph.Moon -> drawPath(
                Path().apply {
                    moveTo(20f * unit, 15f * unit)
                    cubicTo(13f * unit, 18f * unit, 6f * unit, 11f * unit, 9f * unit, 4f * unit)
                    cubicTo(5f * unit, 5f * unit, 3.5f * unit, 8.6f * unit, 3.5f * unit, 12f * unit)
                    cubicTo(3.5f * unit, 17f * unit, 7.5f * unit, 20.5f * unit, 12f * unit, 20.5f * unit)
                    cubicTo(16f * unit, 20.5f * unit, 19f * unit, 17.5f * unit, 20f * unit, 15f * unit)
                    close()
                },
                color,
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
            DashboardMenuGlyph.Sun -> {
                drawCircle(color, radius = 4.5f * unit, style = Stroke(stroke))
                repeat(8) { ray ->
                    val angle = ray * (Math.PI / 4)
                    val x = cos(angle).toFloat()
                    val y = sin(angle).toFloat()
                    line(12f + 7.5f * x, 12f + 7.5f * y, 12f + 10f * x, 12f + 10f * y)
                }
            }
            DashboardMenuGlyph.Blocked -> {
                drawCircle(color, radius = 8f * unit, style = Stroke(stroke))
                line(6.4f, 6.4f, 17.6f, 17.6f)
            }
            DashboardMenuGlyph.Reset -> {
                drawArc(color, 215f, 295f, false, Offset(4f * unit, 4f * unit), Size(16f * unit, 16f * unit),
                    style = Stroke(stroke, cap = StrokeCap.Round))
                line(4f, 5f, 4f, 10f)
                line(4f, 10f, 9f, 10f)
            }
            DashboardMenuGlyph.Logout -> {
                line(12f, 4f, 5f, 4f)
                line(5f, 4f, 5f, 20f)
                line(5f, 20f, 12f, 20f)
                line(10f, 12f, 21f, 12f)
                line(17f, 8f, 21f, 12f)
                line(17f, 16f, 21f, 12f)
            }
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
