/*
 * MainActivity routes Sandesh authentication and forwards foreground and clock events.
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
import android.view.WindowManager
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import com.example.sandesh.data.privacy.*
import com.example.sandesh.ui.chats.PrivacyUiState
import com.example.sandesh.ui.chats.PrivacyDialogs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.example.sandesh.data.conversations.ConversationActionResult
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.sandesh.data.messages.OfflineChatCache
import com.example.sandesh.data.auth.SecureSessionStore
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.ui.auth.CardBackground
import com.example.sandesh.ui.auth.LoginScreenLayout
import com.example.sandesh.ui.auth.MobileNumberScreen
import com.example.sandesh.ui.auth.OtpVerificationScreen
import com.example.sandesh.ui.auth.RoyalBlue
import com.example.sandesh.ui.auth.SecondaryText
import com.example.sandesh.ui.auth.SendOtpClient
import com.example.sandesh.ui.auth.SendOtpViewModel
import com.example.sandesh.ui.auth.SendOtpViewModel.AuthenticationState
import com.example.sandesh.ui.auth.SendOtpViewModel.Recovery
import com.example.sandesh.ui.auth.SendOtpViewModel.Validation
import com.example.sandesh.ui.auth.VerificationHeading
import com.example.sandesh.ui.chats.ChatListScreen
import com.example.sandesh.ui.chats.BlockedUsersScreen
import com.example.sandesh.ui.chats.rememberChatBlockControl
import com.example.sandesh.ui.chats.ChatScreen
import com.example.sandesh.ui.chats.ChatViewModel
import com.example.sandesh.ui.chats.observeParticipantActivity
import com.example.sandesh.ui.chats.MessageHistoryGateway
import com.example.sandesh.ui.chats.MessageMutationGateway
import com.example.sandesh.ui.chats.MessageSendGateway
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.ui.chats.NewChatScreen
import com.example.sandesh.ui.chats.NewChatUiState
import com.example.sandesh.ui.chats.NewChatViewModel
import com.example.sandesh.ui.theme.SandeshTheme

internal fun isExpandedChatLayout(widthDp: Int): Boolean = widthDp >= 840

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
        val defaultSystemBars = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = defaultSystemBars, navigationBarStyle = defaultSystemBars)
        val otpFlow = sendOtp
        val newChatFlow = ViewModelProvider(this)[NewChatViewModel::class.java]
        val chatFlow = ViewModelProvider(this)[ChatViewModel::class.java]
        setContent {
            val preferences = remember { LocalUiPreferences(applicationContext) }
            var darkTheme by remember { mutableStateOf(preferences.darkTheme()) }
            val state = otpFlow?.authenticationState
            val authenticated = state is AuthenticationState.Authenticated
            val effectiveDark = if (authenticated) darkTheme else true
            val showLightAuth = when (state) {
                null, is AuthenticationState.Unauthenticated, AuthenticationState.Authenticating -> true
                else -> false
            }
            LaunchedEffect(effectiveDark, showLightAuth) {
                val style = when {
                    // Older navigation bars use the dark scrim when dark icons are unavailable.
                    showLightAuth -> SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.BLACK)
                    effectiveDark -> defaultSystemBars
                    else -> SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            SandeshTheme(darkTheme = effectiveDark, dynamicColor = false) {
                val snackbar = remember { SnackbarHostState() }
                val signedOut = state as? AuthenticationState.Unauthenticated
                val notice = signedOut?.noticeRes?.let {
                    val message = stringResource(it)
                    if (signedOut?.cleanupIncomplete == true) {
                        "$message ${stringResource(R.string.login_session_cleanup_incomplete)}"
                    } else {
                        message
                    }
                }
                LaunchedEffect(notice) {
                    if (notice != null) snackbar.showSnackbar(notice)
                }
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = Color.Transparent,
                    snackbarHost = { SnackbarHost(snackbar) }
                ) { innerPadding ->
                    if (otpFlow != null && state != null) {
                        AuthenticationContent(
                            innerPadding, otpFlow, newChatFlow, chatFlow, state, foreground, lastInteraction,
                            protectScreen = { enabled -> if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) },
                            onInteraction = { lastInteraction = SystemClock.elapsedRealtime() },
                            darkTheme = darkTheme,
                            onToggleTheme = { darkTheme = !darkTheme; preferences.saveDarkTheme(darkTheme) }
                        )
                    } else {
                        LoginScreenLayout(innerPadding) {
                            Text("Backend URL is missing or invalid. Configure the release HTTPS origin and rebuild.", color = Color.White)
                        }
                    }
                }
            }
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
        val allowDevelopmentOtp = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
                origin == "http://localhost:5261"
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
        AuthenticationState.LoggingOut -> SessionProgress(padding, R.string.login_logout_progress)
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
            val latestInteraction by rememberUpdatedState(lastInteraction)
            val latestForeground by rememberUpdatedState(foreground)
            val latestProtection by rememberUpdatedState(protectScreen)
            fun exitPrivacy() {
                val grant = privacy.grant
                if (chat.selection?.isLocked == true) chat.closeConversation()
                PrivacyMemory.clear(state.session)
                privacy.grant = null
                if (grant != null) sendOtp.revokePrivacy(state.session, grant)
            }
            suspend fun acceptGrant(grant: PrivacyGrant): Boolean {
                if (!grant.valid() || !sendOtp.authorizePrivacy(state.session, grant.token) ||
                    !grant.valid() || (sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session !== state.session) {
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
                onDispose { exitPrivacy(); latestProtection(false) }
            }
            val protecting = privacy.grant != null || privacy.prompt != null || privacy.showSettings
            LaunchedEffect(protecting) { latestProtection(protecting) }
            LaunchedEffect(state.session, privacy.reload, contentRevision.sensitiveVersion, foreground, signalRState) {
                try { privacy.settings = PrivacyClient.settings(state.session) }
                catch (cancel: CancellationException) { throw cancel }
                catch (failure: PrivacyFailure) { if (failure.status == 401) sendOtp.onConversationUnauthorized(state.session) }
                catch (_: Exception) { /* Keep public chat usable offline. */ }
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
                if (signalRState != SessionSignalRConnectionState.Connected && privacy.grant != null) exitPrivacy()
            }
            // Android backgrounding is the native equivalent of the web pagehide privacy boundary.
            // Fail closed before private content can remain visible in Recents or after screen unlock.
            LaunchedEffect(foreground) {
                if (!foreground && privacy.grant != null) exitPrivacy()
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
            val historyGateway = remember(sendOtp) {
                MessageHistoryGateway { session, conversationId, pageNumber, pageSize ->
                    sendOtp.loadMessageHistory(
                        session, conversationId, pageNumber, pageSize
                    )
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
            LaunchedEffect(state.session, contentRevision) {
                chat.observeContentRevision(state.session, contentRevision)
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

            val status = when (state.validation) {
                Validation.Pending -> R.string.login_session_validation_pending
                Validation.Unavailable -> R.string.login_session_validation_unavailable
                Validation.Confirmed -> null
            }
            val sessionNotice = if (status != null) stringResource(status) else null

            val actionScope = rememberCoroutineScope()
            var chatAction by remember(state.session) { mutableStateOf<ConversationActionRequest?>(null) }
            var chatActionBusy by remember(state.session) { mutableStateOf(false) }
            var chatActionNotice by remember(state.session) { mutableStateOf<String?>(null) }
            val selectedChat = chat.selection
            LaunchedEffect(selectedChat) { if (selectedChat == null) chatAction = null }
            chatAction?.let { request ->
                ConversationActionDialog(request, onDismiss = { chatAction = null }, onConfirm = {
                    chatAction = null
                    if (!chatActionBusy && chat.selection?.conversationId == request.conversation.conversationId &&
                        (!request.conversation.isLocked || privacy.grant?.valid() == true) &&
                        signalRState == SessionSignalRConnectionState.Connected && !chat.history.fromCache && !chat.history.restricted) {
                        chatActionBusy = true
                        actionScope.launch {
                            try {
                                when (val result = sendOtp.performConversationAction(state.session, request.conversation.conversationId, request.action)) {
                                    ConversationActionResult.Success -> chatActionNotice = request.action.successMessage
                                    ConversationActionResult.Unauthorized -> sendOtp.onConversationUnauthorized(state.session)
                                    is ConversationActionResult.Failure -> chatActionNotice = result.message
                                }
                            } finally { dashboardRefresh++; chatActionBusy = false }
                        }
                    }
                })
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
                        onLogout = { showLogoutConfirmation = true },
                        onBlockedUsers = {
                            if (expandedLayout) chat.closeConversation()
                            showBlockedUsers = true
                        },
                        darkTheme = darkTheme,
                        onToggleTheme = onToggleTheme,
                        contactAlias = contactNames::get,
                        onUnauthorized = { sendOtp.onConversationUnauthorized(state.session) },
                        onNewChat = {
                            if (!showNewChat) {
                                if (expandedLayout) chat.closeConversation()
                                showNewChat = true
                            }
                        },
                        onConversationSelected = { conversation ->
                            val current = chat.selection
                            if (current == null || (expandedLayout && current.conversationId != conversation.conversationId)) {
                                chat.openConversation(
                                    state.session, conversation, historyGateway,
                                    privacyAuthorized = conversation.isLocked && privateAuthorized,
                                )
                            }
                        },
                        refreshKey = dashboardRefresh,
                        liveRevision = contentRevision.version,
                        sensitiveRevision = contentRevision.sensitiveVersion,
                        loadConversations = sendOtp::loadConversations,
                        performAction = sendOtp::performConversationAction,
                        highlightedConversationId = highlightedConversationId,
                        sessionNotice = sessionNotice,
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
                    val blockControl = rememberChatBlockControl(sendOtp, state.session, selectedChat,
                        available = (!selectedChat.isLocked || privateAuthorized) && !chat.history.restricted &&
                                (chat.history.loadedPage > 0 || chat.history.fromCache),
                        foreground = foreground,
                        connected = signalRState == SessionSignalRConnectionState.Connected,
                        revision = activity.presenceRevision)
                    BackHandler { if (!blockControl.busy) chat.closeConversation() }
                    val participantActivity = observeParticipantActivity(
                        sendOtp, state.session, chat, selectedChat, activity,
                        signalRState == SessionSignalRConnectionState.Connected, foreground,
                        typingAllowed = blockControl.canCompose,
                        privacyAuthorized = privateAuthorized,
                    )
                    val chatPane: @Composable (Modifier) -> Unit = { paneModifier ->
                        ChatScreen(
                        contentPadding = padding,
                        modifier = paneModifier,
                        session = state.session,
                        selection = selectedChat,
                        blockControl = blockControl,
                        privacyAuthorized = privateAuthorized,
                        setBlocked = { blocked -> sendOtp.setUserBlocked(state.session, selectedChat.participantId, blocked) },
                        contactAlias = contactNames.get(selectedChat.participantId),
                        onSaveContactAlias = { value ->
                            if (chat.selection == selectedChat && !chat.history.restricted && (!selectedChat.isLocked || privateAuthorized) &&
                                (sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session === state.session) {
                                contactNames.save(selectedChat.participantId, value)
                            } else false
                        },
                        onConversationAction = { chatAction = it },
                        conversationActionBusy = chatActionBusy || privacy.busy,
                        onPrivacyAction = if (privacy.settings != null) ({
                            if (privacy.settings?.pinConfigured == true) privacy.ask(if (selectedChat.isLocked) PrivacyOperation.Remove else PrivacyOperation.Lock, selectedChat.conversationId)
                            else privacy.ask(PrivacyOperation.Setup)
                        }) else null,
                        history = chat.history,
                        composer = chat.composer,
                        actions = chat.actions,
                        participantActivity = participantActivity,
                        receipts = activity.receipts,
                        connected = signalRState == SessionSignalRConnectionState.Connected,
                        onDraftChange = { value -> onInteraction(); chat.updateDraft(value) },
                        onSend = {
                            if (blockControl.canCompose) {
                                chat.submitComposer(sendGateway, mutationGateway, mediaGateway, attachmentTransferGateway)
                            }
                        },
                        mediaAuthorized = { sendOtp.canUseMedia(state.session) && chat.selection == selectedChat && !chat.history.restricted && (!selectedChat.isLocked || privateAuthorized) },
                        onAttachment = { if (blockControl.canCompose) chat.addAttachment(state.session, selectedChat.conversationId, it) },
                        onRemoveAttachment = chat::removeAttachment,
                        onLocation = { if (blockControl.canCompose) chat.setLocation(it) },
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

            PrivacyDialogs(state.session, privacy, sendOtp, onGrant = { acceptGrant(it) }, onExit = { exitPrivacy() })
            if (showLogoutConfirmation && !showNewChat && selectedChat == null) {
                LogoutConfirmationDialog(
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
private fun LogoutConfirmationDialog(onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = CardBackground,
        titleContentColor = Color.White,
        textContentColor = SecondaryText,
        title = { Text(stringResource(R.string.login_logout_title)) },
        text = { Text(stringResource(R.string.login_logout_message)) },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = SecondaryText)
            ) {
                Text(stringResource(R.string.login_logout_cancel))
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = RoyalBlue, contentColor = Color.White)
            ) {
                Text(stringResource(R.string.login_logout_action))
            }
        }
    )
}

@Composable
private fun SessionProgress(padding: PaddingValues, title: Int) {
    LoginScreenLayout(padding) {
        Text(
            text = stringResource(title),
            color = Color.White,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
        CircularProgressIndicator(color = RoyalBlue)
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
    LoginScreenLayout(padding) {
        VerificationHeading(
            title = stringResource(R.string.login_session_recovery_title),
            subtitle = stringResource(message)
        )
        Button(
            onClick = sendOtp::retryStorage,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = RoyalBlue, contentColor = Color.White)
        ) {
            Text(stringResource(retry))
        }
        if (reason != Recovery.Invalidate) {
            TextButton(
                onClick = sendOtp::discardStoredSession,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = SecondaryText)
            ) {
                Text(stringResource(R.string.login_session_discard))
            }
        }
    }
}
