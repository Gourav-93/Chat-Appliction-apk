// Observes presence, typing, and read activity for the current conversation.
package com.example.sandesh.ui.chats

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.ChatActivitySnapshot
import com.example.sandesh.model.UserPresencePayload
import com.example.sandesh.model.needsReadBy
import com.example.sandesh.ui.auth.SendOtpViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext

internal data class ParticipantActivity(
    val presence: UserPresencePayload? = null,
    val typing: Boolean = false,
    val error: String? = null,
    val retry: () -> Unit = {},
)

/** Effects exist only while the selected native chat is on screen. */
@Composable
internal fun observeParticipantActivity(
    sendOtp: SendOtpViewModel, session: SessionRecord, chat: ChatViewModel,
    selection: ChatSelection, snapshot: ChatActivitySnapshot,
    connected: Boolean, foreground: Boolean, typingAllowed: Boolean = true, privacyAuthorized: Boolean = false,
    sensitiveRevision: Long, presenceAuthorized: () -> Boolean,
): ParticipantActivity {
    val enabled = connected && foreground && (!selection.isLocked || privacyAuthorized) && !chat.history.restricted
    val effectScope = rememberCoroutineScope()
    val typingEnabled = enabled && typingAllowed
    val participantRevision = snapshot.presenceRevisionFor(selection.participantId)
    val invalidationRevision = snapshot.presenceInvalidationRevision
    fun ownsPresence(): Boolean {
        val current = sendOtp.chatActivity.value
        return presenceAuthorized() && current.presenceInvalidationRevision == invalidationRevision &&
            current.presenceRevisionFor(selection.participantId) == participantRevision
    }
    // Unrelated presence events leave this participant's verified status and lookup intact.
    var presence by remember(session, selection, participantRevision, invalidationRevision, sensitiveRevision, enabled) {
        mutableStateOf<UserPresencePayload?>(null)
    }
    LaunchedEffect(session, selection, participantRevision, invalidationRevision, sensitiveRevision, enabled) {
        if (enabled) {
            while (ownsPresence()) {
                val result = sendOtp.getParticipantPresence(session, selection.participantId)
                if (!ownsPresence()) break
                presence = result
                delay(30_000L)
            }
        }
    }
    val notice = snapshot.typing[selection.conversationId]?.takeIf {
        it.userId.equals(selection.participantId, true)
    }
    var typing by remember(session, selection, notice, typingEnabled) { mutableStateOf(false) }
    LaunchedEffect(session, selection, notice, typingEnabled) {
        if (typingEnabled && notice?.isTyping == true) {
            val remaining = 5_000L - ((System.nanoTime() - notice.receivedAtNanos) / 1_000_000L)
            if (remaining > 0) {
                typing = true
                delay(remaining.coerceAtMost(5_000L))
                typing = false
            }
        }
    }

    // MarkRead is conversation-level in this backend (not a per-message API).
    // Only use it when a successful history load reveals unread incoming messages.
    val unreadIds = chat.history.messages.filter { it.needsReadBy(session.userId) }.map { it.id }
    val unreadKey = unreadIds.joinToString(",")
    var failedReadKey by remember(session, selection) { mutableStateOf<String?>(null) }
    var readError by remember(session, selection) { mutableStateOf<String?>(null) }
    var readAttempt by remember(session, selection) { mutableStateOf(0) }
    LaunchedEffect(session, selection, enabled, unreadKey, chat.history.loadedPage, readAttempt) {
        if (enabled && chat.history.loadedPage > 0 && unreadIds.isNotEmpty() && failedReadKey != unreadKey) {
            if (chat.selection != selection || chat.history.restricted) return@LaunchedEffect
            if (sendOtp.markConversationRead(session, selection.conversationId)) {
                failedReadKey = null
                readError = null
            } else if (chat.selection == selection && enabled) {
                // Match React: retain the failed key and require the visible
                // activity retry action before attempting MarkRead again.
                failedReadKey = unreadKey
                readError = "Read receipts could not be updated."
            }
        }
    }

    // Existing drafts do not broadcast typing until edited. Throttle true and expire on idle.
    LaunchedEffect(session, selection, typingEnabled) {
        if (!typingEnabled) return@LaunchedEffect
        var announced = false
        var lastSent = 0L
        try {
            snapshotFlow { chat.composer.text }.drop(1).collectLatest { text ->
                if (chat.selection != selection || chat.history.restricted) return@collectLatest
                if (text.isBlank()) {
                    if (announced) sendOtp.sendTyping(session, selection.conversationId, false)
                    announced = false
                    lastSent = 0L
                } else {
                    val now = System.nanoTime()
                    if (!announced || now - lastSent >= 1_500_000_000L) {
                        announced = true
                        lastSent = now
                        sendOtp.sendTyping(session, selection.conversationId, true)
                    }
                    delay(2_500L)
                    sendOtp.sendTyping(session, selection.conversationId, false)
                    announced = false
                    lastSent = 0L
                }
            }
        } finally {
            if (announced) withContext(NonCancellable) {
                sendOtp.sendTyping(session, selection.conversationId, false)
            }
        }
    }
    val activityError = readError ?: snapshot.receiptError
    return ParticipantActivity(
        presence = presence.takeIf { enabled && ownsPresence() },
        typing = typing,
        error = activityError,
        retry = {
            if (enabled) {
                failedReadKey = null
                readError = null
                readAttempt++
                if (snapshot.receiptError != null) {
                    effectScope.launch { sendOtp.retryDeliveryReceipts(session) }
                }
            }
        },
    )
}
