// Displays the Chats dashboard, local search, and session-scoped conversation pagination.
package com.example.sandesh.ui.chats

import android.os.Build
import android.os.SystemClock
import android.text.format.DateFormat as AndroidDateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.data.conversations.ConversationActionResult
import com.example.sandesh.data.conversations.ConversationClient
import com.example.sandesh.data.conversations.ConversationResult
import com.example.sandesh.data.conversations.ConversationSection
import com.example.sandesh.data.privacy.PrivacyClient
import com.example.sandesh.data.privacy.PrivacyGrant
import com.example.sandesh.data.privacy.PrivacyMemory
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.contactDisplayName
import com.example.sandesh.model.matchesContactQuery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Duration.Companion.milliseconds

private val ChatsTeal = Color(0xFF087F75)
private val ChatsMint = Color(0xFFDDF2EC)
private val ChatsCharcoal = Color(0xFF102027)
private val ChatsDarkAccent = Color(0xFF82DECF)

// The existing gateway uses this message for a response that lost session or revision ownership.
private const val ChatsAccessChanged = "Chat access changed. Please refresh."
private const val ChatsRateLimited = "Too many requests. Please try again later."
private val ChatsLiveRefreshWindow = 350.milliseconds
private const val ChatsDuplicatePageSkips = 2

private enum class ChatsLoad { Refresh, Append }

private data class ChatsRefreshStamp(val dashboardKey: Int, val liveRevision: Long, val connected: Boolean)

private data class ChatsPage(
    val conversations: List<ConversationSummary>,
    val hasNext: Boolean,
    val fromCache: Boolean,
)

private data class ChatsLoadError(val message: String, val retry: ChatsLoad)

private fun ConversationAction.allowedFor(conversation: ConversationSummary): Boolean {
    // V1 chooses Archive or Unarchive by the archive flag even for an authorized locked row.
    val actionSection = if (conversation.isArchived) ConversationSection.Archived else ConversationSection.Normal
    return allowedIn(actionSection)
}

