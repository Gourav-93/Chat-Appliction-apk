// Displays chat lists, folder navigation, search, and responsive conversation and profile menus.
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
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
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal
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
import kotlin.math.roundToInt
import org.json.JSONObject
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Duration.Companion.milliseconds

// The existing gateway uses this message for a response that lost session or revision ownership.
private const val ChatsAccessChanged = "Chat access changed. Please refresh."
private const val ChatsRateLimited = "Too many requests. Please try again later."
private val ChatsLiveRefreshWindow = 350.milliseconds
private const val ChatsDuplicatePageSkips = 2

internal enum class ChatsLoad { Refresh, Append }

internal data class ChatsRefreshStamp(val dashboardKey: Int, val liveRevision: Long, val connected: Boolean)

internal data class ChatsPage(
    val conversations: List<ConversationSummary>,
    val hasNext: Boolean,
    val allRowsAccepted: Boolean,
)

internal data class ChatsLoadError(val message: String, val retry: ChatsLoad, val temporary: Boolean = false)

private fun List<List<ConversationSummary>>.asSavedPages() =
    map { rows -> ChatsPage(rows, rows.size == ConversationClient.PAGE_SIZE, true) }

internal class ChatsSnapshot(
    initialPages: List<List<ConversationSummary>>? = null,
    initialCacheRevision: Long? = null,
) {
    val pages = mutableStateOf(initialPages.orEmpty().asSavedPages())
    var savedReadComplete = initialCacheRevision != null
    val stale = mutableStateOf(false)
    val appendPaused = mutableStateOf(false)
    val failure = mutableStateOf<ChatsLoadError?>(null)
    var appliedRefresh: ChatsRefreshStamp? = null
    var cachedRevision by mutableStateOf(initialCacheRevision.takeIf { initialPages != null })
    var invalidation by mutableIntStateOf(0)
        private set

    fun clear() {
        pages.value = emptyList()
        stale.value = false
        appendPaused.value = false
        failure.value = null
        appliedRefresh = null
        cachedRevision = null
    }

    fun invalidate() {
        invalidation++
        clear()
    }
}

internal class ChatsSearchState {
    val open = mutableStateOf(false)
    val query = mutableStateOf("")
    val listState = LazyListState()
}

internal class ChatsPublicSectionState(
    val loadedDepth: MutableIntState,
    val listState: LazyListState,
    val snapshot: ChatsSnapshot,
    val search: ChatsSearchState?,
) {
    fun invalidate() {
        snapshot.invalidate()
        loadedDepth.intValue = 1
    }
}

internal class ChatsArchiveAvailability {
    private var sectionsHaveChats by mutableStateOf<Boolean?>(null)
    private var firstPage by mutableStateOf<Pair<Long, Boolean>?>(null)

    fun applySections(hasChats: Boolean) {
        sectionsHaveChats = hasChats
        if (!hasChats && (firstPage?.second == true)) firstPage = null
    }

    fun applyFirstPage(revision: Long, hasChats: Boolean) {
        firstPage = revision to hasChats
    }

    // The settings flag can count chats excluded from the live Archived list.
    // Keep a confirmed empty page through ordinary revisions and delayed settings responses.
    fun hasChats(revision: Long): Boolean =
        firstPage?.takeIf { (pageRevision, hasChats) -> !hasChats || (pageRevision == revision) }
            ?.second ?: (sectionsHaveChats == true)
}

internal class ChatsDashboardState(
    val publicSection: MutableState<ConversationSection>,
    private val normal: ChatsPublicSectionState,
    private val archived: ChatsPublicSectionState,
    val archiveAvailability: ChatsArchiveAvailability,
) {
    fun stateFor(section: ConversationSection): ChatsPublicSectionState =
        if (section == ConversationSection.Archived) archived else normal

    fun invalidate() {
        normal.invalidate()
        archived.invalidate()
    }
}

private fun PrivacyUiState?.isChangingChatLock(): Boolean = this?.busy == true &&
    (prompt?.operation == PrivacyOperation.Lock || prompt?.operation == PrivacyOperation.Remove)

@Composable
internal fun rememberChatsDashboardState(
    session: SessionRecord,
    sensitiveRevision: Long,
    privacy: PrivacyUiState,
    initialNormalPages: List<List<ConversationSummary>>? = null,
    initialCacheRevision: Long? = null,
): ChatsDashboardState {
    val publicSection = rememberSaveable(session.userId) { mutableStateOf(ConversationSection.Normal) }
    val publicAccess = privacy.grant == null
    val lockChanging = privacy.isChangingChatLock()
    // A Normal search might contain a Secret Code when settings are unknown or a code is configured.
    val retainNormalSearch = privacy.settings?.let { !it.hideLockedChats && !it.secretCodeConfigured } == true
    // Keep both public lists across section navigation, and recreate them at privacy boundaries.
    val normal = rememberChatsSectionState(
        session, ConversationSection.Normal, sensitiveRevision, publicAccess, lockChanging, retainNormalSearch,
    ) { ChatsSnapshot(initialNormalPages, initialCacheRevision) }
    val archived = rememberChatsSectionState(
        session, ConversationSection.Archived, sensitiveRevision, publicAccess, lockChanging, retainSearch = true,
    )
    val archiveAvailability = remember(session, sensitiveRevision) { ChatsArchiveAvailability() }
    return remember(publicSection, normal, archived, archiveAvailability) {
        ChatsDashboardState(publicSection, normal, archived, archiveAvailability)
    }
}

