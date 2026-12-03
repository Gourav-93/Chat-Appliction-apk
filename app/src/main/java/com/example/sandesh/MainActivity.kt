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
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.example.sandesh.data.preferences.LocalUiPreferences
import com.example.sandesh.data.preferences.LocalContactNames
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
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
import com.example.sandesh.ui.auth.DevelopmentOtpDialog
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

class MainActivity : ComponentActivity() {
    private val sendOtp by lazy { localSendOtpViewModel() }
    private var foreground by mutableStateOf(false)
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
            val authenticated = otpFlow?.authenticationState is AuthenticationState.Authenticated
            // Existing login screens have fixed dark backgrounds; keep their contrast intact.
            val effectiveDark = if (authenticated) darkTheme else true
            LaunchedEffect(effectiveDark) {
                val style = if (effectiveDark) SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            SandeshTheme(darkTheme = effectiveDark, dynamicColor = false) {
                val snackbar = remember { SnackbarHostState() }
                val state = otpFlow?.authenticationState
                val showMobileNumber = when {
                    otpFlow == null -> true
                    state is AuthenticationState.Unauthenticated || state == AuthenticationState.Authenticating ->
                        otpFlow.verificationNumber == null
                    else -> false
                }
                if (showMobileNumber) {
                    DisposableEffect(Unit) {
                        // Older navigation bars use the dark scrim when dark icons are unavailable.
                        val loginSystemBars = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.BLACK)
                        enableEdgeToEdge(statusBarStyle = loginSystemBars, navigationBarStyle = loginSystemBars)
                        onDispose {
                            enableEdgeToEdge(statusBarStyle = defaultSystemBars, navigationBarStyle = defaultSystemBars)
                        }
                    }
                }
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
                            innerPadding, otpFlow, newChatFlow, chatFlow, state, foreground,
                            darkTheme = darkTheme,
                            onToggleTheme = { darkTheme = !darkTheme; preferences.saveDarkTheme(darkTheme) }
                        )
                    } else {
                        MobileNumberScreen(contentPadding = innerPadding)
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
        val origin = appInfo.metaData?.getString("com.example.sandesh.SEND_OTP_ORIGIN") ?: return null
        val allowDevelopmentOtp = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
                origin == "http://localhost:5261"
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
                sendOtp.developmentOtp?.let { otp ->
                    DevelopmentOtpDialog(otp = otp, onDismiss = sendOtp::dismissDevelopmentOtp)
                }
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

            val selectedChat = chat.selection
            when {
                selectedChat != null -> {
                    BackHandler { chat.closeConversation() }
                    val participantActivity = observeParticipantActivity(
                        sendOtp, state.session, chat, selectedChat, activity,
                        signalRState == SessionSignalRConnectionState.Connected, foreground,
                    )
                    ChatScreen(
                        contentPadding = padding,
                        session = state.session,
                        selection = selectedChat,
                        contactAlias = contactNames.get(selectedChat.participantId),
                        onSaveContactAlias = { value ->
                            if (chat.selection == selectedChat && !chat.history.restricted && !selectedChat.isLocked &&
                                (sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session === state.session) {
                                contactNames.save(selectedChat.participantId, value)
                            } else false
                        },
                        history = chat.history,
                        composer = chat.composer,
                        actions = chat.actions,
                        participantActivity = participantActivity,
                        receipts = activity.receipts,
                        connected = signalRState == SessionSignalRConnectionState.Connected,
                        onDraftChange = chat::updateDraft,
                        onSend = { chat.submitComposer(sendGateway, mutationGateway, mediaGateway) },
                        mediaAuthorized = { sendOtp.canUseMedia(state.session) && chat.selection == selectedChat && !chat.history.restricted && !selectedChat.isLocked },
                        onAttachment = { chat.addAttachment(state.session, selectedChat.conversationId, it) },
                        onRemoveAttachment = chat::removeAttachment,
                        onLocation = chat::setLocation,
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
                        onBack = chat::closeConversation,
                        onRetry = chat::retry,
                        onLoadOlder = chat::loadOlder,
                    )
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
                else -> dashboardStateHolder.SaveableStateProvider(
                    key = "dashboard-${state.session.userId}"
                ) {
                    ChatListScreen(
                        contentPadding = padding,
                        session = state.session,
                        onLogout = { showLogoutConfirmation = true },
                        darkTheme = darkTheme,
                        onToggleTheme = onToggleTheme,
                        contactAlias = contactNames::get,
                        onUnauthorized = {
                            sendOtp.onConversationUnauthorized(state.session)
                        },
                        onNewChat = {
                            if (!showNewChat) showNewChat = true
                        },
                        onConversationSelected = { conversation ->
                            if (chat.selection == null) {
                                chat.openConversation(
                                    state.session, conversation, historyGateway
                                )
                            }
                        },
                        refreshKey = dashboardRefresh,
                        liveRevision = contentRevision.version,
                        sensitiveRevision = contentRevision.sensitiveVersion,
                        loadConversations = sendOtp::loadConversations,
                        highlightedConversationId = highlightedConversationId,
                        sessionNotice = sessionNotice,
                        signalRState = signalRState,
                    )
                }
            }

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