@Composable
internal fun ChatListScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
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
    onRevealGrant: suspend (PrivacyGrant) -> Boolean = { false },
    onDiscardGrant: (PrivacyGrant) -> Unit = {},
    onPrivacyInteraction: () -> Unit = {},
) {

    var publicSection by rememberSaveable(session.userId) { mutableStateOf(ConversationSection.Normal) }
    val connected = signalRState == SessionSignalRConnectionState.Connected
    val latestConnected by rememberUpdatedState(connected)
    val grant = privacy?.grant
    val lockedAccess = connected && grant?.valid() == true && PrivacyMemory.get(session)?.token == grant.token
    val section = if (lockedAccess) ConversationSection.Locked else publicSection
    // Keep a stable owner on same-token renewal, but never save a token or a protected list.
    val owner = remember(session, section, grant?.token, sensitiveRevision) { Any() }
    val latestOwner by rememberUpdatedState(owner)
    var actionBusy by remember(session) { mutableStateOf(false) }
    var mutationRevision by remember(session) { mutableIntStateOf(0) }
    var actionNotice by remember(session) { mutableStateOf<String?>(null) }
    val actionScope = rememberCoroutineScope()

    fun loadingBlocked(): Boolean = actionBusy || (privacy?.busy == true &&
        (privacy.prompt?.operation == PrivacyOperation.Lock || privacy.prompt?.operation == PrivacyOperation.Remove))

    val pausedForMutation = loadingBlocked()
    val interactionBusy = actionBusy || privacy?.busy == true

    fun ownsSection(): Boolean {
        if (latestOwner !== owner) return false
        val currentGrant = privacy?.grant
        return if (section == ConversationSection.Locked) {
            latestConnected && currentGrant?.valid() == true && currentGrant.token == grant?.token &&
                PrivacyMemory.get(session)?.token == currentGrant.token
        } else {
            grant == null && currentGrant == null && publicSection == section
        }
    }

    LaunchedEffect(session, grant, connected) {
        if (grant != null) {
            if (connected && PrivacyMemory.get(session)?.token == grant.token) {
                delay((grant.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            }
            if (privacy?.grant === grant) onExitPrivacy()
        }
    }

    var pages by remember(owner, pausedForMutation) { mutableStateOf(emptyList<ChatsPage>()) }
    var staleSnapshot by remember(owner, pausedForMutation) { mutableStateOf(value = false) }
    var appendPaused by remember(owner, pausedForMutation) { mutableStateOf(value = false) }
    var failure by remember(owner, pausedForMutation) { mutableStateOf<ChatsLoadError?>(null) }
    var searchOpen by remember(owner) { mutableStateOf(value = false) }
    var query by remember(owner) { mutableStateOf("") }
    var queryRevision by remember(owner) { mutableIntStateOf(0) }
    var pendingAction by remember(owner) { mutableStateOf<ConversationActionRequest?>(null) }
    var actionMenuId by remember(owner) { mutableStateOf<Int?>(null) }
    var rowPrivacyPrompt by remember(owner) { mutableStateOf<PrivacyPrompt?>(null) }
    DisposableEffect(owner) {
        onDispose {
            if (privacy != null && rowPrivacyPrompt != null && privacy.prompt === rowPrivacyPrompt && !privacy.busy) {
                privacy.prompt = null
            }
        }
    }

    // Public scroll/depth can be restored. Locked scroll, rows, and search are memory-only.
    val loadedDepth = if (section == ConversationSection.Locked) {
        remember(owner) { mutableIntStateOf(1) }
    } else key(section, sensitiveRevision) { rememberSaveable(session.userId) { mutableIntStateOf(1) } }
    val listState = if (section == ConversationSection.Locked) {
        remember(owner) { LazyListState() }
    } else key(section, sensitiveRevision) { rememberLazyListState() }
    val searchState = remember(owner) { LazyListState() }
    val statusState = remember(owner) { LazyListState() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val latestLoader by rememberUpdatedState(loadConversations)
    val unauthorized by rememberUpdatedState(onUnauthorized)
    val requestLock = remember { Mutex() }

    val workerMutationRevision = mutationRevision
    val actions = remember(owner, pausedForMutation, workerMutationRevision) {
        Channel<ChatsLoad>(Channel.CONFLATED)
    }
    val refreshes = remember(actions) { Channel<Unit>(Channel.CONFLATED) }
    val stamp = ChatsRefreshStamp(refreshKey, liveRevision, connected)
    val latestStamp = rememberUpdatedState(stamp)
    val initialStamp = remember(actions) { stamp }
    val mixedSourceMessage by rememberUpdatedState(stringResource(R.string.chats_mixed_page_source))
    var activeLoad by remember(actions) { mutableStateOf<ChatsLoad?>(ChatsLoad.Refresh) }
    var loadQueued by remember(actions) { mutableStateOf(value = false) }

    fun requestLoad(action: ChatsLoad) {
        if (!ownsSection() || actionBusy || privacy?.busy == true) return
        if (loadQueued || (activeLoad == ChatsLoad.Append) || (activeLoad != null && action == ChatsLoad.Refresh)) return
        loadQueued = true
        if (actions.trySend(action).isFailure) loadQueued = false
    }

    LaunchedEffect(refreshes) {
        val refreshScope = this
        var observed = initialStamp
        var pendingLiveRefresh: Job? = null
        snapshotFlow { latestStamp.value }.collect { current ->
            if (current != observed) {
                val immediate = current.dashboardKey != observed.dashboardKey || current.connected != observed.connected
                observed = current
                if (immediate) {
                    pendingLiveRefresh?.cancel()
                    refreshes.trySend(Unit)
                } else if (pendingLiveRefresh?.isActive != true) {
                    // A fixed window coalesces bursts without postponing refreshes indefinitely.
                    pendingLiveRefresh = refreshScope.launch {
                        delay(ChatsLiveRefreshWindow)
                        refreshes.trySend(Unit)
                    }
                }
            }
        }
    }

    LaunchedEffect(actions) {
        fun clearSnapshot() {
            pages = emptyList()
            loadedDepth.intValue = 1
            staleSnapshot = false
            appendPaused = false
        }

        fun canLoad(): Boolean {
            if (latestOwner !== owner || mutationRevision != workerMutationRevision || loadingBlocked()) return false
            if (ownsSection()) return true

            // Invalid access can be noticed by a request before the deadline/disconnect effect runs.
            // Retire only this grant so the public worker can start when the owner changes.
            if (section == ConversationSection.Locked && grant != null && privacy?.grant?.token == grant.token) {
                clearSnapshot()
                onExitPrivacy()
            }
            return false
        }

        suspend fun load(action: ChatsLoad): Boolean {
            val refreshing = action == ChatsLoad.Refresh
            val firstPage = if (refreshing) 1 else pages.size + 1
            val lastPage = if (refreshing) maxOf(loadedDepth.intValue, pages.size)
            else firstPage + ChatsDuplicatePageSkips
            val updated = if (refreshing) mutableListOf() else pages.toMutableList()
            val seen = updated.asSequence().flatMap { (rows) -> rows.asSequence() }
                .mapTo(mutableSetOf()) { (id) -> id }
            failure = null
            if (!refreshing) appendPaused = false

            // Mutations and protection changes fence even a request already waiting on the lock.
            for (page in firstPage..lastPage) {
                val response = requestLock.withLock {
                    if (!canLoad()) return false
                    latestLoader(session, page, section)
                }
                currentCoroutineContext().ensureActive()
                if (!canLoad()) return false

                when (response) {
                    ConversationResult.Unauthorized -> {
                        clearSnapshot()
                        unauthorized()
                        return false
                    }

                    is ConversationResult.Failure -> {
                        if (response.accessDenied || (response.message == ChatsAccessChanged)) {
                            clearSnapshot()
                            if (section == ConversationSection.Locked && response.accessDenied) {
                                onExitPrivacy()
                                return false
                            }
                            failure = ChatsLoadError(response.message, ChatsLoad.Refresh)
                        } else if (section == ConversationSection.Locked && response.allowCached) {
                            clearSnapshot()
                            failure = ChatsLoadError(response.message, ChatsLoad.Refresh)
                        } else {
                            if (!refreshing) {
                                // Remember duplicate-only pages already checked so Retry starts
                                // at the offset that failed instead of fetching them again.
                                pages = updated.toList()
                                loadedDepth.intValue = maxOf(loadedDepth.intValue, pages.size)
                            } else {
                                val recoverable = section == ConversationSection.Normal &&
                                    (response.allowCached || response.message == ChatsRateLimited)
                                if (pages.isEmpty() || !recoverable) {
                                    pages = updated.toList()
                                    staleSnapshot = false
                                }
                            }
                            if (response.allowCached && pages.isNotEmpty()) staleSnapshot = true
                            failure = ChatsLoadError(response.message, action)
                        }
                        return true
                    }

                    is ConversationResult.Success -> {
                        if (response.fromCache && section != ConversationSection.Normal) {
                            clearSnapshot()
                            failure = ChatsLoadError("Connect to load these chats.", ChatsLoad.Refresh)
                            return true
                        }
                        val firstSource = updated.firstOrNull()?.fromCache
                        if ((firstSource != null) && (firstSource != response.fromCache)) {
                            // Offsets from an old disk snapshot do not line up with a live prefix.
                            // Retry rebuilds from page one and includes the requested next page.
                            if (!refreshing || pages.isEmpty()) pages = updated.toList()
                            loadedDepth.intValue = maxOf(loadedDepth.intValue, page)
                            staleSnapshot = staleSnapshot || response.fromCache
                            failure = ChatsLoadError(mixedSourceMessage, ChatsLoad.Refresh)
                            return true
                        }

                        val rows = response.conversations.filter {
                            section.accepts(it.isLocked, it.isArchived) && seen.add(it.conversationId)
                        }
                        val hasNext = response.conversations.size == ConversationClient.PAGE_SIZE
                        updated.add(ChatsPage(rows, hasNext, response.fromCache))
                        if (!hasNext || (!refreshing && rows.isNotEmpty())) break

                        if (!refreshing && (page == lastPage)) {
                            // A full duplicate page can precede unseen chats after an order change.
                            // Bound automatic probing and let Retry continue from the next offset.
                            appendPaused = true
                        }
                    }
                }
            }

            staleSnapshot = false
            if (refreshing) {
                // A live refresh alone doesn't rearm a stalled append unless it made progress
                // or found the end. Otherwise Retry owns the next attempt.
                if (updated.lastOrNull()?.hasNext != true || seen.size > pages.sumOf { (rows) -> rows.size }) {
                    appendPaused = false
                }
            }
            pages = updated.toList()
            loadedDepth.intValue = pages.size.coerceAtLeast(1)
            return true
        }

        try {
            if (pausedForMutation || !canLoad()) return@LaunchedEffect
            var handledStamp = latestStamp.value
            if (!load(ChatsLoad.Refresh)) return@LaunchedEffect
            activeLoad = null

            while (true) {
                // Give queued scrolling or Retry priority over a pending live refresh.
                val requested = select<ChatsLoad?> {
                    actions.onReceive { it }
                    refreshes.onReceive { null }
                }
                if (requested != null) loadQueued = false
                val currentStamp = latestStamp.value
                if ((requested == null) && (currentStamp == handledStamp)) continue

                val action = requested ?: ChatsLoad.Refresh
                if (!canLoad()) return@LaunchedEffect
                if ((action == ChatsLoad.Append) &&
                    (pages.lastOrNull()?.hasNext != true || failure?.retry == ChatsLoad.Refresh ||
                        (searchOpen && query.isBlank()))
                ) continue

                activeLoad = action
                if (action == ChatsLoad.Refresh) handledStamp = currentStamp
                if (!load(action)) return@LaunchedEffect
                activeLoad = null
            }
        } finally {
            activeLoad = null
            loadQueued = false
        }
    }

    val browsingState = if (searchOpen) searchState else listState
    LaunchedEffect(actions, browsingState) {
        snapshotFlow {
            val visible = browsingState.layoutInfo
            val lastVisible = visible.visibleItemsInfo.lastOrNull()?.index ?: -1
            // A short filtered list should wait for Search more rather than scan pages on its own.
            val approachedEnd = !searchOpen || (query.isNotBlank() &&
                browsingState.isScrollInProgress && browsingState.canScrollBackward)
            if (!appendPaused && !loadQueued && activeLoad != ChatsLoad.Append && failure == null &&
                pages.lastOrNull()?.hasNext == true && approachedEnd &&
                lastVisible >= 0 && lastVisible >= visible.totalItemsCount - 5
            ) pages.size else null
        }.filterNotNull().collect { loadedPages ->
            if (loadedPages == pages.size && !appendPaused && failure == null) requestLoad(ChatsLoad.Append)
        }
    }

    fun updateQuery(text: String) {
        if (!ownsSection() || actionBusy || privacy?.busy == true) return
        val next = text.take(200)
        if (query == next) return
        onPrivacyInteraction()
        query = next
        queryRevision++
    }

    fun closeSearch() {
        updateQuery("")
        focusManager.clearFocus()
        keyboard?.hide()
        searchOpen = false
    }

    fun returnToChats() {
        if (section == ConversationSection.Locked) onExitPrivacy()
        else publicSection = ConversationSection.Normal
        actionNotice = null
    }

    BackHandler(enabled = searchOpen || section != ConversationSection.Normal || interactionBusy) {
        if (!interactionBusy) {
            if (searchOpen) closeSearch()
            else returnToChats()
        }
    }
    LaunchedEffect(searchOpen, query) {
        if (searchOpen) searchState.scrollToItem(0)
    }

    // Keep Secret Code candidates scoped to an exact search edit, even when text is retyped.
    val edit = queryRevision
    val hiddenSearch = section == ConversationSection.Normal && connected && searchOpen &&
        privacy?.settings?.hideLockedChats == true
    var reveal by remember(owner, edit, hiddenSearch) { mutableStateOf<PrivacyGrant?>(null) }
    var claimed by remember(owner, edit, hiddenSearch) { mutableStateOf<PrivacyGrant?>(null) }
    val discardGrant = remember(session) { onDiscardGrant }
    val secretRequestLock = remember(session) { Mutex() }
    val revealOwner = remember(session, sensitiveRevision) { Any() }
    val latestRevealOwner by rememberUpdatedState(revealOwner)

    fun canVerifySecret(): Boolean = hiddenSearch && ownsSection() && latestConnected &&
        searchOpen && queryRevision == edit && query.isNotBlank() &&
        query.codePointCount(0, query.length) <= 100 && privacy?.settings?.hideLockedChats == true &&
        !actionBusy && !privacy.busy

    LaunchedEffect(owner, edit, hiddenSearch) {
        if (!canVerifySecret()) return@LaunchedEffect
        val code = query
        var issued: PrivacyGrant? = null
        var published = false
        try {
            delay(350)
            secretRequestLock.withLock {
                if (!canVerifySecret()) return@withLock
                // Finish reading an in-flight response so cancellation cannot orphan its grant.
                withContext(NonCancellable) {
                    val response = PrivacyClient.request(session, "POST", "/api/privacy/secret-code/verify",
                        JSONObject().put("secretCode", code))
                    issued = response?.let { PrivacyClient.grant(it) }
                }
            }
            currentCoroutineContext().ensureActive()
            val candidate = issued
            if (candidate != null && candidate.valid() && canVerifySecret()) {
                reveal = candidate
                published = true
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Secret Code lookup must not interrupt ordinary search.
        } finally {
            if (!published) issued?.let(discardGrant)
        }
    }
    val candidate = reveal
    DisposableEffect(candidate) {
        onDispose { if (candidate != null && claimed !== candidate) discardGrant(candidate) }
    }
    LaunchedEffect(candidate) {
        if (candidate != null) {
            delay((candidate.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
            if (reveal === candidate) reveal = null
        }
    }

    fun revealLockedChats(candidate: PrivacyGrant) {
        val state = privacy ?: return
        if (!canVerifySecret() || reveal !== candidate || claimed != null || !candidate.valid()) return
        onPrivacyInteraction()
        claimed = candidate
        state.busy = true
        actionScope.launch {
            var accepted = false
            try {
                if (onRevealGrant(candidate)) {
                    // Successful activation moves to Locked and changes the list owner.
                    // The reveal still belongs to the same login, privacy revision, and search edit.
                    val activeGrant = state.grant
                    accepted = latestRevealOwner === revealOwner && publicSection == ConversationSection.Normal &&
                        searchOpen && queryRevision == edit && latestConnected && activeGrant != null &&
                        activeGrant.token == candidate.token && activeGrant.valid() &&
                        PrivacyMemory.get(session)?.token == candidate.token
                }
                if (accepted) {
                    query = ""
                    searchOpen = false
                    focusManager.clearFocus()
                    keyboard?.hide()
                } else if (latestOwner === owner) {
                    state.notice = "Unable to open Locked Chats. Try again."
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (latestOwner === owner) state.notice = "Unable to open Locked Chats. Try again."
            } finally {
                if (!accepted) {
                    if (state.grant?.token == candidate.token) onExitPrivacy()
                    else discardGrant(candidate)
                }
                if (reveal === candidate) reveal = null
                state.busy = false
            }
        }
    }

    val conversations = remember(pages) { pages.flatMap { it.conversations } }
    val fromCache = staleSnapshot || pages.any { it.fromCache }
    LaunchedEffect(fromCache, interactionBusy) {
        if (fromCache || interactionBusy) {
            actionMenuId = null
            pendingAction = null
        }
    }

    fun actionableConversation(id: Int): ConversationSummary? {
        if (!ownsSection() || actionBusy || privacy?.busy == true ||
            staleSnapshot || pages.any { it.fromCache }
        ) return null
        return pages.asSequence().flatMap { it.conversations.asSequence() }
            .firstOrNull { it.conversationId == id && section.accepts(it.isLocked, it.isArchived) }
    }

    pendingAction?.let { request ->
        ConversationActionDialog(
            request = request,
            onDismiss = { pendingAction = null },
            onConfirm = {
                pendingAction = null
                val current = actionableConversation(request.conversation.conversationId)
                if (current != null && request.action.allowedFor(current)) {
                    onPrivacyInteraction()
                    // Fence a pre-action refresh even if the busy transition fits in one frame.
                    mutationRevision++
                    actionBusy = true
                    actionNotice = null
                    pages = emptyList()
                    loadedDepth.intValue = 1
                    actionScope.launch {
                        try {
                            val result = requestLock.withLock {
                                if (!ownsSection()) return@launch
                                performAction(session, current.conversationId, request.action)
                            }
                            currentCoroutineContext().ensureActive()
                            when (result) {
                                ConversationActionResult.Success -> actionNotice = request.action.successMessage
                                ConversationActionResult.Unauthorized -> unauthorized()
                                is ConversationActionResult.Failure -> actionNotice = result.message
                            }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            actionNotice = "Unable to update chat. Try again."
                        } finally {
                            actionBusy = false
                        }
                    }
                }
            },
        )
    }

    val searching = searchOpen && query.isNotBlank()
    val filtered = when {
        !ownsSection() -> emptyList()
        !searchOpen -> conversations
        searching -> conversations.filter { it.matchesContactQuery(query, contactAlias(it.otherUserId)) }
        else -> emptyList()
    }
    val dayWindow = rememberChatsDayWindow()
    val hasMore = pages.lastOrNull()?.hasNext == true
    val visibleFailure = failure ?: if (appendPaused && hasMore) {
        ChatsLoadError(stringResource(R.string.chats_paging_no_progress), ChatsLoad.Append)
    } else null
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val connectionStatus = when (signalRState) {
        SessionSignalRConnectionState.Connecting -> R.string.chat_connection_connecting
        SessionSignalRConnectionState.Reconnecting -> R.string.chat_connection_reconnecting
        SessionSignalRConnectionState.Disconnected ->
            R.string.chat_connection_disconnected.takeIf { sessionNotice == null }
        SessionSignalRConnectionState.Connected -> null
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = if (darkTheme) MaterialTheme.colorScheme.surface else Color.White,
        contentColor = if (darkTheme) MaterialTheme.colorScheme.onSurface else ChatsCharcoal,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            if (!darkTheme && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                // Android 7 uses light navigation buttons even in the light app theme.
                Spacer(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .height(contentPadding.calculateBottomPadding()).background(ChatsCharcoal),
                )
            }

            Column(
                Modifier.padding(contentPadding).consumeWindowInsets(contentPadding).imePadding()
                    .widthIn(max = 640.dp).fillMaxSize(),
            ) {
                if (searchOpen) {
                    ChatsSearchHeader(query, ::updateQuery, ::closeSearch, darkTheme, enabled = !interactionBusy)
                } else {
                    ChatsHeader(
                        session, darkTheme, accent, onToggleTheme, onLogout, onBlockedUsers,
                        onPrivacySettings = { privacy?.showSettings = true },
                        showMenu = section != ConversationSection.Locked && !interactionBusy,
                    )
                }

                LazyColumn(
                    state = if (searchOpen || pages.isNotEmpty()) browsingState else statusState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
                ) {
                    if (!searchOpen) {
                        item("heading") {
                            Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp)) {
                                Text(
                                    when (section) {
                                        ConversationSection.Normal -> stringResource(R.string.chats_title)
                                        ConversationSection.Archived -> "Archived Chats"
                                        ConversationSection.Locked -> "Locked Chats"
                                    },
                                    modifier = Modifier.semantics { heading() },
                                    color = accent,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Spacer(Modifier.height(6.dp))
                                Spacer(Modifier.width(44.dp).height(3.dp).background(accent, CircleShape))
                            }
                        }
                        item("search_bar") {
                            ChatsSearchBar(darkTheme, enabled = !interactionBusy) {
                                if (ownsSection() && !interactionBusy) {
                                    onPrivacyInteraction()
                                    searchOpen = true
                                }
                            }
                        }
                        val settings = privacy?.settings
                        if (section != ConversationSection.Normal || settings?.hasArchivedChats != false ||
                            (settings?.hasLockedChats == true && !settings.hideLockedChats)
                        ) {
                            item("sections") {
                                Column(Modifier.padding(horizontal = 16.dp)) {
                                    if (section == ConversationSection.Normal) {
                                        if (settings?.hasArchivedChats != false) {
                                            TextButton(enabled = !interactionBusy, onClick = {
                                                if (ownsSection()) {
                                                    actionNotice = null
                                                    publicSection = ConversationSection.Archived
                                                }
                                            }) { Text("Archived") }
                                        }
                                        if (settings?.hasLockedChats == true && !settings.hideLockedChats) {
                                            TextButton(enabled = !interactionBusy, onClick = {
                                                if (ownsSection()) privacy?.ask(PrivacyOperation.Unlock)
                                            }) { Text("Locked Chats") }
                                        }
                                    } else {
                                        TextButton(enabled = !interactionBusy, onClick = ::returnToChats) {
                                            Text("Back to chats")
                                        }
                                        if (section == ConversationSection.Locked) {
                                            TextButton(onClick = onExitPrivacy) { Text("Lock now") }
                                            TextButton(enabled = !interactionBusy,
                                                onClick = { if (ownsSection()) privacy?.showSettings = true }) {
                                                Text("Chat Lock settings")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    privacy?.notice?.let { item("privacy_notice") { ChatsNotice(it) } }
                    actionNotice?.let { item("action_notice") { ChatsNotice(it) } }
                    if (actionBusy) {
                        item("action_busy") { ChatsLoading("Updating chat…") }
                    }
                    if (candidate != null && candidate.valid() && canVerifySecret()) {
                        item("secret_reveal") {
                            TextButton(
                                onClick = { revealLockedChats(candidate) },
                                modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp),
                            ) { Text("Locked Chats") }
                        }
                    }

                    sessionNotice?.let { item("session") { ChatsNotice(it) } }
                    connectionStatus?.let { item("connection") { ChatsNotice(stringResource(it)) } }
                    if (fromCache) {
                        item("offline") {
                            ChatsNotice(if (section == ConversationSection.Normal) stringResource(R.string.chats_offline)
                                else "Offline · Showing previously loaded chats.")
                        }
                    }
                    if (searching) {
                        item("search_scope") { ChatsNotice(stringResource(R.string.chats_search_scope)) }
                    }
                    if (!searchOpen && section == ConversationSection.Normal && pages.isNotEmpty() &&
                        highlightedConversationId != null &&
                        conversations.none { it.conversationId == highlightedConversationId }
                    ) {
                        item("highlight") { ChatsNotice(stringResource(R.string.chats_created_not_visible)) }
                    }

                    if (pages.isEmpty() && activeLoad != null) {
                        item("initial_loading") { ChatsLoading(stringResource(R.string.chats_loading)) }
                    } else if ((!searchOpen || searching) && pages.isNotEmpty() && filtered.isEmpty() && failure == null) {
                        item("empty") {
                            ChatsNotice(when {
                                searching -> stringResource(R.string.chats_no_matches)
                                section == ConversationSection.Archived -> "No archived chats."
                                section == ConversationSection.Locked -> "No locked chats."
                                else -> stringResource(R.string.chats_empty)
                            })
                        }
                    }

                    items(filtered, key = { it.conversationId }) { conversation ->
                        val contactName = contactDisplayName(conversation.otherUserName,
                            conversation.otherUserMobileNumber, contactAlias(conversation.otherUserId))
                        val actionsEnabled = !interactionBusy && !fromCache
                        Box {
                            ConversationRow(
                                conversation = conversation,
                                name = contactName,
                                highlighted = section == ConversationSection.Normal &&
                                    conversation.conversationId == highlightedConversationId,
                                darkTheme = darkTheme,
                                dayWindow = dayWindow,
                                enabled = !interactionBusy,
                                onLongClick = if (actionsEnabled) ({
                                    if (actionableConversation(conversation.conversationId) != null) {
                                        onPrivacyInteraction()
                                        actionMenuId = conversation.conversationId
                                    }
                                }) else null,
                            ) {
                                if (ownsSection() && !actionBusy && privacy?.busy != true) {
                                    pages.asSequence().flatMap { it.conversations.asSequence() }
                                        .firstOrNull {
                                            it.conversationId == conversation.conversationId &&
                                                section.accepts(it.isLocked, it.isArchived)
                                        }?.let {
                                            onPrivacyInteraction()
                                            onConversationSelected(it)
                                        }
                                }
                            }

                            // The row is the menu anchor. Its trailing area remains available for time and unread count.
                            DropdownMenu(
                                expanded = actionMenuId == conversation.conversationId && actionsEnabled,
                                onDismissRequest = { actionMenuId = null },
                            ) {
                                val settings = privacy?.settings
                                if (settings != null) {
                                    DropdownMenuItem(
                                        text = { Text(if (conversation.isLocked) "Remove chat lock" else "Lock chat") },
                                        onClick = {
                                            actionMenuId = null
                                            val current = actionableConversation(conversation.conversationId)
                                            if (current != null) {
                                                onPrivacyInteraction()
                                                val pinConfigured = privacy.settings?.pinConfigured
                                                if (pinConfigured == true) {
                                                    privacy.ask(if (current.isLocked) PrivacyOperation.Remove
                                                        else PrivacyOperation.Lock, current.conversationId)
                                                    rowPrivacyPrompt = privacy.prompt
                                                } else if (pinConfigured == false) privacy.ask(PrivacyOperation.Setup)
                                            }
                                        },
                                    )
                                }
                                ConversationAction.entries.filter { it.allowedFor(conversation) }.forEach { action ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(action.label, color = if (action == ConversationAction.DeleteForMe)
                                                MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                        },
                                        onClick = {
                                            actionMenuId = null
                                            val current = actionableConversation(conversation.conversationId)
                                            if (current != null && action.allowedFor(current)) {
                                                onPrivacyInteraction()
                                                pendingAction = ConversationActionRequest(current, action, contactName)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    val error = visibleFailure?.takeUnless { searchOpen && !searching && it.retry == ChatsLoad.Append }
                    if (error != null) {
                        item("retry") {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text(
                                    error.message,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                                TextButton(
                                    enabled = activeLoad == null && !interactionBusy,
                                    onClick = { requestLoad(error.retry) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    colors = ButtonDefaults.textButtonColors(contentColor = accent),
                                ) {
                                    Text(stringResource(R.string.chat_retry))
                                }
                            }
                        }
                    } else if (activeLoad == ChatsLoad.Append && (!searchOpen || searching)) {
                        item("loading_more") { ChatsLoading(stringResource(R.string.chats_loading_more)) }
                    } else if (searching && hasMore && activeLoad == null) {
                        // A narrowed search can have no rows to scroll, so allow explicit continuation.
                        item("search_more") {
                            TextButton(
                                onClick = { requestLoad(ChatsLoad.Append) },
                                enabled = !interactionBusy,
                                modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp),
                                colors = ButtonDefaults.textButtonColors(contentColor = accent),
                            ) {
                                Text(stringResource(R.string.chats_search_more))
                            }
                        }
                    }
                }

                if (!searchOpen && section == ConversationSection.Normal && !interactionBusy) {
                    val newChatLabel = stringResource(R.string.new_chat_title)
                    FloatingActionButton(
                        onClick = { if (ownsSection() && !actionBusy && privacy?.busy != true) onNewChat() },
                        modifier = Modifier.align(Alignment.End).padding(end = 16.dp, top = 4.dp, bottom = 16.dp)
                            .semantics { contentDescription = newChatLabel },
                        shape = CircleShape,
                        containerColor = ChatsTeal,
                        contentColor = Color.White,
                    ) {
                        ChatsIcon(ChatsGlyph.Compose)
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatsHeader(
    session: SessionRecord,
    darkTheme: Boolean,
    accent: Color,
    onToggleTheme: () -> Unit,
    onLogout: () -> Unit,
    onBlockedUsers: () -> Unit,
    onPrivacySettings: () -> Unit,
    showMenu: Boolean,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(ChatsTeal),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_sandesh_launcher_foreground),
                contentDescription = null,
                modifier = Modifier.matchParentSize().graphicsLayer { scaleX = 1.5f; scaleY = 1.5f },
            )
        }
        Text(
            stringResource(R.string.app_name),
            modifier = Modifier.weight(1f).padding(start = 10.dp),
            color = accent,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showMenu) {
            DashboardProfileMenu(session, darkTheme, onToggleTheme, onLogout, onBlockedUsers, onPrivacySettings)
        }
    }
}

@Composable
private fun ChatsSearchBar(darkTheme: Boolean, enabled: Boolean, onSearch: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth().clip(CircleShape)
            .clickable(
                role = Role.Button,
                enabled = enabled,
                onClickLabel = stringResource(R.string.chats_search_action),
                onClick = onSearch,
            ),
        shape = CircleShape,
        color = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint,
        contentColor = scheme.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChatsIcon(ChatsGlyph.Search)
            Text(stringResource(R.string.chats_search_hint), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun ChatsSearchHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    darkTheme: Boolean,
    enabled: Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    val container = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint
    val textColor = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) {
        requester.requestFocus()
        keyboard?.show()
    }

    Row(
        Modifier.fillMaxWidth().padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatsIconButton(ChatsGlyph.Back, stringResource(R.string.chats_close_search), enabled, onClose)
        val hint = stringResource(R.string.chats_search_hint)
        val searchLabel = stringResource(R.string.chats_search_action)
        TextField(
            value = query,
            onValueChange = onQueryChange,
            enabled = enabled,
            modifier = Modifier.weight(1f).focusRequester(requester)
                .semantics { contentDescription = searchLabel },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = if (query.isNotEmpty()) {
                { ChatsIconButton(ChatsGlyph.Close, stringResource(R.string.chats_clear_search), enabled) { onQueryChange("") } }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    focusManager.clearFocus()
                    keyboard?.hide()
                },
            ),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = container,
                unfocusedContainerColor = container,
                focusedTextColor = textColor,
                unfocusedTextColor = textColor,
                focusedPlaceholderColor = scheme.onSurfaceVariant,
                unfocusedPlaceholderColor = scheme.onSurfaceVariant,
                cursorColor = if (darkTheme) scheme.primary else ChatsTeal,
                focusedTrailingIconColor = scheme.onSurfaceVariant,
                unfocusedTrailingIconColor = scheme.onSurfaceVariant,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun ChatsNotice(message: String) {
    Text(
        message,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ChatsLoading(message: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(message, style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    conversation: ConversationSummary,
    name: String,
    highlighted: Boolean,
    darkTheme: Boolean,
    dayWindow: ChatsDayWindow,
    enabled: Boolean,
    onLongClick: (() -> Unit)?,
    onClick: () -> Unit,
) {
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val avatarColor = if (darkTheme) Color(0xFF21433F) else ChatsMint
    val avatarSize = with(LocalDensity.current) { maxOf(44.dp, 28.sp.toDp()) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (highlighted) avatarColor.copy(alpha = 0.55f) else Color.Transparent)
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = stringResource(R.string.chats_open_conversation, name),
                onLongClickLabel = "Chat actions",
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(avatarSize).background(avatarColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name.firstOrNull()?.uppercase() ?: "?",
                color = accent,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 3.dp).clearAndSetSemantics { },
            )
        }
        val timestamp = chatsTimestamp(conversation.lastMessageAt, dayWindow)
        Column(
            Modifier.weight(1f).padding(start = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    name,
                    modifier = Modifier.weight(1f).alignByBaseline(),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (timestamp != null) {
                    Text(
                        timestamp,
                        modifier = Modifier.widthIn(max = 112.dp).alignByBaseline(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    conversation.lastMessage?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_empty),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                val count = conversation.unreadCount
                if (count > 0) {
                    val description = if (count > 99) stringResource(R.string.chats_unread_over_limit)
                    else pluralStringResource(R.plurals.chats_unread_messages, count, count)
                    Surface(shape = CircleShape, color = ChatsTeal, contentColor = Color.White) {
                        Text(
                            if (count > 99) "99+" else count.toString(),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                .clearAndSetSemantics { contentDescription = description },
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }
    }
}

private data class ChatsDayWindow(val yesterday: Long, val today: Long, val tomorrow: Long)

private fun chatsDayWindow(timeZone: TimeZone): ChatsDayWindow {
    val today = Calendar.getInstance(timeZone)
    fun startOfDay(offset: Int): Long = (today.clone() as Calendar).apply {
        add(Calendar.DATE, offset)
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    return ChatsDayWindow(startOfDay(-1), startOfDay(0), startOfDay(1))
}

@Composable
private fun rememberChatsDayWindow(): ChatsDayWindow {
    val timeZone = TimeZone.getDefault()
    val initialWindow = remember(timeZone) { chatsDayWindow(timeZone) }
    val window by produceState(initialWindow, timeZone) {
        // A single screen-level timer keeps relative date labels current at local midnight.
        while (true) {
            val now = chatsDayWindow(timeZone)
            value = now
            delay((now.tomorrow - System.currentTimeMillis()).coerceAtLeast(1L).milliseconds)
        }
    }
    return window
}

private val ChatsTimestampPattern =
    Regex("""^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$""")

private fun parseChatsTimestamp(raw: String): Date? {
    val match = ChatsTimestampPattern.matchEntire(raw.trim()) ?: return null
    val base = match.groupValues[1]
    val fraction = match.groupValues[2].take(3).padEnd(3, '0')
    // Match the chat detail parser and interpret server dates without an offset as UTC.
    val zone = match.groupValues[3].ifBlank { "Z" }.let { offset ->
        if (offset.length == 5) offset.substring(0, 3) + ":" + offset.substring(3) else offset
    }
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).apply {
            isLenient = false
        }.parse("$base.$fraction$zone")
    }.getOrNull()
}

@Composable
private fun chatsTimestamp(raw: String?, window: ChatsDayWindow): String? {
    val date = remember(raw) { raw?.let(::parseChatsTimestamp) } ?: return null
    return when (date.time) {
        in window.today until window.tomorrow ->
            AndroidDateFormat.getTimeFormat(LocalContext.current).format(date)
        in window.yesterday until window.today -> stringResource(R.string.chats_yesterday)
        else -> DateFormat.getDateInstance(DateFormat.SHORT, LocalConfiguration.current.locales[0]).format(date)
    }
}

private enum class ChatsGlyph { Search, Back, Close, Compose }

@Composable
private fun ChatsIconButton(glyph: ChatsGlyph, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
    ) {
        ChatsIcon(glyph)
    }
}

@Composable
private fun ChatsIcon(glyph: ChatsGlyph) {
    val color = LocalContentColor.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.size(24.dp)) {
        val unit = size.width / 24f
        val stroke = 1.8f * unit
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(color, Offset(x1 * unit, y1 * unit), Offset(x2 * unit, y2 * unit), stroke, StrokeCap.Round)
        }
        when (glyph) {
            ChatsGlyph.Search -> {
                drawCircle(color, 5.5f * unit, Offset(10.5f * unit, 10.5f * unit), style = Stroke(stroke))
                line(14.5f, 14.5f, 19f, 19f)
            }
            ChatsGlyph.Back -> {
                val tip = if (rtl) 18f else 6f
                line(6f, 12f, 18f, 12f)
                line(tip, 12f, 12f, 6f)
                line(tip, 12f, 12f, 18f)
            }
            ChatsGlyph.Close -> {
                line(7f, 7f, 17f, 17f)
                line(17f, 7f, 7f, 17f)
            }
            ChatsGlyph.Compose -> {
                drawRoundRect(
                    color,
                    topLeft = Offset(4f * unit, 5f * unit),
                    size = Size(14f * unit, 15f * unit),
                    cornerRadius = CornerRadius(2f * unit),
                    style = Stroke(stroke),
                )
                drawLine(ChatsTeal, Offset(10f * unit, 15f * unit), Offset(20f * unit, 5f * unit), stroke * 3, StrokeCap.Round)
                line(9f, 16f, 10f, 12.5f)
                line(10f, 12.5f, 18.5f, 4f)
                line(18.5f, 4f, 21f, 6.5f)
                line(21f, 6.5f, 12.5f, 15f)
                line(12.5f, 15f, 9f, 16f)
            }
        }
    }
}
