/*
 * MainActivity routes Sandesh authentication, chat navigation, and foreground privacy events.
 */
package com.example.sandesh

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import com.example.sandesh.data.privacy.*
import com.example.sandesh.ui.chats.PrivacyUiState
import com.example.sandesh.ui.chats.PrivacyDialogs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import com.example.sandesh.data.preferences.LocalUiPreferences
import com.example.sandesh.data.preferences.LocalContactNames
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.example.sandesh.ui.chats.ConversationActionRequest
import com.example.sandesh.ui.chats.ConversationActionDialog
import com.example.sandesh.ui.chats.PrivacyOperation
import com.example.sandesh.ui.chats.successMessage
import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.data.conversations.ConversationActionResult
import com.example.sandesh.data.users.BlockResult
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.sandesh.data.conversations.ConversationSection
import com.example.sandesh.data.attachments.ImagePreviewAccess
import com.example.sandesh.data.messages.MessageHistoryCacheRevision
import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.OfflineChatCache
import com.example.sandesh.data.auth.SecureSessionStore
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.ui.auth.LightAuthLayout
import com.example.sandesh.ui.auth.LoginScreenLayout
import com.example.sandesh.ui.auth.MobileNumberScreen
import com.example.sandesh.ui.auth.OtpVerificationScreen
import com.example.sandesh.ui.auth.SendOtpClient
import com.example.sandesh.ui.auth.SendOtpViewModel
import com.example.sandesh.ui.auth.SendOtpViewModel.AuthenticationState
import com.example.sandesh.ui.auth.SendOtpViewModel.Recovery
import com.example.sandesh.ui.chats.ChatListScreen
import com.example.sandesh.ui.chats.rememberChatsDashboardState
import com.example.sandesh.ui.chats.BlockedUsersScreen
import com.example.sandesh.ui.chats.rememberChatBlockControl
import com.example.sandesh.ui.chats.ChatScreen
import com.example.sandesh.ui.chats.ChatSelection
import com.example.sandesh.ui.chats.ChatViewModel
import com.example.sandesh.ui.chats.observeParticipantActivity
import com.example.sandesh.ui.chats.MessageHistoryGateway
import com.example.sandesh.ui.chats.RecentHistoryPrewarmLimit
import com.example.sandesh.ui.chats.MessageMutationGateway
import com.example.sandesh.ui.chats.MessageSendGateway
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.ui.chats.NewChatScreen
import com.example.sandesh.ui.chats.NewChatUiState
import com.example.sandesh.ui.chats.NewChatViewModel
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsTeal
import com.example.sandesh.ui.theme.SandeshTheme

internal fun isExpandedChatLayout(widthDp: Int): Boolean = widthDp >= 840

private class SelectedChatAction(
    val session: SecureSessionStore.SessionRecord,
    val selection: ChatSelection,
    val sensitiveRevision: Long,
    val request: ConversationActionRequest,
)

