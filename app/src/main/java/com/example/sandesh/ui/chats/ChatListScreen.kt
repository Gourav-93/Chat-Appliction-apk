package com.example.sandesh.ui.chats

import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.data.conversations.ConversationActionResult
import com.example.sandesh.data.conversations.ConversationSection
import com.example.sandesh.data.conversations.ConversationClient
import com.example.sandesh.data.conversations.ConversationResult
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.contactDisplayName
import com.example.sandesh.model.matchesContactQuery
import kotlinx.coroutines.launch

@Composable
internal fun ChatListScreen(
    contentPadding: PaddingValues,
    session: SessionRecord,
    onLogout: () -> Unit,
    onBlockedUsers: () -> Unit,
    onUnauthorized: () -> Unit,
    onNewChat: () -> Unit,
    onConversationSelected: (ConversationSummary) -> Unit,
    refreshKey: Int = 0,
    liveRevision: Long = 0L,
    sensitiveRevision: Long = 0L,
    loadConversations: suspend (SessionRecord, Int, ConversationSection) -> ConversationResult = { session, page, section ->
        ConversationClient.getConversations(session, page, section)
    },
    performAction: suspend (SessionRecord, Int, ConversationAction) -> ConversationActionResult,
    highlightedConversationId: Int? = null,
    sessionNotice: String? = null,
    signalRState: SessionSignalRConnectionState = SessionSignalRConnectionState.Disconnected,
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    contactAlias: (String) -> String? = { null },
    privacy: PrivacyUiState? = null,
    onExitPrivacy: () -> Unit = {},
    onRevealGrant: suspend (com.example.sandesh.data.privacy.PrivacyGrant) -> Boolean = { false },
    onDiscardGrant: (com.example.sandesh.data.privacy.PrivacyGrant) -> Unit = {},
    onPrivacyInteraction: () -> Unit = {},
) {

    val publicPageNumber = rememberSaveable(session.userId) {
        mutableIntStateOf(1)
    }

    var refreshCount by rememberSaveable(session.userId) {
        mutableIntStateOf(0)
    }

    var publicSection by rememberSaveable(session.userId) { mutableStateOf(ConversationSection.Normal) }
    val section = if (privacy?.grant?.valid() == true) ConversationSection.Locked else publicSection
    val lockedPageNumber = remember(session, section) { mutableIntStateOf(1) }
    var pageNumber by (if (section == ConversationSection.Locked) lockedPageNumber else publicPageNumber)
    val listState = rememberLazyListState()
    var query by remember(session, section) { mutableStateOf("") }
    var pendingAction by remember(session, section, sensitiveRevision) { mutableStateOf<ConversationActionRequest?>(null) }
    var actionBusy by remember(session) { mutableStateOf(false) }
    var actionNotice by remember(session) { mutableStateOf<String?>(null) }
    val actionScope = rememberCoroutineScope()

    var result by remember(session, section, sensitiveRevision) {
        mutableStateOf<ConversationResult?>(null)
    }

    var hasMore by remember(session, section, sensitiveRevision) { mutableStateOf(false) }
    var loadingMore by remember(session, section, sensitiveRevision) { mutableStateOf(false) }

    val unauthorized by rememberUpdatedState(
        onUnauthorized
    )

    fun changeSection(next: ConversationSection) {
        if (actionBusy || next == section) return
        pendingAction = null
        result = null
        actionNotice = null
        pageNumber = 1
        publicSection = next
    }
    BackHandler(enabled = section != ConversationSection.Normal || actionBusy) {
        if (!actionBusy) { if (section == ConversationSection.Locked) onExitPrivacy() else changeSection(ConversationSection.Normal) }
    }

    var reveal by remember(session, query) { mutableStateOf<com.example.sandesh.data.privacy.PrivacyGrant?>(null) }
    var consumedReveal by remember(session, query) { mutableStateOf(false) }
    val revealCandidate = section == ConversationSection.Normal && privacy?.settings?.hideLockedChats == true && query.isNotBlank() && query.codePointCount(0, query.length) <= 100
    LaunchedEffect(session, query, revealCandidate) {
        if (revealCandidate) {
            kotlinx.coroutines.delay(350)
            try {
                val response = com.example.sandesh.data.privacy.PrivacyClient.request(session, "POST", "/api/privacy/secret-code/verify", org.json.JSONObject().put("secretCode", query))
                if (response != null) reveal = com.example.sandesh.data.privacy.PrivacyClient.grant(response)
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { /* Ordinary search must still work. */ }
        }
    }
    val candidateGrant = reveal
    DisposableEffect(candidateGrant) {
        onDispose { if (candidateGrant != null && !consumedReveal) onDiscardGrant(candidateGrant) }
    }
    LaunchedEffect(candidateGrant) {
        if (candidateGrant != null) {
            kotlinx.coroutines.delay((candidateGrant.deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            if (reveal === candidateGrant) reveal = null
        }
    }

    // Fetch conversations when screen opens,
    // page changes or refresh is requested.

    LaunchedEffect(
        session,
        pageNumber,
        section,
        actionBusy,
        refreshCount,
        refreshKey,
        liveRevision,
        sensitiveRevision,
        signalRState == SessionSignalRConnectionState.Connected,
    ) {
        // Keep the current page visible during a refresh; the gateway only falls back
        // to disk for transport/server failures, not authentication/access denials.
        if (actionBusy) return@LaunchedEffect
        loadingMore = true
        try {
            val loaded = linkedMapOf<Int, ConversationSummary>()
            var cached = false
            var more = false
            for (page in 1..pageNumber) {
                when (val response = loadConversations(session, page, section)) {
                    ConversationResult.Unauthorized -> {
                        result = null
                        hasMore = false
                        unauthorized()
                        return@LaunchedEffect
                    }
                    is ConversationResult.Failure -> {
                        if (section == ConversationSection.Locked && response.accessDenied) {
                            result = null
                            hasMore = false
                            onExitPrivacy()
                            return@LaunchedEffect
                        }
                        if (section == ConversationSection.Normal && response.allowCached && loaded.isNotEmpty()) {
                            cached = true
                            more = false
                            break
                        }
                        result = if (section == ConversationSection.Normal && response.allowCached) {
                            (result as? ConversationResult.Success)?.copy(fromCache = true) ?: response
                        } else response
                        hasMore = false
                        return@LaunchedEffect
                    }
                    is ConversationResult.Success -> {
                        response.conversations.forEach { loaded[it.conversationId] = it }
                        cached = cached || response.fromCache
                        more = response.conversations.size == ConversationClient.PAGE_SIZE
                        if (!more) break
                    }
                }
            }
            result = ConversationResult.Success(loaded.values.toList(), fromCache = cached)
            hasMore = more
        } finally { loadingMore = false }
    }

    LaunchedEffect(section) { listState.scrollToItem(0) }

    pendingAction?.let { request ->
        ConversationActionDialog(
            request = request,
            onDismiss = { pendingAction = null },
            onConfirm = {
                val current = result as? ConversationResult.Success
                if (!actionBusy && current != null && !current.fromCache &&
                    current.conversations.any { it.conversationId == request.conversation.conversationId } &&
                    request.action.allowedIn(if (request.conversation.isArchived) ConversationSection.Archived else ConversationSection.Normal)) {
                    pendingAction = null
                    actionBusy = true
                    actionNotice = null
                    result = null
                    actionScope.launch {
                        try {
                            when (val outcome = performAction(session, request.conversation.conversationId, request.action)) {
                                ConversationActionResult.Success -> actionNotice = request.action.successMessage
                                ConversationActionResult.Unauthorized -> unauthorized()
                                is ConversationActionResult.Failure -> actionNotice = outcome.message
                            }
                        } finally {
                            result = null
                            pageNumber = 1
                            refreshCount++
                            actionBusy = false
                        }
                    }
                } else pendingAction = null
            },
        )
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 88.dp)
            ) {

                // Dashboard Header

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),

                    verticalAlignment =
                        Alignment.CenterVertically
                ) {

                    Column(
                        modifier = Modifier.weight(1f)
                    ) {

                        Text(
                            text = "Sandesh",
                            style = MaterialTheme
                                .typography.headlineSmall
                        )

                        Text(
                            text = "Welcome, ${
                                session.userName.ifBlank {
                                    session.mobileNumber.orEmpty()
                                }
                            }",

                            style = MaterialTheme
                                .typography.bodyMedium,

                            maxLines = 1,

                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    TextButton(
                        onClick = {
                            refreshCount++
                        },

                        enabled = result != null && !actionBusy
                    ) {

                        Text("Refresh")
                    }

                    if (!actionBusy && section != ConversationSection.Locked) DashboardProfileMenu(session, darkTheme, onToggleTheme, onLogout, onBlockedUsers) { privacy?.showSettings = true }
                }

                // Preserve existing session feedback.

                if (sessionNotice != null) {

                    Text(
                        text = sessionNotice,

                        modifier = Modifier.padding(
                            horizontal = 16.dp,
                            vertical = 8.dp
                        ),

                        style = MaterialTheme
                            .typography.bodySmall,

                        color = MaterialTheme
                            .colorScheme.onSurfaceVariant
                    )
                }

                val connectionStatus = when (signalRState) {
                    SessionSignalRConnectionState.Connecting -> R.string.chat_connection_connecting
                    SessionSignalRConnectionState.Reconnecting -> R.string.chat_connection_reconnecting
                    SessionSignalRConnectionState.Disconnected ->
                        R.string.chat_connection_disconnected.takeIf { sessionNotice == null }
                    SessionSignalRConnectionState.Connected -> null
                }

                if (connectionStatus != null) {
                    Text(
                        text = stringResource(connectionStatus),
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = when (section) { ConversationSection.Archived -> "Archived Chats"; ConversationSection.Locked -> "Locked Chats"; else -> "Chats" },
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (section != ConversationSection.Normal || privacy?.settings?.hasArchivedChats != false) TextButton(
                        enabled = !actionBusy,
                        onClick = { if (section == ConversationSection.Locked) onExitPrivacy() else changeSection(if (section == ConversationSection.Normal)
                            ConversationSection.Archived else ConversationSection.Normal) },
                    ) { Text(if (section == ConversationSection.Normal) "Archived" else "Back to chats") }
                    if (section == ConversationSection.Locked) TextButton(onClick = onExitPrivacy) { Text("Lock now") }
                }
                if (section == ConversationSection.Normal && privacy?.settings?.hasLockedChats == true && privacy.settings?.hideLockedChats == false) {
                    TextButton(enabled = !actionBusy && !privacy.busy, onClick = { privacy.ask(PrivacyOperation.Unlock) }) { Text("Locked Chats") }
                }
                if (section == ConversationSection.Locked) TextButton(onClick = { privacy?.showSettings = true }) { Text("Chat Lock settings") }
                privacy?.notice?.let { Text(it, modifier = Modifier.padding(horizontal = 16.dp)) }
                if (candidateGrant != null && candidateGrant.valid() && revealCandidate) {
                    TextButton(enabled = privacy?.busy != true, onClick = {
                        if (privacy?.busy == true) return@TextButton
                        consumedReveal = true
                        privacy?.busy = true
                        actionScope.launch {
                            try {
                                if (!onRevealGrant(candidateGrant)) { onDiscardGrant(candidateGrant); privacy?.notice = "Unable to open Locked Chats. Try again." }
                                query = ""; reveal = null
                            } finally { privacy?.busy = false }
                        }
                    }) { Text("Locked Chats") }
                }
                if (actionBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("Updating chat…", modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                }
                actionNotice?.let { notice ->
                    Text(notice, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium)
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { onPrivacyInteraction(); query = it.take(200) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    singleLine = true,
                    label = { Text(when (section) { ConversationSection.Archived -> "Search archived chats"; ConversationSection.Locked -> "Search locked chats"; else -> "Search chats by name or mobile" }) },
                    enabled = !actionBusy,
                    trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("Clear") } },
                )

                // Handle API response

                when (val currentResult = result) {

                    null,
                    ConversationResult.Unauthorized -> {

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),

                            contentAlignment = Alignment.Center
                        ) {

                            CircularProgressIndicator()
                        }
                    }

                    is ConversationResult.Failure -> {

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(24.dp),

                            contentAlignment = Alignment.Center
                        ) {

                            Column(
                                horizontalAlignment =
                                    Alignment.CenterHorizontally
                            ) {

                                Text(
                                    text = currentResult.message
                                )

                                Spacer(
                                    modifier = Modifier.height(12.dp)
                                )

                                Button(
                                    onClick = {

                                        result = null

                                        refreshCount++
                                    }
                                ) {

                                    Text("Retry")
                                }
                                if (pageNumber > 1) {
                                    TextButton(onClick = { result = null; pageNumber = 1 }) {
                                        Text("Reload first page")
                                    }
                                }
                            }
                        }
                    }

                    is ConversationResult.Success -> {

                        val conversations =
                            currentResult.conversations
                        val filtered = conversations.filter { it.matchesContactQuery(query, contactAlias(it.otherUserId)) }
                        if (query.isNotBlank()) Text(
                            "Search covers loaded chats in this section.",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        if (currentResult.fromCache) {
                            Text(
                                text = "Offline - showing saved chats. Updates may be out of date.",
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (
                            section == ConversationSection.Normal && highlightedConversationId != null &&
                            conversations.none {
                                it.conversationId == highlightedConversationId
                            }
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.new_chat_created_not_visible,
                                ),
                                modifier = Modifier.padding(
                                    horizontal = 16.dp,
                                    vertical = 8.dp,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (filtered.isEmpty()) {

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(24.dp),

                                contentAlignment = Alignment.Center
                            ) {

                                Text(
                                    text = if (query.isNotBlank()) {
                                        "No matching loaded chats. Load more if available."
                                    } else if (pageNumber == 1) {
                                        when (section) { ConversationSection.Archived -> "No archived chats."; ConversationSection.Locked -> "No locked chats."; else -> "No conversations yet." }
                                    } else {
                                        "No more conversations."
                                    }
                                )
                            }

                        } else {

                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            ) {

                                items(
                                    items = filtered,

                                    key = {
                                        it.conversationId
                                    }

                                ) { conversation ->

                                    ConversationRow(
                                        conversation = conversation,
                                        alias = contactAlias(conversation.otherUserId),
                                        highlighted = conversation.conversationId ==
                                                highlightedConversationId,
                                        onClick = { if (!actionBusy) onConversationSelected(conversation) },
                                        actionsEnabled = !actionBusy && !currentResult.fromCache,
                                        onAction = { pendingAction = it },
                                        onPrivacyAction = if (privacy?.settings?.pinConfigured == true) ({
                                            privacy.ask(if (conversation.isLocked) PrivacyOperation.Remove else PrivacyOperation.Lock, conversation.conversationId)
                                        }) else if (privacy?.settings?.pinConfigured == false) ({ privacy.ask(PrivacyOperation.Setup) }) else null,
                                    )

                                    HorizontalDivider(
                                        modifier = Modifier.padding(
                                            start = 76.dp
                                        )
                                    )
                                }
                            }
                        }

                        if (hasMore || loadingMore) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.Center) {
                                TextButton(enabled = !loadingMore && !actionBusy && hasMore,
                                    onClick = { pageNumber++ }) {
                                    Text(if (loadingMore) "Loading chats…" else "Load more chats")
                                }
                            }
                        }

                    }
                }
            }

            if (section == ConversationSection.Normal && !actionBusy) FloatingActionButton(
                onClick = onNewChat,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .semantics {
                        contentDescription = "New chat"
                        role = Role.Button
                    }
            ) {
                Text("+", style = MaterialTheme.typography.headlineSmall)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    conversation: ConversationSummary,
    highlighted: Boolean,
    alias: String?,
    onClick: () -> Unit,
    actionsEnabled: Boolean,
    onAction: (ConversationActionRequest) -> Unit,
    onPrivacyAction: (() -> Unit)? = null,
) {

    val contactName = contactDisplayName(conversation.otherUserName, conversation.otherUserMobileNumber, alias)
    var menuExpanded by remember(conversation.conversationId, actionsEnabled) { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (highlighted) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                } else {
                    MaterialTheme.colorScheme.surface
                },
            )
            .combinedClickable(
                role = Role.Button,
                onClickLabel = "Open chat with $contactName",
                onClick = onClick,
                onLongClick = if (actionsEnabled) ({ menuExpanded = true }) else null,
            )
            .padding(
                horizontal = 16.dp,
                vertical = 12.dp
            ),

        verticalAlignment = Alignment.CenterVertically
    ) {

        // Contact Avatar

        Surface(
            modifier = Modifier.size(46.dp),

            shape = CircleShape,

            color = MaterialTheme
                .colorScheme.primaryContainer
        ) {

            Box(
                contentAlignment = Alignment.Center
            ) {

                Text(
                    text = contactName
                        .firstOrNull()
                        ?.uppercase()
                        ?: "?",

                    color = MaterialTheme
                        .colorScheme.onPrimaryContainer
                )
            }
        }

        // Name and Last Message

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 14.dp)
        ) {

            Text(
                text = contactName,

                style = MaterialTheme
                    .typography.titleMedium,

                maxLines = 1,

                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = conversation.lastMessage
                    ?.takeIf { it.isNotBlank() }
                    ?: "No messages yet",

                style = MaterialTheme
                    .typography.bodyMedium,

                color = MaterialTheme
                    .colorScheme.onSurfaceVariant,

                maxLines = 1,

                overflow = TextOverflow.Ellipsis
            )
        }

        // Unread Message Counter

        if (conversation.unreadCount > 0) {

            Surface(
                shape = CircleShape,

                color = MaterialTheme
                    .colorScheme.primary
            ) {

                Text(
                    text = if (
                        conversation.unreadCount > 99
                    ) {
                        "99+"
                    } else {
                        conversation.unreadCount.toString()
                    },

                    modifier = Modifier.padding(
                        horizontal = 8.dp,
                        vertical = 4.dp
                    ),

                    color = MaterialTheme
                        .colorScheme.onPrimary,

                    style = MaterialTheme
                        .typography.labelSmall
                )
            }
        }
        ConversationActionsMenu(
            conversation = conversation,
            contactName = contactName,
            enabled = actionsEnabled,
            expanded = menuExpanded,
            onExpandedChange = { menuExpanded = it },
            onAction = onAction,
            onPrivacyAction = onPrivacyAction,
        )
    }
}