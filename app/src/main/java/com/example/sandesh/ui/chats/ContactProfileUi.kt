// Defines the Chats dashboard overflow and the conversation contact information dialog.
package com.example.sandesh.ui.chats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.contactDisplayName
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
    onPrivacySettings: () -> Unit = {},
) {
    var expanded by remember(session) { mutableStateOf(value = false) }
    val fallbackName = stringResource(R.string.chats_account_fallback)
    val name = session.userName.ifBlank { session.mobileNumber.orEmpty().ifBlank { fallbackName } }
    val menuLabel = stringResource(R.string.chats_account_menu)
    val themeAction = stringResource(if (darkTheme) R.string.chats_use_light_theme else R.string.chats_use_dark_theme)
    val scheme = MaterialTheme.colorScheme
    val menuColor = if (darkTheme) scheme.surfaceVariant else Color.White
    val menuText = if (darkTheme) scheme.onSurface else Color(0xFF102027)
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(48.dp).semantics { contentDescription = menuLabel },
        ) {
            Surface(shape = CircleShape, color = if (darkTheme) scheme.surfaceVariant else ChatsMint, modifier = Modifier.size(36.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text(name.take(1).uppercase(), color = if (darkTheme) ChatsDarkAccent else ChatsTeal)
                }
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = menuColor,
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
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chats_theme), color = menuText) },
                leadingIcon = {
                    DashboardMenuIcon(
                        glyph = if (darkTheme) DashboardMenuGlyph.Sun else DashboardMenuGlyph.Moon,
                        color = menuText,
                        modifier = Modifier.semantics { contentDescription = themeAction },
                    )
                },
                onClick = {
                    expanded = false
                    onToggleTheme()
                },
            )
            DropdownMenuItem(
                text = { Text("Privacy PIN / Chat Lock settings", color = menuText) },
                onClick = {
                    expanded = false
                    onPrivacySettings()
                },
            )
            DropdownMenuItem(
                text = { Text("Blocked users", color = menuText) },
                onClick = {
                    expanded = false
                    onBlockedUsers()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.login_logout_action), color = scheme.error) },
                leadingIcon = { DashboardMenuIcon(DashboardMenuGlyph.Logout, scheme.error) },
                onClick = {
                    expanded = false
                    onLogout()
                },
            )
        }
    }
}

private enum class DashboardMenuGlyph { Moon, Sun, Logout }

@Composable
private fun DashboardMenuIcon(glyph: DashboardMenuGlyph, color: Color, modifier: Modifier = Modifier) {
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