class MainActivity : ComponentActivity() {
    private val sendOtp by lazy { localSendOtpViewModel() }
    private var foreground by mutableStateOf(false)
    private var lastInteraction by mutableLongStateOf(0L)
    override fun onUserInteraction() { super.onUserInteraction(); lastInteraction = SystemClock.elapsedRealtime() }
    private val clockChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            sendOtp?.checkSessionExpiration()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkSystemBars = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        // Older authentication navigation bars need a dark scrim when dark icons are unavailable.
        val lightAuthSystemBars = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.BLACK)
        val lightDashboardSystemBars = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        fun systemBarsFor(state: AuthenticationState?, darkTheme: Boolean): SystemBarStyle = when (state) {
            is AuthenticationState.Authenticated -> if (darkTheme) darkSystemBars else lightDashboardSystemBars
            AuthenticationState.LoggingOut -> if (darkTheme) darkSystemBars else lightAuthSystemBars
            else -> lightAuthSystemBars
        }

        val otpFlow = sendOtp
        var launchContentReady = false
        val holdLaunchWindow = otpFlow?.authenticationState == AuthenticationState.Restoring ||
            otpFlow?.preparingRestoredDashboard == true
        val preferences = LocalUiPreferences(applicationContext)
        val initialDarkTheme = preferences.darkTheme()
        val initialSystemBars = systemBarsFor(otpFlow?.authenticationState, initialDarkTheme)
        enableEdgeToEdge(statusBarStyle = initialSystemBars, navigationBarStyle = initialSystemBars)
        val newChatFlow = ViewModelProvider(this)[NewChatViewModel::class.java]
        val chatFlow = ViewModelProvider(this)[ChatViewModel::class.java]
        setContent {
            var darkTheme by remember { mutableStateOf(initialDarkTheme) }
            val state = otpFlow?.authenticationState
            val preparingDashboard = otpFlow?.preparingRestoredDashboard == true
            val effectiveDark = when (state) {
                is AuthenticationState.Authenticated, AuthenticationState.LoggingOut -> darkTheme
                else -> true
            }
            val systemBars = systemBarsFor(state, darkTheme)
            LaunchedEffect(systemBars) {
                enableEdgeToEdge(statusBarStyle = systemBars, navigationBarStyle = systemBars)
            }
            SandeshTheme(darkTheme = effectiveDark, dynamicColor = false) {
                val snackbarSession = (state as? AuthenticationState.Authenticated)?.session
                val snackbar = remember(snackbarSession) { SnackbarHostState() }
                val signedOut = state as? AuthenticationState.Unauthenticated
                val notice = signedOut?.noticeRes?.let {
                    val message = stringResource(it)
                    if (signedOut?.cleanupIncomplete == true) {
                        "$message ${stringResource(R.string.login_session_cleanup_incomplete)}"
                    } else {
                        message
                    }
                }
                LaunchedEffect(snackbar, notice) {
                    if (notice != null) snackbar.showSnackbar(notice)
                }
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = Color.Transparent,
                    snackbarHost = { key(snackbar) { SnackbarHost(snackbar) } }
                ) { innerPadding ->
                    if (preparingDashboard) {
                        SessionProgress(innerPadding, R.string.login_session_restoring)
                    } else if (otpFlow != null && state != null) {
                        AuthenticationContent(
                            innerPadding, otpFlow, newChatFlow, chatFlow, state, foreground, lastInteraction,
                            protectScreen = { enabled -> if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) },
                            onInteraction = { lastInteraction = SystemClock.elapsedRealtime() },
                            darkTheme = darkTheme,
                            snackbar = snackbar,
                            onToggleTheme = { darkTheme = !darkTheme; preferences.saveDarkTheme(darkTheme) }
                        )
                    } else {
                        LoginScreenLayout(innerPadding) {
                            Text("Backend URL is missing or invalid. Configure the release HTTPS origin and rebuild.", color = Color.White)
                        }
                    }
                    SideEffect { launchContentReady = state != AuthenticationState.Restoring && !preparingDashboard }
                }
            }
        }
        if (holdLaunchWindow) {
            val content = findViewById<View>(android.R.id.content)
            // Keep the launch window until Compose has applied the ready destination.
            content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (!launchContentReady) return false
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            })
        }
    }

    override fun onStart() {
        super.onStart()
        if (sendOtp != null) {
            ContextCompat.registerReceiver(
                this, clockChanges, IntentFilter(Intent.ACTION_TIME_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        sendOtp?.setChatForeground(true)
        sendOtp?.onForeground()
    }

    override fun onPause() {
        foreground = false
        sendOtp?.setChatForeground(false)
        super.onPause()
    }

    override fun onStop() {
        if (sendOtp != null) unregisterReceiver(clockChanges)
        super.onStop()
    }

    private fun localSendOtpViewModel(): SendOtpViewModel? {
        @Suppress("DEPRECATION")
        val appInfo = packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
        val origin = appInfo.metaData?.getString("com.example.sandesh.SEND_OTP_ORIGIN")?.trim()?.trimEnd('/') ?: return null
 
//      val allowDevelopmentOtp = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&  origin == "http://localhost:5261"
        //
        val isDebuggable =
            (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        val allowDevelopmentOtp =
            isDebuggable && (
                    origin == "http://localhost:5261" ||
                            origin == "https://sandesh.plutosafe.in"
                    )
        //
 
        if (!allowDevelopmentOtp && !com.example.sandesh.data.auth.isProductionOrigin(origin)) return null
        val factory = viewModelFactory {
            initializer {
                SendOtpViewModel(
                    SendOtpClient(origin, allowDevelopmentOtp),
                    SecureSessionStore(applicationContext),
                    origin,
                    allowDevelopmentOtp,
                    OfflineChatCache(applicationContext),
                )
            }
        }
        return ViewModelProvider(this, factory)[SendOtpViewModel::class.java]
    }
}

@Composable
private fun AuthenticationContent(
    padding: PaddingValues,
    sendOtp: SendOtpViewModel,
    newChat: NewChatViewModel,
    chat: ChatViewModel,
    state: AuthenticationState,
    foreground: Boolean,
    lastInteraction: Long,
    protectScreen: (Boolean) -> Unit,
    onInteraction: () -> Unit,
    darkTheme: Boolean,
    snackbar: SnackbarHostState,
    onToggleTheme: () -> Unit,
) {
    LaunchedEffect(state) {
        if (state !is AuthenticationState.Authenticated) {
            newChat.clearSession()
            chat.clearSession()
        }
    }

    when (state) {
        is AuthenticationState.Unauthenticated, AuthenticationState.Authenticating -> {
            val number = sendOtp.verificationNumber
            if (number == null) {
                MobileNumberScreen(contentPadding = padding, sendOtp = sendOtp)
            } else {
                OtpVerificationScreen(contentPadding = padding, mobileNumber = number, sendOtp = sendOtp)
            }
        }
        AuthenticationState.Restoring -> SessionProgress(padding, R.string.login_session_restoring)
        AuthenticationState.Saving -> SessionProgress(padding, R.string.login_session_saving)
        AuthenticationState.Invalidating -> SessionProgress(padding, R.string.login_session_invalidating)
        AuthenticationState.LoggingOut -> SessionProgress(padding, R.string.login_logout_progress, darkTheme = darkTheme)
        is AuthenticationState.Authenticated -> {
            val context = LocalContext.current.applicationContext
            val contactNames = remember(state.session) {
                LocalContactNames(context, state.session.backendOrigin, state.session.userId)
            }
            var showLogoutConfirmation by remember(state.session) {
                mutableStateOf(false)
            }
            var showNewChat by rememberSaveable(state.session.userId) {
                mutableStateOf(false)
            }
            var showBlockedUsers by remember(state.session) { mutableStateOf(false) }
            var dashboardRefresh by rememberSaveable(state.session.userId) {
                mutableIntStateOf(0)
            }
            var highlightedConversationId by rememberSaveable(state.session.userId) {
                mutableStateOf<Int?>(null)
            }
            val newChatState = newChat.state
            val signalRState by sendOtp.signalRState.collectAsState()
            val contentRevision by sendOtp.contentRevision.collectAsState()
            val activity by sendOtp.chatActivity.collectAsState()
            val dashboardStateHolder = rememberSaveableStateHolder()
            val privacy = remember(state.session) { PrivacyUiState() }
            val dashboardSensitiveRevision = contentRevision.sensitiveVersion
            val preparedDashboard = sendOtp.preparedDashboardFor(state.session, dashboardSensitiveRevision)
            val dashboardState = rememberChatsDashboardState(
                state.session, dashboardSensitiveRevision, privacy,
                initialNormalPages = preparedDashboard?.pages,
                initialCacheRevision = preparedDashboard?.cacheRevision,
            )
            if (preparedDashboard != null) {
                SideEffect { sendOtp.consumePreparedDashboard(preparedDashboard) }
            }
            val latestDashboardState by rememberUpdatedState(dashboardState)
            var chatActionBusy by remember(state.session) { mutableStateOf(false) }
            val latestInteraction by rememberUpdatedState(lastInteraction)
            val latestForeground by rememberUpdatedState(foreground)
            val latestProtection by rememberUpdatedState(protectScreen)
            fun exitPrivacy(returningAfterShow: Boolean = false) {
                if (!returningAfterShow) privacy.cancelHiddenRemovalReturn(closeSettings = true)
                val grant = privacy.grant
                if (chat.selection?.isLocked == true) chat.closeConversation()
                PrivacyMemory.clear(state.session)
                privacy.grant = null
                if (grant != null) sendOtp.revokePrivacy(state.session, grant)
            }
            suspend fun acceptGrant(grant: PrivacyGrant, stillRequested: () -> Boolean = { true }): Boolean {
                if (!stillRequested() || !grant.valid() || !sendOtp.authorizePrivacy(state.session, grant.token) ||
                    !stillRequested() || !grant.valid() ||
                    (sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session !== state.session) {
                    sendOtp.revokePrivacy(state.session, grant)
                    return false
                }
                PrivacyMemory.set(state.session, grant)
                privacy.grant = grant
                privacy.notice = null
                privacy.showSettings = false
                return true
            }
            DisposableEffect(state.session) {
                onDispose {
                    chat.cancelPendingConversationOpen()
                    exitPrivacy()
                    latestProtection(false)
                }
            }
            val protecting = privacy.grant != null || privacy.prompt != null || privacy.showSettings
            LaunchedEffect(protecting) { latestProtection(protecting) }
            // Only a successful fetch for these inputs can confirm the current settings.
            val settingsReload = privacy.reload
            var settingsConfirmed by remember(state.session, settingsReload, dashboardSensitiveRevision, foreground, signalRState) {
                mutableStateOf(false)
            }
            LaunchedEffect(state.session, settingsReload, dashboardSensitiveRevision, foreground, signalRState) {
                val requestedReload = privacy.reload
                fun ownsRefresh(): Boolean =
                    (sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session === state.session &&
                        privacy.reload == requestedReload &&
                        sendOtp.contentRevision.value.sensitiveVersion == dashboardSensitiveRevision

                try {
                    val settings = PrivacyClient.settings(state.session)
                    if (ownsRefresh()) {
                        privacy.settings = settings
                        settingsConfirmed = true
                        privacy.finishSettingsRefresh(failed = false)
                        dashboardState.archiveAvailability.applySections(settings.hasArchivedChats)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: PrivacyFailure) {
                    if (failure.status == 401) sendOtp.onConversationUnauthorized(state.session)
                    if (ownsRefresh()) privacy.finishSettingsRefresh(failed = true)
                } catch (_: Exception) {
                    if (ownsRefresh()) privacy.finishSettingsRefresh(failed = true)
                }
            }
            var priorSensitive by remember(state.session) { mutableStateOf(contentRevision.sensitiveVersion) }
            LaunchedEffect(contentRevision.sensitiveVersion) {
                if (priorSensitive != contentRevision.sensitiveVersion) {
                    priorSensitive = contentRevision.sensitiveVersion
                    val grant = privacy.grant
                    if (grant != null) {
                        try {
                            val status = PrivacyClient.request(state.session, "GET", "/api/privacy", token = grant.token)
                            if (privacy.grant?.token == grant.token && status?.optBoolean("hasPrivacyAccess") != true) exitPrivacy()
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { if (privacy.grant?.token == grant.token) exitPrivacy() }
                    }
                }
            }
            LaunchedEffect(signalRState) {
                if (signalRState != SessionSignalRConnectionState.Connected) {
                    if (privacy.grant != null) exitPrivacy()
                    else privacy.cancelHiddenRemovalReturn(closeSettings = true)
                }
            }
            // Android backgrounding is the native equivalent of the web pagehide privacy boundary.
            // Fail closed before private content can remain visible in Recents or after screen unlock.
            LaunchedEffect(foreground) {
                if (!foreground) {
                    if (privacy.grant != null) exitPrivacy()
                    else privacy.cancelHiddenRemovalReturn(closeSettings = true)
                }
            }
            // Renew only after real user interaction, never because a message or poll arrived.
            val activeToken = privacy.grant?.token
            val activeDeadline = privacy.grant?.deadline
            LaunchedEffect(activeDeadline) {
                if (activeDeadline != null) {
                    delay((activeDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                    if (privacy.grant?.deadline == activeDeadline) exitPrivacy()
                }
            }
            LaunchedEffect(state.session, activeToken) {
                if (activeToken != null) {
                    val renewalFence = PrivacyRenewalFence(state.session, activeToken)
                    var lastSent = SystemClock.elapsedRealtime()
                    var acknowledgedInteraction = latestInteraction
                    while (privacy.grant?.token == activeToken) {
                        val current = privacy.grant ?: break
                        if (!current.valid()) { exitPrivacy(); break }
                        val now = SystemClock.elapsedRealtime()
                        if (latestForeground && latestInteraction > acknowledgedInteraction &&
                            (now - lastSent >= 15_000L || current.deadline - now < 15_000L)) {
                            val interaction = latestInteraction
                            try {
                                val response = PrivacyClient.request(state.session, "POST", "/api/privacy/activity",
                                    JSONObject().put("token", activeToken).put("inactiveMilliseconds", (now - interaction).coerceAtLeast(0L)))
                                val authenticatedSession =
                                    (sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session
                                if (!renewalFence.accepts(authenticatedSession, privacy.grant, latestForeground)) break
                                val renewed = PrivacyClient.grant(requireNotNull(response), activeToken)
                                PrivacyMemory.set(state.session, renewed)
                                privacy.grant = renewed
                                lastSent = now; acknowledgedInteraction = interaction
                            } catch (cancel: CancellationException) { throw cancel }
                            catch (_: Exception) { exitPrivacy(); break }
                        }
                        delay(500)
                    }
                }
            }
            fun ownsChatSession(session: SecureSessionStore.SessionRecord): Boolean {
                val current = sendOtp.authenticationState as? AuthenticationState.Authenticated ?: return false
                return current.session === session && System.currentTimeMillis() < session.expiresAtMillis &&
                    SystemClock.elapsedRealtime() < current.elapsedDeadline
            }

            val historyGateway = remember(sendOtp, chat) {
                object : MessageHistoryGateway {
                    override fun cacheRevision(session: SecureSessionStore.SessionRecord) =
                        sendOtp.messageHistoryCacheRevision(session)

                    override suspend fun readCached(
                        session: SecureSessionStore.SessionRecord, conversationId: Int, revision: MessageHistoryCacheRevision,
                    ) = sendOtp.readCachedMessageHistory(session, conversationId, revision)

                    override suspend fun load(
                        session: SecureSessionStore.SessionRecord, conversationId: Int, pageNumber: Int, pageSize: Int,
                    ): MessageHistoryResult {
                        val normal = chat.selection?.let { it.conversationId == conversationId && it.isNormal } == true
                        val result = sendOtp.loadMessageHistory(session, conversationId, pageNumber, pageSize, normal)
                        if (result == MessageHistoryResult.Restricted &&
                            chat.selection?.conversationId == conversationId &&
                            (sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session === session
                        ) {
                            // Access denied in a chat also retires its retained dashboard preview.
                            latestDashboardState.invalidate()
                        }
                        return result
                    }
                }
            }

            val sendGateway = remember(sendOtp) {
                MessageSendGateway { session, conversationId, text, operationId, replyToMessageId ->
                    sendOtp.sendTextMessage(session, conversationId, text, operationId, replyToMessageId)
                }
            }
            val mediaGateway = remember(sendOtp) {
                com.example.sandesh.ui.chats.MediaSendGateway { session, conversationId, text, operationId, replyId, ids, location ->
                    sendOtp.sendTextMessage(session, conversationId, text, operationId, replyId, ids, location)
                }
            }
            val attachmentTransferGateway = remember(context) {
                object : com.example.sandesh.ui.chats.AttachmentTransferGateway {
                    override suspend fun capabilities(session: SecureSessionStore.SessionRecord) =
                        com.example.sandesh.data.attachments.AttachmentClient.capabilities(session)

                    override suspend fun upload(
                        session: SecureSessionStore.SessionRecord,
                        conversationId: Int,
                        draft: com.example.sandesh.data.attachments.AttachmentDraft,
                        limits: com.example.sandesh.data.attachments.AttachmentCapabilities,
                        remainingBytes: Long,
                    ) = com.example.sandesh.data.attachments.AttachmentClient.upload(
                        context, session, conversationId, draft, limits, remainingBytes
                    )

                    override suspend fun cancel(session: SecureSessionStore.SessionRecord, attachmentId: String) =
                        com.example.sandesh.data.attachments.AttachmentClient.cancel(session, attachmentId)
                }
            }
            val mutationGateway = remember(sendOtp) {
                MessageMutationGateway(
                    edit = sendOtp::editMessage,
                    delete = sendOtp::deleteMessage,
                )
            }
            LaunchedEffect(state.session, signalRState) {
                chat.bindSession(state.session)
                chat.onConnectionStateChanged(signalRState)
            }
            LaunchedEffect(state.session, contentRevision, sendOtp.dashboardCacheRevision, privacy.grant != null) {
                chat.observeContentRevision(state.session, contentRevision)
                chat.observeHistoryCacheRevision(state.session, sendOtp.messageHistoryCacheRevision(state.session))
            }

            val normalSnapshot = dashboardState.stateFor(ConversationSection.Normal).snapshot
            val historyCacheRevision = sendOtp.messageHistoryCacheRevision(state.session)
            LaunchedEffect(state.session, normalSnapshot, historyCacheRevision, foreground, privacy.grant != null) {
                if (historyCacheRevision == null || !foreground || privacy.grant != null) return@LaunchedEffect
                fun isNormalDashboardVisible() = latestForeground && !showNewChat && !showBlockedUsers &&
                    privacy.grant == null && latestDashboardState.publicSection.value == ConversationSection.Normal &&
                    latestDashboardState.stateFor(ConversationSection.Normal).snapshot === normalSnapshot &&
                    normalSnapshot.cachedRevision?.let { it == sendOtp.dashboardCacheRevision } != false

                val candidates = snapshotFlow {
                    if (!isNormalDashboardVisible() || chat.selection != null || chat.openingConversationId != null) {
                        emptyList()
                    } else {
                        normalSnapshot.pages.value.asSequence().flatMap { it.conversations.asSequence() }
                            .filter { !it.isLocked && !it.isArchived }
                            .map { it.conversationId }.distinct().take(RecentHistoryPrewarmLimit).toList()
                    }
                }.first { it.isNotEmpty() }

                // Let the populated dashboard draw before starting any optional encrypted history IO.
                withFrameNanos { }
                withFrameNanos { }
                chat.prewarmRecentHistory(state.session, candidates, historyGateway) { id ->
                    isNormalDashboardVisible() && normalSnapshot.pages.value.any { page ->
                        page.conversations.any { it.conversationId == id && !it.isLocked && !it.isArchived }
                    }
                }
            }

            LaunchedEffect(
                state.session.userId,
                state.session.token,
                newChatState,
            ) {
                newChat.bind(state.session)
                chat.bindSession(state.session)
                when (val currentNewChatState = newChat.state) {
                    is NewChatUiState.ConversationCreated -> {
                        highlightedConversationId = currentNewChatState.conversationId
                        val user = currentNewChatState.user
                        chat.openConversation(
                            state.session,
                            ConversationSummary(
                                conversationId = currentNewChatState.conversationId,
                                otherUserId = user.id,
                                otherUserName = user.userName,
                                otherUserMobileNumber = user.mobileNumber,
                                lastMessage = null,
                                lastMessageAt = null,
                                lastMessageSenderId = null,
                                unreadCount = 0,
                                isLocked = currentNewChatState.isLocked,
                                isArchived = currentNewChatState.isArchived,
                            ),
                            historyGateway,
                            canOpen = {
                                ownsChatSession(state.session) &&
                                    sendOtp.contentRevision.value.sensitiveVersion == dashboardSensitiveRevision
                            },
                        )
                        newChat.consumeConversationCreated()
                        showNewChat = false
                        dashboardRefresh++
                    }
                    NewChatUiState.Unauthorized -> {
                        sendOtp.onConversationUnauthorized(state.session)
                    }
                    else -> Unit
                }
            }

            val closeNewChat = {
                if (newChatState !is NewChatUiState.CreatingConversation) {
                    newChat.onScreenClosed()
                    showNewChat = false
                }
            }

            val actionScope = rememberCoroutineScope()
            var chatAction by remember(state.session) { mutableStateOf<SelectedChatAction?>(null) }
            var chatActionNotice by remember(state.session) { mutableStateOf<String?>(null) }
            val selectedChat = chat.selection
            var contactArchiveOverride by remember(state.session, selectedChat) { mutableStateOf<Boolean?>(null) }

            fun ownsSelectedChat(session: SecureSessionStore.SessionRecord, selection: ChatSelection): Boolean =
                ownsChatSession(session) && chat.selection === selection && !chat.history.restricted &&
                    (!selection.isLocked || (latestForeground &&
                        PrivacyMemory.get(session)?.let { it === privacy.grant } == true))

            fun canConfirm(action: SelectedChatAction): Boolean =
                ownsSelectedChat(action.session, action.selection) &&
                    action.sensitiveRevision == sendOtp.contentRevision.value.sensitiveVersion &&
                    sendOtp.signalRState.value == SessionSignalRConnectionState.Connected && !chat.history.fromCache &&
                    !privacy.busy

            chatAction?.let { action ->
                val available = canConfirm(action)
                LaunchedEffect(action, available) {
                    if (!available && chatAction === action) chatAction = null
                }
                if (available) ConversationActionDialog(
                    action.request,
                    onDismiss = { if (chatAction === action) chatAction = null },
                    onConfirm = confirm@{
                        if (chatAction !== action) return@confirm
                        chatAction = null
                        if (chatActionBusy || !canConfirm(action)) return@confirm
                        chatActionBusy = true
                        actionScope.launch {
                            try {
                                if (!canConfirm(action)) return@launch
                                latestDashboardState.invalidate()
                                val operation = action.request.action
                                when (val result = sendOtp.performConversationAction(
                                    action.session, action.selection.conversationId, operation,
                                )) {
                                    ConversationActionResult.Success -> if (ownsSelectedChat(action.session, action.selection)) {
                                        // Keep the selection identity used by history requests.
                                        when (operation) {
                                            ConversationAction.Archive -> contactArchiveOverride = true
                                            ConversationAction.Unarchive -> contactArchiveOverride = false
                                            else -> Unit
                                        }
                                        chatActionNotice = operation.successMessage
                                    }
                                    ConversationActionResult.Unauthorized -> sendOtp.onConversationUnauthorized(action.session)
                                    is ConversationActionResult.Failure -> {
                                        // A retired chat can report its failure on the dashboard.
                                        if (ownsChatSession(action.session) &&
                                            (chat.selection == null || chat.selection === action.selection)
                                        ) {
                                            chatActionNotice = result.message
                                        }
                                    }
                                }
                            } finally {
                                if (ownsChatSession(action.session)) dashboardRefresh++
                                chatActionBusy = false
                            }
                        }
                    },
                )
            }
            chatActionNotice?.let { notice -> AlertDialog(onDismissRequest = { chatActionNotice = null },
                title = { Text("Chat update") }, text = { Text(notice) },
                confirmButton = { TextButton(onClick = { chatActionNotice = null }) { Text("OK") } }) }
            val privateAuthorized = privacy.grant?.valid() == true
            val expandedLayout = isExpandedChatLayout(LocalConfiguration.current.screenWidthDp)
            val dashboardPane: @Composable (Modifier) -> Unit = { paneModifier ->
                dashboardStateHolder.SaveableStateProvider(key = "dashboard-${state.session.userId}") {
                    ChatListScreen(
                        contentPadding = padding,
                        modifier = paneModifier,
                        session = state.session,
                        dashboardState = dashboardState,
                        isSessionCurrent = {
                            val current = sendOtp.authenticationState as? AuthenticationState.Authenticated
                            current != null && current.session === state.session &&
                                System.currentTimeMillis() < current.session.expiresAtMillis &&
                                SystemClock.elapsedRealtime() < current.elapsedDeadline &&
                                sendOtp.contentRevision.value.sensitiveVersion == dashboardSensitiveRevision
                        },
                        chatMutationInProgress = chatActionBusy,
                        onLogout = {
                            chat.cancelPendingConversationOpen()
                            showLogoutConfirmation = true
                        },
                        onBlockedUsers = {
                            chat.cancelPendingConversationOpen()
                            if (expandedLayout) chat.closeConversation()
                            showBlockedUsers = true
                        },
                        darkTheme = darkTheme,
                        onToggleTheme = onToggleTheme,
                        contactAlias = contactNames::get,
                        onUnauthorized = { sendOtp.onConversationUnauthorized(state.session) },
                        onNewChat = {
                            if (!showNewChat) {
                                chat.cancelPendingConversationOpen()
                                if (expandedLayout) chat.closeConversation()
                                showNewChat = true
                            }
                        },
                        onConversationSelected = { conversation ->
                            val current = chat.selection
                            if (current == null || (expandedLayout && current.conversationId != conversation.conversationId)) {
                                val section = dashboardState.publicSection.value
                                val snapshot = dashboardState.stateFor(section).snapshot
                                val invalidation = snapshot.invalidation
                                val grantToken = privacy.grant?.token
                                chat.openConversation(
                                    state.session, conversation, historyGateway,
                                    privacyAuthorized = conversation.isLocked && privateAuthorized,
                                    canOpen = {
                                        val listed = grantToken != null ||
                                            (snapshot.cachedRevision?.let { it == sendOtp.dashboardCacheRevision } != false &&
                                                snapshot.pages.value.any { page ->
                                                    page.conversations.any { row ->
                                                        row.conversationId == conversation.conversationId &&
                                                            section.accepts(row.isLocked, row.isArchived)
                                                    }
                                                })
                                        listed && ownsChatSession(state.session) && latestForeground &&
                                            sendOtp.contentRevision.value.sensitiveVersion == dashboardSensitiveRevision &&
                                            !showLogoutConfirmation && !showNewChat && !showBlockedUsers &&
                                            !chatActionBusy && !privacy.busy && privacy.grant?.token == grantToken &&
                                            (!conversation.isLocked || privacy.grant?.valid() == true) &&
                                            latestDashboardState.publicSection.value == section &&
                                            latestDashboardState.stateFor(section).snapshot === snapshot &&
                                            snapshot.invalidation == invalidation
                                    },
                                )
                            } else if (current.conversationId == conversation.conversationId) {
                                chat.cancelPendingConversationOpen()
                            }
                        },
                        refreshKey = dashboardRefresh,
                        liveRevision = contentRevision.version,
                        sensitiveRevision = dashboardSensitiveRevision,
                        loadConversations = sendOtp::loadConversations,
                        readSavedConversations = sendOtp::readDashboardConversations,
                        savedConversationsRevision = { sendOtp.dashboardCacheRevision },
                        saveConversations = sendOtp::saveDashboardConversations,
                        performAction = sendOtp::performConversationAction,
                        highlightedConversationId = highlightedConversationId,
                        signalRState = signalRState,
                        privacy = privacy,
                        onExitPrivacy = { exitPrivacy() },
                        onRevealGrant = { grant -> acceptGrant(grant) },
                        onDiscardGrant = { grant -> sendOtp.revokePrivacy(state.session, grant) },
                        onPrivacyInteraction = onInteraction,
                    )
                }
            }
            LaunchedEffect(selectedChat, chat.history.restricted) {
                if (selectedChat?.isLocked == true && chat.history.restricted) exitPrivacy()
            }
            when {
                selectedChat?.isLocked == true && !privateAuthorized -> {
                    LaunchedEffect(selectedChat) { chat.closeConversation() }
                }
                selectedChat != null -> {
                    val contactInfoAuthorized = {
                        ownsSelectedChat(state.session, selectedChat) &&
                            sendOtp.contentRevision.value.sensitiveVersion == dashboardSensitiveRevision
                    }
                    val connected = signalRState == SessionSignalRConnectionState.Connected
                    val blockRevision = activity.presenceInvalidationRevision
                    val (blockControl, isBlockStatusVerified) = rememberChatBlockControl(
                        sendOtp, state.session, selectedChat,
                        available = chat.history.loadedPage > 0 || chat.history.fromCache,
                        foreground = foreground,
                        connected = connected,
                        authorized = contactInfoAuthorized(),
                        sensitiveRevision = dashboardSensitiveRevision,
                        revision = blockRevision,
                        ownsVerification = {
                            contactInfoAuthorized() && latestForeground &&
                                (sendOtp.signalRState.value == SessionSignalRConnectionState.Connected) == connected &&
                                sendOtp.chatActivity.value.presenceInvalidationRevision == blockRevision
                        },
                    )
                    // A system picker can pause a Normal chat without changing who owns its result.
                    val ownsMediaSelection = {
                        contactInfoAuthorized() && blockControl.blocked != true && !blockControl.accessDenied
                    }
                    val messagingAuthorized = {
                        contactInfoAuthorized() && latestForeground && blockControl.canCompose && isBlockStatusVerified() &&
                            sendOtp.chatActivity.value.presenceInvalidationRevision == blockRevision &&
                            sendOtp.signalRState.value == SessionSignalRConnectionState.Connected &&
                            !chat.history.fromCache && chat.history.loadedPage > 0
                    }
                    BackHandler { if (!blockControl.busy) chat.closeConversation() }
                    val participantActivity = observeParticipantActivity(
                        sendOtp, state.session, chat, selectedChat, activity, connected, foreground,
                        typingAllowed = messagingAuthorized(),
                        privacyAuthorized = privateAuthorized,
                        sensitiveRevision = dashboardSensitiveRevision,
                        presenceAuthorized = {
                            contactInfoAuthorized() && latestForeground &&
                                sendOtp.signalRState.value == SessionSignalRConnectionState.Connected
                        },
                    )
                    val locationSensitiveRevision = contentRevision.sensitiveVersion
                    val authorizeLocationSend = {
                        messagingAuthorized() && !chatActionBusy && !privacy.busy &&
                            (!selectedChat.isLocked || privacy.grant?.valid() == true) &&
                            sendOtp.canUseMedia(state.session)
                    }
                    val canDownloadMedia = {
                        sendOtp.canUseMedia(state.session) && chat.selection === selectedChat &&
                            !chat.history.fromCache && !chat.history.restricted &&
                            (!selectedChat.isLocked || privacy.grant?.valid() == true)
                    }
                    val imageCache = remember(state.session, selectedChat, historyCacheRevision) {
                        historyCacheRevision?.takeIf { selectedChat.isNormal }?.let { revision ->
                            ImagePreviewAccess(
                                sendOtp.imagePreviews, state.session, revision,
                                scopeValid = {
                                    sendOtp.messageHistoryCacheRevision(state.session) == revision &&
                                        contactArchiveOverride != true
                                },
                                readable = { key ->
                                    chat.selection === selectedChat && !chat.history.restricted &&
                                        key.conversationId == selectedChat.conversationId &&
                                        chat.history.messages.any(key::matches)
                                },
                                downloadable = canDownloadMedia,
                            )
                        }
                    }
                    val chatPane: @Composable (Modifier) -> Unit = { paneModifier ->
                        ChatScreen(
                        contentPadding = padding,
                        modifier = paneModifier,
                        session = state.session,
                        selection = selectedChat,
                        blockControl = blockControl,
                        privacyAuthorized = privateAuthorized,
                        setBlocked = { blocked ->
                            if (contactInfoAuthorized()) {
                                sendOtp.setUserBlocked(state.session, selectedChat.participantId, blocked)
                            } else BlockResult.Unauthorized
                        },
                        contactAlias = contactNames.get(selectedChat.participantId),
                        onSaveContactAlias = { value ->
                            contactInfoAuthorized() && contactNames.save(selectedChat.participantId, value)
                        },
                        onConversationAction = { request ->
                            if (contactInfoAuthorized() && request.conversation.conversationId == selectedChat.conversationId &&
                                request.conversation.otherUserId == selectedChat.participantId &&
                                !chatActionBusy && chatAction == null
                            ) {
                                chatAction = SelectedChatAction(state.session, selectedChat, dashboardSensitiveRevision, request)
                            }
                        },
                        conversationActionBusy = chatActionBusy || privacy.busy,
                        contactActionsArchived = contactArchiveOverride ?: selectedChat.isArchived,
                        contactInfoAuthorized = contactInfoAuthorized,
                        onPrivacyAction = if (privacy.settings != null) ({
                            if (contactInfoAuthorized() && !privacy.busy) {
                                when (privacy.settings?.pinConfigured) {
                                    true -> privacy.ask(
                                        if (selectedChat.isLocked) PrivacyOperation.Remove else PrivacyOperation.Lock,
                                        selectedChat.conversationId,
                                    )
                                    false -> privacy.ask(PrivacyOperation.Setup)
                                    null -> Unit
                                }
                            }
                        }) else null,
                        history = chat.history,
                        composer = chat.composer,
                        locationSend = chat.locationSendState,
                        actions = chat.actions,
                        participantActivity = participantActivity,
                        receipts = activity.receipts,
                        connected = connected,
                        messagingAuthorized = messagingAuthorized,
                        ownsMediaSelection = ownsMediaSelection,
                        onDraftChange = { value ->
                            val localDraft = selectedChat.isNormal && contactArchiveOverride != true
                            if (contactInfoAuthorized() && !blockControl.busy && blockControl.blocked != true &&
                                (localDraft || blockControl.canCompose)
                            ) {
                                onInteraction()
                                chat.updateDraft(value)
                            }
                        },
                        onSend = {
                            if (messagingAuthorized()) {
                                chat.submitComposer(sendGateway, mutationGateway, mediaGateway, attachmentTransferGateway)
                            }
                        },
                        mediaAuthorized = canDownloadMedia,
                        imageCache = imageCache,
                        locationSnapshotsForeground = foreground,
                        locationMessageAuthorized = { message ->
                            val owner = sendOtp.authenticationState as? AuthenticationState.Authenticated
                            owner != null && owner.session === state.session &&
                                System.currentTimeMillis() < owner.session.expiresAtMillis &&
                                SystemClock.elapsedRealtime() < owner.elapsedDeadline &&
                                chat.selection === selectedChat && !chat.history.restricted &&
                                sendOtp.contentRevision.value.sensitiveVersion == locationSensitiveRevision &&
                                (!selectedChat.isLocked || (latestForeground && privacy.grant?.valid() == true)) &&
                                message.conversationId == selectedChat.conversationId &&
                                chat.history.messages.any { it.id == message.id && !it.isDeletedForEveryone && it.location == message.location }
                        },
                        onAttachment = {
                            ownsMediaSelection() && messagingAuthorized() &&
                                chat.addAttachment(state.session, selectedChat.conversationId, it)
                        },
                        onRemoveAttachment = chat::removeAttachment,
                        onSendLocation = { point ->
                            chat.sendDirectLocation(state.session, selectedChat, point, mediaGateway, authorizeLocationSend)
                        },
                        onRetryLocation = {
                            chat.retryDirectLocation(state.session, selectedChat, mediaGateway, authorizeLocationSend)
                        },
                        onDismissLocation = { chat.dismissDirectLocation(state.session, selectedChat) },
                        onDiscardDraft = chat::discardDraft,
                        onSelectMessage = chat::selectMessage,
                        onDismissActions = chat::dismissMessageActions,
                        onReply = chat::beginReply,
                        onCancelReply = chat::cancelReply,
                        onEdit = chat::beginEdit,
                        onCancelEdit = chat::cancelEdit,
                        onMessageInfo = chat::showMessageInfo,
                        onRequestDelete = chat::requestDelete,
                        onCancelDelete = chat::cancelDelete,
                        onConfirmDelete = { chat.confirmDelete(mutationGateway) },
                        onBack = { if (!blockControl.busy) chat.closeConversation() },
                        onRetry = chat::retry,
                        onLoadOlder = chat::loadOlder,
                    )
                    }
                    if (expandedLayout) {
                        Row(Modifier.fillMaxSize()) {
                            dashboardPane(Modifier.weight(0.40f).fillMaxHeight().widthIn(min = 320.dp))
                            VerticalDivider(Modifier.fillMaxHeight())
                            chatPane(Modifier.weight(0.60f).fillMaxHeight())
                        }
                    } else {
                        chatPane(Modifier.fillMaxSize())
                    }
                }
                showBlockedUsers -> {
                    BlockedUsersScreen(padding, state.session, sendOtp, activity.presenceRevision, foreground,
                        signalRState == SessionSignalRConnectionState.Connected, contactNames::get,
                        onBack = { showBlockedUsers = false })
                }
                showNewChat -> {
                    BackHandler { closeNewChat() }
                    NewChatScreen(
                        contentPadding = padding,
                        session = state.session,
                        viewModel = newChat,
                        onBack = closeNewChat,
                    )
                }
                else -> {
                    if (expandedLayout) {
                        Row(Modifier.fillMaxSize()) {
                            dashboardPane(Modifier.weight(0.40f).fillMaxHeight().widthIn(min = 320.dp))
                            VerticalDivider(Modifier.fillMaxHeight())
                            Box(
                                modifier = Modifier.weight(0.60f).fillMaxHeight(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    "Select a conversation to start chatting",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        dashboardPane(Modifier.fillMaxSize())
                    }
                }
            }

            BackHandler(enabled = chat.openingConversationId != null) { chat.cancelPendingConversationOpen() }

            val privacyFeedbackScope = key(state.session) { rememberCoroutineScope() }
            val privacyPinSetMessage = stringResource(R.string.privacy_pin_set_success)
            PrivacyDialogs(
                state.session, privacy, sendOtp, foreground,
                settingsConfirmed = {
                    settingsConfirmed && privacy.reload == settingsReload &&
                        sendOtp.contentRevision.value.sensitiveVersion == dashboardSensitiveRevision &&
                        sendOtp.signalRState.value == signalRState && latestForeground == foreground &&
                        (sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session === state.session
                },
                onGrant = { grant, stillRequested -> acceptGrant(grant, stillRequested) },
                onExit = { returningAfterShow -> exitPrivacy(returningAfterShow) },
                onSetupSuccess = {
                    privacyFeedbackScope.launch {
                        if ((sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session === state.session) {
                            snackbar.showSnackbar(privacyPinSetMessage, duration = SnackbarDuration.Short)
                        }
                    }
                },
            )
            if (showLogoutConfirmation && !showNewChat && selectedChat == null) {
                LogoutConfirmationDialog(
                    darkTheme = darkTheme,
                    onCancel = { showLogoutConfirmation = false },
                    onConfirm = {
                        showLogoutConfirmation = false
                        sendOtp.confirmLogout(state.session)
                    }
                )
            }
        }
        is AuthenticationState.StorageRecovery -> StorageRecoveryScreen(padding, sendOtp, state.reason)
    }
}

@Composable
private fun LogoutConfirmationDialog(darkTheme: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val foregroundColor = if (darkTheme) colors.onSurface else ChatsCharcoal
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = if (darkTheme) colors.surfaceVariant else Color.White,
        titleContentColor = foregroundColor,
        textContentColor = colors.onSurfaceVariant,
        title = { Text(stringResource(R.string.login_logout_title)) },
        text = { Text(stringResource(R.string.login_logout_message)) },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = foregroundColor)
            ) {
                Text(stringResource(R.string.login_logout_cancel))
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
            ) {
                Text(stringResource(R.string.login_logout_action))
            }
        }
    )
}

@Composable
private fun SessionProgress(padding: PaddingValues, title: Int, darkTheme: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (darkTheme) colors.surface else Color.White)
            .padding(padding)
            .consumeWindowInsets(padding)
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = stringResource(title),
                color = if (darkTheme) colors.onSurface else ChatsCharcoal,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            CircularProgressIndicator(color = if (darkTheme) ChatsDarkAccent else ChatsTeal)
        }
    }
}

@Composable
private fun StorageRecoveryScreen(padding: PaddingValues, sendOtp: SendOtpViewModel, reason: Recovery) {
    val message = when (reason) {
        Recovery.Read -> R.string.login_session_read_error
        Recovery.Unusable -> R.string.login_session_unusable
        Recovery.Save -> R.string.login_session_save_error
        Recovery.Invalidate -> R.string.login_session_invalidation_error
    }
    val retry = when (reason) {
        Recovery.Read, Recovery.Unusable -> R.string.login_session_retry_read
        Recovery.Save -> R.string.login_session_retry_save
        Recovery.Invalidate -> R.string.login_session_retry_clear
    }
    LightAuthLayout(padding) {
        val colors = MaterialTheme.colorScheme
        Text(
            text = stringResource(R.string.login_session_recovery_title),
            modifier = Modifier.fillMaxWidth().semantics { heading() },
            color = colors.onBackground,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(message),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 28.dp),
            color = colors.onBackground.copy(alpha = 0.8f),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
        Button(
            onClick = sendOtp::retryStorage,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            shape = RoundedCornerShape(24.dp),
            elevation = null,
            colors = ButtonDefaults.buttonColors(containerColor = colors.primary, contentColor = colors.onPrimary)
        ) {
            Text(stringResource(retry), fontWeight = FontWeight.Medium)
        }
        if (reason != Recovery.Invalidate) {
            TextButton(
                onClick = sendOtp::discardStoredSession,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.primary)
            ) {
                Text(stringResource(R.string.login_session_discard))
            }
        }
    }
}