@Composable
private fun rememberChatsSectionState(
    session: SessionRecord,
    section: ConversationSection,
    sensitiveRevision: Long,
    publicAccess: Boolean,
    lockChanging: Boolean,
    retainSearch: Boolean,
    createSnapshot: () -> ChatsSnapshot = { ChatsSnapshot() },
): ChatsPublicSectionState {
    val snapshot = remember(session, section, sensitiveRevision, publicAccess, lockChanging) {
        if (publicAccess && !lockChanging) createSnapshot() else ChatsSnapshot()
    }
    // Save only public scroll and depth. Rows and search remain in memory under the current session.
    val loadedDepth = key(session.userId, section, sensitiveRevision, publicAccess) {
        rememberSaveable { mutableIntStateOf(1) }
    }
    val listState = key(session.userId, section, sensitiveRevision, publicAccess) { rememberLazyListState() }
    val keepSearch = publicAccess && retainSearch
    val search = remember(session, section, sensitiveRevision, keepSearch) {
        if (keepSearch) ChatsSearchState() else null
    }
    return remember(loadedDepth, listState, snapshot, search) {
        ChatsPublicSectionState(loadedDepth, listState, snapshot, search)
    }
}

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
    dashboardState: ChatsDashboardState,
    isSessionCurrent: () -> Boolean,
    chatMutationInProgress: Boolean,
    onLogout: () -> Unit,
    onBlockedUsers: () -> Unit,
    onUnauthorized: () -> Unit,
    onNewChat: () -> Unit,
    onConversationSelected: (ConversationSummary) -> Unit,
    refreshKey: Int = 0,
    liveRevision: Long = 0L,
    sensitiveRevision: Long = 0L,
    loadConversations: suspend (SessionRecord, Int, ConversationSection) -> ConversationResult =
        ConversationClient::getConversations,
    readSavedConversations: suspend (SessionRecord, Long, Long) -> List<List<ConversationSummary>>? = { _, _, _ -> null },
    savedConversationsRevision: () -> Long = { 0L },
    saveConversations: suspend (SessionRecord, Long, Long, List<List<ConversationSummary>>) -> Unit = { _, _, _, _ -> },
    performAction: suspend (SessionRecord, Int, ConversationAction) -> ConversationActionResult,
    highlightedConversationId: Int? = null,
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

    var publicSection by dashboardState.publicSection
    val connected = signalRState == SessionSignalRConnectionState.Connected
    val latestConnected by rememberUpdatedState(connected)
    val latestSessionCheck by rememberUpdatedState(isSessionCurrent)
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

    val latestChatMutation by rememberUpdatedState(chatMutationInProgress)

    fun loadingBlocked(): Boolean = actionBusy || latestChatMutation || privacy.isChangingChatLock()

    val pausedForMutation = loadingBlocked()
    val interactionBusy = actionBusy || chatMutationInProgress || privacy?.busy == true

    fun ownsSection(): Boolean {
        if (latestOwner !== owner || !latestSessionCheck()) return false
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

    val archivedSection = section == ConversationSection.Archived
    val lockedSection = section == ConversationSection.Locked
    val sectionState = dashboardState.stateFor(section)
    val snapshot = if (grant == null) sectionState.snapshot
    else remember(owner, pausedForMutation) { ChatsSnapshot() }
    var pages by snapshot.pages
    var staleSnapshot by snapshot.stale
    var appendPaused by snapshot.appendPaused
    var failure by snapshot.failure
    val search = (if (grant == null) sectionState.search else null) ?: remember(owner) { ChatsSearchState() }
    var searchOpen by search.open
    var query by search.query
    val latestSearch by rememberUpdatedState(search)
    var focusSearchOnOpen by remember(owner, search) { mutableStateOf(false) }
    var queryRevision by remember(owner) { mutableIntStateOf(0) }
    var pendingAction by remember(owner) { mutableStateOf<ConversationActionRequest?>(null) }
    var actionMenuId by remember(owner) { mutableStateOf<Int?>(null) }
    var selectedArchivedId by remember(owner) { mutableStateOf<Int?>(null) }
    var rowPrivacyPrompt by remember(owner) { mutableStateOf<PrivacyPrompt?>(null) }
    DisposableEffect(owner) {
        onDispose {
            if (privacy != null && rowPrivacyPrompt != null && privacy.prompt === rowPrivacyPrompt && !privacy.busy) {
                privacy.prompt = null
            }
        }
    }

    // Protected scroll and depth belong only to this visible grant-owned list.
    val loadedDepth = if (grant == null) sectionState.loadedDepth else remember(owner) { mutableIntStateOf(1) }
    val listState = if (grant == null) sectionState.listState else remember(owner) { LazyListState() }
    val searchState = search.listState
    val statusState = remember(owner) { LazyListState() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val latestLoader by rememberUpdatedState(loadConversations)
    val latestSavedReader by rememberUpdatedState(readSavedConversations)
    val latestSavedRevision by rememberUpdatedState(savedConversationsRevision)
    val latestCacheWriter by rememberUpdatedState(saveConversations)
    val unauthorized by rememberUpdatedState(onUnauthorized)
    val requestLock = remember { Mutex() }

    val workerMutationRevision = mutationRevision
    val snapshotInvalidation = snapshot.invalidation
    val actions = remember(owner, snapshot, snapshotInvalidation, pausedForMutation, workerMutationRevision) {
        Channel<ChatsLoad>(Channel.CONFLATED)
    }
    val refreshes = remember(actions) { Channel<Unit>(Channel.CONFLATED) }
    val stamp = ChatsRefreshStamp(refreshKey, liveRevision, connected)
    val latestStamp = rememberUpdatedState(stamp)
    val initialStamp = remember(actions) { stamp }

    fun hasAppliedRefresh(stamp: ChatsRefreshStamp): Boolean {
        val applied = snapshot.appliedRefresh ?: return false
        if (pages.isEmpty() || staleSnapshot) return false
        if (applied == stamp) return true
        // SignalR publishes its connection revision before Connected. A live snapshot that
        // already covers that revision does not need another fetch for the state change alone.
        return !applied.connected && stamp.connected &&
            applied.dashboardKey == stamp.dashboardKey && applied.liveRevision == stamp.liveRevision &&
            failure == null && !appendPaused
    }

    var activeLoad by remember(actions) {
        mutableStateOf<ChatsLoad?>(ChatsLoad.Refresh.takeUnless { hasAppliedRefresh(stamp) })
    }
    var loadQueued by remember(actions) { mutableStateOf(value = false) }
    var checkingSavedRows by remember(actions) {
        mutableStateOf(section == ConversationSection.Normal && pages.isEmpty() && !snapshot.savedReadComplete)
    }

    fun ownsSavedRows() = snapshot.cachedRevision?.let { it == latestSavedRevision() } ?: true

    fun discardRevokedSavedRows() {
        if (!ownsSavedRows()) {
            pages = emptyList()
            snapshot.cachedRevision = null
            snapshot.appliedRefresh = null
        }
    }

    LaunchedEffect(snapshot, latestSavedRevision()) { discardRevokedSavedRows() }

    fun clearSnapshot() {
        snapshot.clear()
        loadedDepth.intValue = 1
    }

    fun requestLoad(action: ChatsLoad) {
        if (!ownsSection() || loadingBlocked() || privacy?.busy == true) return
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
        fun canLoad(): Boolean {
            if (latestOwner !== owner || snapshot.invalidation != snapshotInvalidation ||
                mutationRevision != workerMutationRevision || loadingBlocked()
            ) return false
            if (ownsSection()) return true

            // Invalid access can be noticed by a request before the deadline/disconnect effect runs.
            // Retire only this grant so the public worker can start when the owner changes.
            if (section == ConversationSection.Locked && grant != null && privacy?.grant?.token == grant.token) {
                clearSnapshot()
                onExitPrivacy()
            }
            return false
        }

        suspend fun load(action: ChatsLoad, requestStamp: ChatsRefreshStamp): Boolean {
            val refreshing = action == ChatsLoad.Refresh
            val normal = section == ConversationSection.Normal
            val cacheRevision = latestSavedRevision()
            fun matchesRequest(stamp: ChatsRefreshStamp?) =
                stamp?.dashboardKey == requestStamp.dashboardKey && stamp.liveRevision == requestStamp.liveRevision
            // Let the queued refresh rebuild an older live prefix. Retry can still append to the same revision.
            if (normal && !refreshing && !matchesRequest(snapshot.appliedRefresh)) return true
            val firstPage = if (refreshing) 1 else pages.size + 1
            val lastPage = if (refreshing) maxOf(loadedDepth.intValue, pages.size)
            else firstPage + ChatsDuplicatePageSkips
            val updated = if (refreshing) mutableListOf() else pages.toMutableList()

            val seen = updated.asSequence().flatMap { (rows) -> rows.asSequence() }
                .mapTo(mutableSetOf()) { (id) -> id }
            var pauseAppend = false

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
                                val recoverable = normal &&
                                    (response.allowCached || response.message == ChatsRateLimited)
                                if (!recoverable) {
                                    pages = if (normal) emptyList() else updated.toList()
                                    staleSnapshot = false
                                    snapshot.cachedRevision = null
                                    snapshot.appliedRefresh = null
                                }
                            }
                            if (response.allowCached && pages.isNotEmpty()) staleSnapshot = true
                            failure = ChatsLoadError(response.message, action, temporary = response.allowCached)
                        }
                        return true
                    }

                    is ConversationResult.Success -> {
                        if (normal && cacheRevision != latestSavedRevision()) {
                            clearSnapshot()
                            failure = ChatsLoadError(ChatsAccessChanged, ChatsLoad.Refresh)
                            return true
                        }
                        if (normal && !matchesRequest(latestStamp.value)) return true
                        if (response.fromCache) {
                            clearSnapshot()
                            failure = ChatsLoadError("Connect to load these chats.", ChatsLoad.Refresh)
                            return true
                        }

                        val rows = response.conversations.filter {
                            section.accepts(it.isLocked, it.isArchived) && seen.add(it.conversationId)
                        }
                        if (archivedSection && page == 1 &&
                            requestStamp.liveRevision == latestStamp.value.liveRevision
                        ) {
                            // A live first page can confirm or disprove the settings flag.
                            dashboardState.archiveAvailability.applyFirstPage(requestStamp.liveRevision, rows.isNotEmpty())
                        }
                        val hasNext = response.conversations.size == ConversationClient.PAGE_SIZE
                        updated.add(ChatsPage(rows, hasNext, rows.size == response.conversations.size))
                        if (!hasNext || (!refreshing && rows.isNotEmpty())) break

                        if (!refreshing && (page == lastPage)) {
                            // A full duplicate page can precede unseen chats after an order change.
                            // Bound automatic probing and let Retry continue from the next offset.
                            pauseAppend = true
                        }
                    }
                }
            }

            currentCoroutineContext().ensureActive()
            if (!canLoad()) return false
            failure = null
            staleSnapshot = false
            if (refreshing) {
                // A live refresh alone doesn't rearm a stalled append unless it made progress
                // or found the end. Otherwise Retry owns the next attempt.
                if (updated.lastOrNull()?.hasNext != true || seen.size > pages.sumOf { (rows) -> rows.size }) {
                    appendPaused = false
                }
            } else appendPaused = pauseAppend
            pages = updated.toList()
            snapshot.cachedRevision = null
            loadedDepth.intValue = pages.size.coerceAtLeast(1)
            // Record the revision only after the complete live snapshot has passed the ownership checks.
            if (refreshing) snapshot.appliedRefresh = requestStamp
            if (normal && matchesRequest(latestStamp.value) && updated.all { it.allRowsAccepted }) {
                latestCacheWriter(session, sensitiveRevision, requestStamp.liveRevision, updated.map { it.conversations })
            }
            return true
        }

        try {
            if (pausedForMutation || !canLoad()) return@LaunchedEffect
            discardRevokedSavedRows()
            if (section == ConversationSection.Normal && pages.isEmpty() && !snapshot.savedReadComplete) {
                // A Normal list first opened outside startup can still restore its local snapshot.
                val cacheRevision = latestSavedRevision()
                val saved = latestSavedReader(session, sensitiveRevision, cacheRevision)
                currentCoroutineContext().ensureActive()
                if (!canLoad()) return@LaunchedEffect
                if (cacheRevision == latestSavedRevision()) {
                    snapshot.savedReadComplete = true
                    if (saved != null) {
                        snapshot.cachedRevision = cacheRevision
                        pages = saved.asSavedPages()
                    }
                }
            }
            checkingSavedRows = false
            val entryStamp = latestStamp.value
            var lastRefreshAttempt: ChatsRefreshStamp? = null
            if (!hasAppliedRefresh(entryStamp)) {
                activeLoad = ChatsLoad.Refresh
                lastRefreshAttempt = entryStamp
                if (!load(ChatsLoad.Refresh, entryStamp)) return@LaunchedEffect
            }
            activeLoad = null

            while (true) {
                // Give queued scrolling or Retry priority over a pending live refresh.
                val requested = select<ChatsLoad?> {
                    actions.onReceive { it }
                    refreshes.onReceive { null }
                }
                if (requested != null) loadQueued = false
                val currentStamp = latestStamp.value
                // Avoid retrying the same failed revision within this mount unless the user requests it.
                if (requested == null && (hasAppliedRefresh(currentStamp) || currentStamp == lastRefreshAttempt)) continue

                // Cached offsets are meaningful only within that snapshot. Rebuild from page one.
                val action = if (requested == ChatsLoad.Append && snapshot.cachedRevision == null) {
                    ChatsLoad.Append
                } else ChatsLoad.Refresh
                if (!canLoad()) return@LaunchedEffect
                if ((action == ChatsLoad.Append) &&
                    (pages.lastOrNull()?.hasNext != true || failure?.retry == ChatsLoad.Refresh ||
                        (latestSearch.open.value && latestSearch.query.value.isBlank()))
                ) continue

                activeLoad = action
                if (action == ChatsLoad.Refresh) lastRefreshAttempt = currentStamp
                if (!load(action, currentStamp)) return@LaunchedEffect
                activeLoad = null
            }
        } finally {
            checkingSavedRows = false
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
            val refreshingSavedRows = activeLoad == ChatsLoad.Refresh && snapshot.cachedRevision != null
            if (!appendPaused && !loadQueued && activeLoad != ChatsLoad.Append && !refreshingSavedRows && failure == null &&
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
        if (searchOpen) searchState.requestScrollToItem(0)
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

    fun clearArchiveSelection() {
        selectedArchivedId = null
        actionMenuId = null
    }

    BackHandler(enabled = searchOpen || section != ConversationSection.Normal || interactionBusy) {
        if (!interactionBusy) {
            when {
                selectedArchivedId != null -> clearArchiveSelection()
                searchOpen -> closeSearch()
                else -> returnToChats()
            }
        }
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
    val fromCache = staleSnapshot || snapshot.cachedRevision != null
    LaunchedEffect(owner, fromCache, interactionBusy, conversations, selectedArchivedId) {
        if (fromCache || interactionBusy) {
            clearArchiveSelection()
            pendingAction = null
        } else if (selectedArchivedId != null && conversations.none { it.conversationId == selectedArchivedId }) {
            clearArchiveSelection()
        }
    }

    fun actionableConversation(id: Int): ConversationSummary? {
        if (!ownsSection() || actionBusy || privacy?.busy == true ||
            staleSnapshot || snapshot.cachedRevision != null
        ) return null
        return pages.asSequence().flatMap { it.conversations.asSequence() }
            .firstOrNull { it.conversationId == id && section.accepts(it.isLocked, it.isArchived) }
    }

    var menuPaneBounds by remember { mutableStateOf(IntRect.Zero) }
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal

    @Composable
    fun ChatActionsMenu(conversation: ConversationSummary, contactName: String) {
        val expanded = actionMenuId == conversation.conversationId && !interactionBusy && !fromCache
        val onDismiss = { actionMenuId = null }
        val content: @Composable ColumnScope.() -> Unit = {
            val settings = privacy?.settings
            if (settings != null) {
                ChatActionMenuItem(
                    label = if (conversation.isLocked) "Remove chat lock" else "Lock chat",
                    glyph = if (conversation.isLocked) ChatsGlyph.Unlock else ChatsGlyph.Lock,
                    styled = !archivedSection,
                    accent = accent,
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
            ConversationAction.entries.filter {
                it.allowedFor(conversation) && (!archivedSection || it != ConversationAction.Unarchive)
            }.forEach { action ->
                val destructive = action == ConversationAction.DeleteForMe
                if (!archivedSection && destructive) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                }
                ChatActionMenuItem(
                    label = action.label,
                    glyph = when (action) {
                        ConversationAction.Archive -> ChatsGlyph.Archive
                        ConversationAction.Unarchive -> ChatsGlyph.Unarchive
                        ConversationAction.ClearMessages -> ChatsGlyph.ClearMessages
                        ConversationAction.ClearMedia -> ChatsGlyph.ClearMedia
                        ConversationAction.DeleteForMe -> ChatsGlyph.Delete
                    },
                    styled = !archivedSection,
                    accent = accent,
                    destructive = destructive,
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
        if (archivedSection) {
            DropdownMenu(
                expanded = expanded,
                containerColor = MaterialTheme.colorScheme.surface,
                onDismissRequest = onDismiss,
                content = content,
            )
        } else if (expanded) {
            ConversationActionPopup(menuPaneBounds, darkTheme, onDismiss, content)
        }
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
                    clearArchiveSelection()
                    clearSnapshot()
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
        !ownsSection() || !ownsSavedRows() -> emptyList()
        !searchOpen -> conversations
        searching -> conversations.filter { it.matchesContactQuery(query, contactAlias(it.otherUserId)) }
        else -> emptyList()
    }
    val dayWindow = rememberChatsDayWindow()
    val hasMore = pages.lastOrNull()?.hasNext == true
    val ownsNormalDashboard = section == ConversationSection.Normal && ownsSection() && ownsSavedRows()
    val populatedNormalDashboard = ownsNormalDashboard && conversations.isNotEmpty()
    val loadFailure = failure ?: if (appendPaused && hasMore) {
        ChatsLoadError(stringResource(R.string.chats_paging_no_progress), ChatsLoad.Append)
    } else null
    // Keep the refresh failure for automatic recovery and hide only its temporary notice.
    val visibleFailure = loadFailure?.takeUnless {
        populatedNormalDashboard && fromCache && it.temporary && it.retry == ChatsLoad.Refresh
    }
    val connectionStatus = when {
        !ownsNormalDashboard || populatedNormalDashboard || visibleFailure != null -> null
        snapshot.cachedRevision != null && activeLoad == ChatsLoad.Refresh -> null
        fromCache && connected -> R.string.chats_connection_syncing
        fromCache -> R.string.chats_connection_offline
        pages.isNotEmpty() && (signalRState == SessionSignalRConnectionState.Reconnecting ||
            signalRState == SessionSignalRConnectionState.Disconnected) -> R.string.chats_connection_reconnecting
        else -> null
    }
    val selectedArchive = selectedArchivedId?.let(::actionableConversation)
    val selectedArchiveName = selectedArchive?.let {
        contactDisplayName(it.otherUserName, it.otherUserMobileNumber, contactAlias(it.otherUserId))
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = when {
            !darkTheme -> Color.White
            lockedSection -> ChatsCharcoal
            else -> MaterialTheme.colorScheme.surface
        },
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
                    .widthIn(max = 640.dp).fillMaxSize()
                    .onGloballyPositioned { coordinates ->
                        // The pane has already consumed the scaffold and keyboard insets.
                        val bounds = coordinates.boundsInWindow()
                        menuPaneBounds = IntRect(
                            bounds.left.roundToInt(), bounds.top.roundToInt(),
                            bounds.right.roundToInt(), bounds.bottom.roundToInt(),
                        )
                    },
            ) {
                if (selectedArchive != null && selectedArchiveName != null) {
                    ChatsSectionHeader(
                        title = stringResource(R.string.chats_archive_selection_count, 1),
                        accent = accent,
                        backLabel = stringResource(R.string.chats_archive_clear_selection),
                        onBack = ::clearArchiveSelection,
                    ) {
                        ChatsIconButton(ChatsGlyph.Unarchive, stringResource(R.string.chats_archive_unarchive),
                            enabled = !interactionBusy) {
                            actionableConversation(selectedArchive.conversationId)?.let { current ->
                                if (current.isArchived) {
                                    onPrivacyInteraction()
                                    actionMenuId = null
                                    pendingAction = ConversationActionRequest(
                                        current, ConversationAction.Unarchive, selectedArchiveName,
                                    )
                                }
                            }
                        }
                        Box {
                            ChatsIconButton(ChatsGlyph.More, stringResource(R.string.chats_archive_more_actions),
                                enabled = !interactionBusy) { actionMenuId = selectedArchive.conversationId }
                            ChatActionsMenu(selectedArchive, selectedArchiveName)
                        }
                    }
                } else if (lockedSection) {
                    ChatsSectionHeader(
                        title = stringResource(R.string.chats_locked),
                        accent = accent,
                        backLabel = stringResource(R.string.chats_back_from_locked),
                        backTint = accent,
                        onBack = {
                            if (searchOpen) closeSearch()
                            returnToChats()
                        },
                    ) {
                        ChatsIconButton(
                            ChatsGlyph.Settings, stringResource(R.string.privacy_chat_lock_settings),
                            enabled = !interactionBusy, tint = accent,
                        ) {
                            if (ownsSection() && !interactionBusy) privacy?.showSettings = true
                        }
                    }
                    if (searchOpen) {
                        ChatsSearchHeader(
                            query, ::updateQuery, ::closeSearch, darkTheme,
                            enabled = !interactionBusy, focusOnOpen = focusSearchOnOpen, lockedSection = true,
                        )
                    } else {
                        ChatsSearchBar(darkTheme, enabled = !interactionBusy, lockedSection = true) {
                            if (ownsSection() && !interactionBusy) {
                                onPrivacyInteraction()
                                focusSearchOnOpen = true
                                searchOpen = true
                            }
                        }
                    }
                } else if (searchOpen) {
                    ChatsSearchHeader(query, ::updateQuery, ::closeSearch, darkTheme, enabled = !interactionBusy,
                        focusOnOpen = focusSearchOnOpen)
                } else if (archivedSection) {
                    ChatsSectionHeader(
                        title = stringResource(R.string.chats_archived),
                        accent = accent,
                        backLabel = stringResource(R.string.chat_back),
                        onBack = { if (!interactionBusy) returnToChats() },
                        backEnabled = !interactionBusy,
                    ) {
                        ChatsIconButton(ChatsGlyph.Search, stringResource(R.string.chats_search_action),
                            enabled = !interactionBusy) {
                            if (ownsSection()) {
                                focusSearchOnOpen = true
                                searchOpen = true
                            }
                        }
                    }
                } else {
                    ChatsHeader(
                        session, darkTheme, accent, onToggleTheme, onLogout, onBlockedUsers,
                        privacy = privacy,
                        showMenu = section != ConversationSection.Locked && !interactionBusy,
                    )
                }

                LazyColumn(
                    state = if (searchOpen || pages.isNotEmpty()) browsingState else statusState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 8.dp),
                ) {
                    if (!searchOpen && section == ConversationSection.Normal) {
                        item("heading") {
                            Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp)) {
                                Text(
                                    stringResource(R.string.chats_title),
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
                                    focusSearchOnOpen = true
                                    searchOpen = true
                                }
                            }
                        }
                        val settings = privacy?.settings
                        if (ownsSection() &&
                            dashboardState.archiveAvailability.hasChats(liveRevision)
                        ) {
                            item("archive_entry") {
                                ChatsFolderEntry(
                                    label = stringResource(R.string.chats_archived),
                                    glyph = ChatsGlyph.Archive,
                                    accent = accent,
                                    enabled = !interactionBusy,
                                ) {
                                    if (ownsSection()) {
                                        actionNotice = null
                                        publicSection = ConversationSection.Archived
                                    }
                                }
                            }
                        }
                        if (settings?.hasLockedChats == true && !settings.hideLockedChats) {
                            item("sections") {
                                ChatsFolderEntry(
                                    label = stringResource(R.string.chats_locked),
                                    glyph = ChatsGlyph.Lock,
                                    accent = accent,
                                    enabled = !interactionBusy,
                                ) {
                                    if (ownsSection()) privacy?.ask(PrivacyOperation.Unlock)
                                }
                            }
                        }
                    }

                    privacy?.notice?.let { item("privacy_notice") { ChatsNotice(it) } }
                    actionNotice?.let { item("action_notice") { ChatsNotice(it) } }
                    if (actionBusy || chatMutationInProgress) {
                        item("action_busy") { ChatsLoading("Updating chat…") }
                    }
                    if (candidate != null && candidate.valid() && canVerifySecret()) {
                        item("secret_reveal") {
                            ChatsFolderEntry(
                                label = stringResource(R.string.chats_locked),
                                glyph = ChatsGlyph.Lock,
                                accent = accent,
                                enabled = true,
                            ) { revealLockedChats(candidate) }
                        }
                    }

                    connectionStatus?.let { item("connection") { ChatsNotice(stringResource(it)) } }
                    if (pages.isEmpty() && activeLoad != null && !checkingSavedRows) {
                        item("initial_loading") { ChatsLoading(stringResource(R.string.chats_loading)) }
                    } else if (searching && filtered.isEmpty() && activeLoad == null && !loadQueued &&
                        visibleFailure == null && !fromCache && hasAppliedRefresh(stamp) && ownsSection() &&
                        !(candidate?.valid() == true && canVerifySecret())
                    ) {
                        item("search_empty") { ChatsSearchEmpty(darkTheme, accent) }
                    } else if (!searchOpen && ownsSavedRows() && pages.isNotEmpty() && filtered.isEmpty() && failure == null) {
                        item("empty") {
                            ChatsNotice(when {
                                archivedSection -> stringResource(R.string.chats_archived_empty)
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
                                selected = selectedArchivedId == conversation.conversationId,
                                selectionMode = archivedSection && selectedArchive != null,
                                onLongClick = if (actionsEnabled) ({
                                    if (actionableConversation(conversation.conversationId) != null) {
                                        onPrivacyInteraction()
                                        if (archivedSection) {
                                            focusSearchOnOpen = false
                                            focusManager.clearFocus()
                                            keyboard?.hide()
                                            actionMenuId = null
                                            selectedArchivedId = conversation.conversationId
                                        } else {
                                            actionMenuId = conversation.conversationId
                                        }
                                    }
                                }) else null,
                            ) {
                                if (archivedSection && selectedArchive != null) {
                                    if (actionsEnabled && actionableConversation(conversation.conversationId) != null) {
                                        if (selectedArchivedId == conversation.conversationId) clearArchiveSelection()
                                        else {
                                            actionMenuId = null
                                            selectedArchivedId = conversation.conversationId
                                        }
                                    }
                                } else if (ownsSection() && ownsSavedRows() && !actionBusy && privacy?.busy != true) {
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
                            if (!archivedSection) ChatActionsMenu(conversation, contactName)
                        }
                    }

                    val error = visibleFailure?.takeIf {
                        activeLoad == null && (!searchOpen || searching || it.retry != ChatsLoad.Append)
                    }
                    if (error != null) {
                        item("retry") {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text(
                                    when {
                                        !error.temporary -> error.message
                                        archivedSection -> stringResource(R.string.chats_archived_unavailable)
                                        else -> stringResource(R.string.chats_connection_retry)
                                    },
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
                    } else if (searching && hasMore && activeLoad == null && loadFailure == null) {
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
private fun ConversationActionPopup(
    pane: IntRect,
    darkTheme: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (pane.width <= 0 || pane.height <= 0) return

    val density = LocalDensity.current
    val edge = with(density) { 10.dp.roundToPx() }.coerceAtMost(pane.width / 4)
    val verticalGap = with(density) { 4.dp.roundToPx() }.coerceAtMost(pane.height / 4)
    val maxWidth = with(density) { (pane.width - 2 * edge).toDp() }
    val maxHeight = with(density) { (pane.height - 2 * verticalGap).toDp() }
    val preferredWidth = 192.dp * density.fontScale.coerceIn(1f, 1.35f)
    val positionProvider = remember(pane, edge, verticalGap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val top = pane.top + verticalGap
                val bottom = pane.bottom - verticalGap
                val below = (anchorBounds.bottom + verticalGap).coerceIn(top, bottom)
                val above = (anchorBounds.top - verticalGap).coerceIn(top, bottom)
                val height = popupContentSize.height
                val y = when {
                    height <= bottom - below -> below
                    height <= above - top -> above - height
                    // In a short pane, overlap the row only as much as needed to keep the menu visible.
                    bottom - below >= above - top -> bottom - height
                    else -> top
                }
                return IntOffset(
                    (pane.right - edge - popupContentSize.width).coerceAtLeast(pane.left + edge),
                    y.coerceAtLeast(top),
                )
            }
        }
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        val scheme = MaterialTheme.colorScheme
        Surface(
            modifier = Modifier.width(minOf(preferredWidth, maxWidth)).heightIn(max = maxHeight),
            shape = RoundedCornerShape(12.dp),
            color = if (darkTheme) ChatsCharcoal else Color.White,
            contentColor = if (darkTheme) scheme.onSurface else ChatsCharcoal,
            shadowElevation = 4.dp,
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 4.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun ChatActionMenuItem(
    label: String,
    glyph: ChatsGlyph,
    styled: Boolean,
    accent: Color,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    if (!styled) {
        DropdownMenuItem(
            text = { Text(label, color = if (destructive) scheme.error else scheme.onSurface) },
            onClick = onClick,
        )
        return
    }

    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        leadingIcon = {
            CompositionLocalProvider(LocalContentColor provides if (destructive) scheme.error else accent) {
                ChatsIcon(glyph)
            }
        },
        contentPadding = PaddingValues(horizontal = 12.dp),
        colors = MenuDefaults.itemColors(textColor = if (destructive) scheme.error else LocalContentColor.current),
    )
}

@Composable
internal fun ChatsSectionHeader(
    title: String,
    accent: Color,
    backLabel: String,
    onBack: () -> Unit,
    backEnabled: Boolean = true,
    backTint: Color = Color.Unspecified,
    actions: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatsIconButton(ChatsGlyph.Back, backLabel, backEnabled, tint = backTint, onClick = onBack)
        Text(
            title,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { heading() },
            color = accent,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Medium,
        )
        actions()
    }
}

@Composable
private fun ChatsFolderEntry(
    label: String,
    glyph: ChatsGlyph,
    accent: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides accent) { ChatsIcon(glyph) }
        Text(label, style = MaterialTheme.typography.titleMedium)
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
    privacy: PrivacyUiState?,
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
            DashboardProfileMenu(session, darkTheme, onToggleTheme, onLogout, onBlockedUsers, privacy)
        }
    }
}

@Composable
private fun ChatsSearchBar(
    darkTheme: Boolean,
    enabled: Boolean,
    lockedSection: Boolean = false,
    onSearch: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val searchLabel = stringResource(if (lockedSection) R.string.chats_search_locked else R.string.chats_search_action)
    Surface(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth().clip(CircleShape)
            .clickable(
                role = Role.Button,
                enabled = enabled,
                onClickLabel = searchLabel,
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
            Text(
                stringResource(if (lockedSection) R.string.chats_search_locked else R.string.chats_search_hint),
                style = MaterialTheme.typography.bodyLarge,
            )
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
    focusOnOpen: Boolean,
    lockedSection: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val tint = if (lockedSection) {
        if (darkTheme) ChatsDarkAccent else ChatsTeal
    } else Color.Unspecified
    val container = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint
    val textColor = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    LaunchedEffect(focusOnOpen) {
        if (focusOnOpen) {
            requester.requestFocus()
            keyboard?.show()
        }
    }

    Row(
        Modifier.fillMaxWidth().padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatsIconButton(
            if (lockedSection) ChatsGlyph.Close else ChatsGlyph.Back,
            stringResource(R.string.chats_close_search), enabled, tint = tint, onClick = onClose,
        )
        val hint = stringResource(if (lockedSection) R.string.chats_search_locked else R.string.chats_search_hint)
        val searchLabel = stringResource(if (lockedSection) R.string.chats_search_locked else R.string.chats_search_action)
        TextField(
            value = query,
            onValueChange = onQueryChange,
            enabled = enabled,
            modifier = Modifier.weight(1f).focusRequester(requester)
                .semantics { contentDescription = searchLabel },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = if (lockedSection) ({ ChatsIcon(ChatsGlyph.Search) }) else null,
            trailingIcon = if (query.isNotEmpty()) {
                { ChatsIconButton(ChatsGlyph.Close, stringResource(R.string.chats_clear_search), enabled, tint = tint) { onQueryChange("") } }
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
                cursorColor = if (lockedSection && darkTheme) ChatsDarkAccent else if (darkTheme) scheme.primary else ChatsTeal,
                focusedTrailingIconColor = scheme.onSurfaceVariant,
                unfocusedTrailingIconColor = scheme.onSurfaceVariant,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun ChatsSearchEmpty(darkTheme: Boolean, accent: Color) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            modifier = Modifier.size(64.dp),
            shape = CircleShape,
            color = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint,
            contentColor = accent,
        ) {
            Box(contentAlignment = Alignment.Center) { ChatsIcon(ChatsGlyph.Search) }
        }
        Text(
            stringResource(R.string.chats_no_matches),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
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
    selected: Boolean = false,
    selectionMode: Boolean = false,
    onClick: () -> Unit,
) {
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val avatarColor = if (darkTheme) Color(0xFF21433F) else ChatsMint
    val avatarSize = with(LocalDensity.current) { maxOf(44.dp, 28.sp.toDp()) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(when {
                selected -> avatarColor
                highlighted -> avatarColor.copy(alpha = 0.55f)
                else -> Color.Transparent
            })
            .then(if (selectionMode) Modifier.semantics { this.selected = selected } else Modifier)
            .combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = stringResource(
                    if (selectionMode) R.string.chats_archive_select_chat else R.string.chats_open_conversation, name,
                ),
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

internal enum class ChatsGlyph {
    Search, Back, Close, Compose, Archive, Unarchive, Lock, Unlock, ClearMessages, ClearMedia, Delete, More,
    User, UserSearch, Chat, Settings, Blocked, BlockedUser, ShieldCheck, Warning, EyeOff,
}

@Composable
private fun ChatsIconButton(
    glyph: ChatsGlyph,
    label: String,
    enabled: Boolean,
    tint: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    IconButton(
        enabled = enabled,
        onClick = onClick,
        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
        colors = if (tint == Color.Unspecified) {
            IconButtonDefaults.iconButtonColors()
        } else {
            IconButtonDefaults.iconButtonColors(contentColor = tint)
        },
    ) {
        ChatsIcon(glyph)
    }
}

@Composable
internal fun ChatsIcon(glyph: ChatsGlyph) {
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
            ChatsGlyph.Archive, ChatsGlyph.Unarchive -> {
                line(5f, 4f, 19f, 4f)
                line(19f, 4f, 21f, 8f)
                line(21f, 8f, 3f, 8f)
                line(3f, 8f, 5f, 4f)
                line(5f, 8f, 5f, 20f)
                line(5f, 20f, 19f, 20f)
                line(19f, 20f, 19f, 8f)
                val tip = if (glyph == ChatsGlyph.Archive) 17f else 11f
                line(12f, 11f, 12f, 17f)
                line(9f, 14f, 12f, tip)
                line(15f, 14f, 12f, tip)
            }
            ChatsGlyph.Lock, ChatsGlyph.Unlock -> {
                drawArc(
                    color = color,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(7.5f * unit, 3f * unit),
                    size = Size(9f * unit, 9f * unit),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
                line(7.5f, 7.5f, 7.5f, 10f)
                if (glyph == ChatsGlyph.Lock) line(16.5f, 7.5f, 16.5f, 10f)
                drawRoundRect(
                    color = color,
                    topLeft = Offset(5f * unit, 10f * unit),
                    size = Size(14f * unit, 11f * unit),
                    cornerRadius = CornerRadius(2f * unit),
                    style = Stroke(stroke),
                )
                drawCircle(color, 1.2f * unit, Offset(12f * unit, 15.5f * unit))
            }
            ChatsGlyph.ClearMessages -> {
                line(4f, 4f, 20f, 4f)
                line(20f, 4f, 20f, 16f)
                line(20f, 16f, 8f, 16f)
                line(8f, 16f, 4f, 20f)
                line(4f, 20f, 4f, 4f)
                line(9f, 7f, 15f, 13f)
                line(15f, 7f, 9f, 13f)
            }
            ChatsGlyph.ClearMedia -> {
                drawRoundRect(
                    color = color,
                    topLeft = Offset(4f * unit, 4f * unit),
                    size = Size(16f * unit, 16f * unit),
                    cornerRadius = CornerRadius(2f * unit),
                    style = Stroke(stroke),
                )
                drawCircle(color, 1.3f * unit, Offset(14.5f * unit, 8.5f * unit))
                line(5f, 16f, 9f, 12f)
                line(9f, 12f, 13f, 16f)
                line(3f, 3f, 21f, 21f)
            }
            ChatsGlyph.Delete -> {
                line(4f, 7f, 20f, 7f)
                line(9f, 4f, 15f, 4f)
                line(6f, 7f, 7f, 20f)
                line(7f, 20f, 17f, 20f)
                line(17f, 20f, 18f, 7f)
                line(10f, 10f, 10f, 17f)
                line(14f, 10f, 14f, 17f)
            }
            ChatsGlyph.User -> {
                drawCircle(color, 3.5f * unit, Offset(12f * unit, 7f * unit), style = Stroke(stroke))
                drawArc(
                    color, 180f, 180f, false,
                    Offset(5f * unit, 13f * unit), Size(14f * unit, 14f * unit),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            ChatsGlyph.UserSearch -> {
                drawCircle(color, 3f * unit, Offset(8f * unit, 6f * unit), style = Stroke(stroke))
                drawArc(
                    color = color,
                    startAngle = 180f,
                    sweepAngle = 150f,
                    useCenter = false,
                    topLeft = Offset(2.5f * unit, 12f * unit),
                    size = Size(11f * unit, 10f * unit),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
                drawCircle(color, 3.5f * unit, Offset(16.5f * unit, 15.5f * unit), style = Stroke(stroke))
                line(19f, 18f, 22f, 21f)
            }
            ChatsGlyph.Chat -> {
                line(4f, 5f, 20f, 5f)
                line(20f, 5f, 20f, 17f)
                line(20f, 17f, 9f, 17f)
                line(9f, 17f, 4f, 21f)
                line(4f, 21f, 4f, 5f)
                line(8f, 10f, 16f, 10f)
                line(8f, 13f, 13f, 13f)
            }
            ChatsGlyph.Blocked -> {
                drawCircle(color, 8f * unit, style = Stroke(stroke))
                line(6.4f, 6.4f, 17.6f, 17.6f)
            }
            ChatsGlyph.BlockedUser -> {
                drawCircle(color, 3.3f * unit, Offset(9f * unit, 7f * unit), style = Stroke(stroke))
                drawArc(
                    color, 180f, 155f, false,
                    Offset(3f * unit, 12f * unit), Size(12f * unit, 10f * unit),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
                drawCircle(color, 4f * unit, Offset(17.5f * unit, 17f * unit), style = Stroke(stroke))
                line(14.7f, 14.2f, 20.3f, 19.8f)
            }
            ChatsGlyph.EyeOff -> {
                val outline = Path().apply {
                    moveTo(3f * unit, 12f * unit)
                    cubicTo(8f * unit, 4f * unit, 16f * unit, 4f * unit, 21f * unit, 12f * unit)
                    cubicTo(16f * unit, 20f * unit, 8f * unit, 20f * unit, 3f * unit, 12f * unit)
                    close()
                }
                drawPath(outline, color, style = Stroke(stroke))
                drawCircle(color, 2.5f * unit, Offset(12f * unit, 12f * unit), style = Stroke(stroke))
                line(3f, 3f, 21f, 21f)
            }
            ChatsGlyph.Warning -> {
                val triangle = Path().apply {
                    moveTo(12f * unit, 3.5f * unit)
                    lineTo(21f * unit, 20f * unit)
                    lineTo(3f * unit, 20f * unit)
                    close()
                }
                drawPath(triangle, color, style = Stroke(stroke))
                line(12f, 9.5f, 12f, 13.5f)
                drawCircle(color, unit, Offset(12f * unit, 16.5f * unit))
            }
            ChatsGlyph.ShieldCheck -> {
                val shield = Path().apply {
                    moveTo(12f * unit, 3f * unit)
                    lineTo(19f * unit, 6f * unit)
                    lineTo(19f * unit, 11f * unit)
                    quadraticTo(19f * unit, 17.5f * unit, 12f * unit, 21f * unit)
                    quadraticTo(5f * unit, 17.5f * unit, 5f * unit, 11f * unit)
                    lineTo(5f * unit, 6f * unit)
                    close()
                }
                drawPath(shield, color, style = Stroke(stroke))
                line(8.8f, 12f, 11f, 14.2f)
                line(11f, 14.2f, 15.5f, 9.7f)
            }
            ChatsGlyph.Settings -> {
                val outline = Path()
                repeat(8) { tooth ->
                    repeat(4) { corner ->
                        val angle = (tooth + (corner + 0.5) / 4) * Math.PI / 4
                        val radius = if (corner == 1 || corner == 2) 10f else 8f
                        val x = (12f + radius * kotlin.math.cos(angle).toFloat()) * unit
                        val y = (12f + radius * kotlin.math.sin(angle).toFloat()) * unit
                        if (tooth == 0 && corner == 0) outline.moveTo(x, y) else outline.lineTo(x, y)
                    }
                }
                outline.close()
                drawPath(outline, color, style = Stroke(stroke))
                drawCircle(color, 3f * unit, style = Stroke(stroke))
            }
            ChatsGlyph.More -> {
                for (index in 1..3) {
                    drawCircle(color, 1.25f * unit, Offset(12f * unit, index * 6f * unit))
                }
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
