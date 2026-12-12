// Renders conversation history, the composer, chat actions, and the Contact Info entry points.
package com.example.sandesh.ui.chats

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import com.example.sandesh.model.contactDisplayName
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.data.users.BlockResult
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.MessageReceipt
import com.example.sandesh.model.ReceiptLevel
import com.example.sandesh.model.receiptLevel
import com.example.sandesh.ui.maps.LocationMapSnapshots
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.cos
import kotlinx.coroutines.launch

private class TypingFooterAnchor(
    val session: SessionRecord,
    val conversationId: Int,
    val messageId: Int,
    val firstItemKey: Any,
    val firstItemOffset: Int,
    val viewportHeight: Int,
)

internal fun shouldAutoLoadOlder(
    firstVisibleItemIndex: Int,
    initialScrollComplete: Boolean,
    hasMore: Boolean,
    loading: Boolean,
    error: String?,
): Boolean = initialScrollComplete && firstVisibleItemIndex <= 2 && hasMore && !loading && error == null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatScreen(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    session: SessionRecord,
    selection: ChatSelection,
    blockControl: ChatBlockControl,
    setBlocked: suspend (Boolean) -> BlockResult<Boolean>,
    history: ChatHistoryState,
    composer: ComposerState,
    locationSend: LocationSendState?,
    actions: MessageActionState,
    participantActivity: ParticipantActivity,
    receipts: Map<Int, MessageReceipt>,
    connected: Boolean,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onDiscardDraft: () -> Unit,
    onSelectMessage: (ChatMessage) -> Unit,
    onDismissActions: () -> Unit,
    onReply: (ChatMessage) -> Unit,
    onCancelReply: () -> Unit,
    onEdit: (ChatMessage) -> Unit,
    onCancelEdit: () -> Unit,
    onMessageInfo: (ChatMessage) -> Unit,
    onRequestDelete: (ChatMessage, Boolean) -> Unit,
    onCancelDelete: () -> Unit,
    onConfirmDelete: () -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onLoadOlder: () -> Unit,
    mediaAuthorized: () -> Boolean,
    locationSnapshotsForeground: Boolean,
    locationMessageAuthorized: (ChatMessage) -> Boolean,
    onAttachment: (com.example.sandesh.data.attachments.AttachmentDraft) -> Unit,
    onRemoveAttachment: (String) -> Unit,
    onSendLocation: (com.example.sandesh.model.SharedLocation) -> Boolean,
    onRetryLocation: () -> Unit,
    onDismissLocation: () -> Unit,
    privacyAuthorized: Boolean = false,
    contactAlias: String? = null,
    onSaveContactAlias: (String) -> Boolean = { false },
    onConversationAction: (ConversationActionRequest) -> Unit = {},
    onPrivacyAction: (() -> Unit)? = null,
    conversationActionBusy: Boolean = false,
    contactActionsArchived: Boolean = selection.isArchived,
    contactInfoAuthorized: () -> Boolean,
) {
    val canShowContactInfo = contactInfoAuthorized() && !history.restricted &&
        (!selection.isLocked || privacyAuthorized) && !history.isLoading && (history.loadedPage > 0 || history.fromCache)
    var contactInfoOwner by remember(session, canShowContactInfo) {
        mutableStateOf<ChatSelection?>(null, referentialEqualityPolicy())
    }
    var showChatMenu by remember(session, selection, canShowContactInfo) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    fun openContactInfo() {
        if (!canShowContactInfo || !contactInfoAuthorized()) return
        focusManager.clearFocus(force = true)
        keyboard?.hide()
        contactInfoOwner = selection
    }

    fun closeContactInfo() {
        if (contactInfoOwner === selection) contactInfoOwner = null
    }

    val displayName = contactDisplayName(selection.participantName, selection.participantMobileNumber, contactAlias)
    var mediaBusy by remember(session, selection.conversationId) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    // Protected chats never request third-party tiles for their message coordinates.
    val locationSnapshots = remember(session, selection.conversationId, selection.isLocked, history.restricted) {
        if (selection.isLocked || history.restricted) null else LocationMapSnapshots()
    }
    DisposableEffect(locationSnapshots) {
        onDispose { locationSnapshots?.close() }
    }
    val coroutineScope = rememberCoroutineScope()
    val canChangeBlock = canShowContactInfo && connected && !history.fromCache &&
            blockControl.blocked != null && !blockControl.busy && !composer.sending && !mediaBusy && !actions.busy
    blockControl.pending?.takeIf { canChangeBlock }?.let { desired ->
        BlockConfirmation(displayName, desired, onCancel = { blockControl.pending = null }, onConfirm = confirm@{
            if (blockControl.busy || blockControl.pending != desired) return@confirm
            blockControl.pending = null
            blockControl.busy = true
            blockControl.error = null
            coroutineScope.launch {
                try {
                    when (val result = setBlocked(desired)) {
                        is BlockResult.Success -> blockControl.blocked = result.value
                        is BlockResult.Failure -> { blockControl.blocked = null; blockControl.error = result.message }
                        BlockResult.Unauthorized -> blockControl.blocked = null
                    }
                } finally { blockControl.busy = false; blockControl.refresh++ }
            }
        })
    }
    LaunchedEffect(canChangeBlock) { if (!canChangeBlock) blockControl.pending = null }
    LaunchedEffect(blockControl.canCompose) { if (!blockControl.canCompose) mediaBusy = false }
    val context = LocalContext.current
    val clipboard = remember(context) {
        context.getSystemService(android.content.ClipboardManager::class.java)
    }
    val scrollCompleteState = if (selection.isLocked) remember(selection.conversationId) { mutableStateOf(false) }
    else rememberSaveable(selection.conversationId) { mutableStateOf(false) }
    var initialScrollComplete by scrollCompleteState
    val previousIdState = if (selection.isLocked) remember(selection.conversationId) { mutableStateOf<Int?>(null) }
    else rememberSaveable(selection.conversationId) { mutableStateOf<Int?>(null) }
    var previousLastId by previousIdState
    var pendingJumpId by remember(session, selection.conversationId) { mutableStateOf<Int?>(null) }
    var highlightedMessageId by remember(session, selection.conversationId) { mutableStateOf<Int?>(null) }
    var replyScrollJob by remember(session, selection.conversationId) { mutableStateOf<Job?>(null) }
    var typingAnchor by remember(session, selection.conversationId) { mutableStateOf<TypingFooterAnchor?>(null) }

    LaunchedEffect(history.messages.lastOrNull()?.id, history.isLoading) {
        val last = history.messages.lastOrNull()
        if (!history.isLoading && last != null) {
            val nearBottom = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let {
                it >= listState.layoutInfo.totalItemsCount - 3
            } ?: true
            val shouldScroll = !initialScrollComplete || (previousLastId != last.id &&
                    (nearBottom || last.senderId.equals(session.userId, ignoreCase = true)))
            previousLastId = last.id
            if (shouldScroll) {
                typingAnchor = null
                val prefixItems =
                    (if (history.hasMore || history.isLoadingOlder) 1 else 0) +
                            (if (history.error != null) 1 else 0)
                listState.scrollToItem(prefixItems + history.messages.lastIndex)
                initialScrollComplete = true
            }
        }
    }

    fun jumpToMessage(id: Int) {
        // A reply owns the next scroll as soon as it is requested, even before its animation starts.
        typingAnchor = null
        val index = history.messages.indexOfFirst { it.id == id }
        if (index < 0) {
            if (history.hasMore && !history.isLoadingOlder) {
                pendingJumpId = id
                onLoadOlder()
            } else {
                android.widget.Toast.makeText(context, "Original message is unavailable.", android.widget.Toast.LENGTH_SHORT).show()
            }
            return
        }
        // Date separators share their message item. The typing footer sits outside the list.
        val prefix = (if (history.hasMore || history.isLoadingOlder) 1 else 0) + (if (history.error != null) 1 else 0)
        replyScrollJob = coroutineScope.launch {
            listState.animateScrollToItem(prefix + index)
            highlightedMessageId = id
            delay(1_400L)
            if (highlightedMessageId == id) highlightedMessageId = null
        }
    }

    LaunchedEffect(history.messages.map { it.id }, history.hasMore, history.isLoadingOlder, pendingJumpId) {
        val target = pendingJumpId ?: return@LaunchedEffect
        if (history.messages.any { it.id == target }) {
            pendingJumpId = null
            jumpToMessage(target)
        } else if (history.hasMore && !history.isLoadingOlder && history.error == null) {
            onLoadOlder()
        } else if (!history.hasMore && !history.isLoadingOlder) {
            pendingJumpId = null
            android.widget.Toast.makeText(context, "Original message is unavailable.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(listState, history.hasMore, history.isLoadingOlder, history.isLoading, initialScrollComplete) {
        snapshotFlow { listState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { first ->
                if (shouldAutoLoadOlder(
                        first, initialScrollComplete, history.hasMore,
                        history.isLoadingOlder || history.isLoading, history.error,
                    )
                ) onLoadOlder()
            }
    }
    val canRunConversationActions = connected && !history.fromCache && !history.isLoading && !history.isLoadingOlder &&
        !conversationActionBusy && !composer.sending && !mediaBusy && !actions.busy && !blockControl.busy
    // Block status represents isBlockedByMe; an unknown status must never enable messaging.
    val blockedByMe = blockControl.blocked == true
    val canUnblock = blockedByMe && canChangeBlock && !conversationActionBusy
    val canDeleteBlockedChat = blockedByMe && canShowContactInfo && canRunConversationActions
    fun requestUnblock() {
        if (canUnblock) blockControl.pending = false
    }

    fun requestDeleteBlockedChat() {
        if (!canDeleteBlockedChat) return
        val conversation = ConversationSummary(
            conversationId = selection.conversationId,
            otherUserId = selection.participantId,
            otherUserName = selection.participantName,
            otherUserMobileNumber = selection.participantMobileNumber,
            lastMessage = null,
            lastMessageAt = null,
            lastMessageSenderId = null,
            unreadCount = 0,
            isLocked = selection.isLocked,
            isArchived = contactActionsArchived,
        )
        onConversationAction(ConversationActionRequest(conversation, ConversationAction.DeleteForMe, displayName))
    }

    if (contactInfoOwner === selection && canShowContactInfo) {
        ContactDetailsPage(
            selection = selection.copy(isArchived = contactActionsArchived),
            alias = contactAlias,
            session = session,
            history = history,
            connected = connected,
            ownsContact = contactInfoAuthorized,
            authorized = mediaAuthorized,
            onSave = onSaveContactAlias,
            onDismiss = ::closeContactInfo,
            onJump = { id ->
                closeContactInfo()
                if (contactInfoAuthorized()) jumpToMessage(id)
            },
            onLoadOlder = onLoadOlder,
            onRetry = onRetry,
            actionsEnabled = canRunConversationActions,
            onAction = { request ->
                closeContactInfo()
                onConversationAction(request)
            },
            onPrivacy = onPrivacyAction?.let { openPrivacy ->
                {
                    if (canRunConversationActions && contactInfoAuthorized()) {
                        closeContactInfo()
                        openPrivacy()
                    }
                }
            },
            blocked = blockControl.blocked,
            blockEnabled = canChangeBlock,
            onBlock = {
                if (canChangeBlock && contactInfoAuthorized()) {
                    blockControl.blocked?.let { blocked ->
                        closeContactInfo()
                        blockControl.pending = !blocked
                    }
                }
            },
        )
    }
    val scheme = MaterialTheme.colorScheme
    val darkTheme = scheme.surface.luminance() < 0.5f
    val headerColor = if (darkTheme) scheme.surface else Color.White
    val headerContentColor = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val onlineColor = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val messageAreaColor = if (darkTheme) scheme.background else Color(0xFFEDF6F3)

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                // Android 7 uses light navigation buttons even in the light app theme.
                if (!darkTheme && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                    drawRect(ChatsCharcoal)
                    drawRect(headerColor, size = Size(size.width, contentPadding.calculateTopPadding().toPx()))
                } else {
                    drawRect(headerColor)
                }
            }
            // The outer scaffold supplies the system bar insets. Consume them before applying the IME inset.
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding)
            .imePadding(),
        topBar = {
            Column {
                TopAppBar(
                    expandedHeight = 56.dp,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = headerColor,
                        titleContentColor = headerContentColor,
                        navigationIconContentColor = headerContentColor,
                        actionIconContentColor = headerContentColor,
                    ),
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clickable(
                                    enabled = canShowContactInfo,
                                    onClickLabel = stringResource(R.string.chat_open_contact_info),
                                    onClick = ::openContactInfo,
                                ),
                        ) {
                            ParticipantAvatar(displayName, darkTheme)
                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                Text(
                                    text = displayName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                val presence = participantActivity.presence
                                val onlineStatus = "Online"
                                val subtitle = when {
                                    history.restricted || (selection.isLocked && !privacyAuthorized) -> null
                                    history.fromCache -> "Offline - saved history"
                                    !connected -> "Live connection unavailable"
                                    presence?.isOnline == true -> onlineStatus
                                    presence?.isOnline == false -> presence.lastSeenAt?.let { raw ->
                                        parseLastSeenDate(raw)?.let { date ->
                                            "Last seen " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(date)
                                        }
                                    } ?: "Offline"
                                    else -> null // null means unavailable or hidden by backend privacy
                                }
                                (subtitle ?: selection.participantMobileNumber)?.let {
                                    Text(
                                        text = it,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (subtitle == onlineStatus) onlineColor else scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        if (canShowContactInfo) Box {
                            val optionsLabel = stringResource(R.string.chat_options)
                            val anchorSize = 48.dp
                            IconButton(
                                onClick = { showChatMenu = true },
                                modifier = Modifier.size(anchorSize).semantics { contentDescription = optionsLabel },
                            ) {
                                Canvas(Modifier.size(24.dp)) {
                                    for (dot in -1..1) {
                                        drawCircle(
                                            color = headerContentColor,
                                            radius = 1.6.dp.toPx(),
                                            center = Offset(center.x, center.y + dot * 6.dp.toPx()),
                                        )
                                    }
                                }
                            }
                            val density = LocalDensity.current
                            val windowWidth = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
                            val preferredWidth = 192.dp * density.fontScale.coerceIn(1f, 1.35f)
                            val menuWidth = minOf(preferredWidth, (windowWidth - 16.dp).coerceAtLeast(anchorSize))
                            val itemPadding = PaddingValues(horizontal = 12.dp)
                            val unblock = blockControl.blocked == true
                            val blockActionColor = if (unblock) onlineColor else scheme.error
                            DropdownMenu(
                                expanded = showChatMenu,
                                onDismissRequest = { showChatMenu = false },
                                // Align the trailing edges in both layout directions.
                                offset = DpOffset(x = anchorSize - menuWidth, y = 0.dp),
                                modifier = Modifier.width(menuWidth),
                                shape = RoundedCornerShape(16.dp),
                                containerColor = if (darkTheme) ChatsCharcoal else Color.White,
                                tonalElevation = 0.dp,
                                shadowElevation = 4.dp,
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.contact_info_title)) },
                                    leadingIcon = { ChatsIcon(ChatsGlyph.User) },
                                    colors = MenuDefaults.itemColors(
                                        textColor = headerContentColor,
                                        leadingIconColor = onlineColor,
                                    ),
                                    contentPadding = itemPadding,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    onClick = { showChatMenu = false; openContactInfo() },
                                )
                                HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = scheme.outlineVariant)
                                DropdownMenuItem(
                                    text = { Text(if (unblock) "Unblock user" else "Block user") },
                                    leadingIcon = { ChatsIcon(if (unblock) ChatsGlyph.Unlock else ChatsGlyph.Blocked) },
                                    colors = MenuDefaults.itemColors(
                                        textColor = blockActionColor,
                                        leadingIconColor = blockActionColor,
                                    ),
                                    contentPadding = itemPadding,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    enabled = canChangeBlock,
                                    onClick = { showChatMenu = false; blockControl.pending = blockControl.blocked == false },
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        val backLabel = stringResource(R.string.chat_back)
                        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.size(48.dp).semantics { contentDescription = backLabel },
                        ) {
                            Canvas(Modifier.size(24.dp)) {
                                val unit = size.width / 24f
                                val stroke = 1.8f * unit
                                val tip = Offset((if (rtl) 18f else 6f) * unit, 12f * unit)
                                drawLine(headerContentColor, Offset(6f * unit, tip.y), Offset(18f * unit, tip.y), stroke, StrokeCap.Round)
                                drawLine(headerContentColor, tip, Offset(12f * unit, 6f * unit), stroke, StrokeCap.Round)
                                drawLine(headerContentColor, tip, Offset(12f * unit, 18f * unit), stroke, StrokeCap.Round)
                            }
                        }
                    },
                )
                participantActivity.error?.takeIf {
                    connected && !history.fromCache && !history.restricted && (!selection.isLocked || privacyAuthorized)
                }?.let { error ->
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            error,
                            modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = participantActivity.retry) {
                            Text("Retry activity updates")
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (!history.restricted && (!selection.isLocked || privacyAuthorized)) {
                if (!blockControl.canCompose) {
                    BlockedComposer(
                        control = blockControl,
                        connected = connected && !history.fromCache,
                        darkTheme = darkTheme,
                        canDelete = canDeleteBlockedChat,
                        canUnblock = canUnblock,
                        onDelete = ::requestDeleteBlockedChat,
                        onUnblock = ::requestUnblock,
                    )
                } else Column(Modifier.background(messageAreaColor)) {
                    locationSend?.let { state ->
                        val canRetryLocation = connected && !history.fromCache && history.loadedPage > 0 &&
                            !composer.sending && !composer.uncertain && composer.editingMessageId == null &&
                            composer.attachments.isEmpty() && !mediaBusy && !conversationActionBusy
                        LocationSendFeedback(
                            state = state,
                            canRetry = canRetryLocation,
                            onRetry = { if (!mediaBusy) onRetryLocation() },
                            onDismiss = onDismissLocation,
                        )
                    }
                    key(session, selection.conversationId) {
                        MediaComposerTools(session, selection.conversationId, composer,
                            enabled = connected && !history.fromCache && history.loadedPage > 0 && !composer.sending && composer.editingMessageId == null,
                            busy = mediaBusy, onBusy = { mediaBusy = it }, authorized = { blockControl.canCompose && mediaAuthorized() },
                            onAttachment = onAttachment, onRemove = onRemoveAttachment,
                            locationSendPending = locationSend != null, onSendLocation = onSendLocation,
                            recipientName = displayName, darkTheme = darkTheme,
                        ) { mediaActions, draftControls, attachmentPreview ->
                            MessageComposer(
                                state = composer,
                                canSend = connected && !history.fromCache && history.loadedPage > 0 &&
                                    !composer.sending && locationSend?.sending != true && !mediaBusy &&
                                    (composer.text.isNotBlank() || composer.attachments.isNotEmpty()),
                                connected = connected,
                                darkTheme = darkTheme,
                                mediaActions = mediaActions,
                                draftControls = draftControls,
                                attachmentPreview = attachmentPreview,
                                onValueChange = onDraftChange,
                                onSend = onSend,
                                onDiscardDraft = onDiscardDraft,
                                onCancelReply = onCancelReply,
                                onCancelEdit = onCancelEdit,
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .background(messageAreaColor),
        ) {
            val horizontalPadding = 12.dp
            val typingFooterHeight = 32.dp
            val footerHeightPx = with(LocalDensity.current) { typingFooterHeight.roundToPx() }
            val historyHeightPx = constraints.maxHeight
            val latestMessageId = history.messages.lastOrNull()?.id
            val nearLatestMessage by remember(listState, latestMessageId, historyHeightPx, footerHeightPx) {
                derivedStateOf {
                    val layout = listState.layoutInfo
                    val latest = layout.visibleItemsInfo.lastOrNull { it.key == latestMessageId }
                    // Use the same cutoff before and after reserving footer space so the resize cannot hide the bubble.
                    val endWithFooter = historyHeightPx - layout.beforeContentPadding - footerHeightPx
                    latest != null && latest.offset < endWithFooter &&
                            latest.offset + latest.size <= endWithFooter + 2 * footerHeightPx
                }
            }
            val typingEligible = participantActivity.typing && connected && !history.fromCache &&
                    !history.restricted && (!selection.isLocked || privacyAuthorized) && blockControl.canCompose &&
                    !history.isLoading && history.loadedPage > 0 && historyHeightPx >= 2 * footerHeightPx &&
                    (latestMessageId != null || history.error == null)
            var showTypingFooter by remember(session, selection.conversationId, typingEligible) { mutableStateOf(false) }
            var anchorRejected by remember(session, selection.conversationId, typingEligible, latestMessageId) {
                mutableStateOf(false)
            }
            val latestHistoryHeightPx by rememberUpdatedState(historyHeightPx)
            val latestNearMessage by rememberUpdatedState(nearLatestMessage)
            val currentSession by rememberUpdatedState(session)
            val currentConversationId by rememberUpdatedState(selection.conversationId)
            val currentHistory by rememberUpdatedState(history)
            val currentTypingEligible by rememberUpdatedState(typingEligible)

            fun canAnchor(messageId: Int) = currentTypingEligible && initialScrollComplete &&
                    previousLastId == messageId && currentHistory.messages.lastOrNull()?.id == messageId &&
                    !currentHistory.isLoading && !currentHistory.isLoadingOlder && pendingJumpId == null &&
                    replyScrollJob?.isActive != true && highlightedMessageId == null && !listState.isScrollInProgress

            fun firstVisibleKey() = listState.layoutInfo.visibleItemsInfo
                .firstOrNull { it.index == listState.firstVisibleItemIndex }?.key

            LaunchedEffect(session, selection.conversationId, typingEligible, latestMessageId) {
                if (!typingEligible || latestMessageId == null) {
                    typingAnchor = null
                    showTypingFooter = typingEligible
                    return@LaunchedEffect
                }

                fun atBottom() = !listState.canScrollForward &&
                        listState.layoutInfo.visibleItemsInfo.lastOrNull()?.key == latestMessageId

                snapshotFlow {
                    typingAnchor != null || latestNearMessage ||
                        (atBottom() && (showTypingFooter || (!anchorRejected && canAnchor(latestMessageId))))
                }.collect { show ->
                    if (show == showTypingFooter) return@collect
                    // Save the old viewport and anchor before the footer reduces the list height.
                    if (show && !anchorRejected && atBottom() && canAnchor(latestMessageId)) {
                        firstVisibleKey()?.let { key ->
                            typingAnchor = TypingFooterAnchor(
                                session, selection.conversationId, latestMessageId, key,
                                listState.firstVisibleItemScrollOffset, listState.layoutInfo.viewportSize.height,
                            )
                        }
                    }
                    showTypingFooter = show
                }
            }

            val anchor = typingAnchor
            LaunchedEffect(anchor, footerHeightPx) {
                if (anchor == null) return@LaunchedEffect
                fun ownsAnchor() = typingAnchor === anchor && currentSession === anchor.session &&
                        currentConversationId == anchor.conversationId && showTypingFooter &&
                        canAnchor(anchor.messageId) && firstVisibleKey() == anchor.firstItemKey &&
                        listState.firstVisibleItemScrollOffset == anchor.firstItemOffset

                try {
                    // Keep visibility independent of this wait. Drop the request if layout stalls or scrolling takes over.
                    val measuredHeight = withTimeoutOrNull(160L) {
                        snapshotFlow {
                            val height = listState.layoutInfo.viewportSize.height
                            when {
                                !ownsAnchor() -> 0
                                height < anchor.viewportHeight && height <= latestHistoryHeightPx - footerHeightPx -> height
                                else -> null
                            }
                        }.first { it != null }
                    }
                    if (measuredHeight != null && measuredHeight > 0 && ownsAnchor()) {
                        if (listState.canScrollForward) {
                            listState.scrollBy((anchor.viewportHeight - measuredHeight).toFloat())
                        }
                    } else if (typingAnchor === anchor) {
                        // Avoid rearming from the footer's own resize after a rejected adjustment.
                        anchorRejected = true
                    }
                } finally {
                    if (typingAnchor === anchor) typingAnchor = null
                }
            }
            val footerSpace = if (showTypingFooter) typingFooterHeight else 0.dp

            when {
                history.isLoading -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center),
                )
                history.restricted -> ChatStatus(
                    message = history.error
                        ?: stringResource(R.string.chat_restricted),
                    action = null,
                    modifier = Modifier.align(Alignment.Center),
                )
                history.error != null && history.messages.isEmpty() -> ChatStatus(
                    message = history.error,
                    action = onRetry,
                    modifier = Modifier.align(Alignment.Center),
                )
                history.messages.isEmpty() -> Box(
                    modifier = Modifier.fillMaxSize().padding(bottom = footerSpace),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ChatStatus(message = stringResource(R.string.chat_empty), action = null)
                        if (blockedByMe && (!selection.isLocked || privacyAuthorized)) {
                            BlockedChatEvent(
                                blockControl.blockedAt, null, darkTheme, canUnblock, ::requestUnblock,
                            )
                        }
                    }
                }
                else -> {
                    val currentUserId = session.userId
                    // Leave a gutter opposite the bubble, including in split-screen and narrow windows.
                    val availableWidth = (maxWidth - horizontalPadding * 2f).coerceAtLeast(0.dp)
                    val bubbleMaxWidth = (availableWidth * 0.86f).coerceAtMost(320.dp)
                    val imagePreviewWidth = availableWidth * 0.65f
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(bottom = footerSpace),
                        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (history.hasMore || history.isLoadingOlder) {
                            item(key = "load-older") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (history.isLoadingOlder) {
                                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                    } else {
                                        Button(onClick = onLoadOlder) {
                                            Text(stringResource(R.string.chat_load_older))
                                        }
                                    }
                                }
                            }
                        }

                        if (history.error != null) {
                            item(key = "history-error") {
                                ChatStatus(
                                    message = history.error,
                                    action = onRetry,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }

                        itemsIndexed(
                            items = history.messages,
                            key = { _, message -> message.id },
                        ) { index, message ->
                            val date = messageDateLabel(message.sentAt)
                            val previousDate = history.messages
                                .getOrNull(index - 1)
                                ?.sentAt
                                ?.let(::messageDateLabel)
                            if (date != previousDate) {
                                DateSeparator(date, darkTheme)
                            }
                            val requestLocationSnapshot = if (locationSnapshots != null && locationSnapshotsForeground &&
                                connected && !history.fromCache && message.location != null && !message.isDeletedForEveryone
                            ) {
                                val visible by remember(listState, message.id) {
                                    derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.key == message.id } }
                                }
                                visible
                            } else false
                            MessageBubble(
                                message = message,
                                highlighted = highlightedMessageId == message.id,
                                receipt = receipts[message.id],
                                outgoing = message.senderId.equals(currentUserId, ignoreCase = true),
                                darkTheme = darkTheme,
                                maxWidth = bubbleMaxWidth,
                                imagePreviewWidth = imagePreviewWidth,
                                onLongClick = { if (!mediaBusy) onSelectMessage(message) },
                                session = session, connected = connected, mediaAuthorized = mediaAuthorized,
                                locationSnapshots = locationSnapshots,
                                requestLocationSnapshot = requestLocationSnapshot,
                                locationAuthorized = { locationMessageAuthorized(message) },
                                onReplyClick = message.replyToMessageId?.let { replyId ->
                                    ({ jumpToMessage(replyId) })
                                },
                            )
                            // Keep the block event with the latest item without adding a history index or message.
                            if (index == history.messages.lastIndex && blockedByMe && (!selection.isLocked || privacyAuthorized)) {
                                BlockedChatEvent(
                                    blockControl.blockedAt, date, darkTheme, canUnblock, ::requestUnblock,
                                )
                            }
                        }
                    }
                }
            }
            if (showTypingFooter) {
                TypingIndicator(
                    displayName = displayName,
                    darkTheme = darkTheme,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .height(typingFooterHeight)
                        .padding(start = horizontalPadding, bottom = 4.dp),
                )
            }
        }
    }

    actions.selected?.let { message ->
        MessageActionsDialog(
            message = message,
            currentUserId = session.userId,
            connected = connected,
            onDismiss = onDismissActions,
            composerAllowed = blockControl.canCompose,
            onReply = { if (blockControl.canCompose) onReply(message) },
            onCopy = {
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Message", message.text))
                android.widget.Toast.makeText(context, "Message copied", android.widget.Toast.LENGTH_SHORT).show()
                onDismissActions()
            },
            onEdit = { if (blockControl.canCompose) onEdit(message) },
            onInfo = { onMessageInfo(message) },
            onDeleteForMe = { onRequestDelete(message, false) },
            onDeleteForEveryone = { onRequestDelete(message, true) },
        )
    }
    actions.deleteConfirmation?.let { confirmation ->
        DeleteMessageDialog(confirmation, actions.busy, actions.error, onCancelDelete, onConfirmDelete)
    }
    actions.infoMessageId?.let { id ->
        history.messages.firstOrNull { it.id == id }?.let { message ->
            MessageInfoDialog(message, receipts[id], onDismissActions)
        }
    }
}

@Composable
internal fun ParticipantAvatar(
    name: String,
    darkTheme: Boolean,
    lightContentColor: Color = ChatsCharcoal,
    large: Boolean = false,
) {
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    val scheme = MaterialTheme.colorScheme
    val background = when {
        !darkTheme -> ChatsMint
        large -> scheme.surfaceContainerHighest
        else -> scheme.primaryContainer
    }
    val foreground = when {
        !darkTheme -> lightContentColor
        large -> ChatsDarkAccent
        else -> scheme.onPrimaryContainer
    }
    Box(
        modifier = Modifier
            .size(if (large) 104.dp else 40.dp)
            .clearAndSetSemantics { }
            .clip(CircleShape)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initial,
            color = foreground,
            style = if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun BlockedChatEvent(
    blockedAt: String?,
    precedingDateLabel: String?,
    darkTheme: Boolean,
    enabled: Boolean,
    onUnblock: () -> Unit,
) {
    val blockedDate = remember(blockedAt) { blockedAt?.let { parseServerDate(it) } }
    if (blockedDate != null) {
        val label = messageDateLabel(blockedDate)
        if (label != precedingDateLabel) DateSeparator(label, darkTheme)
    }
    BlockedChatNotice(darkTheme, enabled, onUnblock)
    if (blockedDate != null) {
        Text(
            text = messageTimeLabel(blockedDate),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DateSeparator(label: String, darkTheme: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = if (darkTheme) scheme.surfaceVariant else Color.White,
            contentColor = if (darkTheme) scheme.onSurfaceVariant else ChatsCharcoal,
        ) {
            Text(
                text = label,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun TypingIndicator(displayName: String, darkTheme: Boolean, modifier: Modifier = Modifier) {
    val description = stringResource(R.string.chat_participant_typing, displayName)
    val dotColor = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val transition = rememberInfiniteTransition(label = "typingDots")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 1_050, easing = LinearEasing)),
        label = "typingPhase",
    )
    Surface(
        modifier = modifier.semantics { contentDescription = description },
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 5.dp, bottomEnd = 16.dp),
        color = if (darkTheme) MaterialTheme.colorScheme.surface else Color.White,
    ) {
        Canvas(Modifier.padding(horizontal = 10.dp, vertical = 6.dp).size(width = 34.dp, height = 16.dp)) {
            // Read the phase only during drawing. All three dots stay visible with animations disabled.
            val cycle = phase.value
            repeat(3) { index ->
                val pulse = (1f + cos((cycle - index / 3f) * (2f * PI.toFloat()))) / 2f
                drawCircle(
                    color = dotColor,
                    radius = 2.5.dp.toPx(),
                    center = Offset(center.x + (index - 1) * 10.dp.toPx(), center.y - pulse * 2.dp.toPx()),
                    alpha = 0.72f + pulse * 0.28f,
                )
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessage,
    highlighted: Boolean,
    outgoing: Boolean,
    darkTheme: Boolean,
    maxWidth: Dp,
    imagePreviewWidth: Dp,
    receipt: MessageReceipt?,
    onLongClick: () -> Unit,
    onReplyClick: (() -> Unit)?,
    session: SessionRecord,
    connected: Boolean,
    mediaAuthorized: () -> Boolean,
    locationSnapshots: LocationMapSnapshots?,
    requestLocationSnapshot: Boolean,
    locationAuthorized: () -> Boolean,
) {
    val scheme = MaterialTheme.colorScheme
    val bubbleColor = when {
        // Tint highlights while keeping the message, metadata, and receipt colors legible.
        highlighted && darkTheme -> ChatsTeal.copy(alpha = 0.25f).compositeOver(scheme.background)
        highlighted -> ChatsTeal.copy(alpha = 0.10f).compositeOver(if (outgoing) ChatsMint else Color.White)
        // This surface keeps the existing blue read receipt legible in dark mode.
        darkTheme && outgoing -> scheme.surfaceVariant
        darkTheme -> scheme.surface
        outgoing -> ChatsMint
        else -> Color.White
    }
    val bubbleTextColor = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val metadataColor = if (darkTheme) scheme.onSurfaceVariant else ChatsCharcoal.copy(alpha = 0.72f)
    val insetColor = when {
        darkTheme -> scheme.background
        outgoing -> Color.White.copy(alpha = 0.65f)
        else -> ChatsMint.copy(alpha = 0.55f)
    }
    val displayText = when {
        message.isDeletedForEveryone -> stringResource(R.string.chat_message_deleted)
        message.text.isNotBlank() -> message.text
        else -> stringResource(R.string.chat_message_unsupported)
    }
    val imageOnly = !message.isDeletedForEveryone && message.text.isBlank() && message.location == null &&
        message.replyPreview == null && message.editedAt.isNullOrBlank() &&
        message.attachments.isNotEmpty() && message.attachments.all { it.isImage }
    val imageOwnsMetadata = imageOnly && message.attachments.size == 1
    val receiptLevel = if (outgoing && !message.isDeletedForEveryone) message.receiptLevel(receipt) else null
    val timestamp = messageTimeLabel(message.sentAt)
    val imageMetadata: (@Composable (Boolean) -> Unit)? = if (imageOwnsMetadata) {
        { onImage -> MessageMetadata(timestamp, receiptLevel, metadataColor, onImage = onImage) }
    } else null
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (outgoing) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = maxWidth)
                .combinedClickable(
                    onClick = {},
                    onLongClick = { if (!message.isDeletedForEveryone) onLongClick() },
                ),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (outgoing) 16.dp else 5.dp,
                bottomEnd = if (outgoing) 5.dp else 16.dp,
            ),
            color = bubbleColor,
            contentColor = bubbleTextColor,
        ) {
            Column(
                modifier = if (imageOnly) Modifier.padding(if (highlighted) 5.dp else 3.dp)
                else Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                message.replyPreview?.takeIf { !message.isDeletedForEveryone }?.let { preview ->
                    Surface(
                        onClick = { onReplyClick?.invoke() },
                        enabled = onReplyClick != null,
                        color = insetColor,
                        contentColor = bubbleTextColor,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    ) {
                        Column(Modifier.padding(8.dp)) {
                            preview.senderName?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (darkTheme) ChatsDarkAccent else ChatsCharcoal,
                                )
                            }
                            Text(
                                preview.text.ifBlank { preview.kind ?: "Message unavailable" },
                                maxLines = 2,
                                style = MaterialTheme.typography.bodySmall,
                                color = metadataColor,
                            )
                        }
                    }
                }
                MediaMessageContent(
                    message, session, connected, mediaAuthorized,
                    inlineCardColor = insetColor, darkTheme = darkTheme, onMessageLongClick = onLongClick,
                    imageMetadata = imageMetadata, imagePreviewWidth = imagePreviewWidth,
                    locationSnapshots = locationSnapshots, requestLocationSnapshot = requestLocationSnapshot,
                    locationAuthorized = locationAuthorized,
                )
                if (message.isDeletedForEveryone || message.text.isNotBlank() || (message.attachments.isEmpty() && message.location == null)) Text(
                    text = displayText,
                    style = if (!message.isDeletedForEveryone && isEmojiOnlyMessage(message.text)) {
                        MaterialTheme.typography.headlineLarge
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                )
                if (!message.editedAt.isNullOrBlank() && !message.isDeletedForEveryone) {
                    Text("Edited", style = MaterialTheme.typography.labelSmall, color = metadataColor)
                }
                if (!imageOwnsMetadata) {
                    MessageMetadata(timestamp, receiptLevel, metadataColor, modifier = Modifier.align(Alignment.End))
                }
            }
        }
    }
}

@Composable
private fun MessageMetadata(
    timestamp: String,
    receipt: ReceiptLevel?,
    textColor: Color,
    modifier: Modifier = Modifier,
    onImage: Boolean = false,
) {
    FlowRow(
        modifier = modifier.then(if (onImage) {
            Modifier.clip(RoundedCornerShape(8.dp)).background(ChatsCharcoal).padding(horizontal = 6.dp, vertical = 3.dp)
        } else Modifier),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = timestamp,
            style = MaterialTheme.typography.labelSmall,
            color = if (onImage) Color.White else textColor,
        )
        if (receipt != null) ReceiptIndicator(receipt, onImage)
    }
}

@Composable
private fun ReceiptIndicator(level: ReceiptLevel, onImage: Boolean) {
    val label = when (level) {
        ReceiptLevel.Sent -> "Sent"
        ReceiptLevel.Delivered -> "Delivered"
        ReceiptLevel.Read -> "Read"
    }
    val color = when {
        level == ReceiptLevel.Read && onImage -> Color(0xFF82CDFF)
        level == ReceiptLevel.Read -> Color(0xFF087BCD)
        onImage -> Color.White
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val sent = level == ReceiptLevel.Sent
    Canvas(
        Modifier
            .size(width = if (sent) 14.dp else 18.dp, height = 14.dp)
            .semantics { contentDescription = label },
    ) {
        val unit = size.height / 14f
        val stroke = 1.5f * unit
        fun tick(start: Float) {
            val joint = Offset((start + 3f) * unit, 10f * unit)
            drawLine(color, Offset(start * unit, 7f * unit), joint, stroke, StrokeCap.Round)
            drawLine(color, joint, Offset((start + 10f) * unit, 3f * unit), stroke, StrokeCap.Round)
        }
        tick(2f)
        if (!sent) tick(6f)
    }
}

private val ComposerActionSize = 48.dp

@Composable
private fun LocationSendFeedback(
    state: LocationSendState,
    canRetry: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val message = when {
        state.sending -> stringResource(R.string.chat_location_sending)
        state.unconfirmed -> stringResource(R.string.chat_location_send_unconfirmed)
        else -> state.error ?: stringResource(R.string.chat_location_send_failed)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.sending) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(message, style = MaterialTheme.typography.bodySmall,
                color = if (state.sending) scheme.onSurfaceVariant else scheme.error)
        }
        if (!state.sending) {
            if (state.unconfirmed && state.error != null) {
                Text(state.error, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(enabled = canRetry, onClick = onRetry) { Text(stringResource(R.string.chat_retry)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_location_send_dismiss)) }
            }
        }
    }
}

@Composable
private fun MessageComposer(
    state: ComposerState,
    canSend: Boolean,
    connected: Boolean,
    darkTheme: Boolean,
    mediaActions: ComposerMediaActions,
    draftControls: @Composable () -> Unit,
    attachmentPreview: DraftAttachmentPreview,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onDiscardDraft: () -> Unit,
    onCancelReply: () -> Unit,
    onCancelEdit: () -> Unit,
) {
    var panel by remember { mutableStateOf<ComposerPanel?>(null) }
    val shownPanel = panel
    val emojiVisible = shownPanel == ComposerPanel.Emoji
    val hasAttachmentAction = mediaActions.canPickOrCapture || mediaActions.canShareLocation
    val inputFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val catalog = rememberEmojiCatalog()
    var editingValue by remember { mutableStateOf(TextFieldValue(state.text, TextRange(state.text.length))) }
    val renderedValue = editingValue
    val field = if (renderedValue.text == state.text) renderedValue else TextFieldValue(state.text, TextRange(state.text.length))
    val canEditDraft = !state.sending && !state.uncertain
    // Keep the keyboard session and picker alive while an ordinary send owns the draft.
    val canKeepInputOpen = !state.uncertain &&
        (!state.sending || (state.editingMessageId == null && state.attachments.isEmpty()))
    val token = if (field.selection.collapsed && field.composition == null && canEditDraft)
        findEmojiToken(field.text, field.selection.end) else null
    val suggestions = remember(catalog, token?.query) { token?.let { catalog?.suggestions(it.query) }.orEmpty() }
    fun currentField(): TextFieldValue {
        // A second emoji tap can arrive before the first draft update recomposes the field.
        val latest = editingValue
        return if (latest == renderedValue) field else latest
    }
    fun applyValue(value: TextFieldValue) {
        if (value.text.length > 5000 || !canEditDraft) return
        val previousText = currentField().text
        editingValue = value
        if (value.text != previousText) onValueChange(value.text)
    }
    fun applyTypedValue(value: TextFieldValue) {
        val closed = if (value.text != field.text && value.composition == null && value.selection.collapsed)
            findEmojiToken(value.text, value.selection.end, closed = true) else null
        val emoji = closed?.let { catalog?.resolve(it.query)?.emoji }
        if (closed != null && emoji != null) {
            applyValue(TextFieldValue(value.text.replaceRange(closed.start, closed.end, emoji), TextRange(closed.start + emoji.length)))
        } else applyValue(value)
    }
    fun insertEmoji(
        emoji: String,
        value: TextFieldValue = field,
        start: Int = value.selection.min,
        end: Int = value.selection.max,
    ) {
        val text = value.text.replaceRange(start, end, emoji)
        applyValue(TextFieldValue(text, TextRange(start + emoji.length)))
    }
    fun openPanel(next: ComposerPanel) {
        val before = currentField()
        focusManager.clearFocus()
        // Compose can collapse the selection during focus loss. Restore it only for this handoff.
        val after = currentField()
        if (after.text == before.text && after.selection != before.selection) {
            editingValue = after.copy(selection = before.selection)
        }
        keyboard?.hide()
        panel = next
    }
    fun closePanel(hideKeyboard: Boolean = true) {
        panel = null
        if (hideKeyboard) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }
    val panelEligible = when (shownPanel) {
        ComposerPanel.Emoji -> canKeepInputOpen
        ComposerPanel.Attachments -> hasAttachmentAction
        null -> false
    }
    LaunchedEffect(shownPanel, panelEligible) {
        if (shownPanel != null && panel == shownPanel && !panelEligible) closePanel()
    }
    BackHandler(enabled = panel != null) { closePanel() }
    val scheme = MaterialTheme.colorScheme
    val inputColor = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val cursorColor = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val textStyle = MaterialTheme.typography.bodyLarge.copy(
        color = if (canEditDraft) inputColor else inputColor.copy(alpha = 0.6f),
    )
    val mediaButtons: @Composable () -> Unit = {
        val attachmentLabel = stringResource(
            if (panel == ComposerPanel.Attachments) R.string.chat_attachments_close else R.string.chat_composer_attach,
        )
        ComposerActionButton(ComposerGlyph.Attachment, attachmentLabel, hasAttachmentAction) {
            if (panel == ComposerPanel.Attachments) closePanel() else openPanel(ComposerPanel.Attachments)
        }
        ComposerActionButton(
            ComposerGlyph.Camera, stringResource(R.string.chat_composer_camera), mediaActions.canPickOrCapture,
        ) {
            if (panel != null) closePanel()
            mediaActions.onCamera()
        }
    }

    val sendButton: @Composable (Boolean, () -> Unit) -> Unit = { enabled, beforeSend ->
        val sendLabel = stringResource(
            if (state.uncertain) R.string.chat_composer_retry else R.string.chat_composer_send,
        )
        FilledIconButton(
            onClick = { beforeSend(); onSend() },
            enabled = enabled,
            modifier = Modifier.size(ComposerActionSize).semantics { contentDescription = sendLabel },
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = ChatsTeal,
                contentColor = Color.White,
                disabledContainerColor = if (darkTheme) scheme.surfaceVariant else ChatsMint,
                disabledContentColor = scheme.onSurfaceVariant,
            ),
        ) {
            if (state.sending) CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = LocalContentColor.current,
            ) else ComposerIcon(ComposerGlyph.Send)
        }
    }

    // The composer and attachment previews share one caption draft and shortcode handler.
    attachmentPreview(
        {
            Surface(shape = RoundedCornerShape(24.dp), color = if (darkTheme) scheme.surfaceVariant else ChatsMint) {
                Column {
                    EmojiSuggestionRow(suggestions) { entry ->
                        if (token != null && catalog != null) insertEmoji(
                            entry.emoji, start = token.start, end = emojiReplacementEnd(field.text, token, catalog),
                        )
                    }
                    BasicTextField(
                        value = field,
                        onValueChange = ::applyTypedValue,
                        enabled = canEditDraft,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = textStyle,
                        cursorBrush = SolidColor(cursorColor),
                        maxLines = 2,
                        decorationBox = { innerTextField ->
                            Box(
                                Modifier.heightIn(min = ComposerActionSize).padding(horizontal = 14.dp, vertical = 8.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (field.text.isEmpty()) Text(
                                    stringResource(R.string.chat_image_caption),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = inputColor.copy(alpha = 0.75f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                innerTextField()
                            }
                        },
                    )
                }
            }
        },
        { beforeSend -> sendButton(canSend, beforeSend) },
    )

    Column {
        // Measure the editor and active panel first, then scroll the supporting controls in the remaining space.
        Column(
            Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) { draftControls() }
            if (state.editingMessageId != null) {
                ComposerContextRow("Editing message", state.text.take(80), onCancelEdit)
            } else state.replyPreview?.let { preview ->
                ComposerContextRow("Replying to " + (preview.senderName ?: "message"), preview.text, onCancelReply)
            }
            if (!connected) Text("Live connection unavailable", modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
            state.error?.let { Text(it, modifier = Modifier.padding(8.dp), color = MaterialTheme.colorScheme.error) }
            if (state.uncertain && !state.sending) {
                Text("Message may already have been sent. Retry safely or discard this draft.", modifier = Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onDiscardDraft) { Text("Discard draft") }
            }
            EmojiSuggestionRow(suggestions) { entry ->
                if (token != null && catalog != null) insertEmoji(entry.emoji, start = token.start, end = emojiReplacementEnd(field.text, token, catalog))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(8.dp)) {
            val fieldPadding = 4.dp
            val sendGap = 8.dp
            // Move only the media buttons when their touch targets would crowd the text field.
            val minTextWidth = with(LocalDensity.current) { textStyle.fontSize.toDp() } * 7f
            val inlineWidth = ComposerActionSize * 4f + sendGap + fieldPadding * 2f + minTextWidth
            val stackMediaButtons = maxWidth < inlineWidth
            Row(
                horizontalArrangement = Arrangement.spacedBy(sendGap),
                verticalAlignment = Alignment.Bottom,
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(24.dp),
                    color = if (darkTheme) scheme.surface else Color.White,
                    contentColor = inputColor,
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.Bottom) {
                            val toggleLabel = stringResource(
                                if (emojiVisible) R.string.chat_composer_keyboard else R.string.chat_composer_emoji,
                            )
                            ComposerActionButton(
                                if (emojiVisible) ComposerGlyph.Keyboard else ComposerGlyph.Emoji,
                                toggleLabel,
                                canKeepInputOpen,
                            ) {
                                if (panel == ComposerPanel.Emoji) {
                                    closePanel(hideKeyboard = false)
                                    inputFocus.requestFocus()
                                    keyboard?.show()
                                } else {
                                    openPanel(ComposerPanel.Emoji)
                                }
                            }
                            BasicTextField(
                                value = field,
                                onValueChange = ::applyTypedValue,
                                enabled = canKeepInputOpen,
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(inputFocus)
                                    .onFocusChanged {
                                        if (it.isFocused && panel != null) closePanel(hideKeyboard = false)
                                    },
                                textStyle = textStyle,
                                cursorBrush = SolidColor(cursorColor),
                                maxLines = 4,
                                decorationBox = { innerTextField ->
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = ComposerActionSize)
                                            .padding(horizontal = fieldPadding, vertical = 8.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        if (field.text.isEmpty()) {
                                            Text(
                                                stringResource(R.string.chat_composer_hint),
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = scheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        innerTextField()
                                    }
                                },
                            )
                            if (!stackMediaButtons) mediaButtons()
                        }
                        if (stackMediaButtons) Row(Modifier.align(Alignment.End)) { mediaButtons() }
                    }
                }
                // Editable attachments go through the preview. An unconfirmed send keeps its retry path.
                sendButton(canSend && (state.uncertain || state.attachments.isEmpty())) {}
            }
        }
        if (panelEligible) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                // Use the space left by the editor and IME, with room for the supporting controls.
                val panelModifier = Modifier.heightIn(max = minOf(288.dp, maxHeight * 0.68f))
                when (shownPanel) {
                    ComposerPanel.Emoji -> EmojiPickerPanel(
                        catalog = catalog,
                        darkTheme = darkTheme,
                        onEmoji = {
                            if (panel == ComposerPanel.Emoji) insertEmoji(it, value = currentField())
                        },
                        onDismiss = { closePanel() },
                        modifier = panelModifier,
                    )
                    ComposerPanel.Attachments -> AttachmentPanel(
                        actions = mediaActions,
                        darkTheme = darkTheme,
                        modifier = panelModifier,
                        onAction = { action ->
                            if (panel == ComposerPanel.Attachments) {
                                closePanel()
                                action()
                            }
                        },
                    )
                    null -> Unit
                }
            }
        }
    }
}

@Composable
private fun AttachmentPanel(
    actions: ComposerMediaActions,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
    onAction: (() -> Unit) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val labelColor = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val panelLabel = stringResource(R.string.chat_composer_attach)
    val galleryLabel = stringResource(R.string.chat_attachments_gallery)
    val locationLabel = stringResource(R.string.chat_attachments_location)
    val documentLabel = stringResource(R.string.chat_attachments_document)
    val labelStyle = MaterialTheme.typography.labelLarge
    val textMeasurer = rememberTextMeasurer()
    val minOptionWidth = with(LocalDensity.current) {
        val widestLabel = listOf(galleryLabel, locationLabel, documentLabel).maxOf { label ->
            textMeasurer.measure(AnnotatedString(label), style = labelStyle, softWrap = false, maxLines = 1).size.width
        }
        maxOf(88.dp, widestLabel.toDp() + 8.dp)
    }
    Surface(
        modifier = modifier.fillMaxWidth().semantics { paneTitle = panelLabel },
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = if (darkTheme) scheme.surface else Color.White,
        contentColor = labelColor,
    ) {
        BoxWithConstraints {
            val padding = 12.dp
            val gap = 8.dp
            val columns = ((maxWidth - padding * 2f + gap) / (minOptionWidth + gap)).toInt().coerceIn(1, 3)
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                contentPadding = PaddingValues(padding),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                item {
                    AttachmentPanelOption(
                        ComposerGlyph.Gallery, galleryLabel,
                        actions.canPickOrCapture, darkTheme,
                    ) { onAction(actions.onGallery) }
                }
                item {
                    AttachmentPanelOption(
                        ComposerGlyph.Location, locationLabel,
                        actions.canShareLocation, darkTheme,
                    ) { onAction(actions.onLocation) }
                }
                item {
                    AttachmentPanelOption(
                        ComposerGlyph.Document, documentLabel,
                        actions.canPickOrCapture, darkTheme,
                    ) { onAction(actions.onDocument) }
                }
            }
        }
    }
}

@Composable
private fun AttachmentPanelOption(
    glyph: ComposerGlyph,
    label: String,
    enabled: Boolean,
    darkTheme: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val labelColor = LocalContentColor.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ComposerActionSize)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = if (darkTheme) scheme.surfaceVariant else ChatsMint,
            contentColor = if (enabled) accent else accent.copy(alpha = 0.45f),
        ) {
            Box(Modifier.size(ComposerActionSize), contentAlignment = Alignment.Center) {
                ComposerIcon(glyph)
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
            color = if (enabled) labelColor else labelColor.copy(alpha = 0.55f),
        )
    }
}

private enum class ComposerPanel { Emoji, Attachments }

private enum class ComposerGlyph { Emoji, Keyboard, Attachment, Camera, Gallery, Location, Document, Send }

@Composable
private fun ComposerActionButton(glyph: ComposerGlyph, label: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(ComposerActionSize).semantics { contentDescription = label },
        colors = IconButtonDefaults.iconButtonColors(contentColor = LocalContentColor.current),
    ) { ComposerIcon(glyph) }
}

@Composable
private fun ComposerIcon(glyph: ComposerGlyph) {
    val color = LocalContentColor.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(Modifier.size(24.dp)) {
        val unit = size.width / 24f
        val outline = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(unit, unit, pivot = Offset.Zero) {
            when (glyph) {
                ComposerGlyph.Emoji -> {
                    drawCircle(color, radius = 8.5f, center = Offset(12f, 12f), style = outline)
                    drawCircle(color, radius = 1f, center = Offset(9f, 10f))
                    drawCircle(color, radius = 1f, center = Offset(15f, 10f))
                    drawArc(color, 20f, 140f, false, Offset(8f, 10f), Size(8f, 6f), style = outline)
                }
                ComposerGlyph.Keyboard -> {
                    drawRoundRect(
                        color,
                        topLeft = Offset(2f, 5f),
                        size = Size(20f, 14f),
                        cornerRadius = CornerRadius(3f),
                        style = outline,
                    )
                    for (x in 6..18 step 4) {
                        drawCircle(color, radius = 0.8f, center = Offset(x.toFloat(), 9f))
                        drawCircle(color, radius = 0.8f, center = Offset(x.toFloat(), 12f))
                    }
                    drawLine(color, Offset(8f, 15.5f), Offset(16f, 15.5f), 1.5f, StrokeCap.Round)
                }
                ComposerGlyph.Attachment -> drawPath(Path().apply {
                    moveTo(16.5f, 6.5f)
                    lineTo(8.5f, 14.5f)
                    cubicTo(7.1f, 15.9f, 9.1f, 17.9f, 10.5f, 16.5f)
                    lineTo(18.5f, 8.5f)
                    cubicTo(21.4f, 5.6f, 17.4f, 1.6f, 14.5f, 4.5f)
                    lineTo(5.5f, 13.5f)
                    cubicTo(1.2f, 17.8f, 7.2f, 23.8f, 11.5f, 19.5f)
                    lineTo(19f, 12f)
                }, color, style = outline)
                ComposerGlyph.Camera -> {
                    drawPath(Path().apply {
                        moveTo(3f, 7f)
                        lineTo(7.5f, 7f)
                        lineTo(9f, 5f)
                        lineTo(15f, 5f)
                        lineTo(16.5f, 7f)
                        lineTo(21f, 7f)
                        lineTo(21f, 19f)
                        lineTo(3f, 19f)
                        close()
                    }, color, style = outline)
                    drawCircle(color, radius = 3.2f, center = Offset(12f, 13f), style = outline)
                }
                ComposerGlyph.Gallery -> {
                    drawRoundRect(
                        color, topLeft = Offset(3f, 4f), size = Size(18f, 16f),
                        cornerRadius = CornerRadius(2f), style = outline,
                    )
                    drawCircle(color, radius = 1.5f, center = Offset(15.5f, 8.5f), style = outline)
                    drawPath(Path().apply {
                        moveTo(4f, 17.5f)
                        lineTo(9f, 12.5f)
                        lineTo(12.5f, 16f)
                        lineTo(15f, 14f)
                        lineTo(20f, 18f)
                    }, color, style = outline)
                }
                ComposerGlyph.Location -> {
                    drawPath(Path().apply {
                        moveTo(12f, 21f)
                        cubicTo(9f, 18f, 5.5f, 13.5f, 5.5f, 9.5f)
                        cubicTo(5.5f, 6f, 8.4f, 3f, 12f, 3f)
                        cubicTo(15.6f, 3f, 18.5f, 6f, 18.5f, 9.5f)
                        cubicTo(18.5f, 13.5f, 15f, 18f, 12f, 21f)
                        close()
                    }, color, style = outline)
                    drawCircle(color, radius = 2.3f, center = Offset(12f, 9.5f), style = outline)
                }
                ComposerGlyph.Document -> {
                    drawPath(Path().apply {
                        moveTo(6f, 3f)
                        lineTo(14f, 3f)
                        lineTo(19f, 8f)
                        lineTo(19f, 21f)
                        lineTo(6f, 21f)
                        close()
                        moveTo(14f, 3f)
                        lineTo(14f, 8f)
                        lineTo(19f, 8f)
                        moveTo(9f, 12f)
                        lineTo(16f, 12f)
                        moveTo(9f, 16f)
                        lineTo(16f, 16f)
                    }, color, style = outline)
                }
                ComposerGlyph.Send -> {
                    scale(if (rtl) -1f else 1f, 1f, pivot = Offset(12f, 12f)) {
                        drawPath(Path().apply {
                            moveTo(3f, 4f)
                            lineTo(22f, 12f)
                            lineTo(3f, 20f)
                            lineTo(5f, 13.4f)
                            lineTo(14.5f, 12f)
                            lineTo(5f, 10.6f)
                            close()
                        }, color)
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerContextRow(title: String, preview: String, onCancel: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(preview.ifBlank { "Message" }, maxLines = 1, style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onClick = onCancel, modifier = Modifier.semantics { contentDescription = "Cancel" }) { Text("×") }
    }
}

@Composable
private fun MessageActionsDialog(
    message: ChatMessage,
    currentUserId: String,
    connected: Boolean,
    onDismiss: () -> Unit,
    composerAllowed: Boolean,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onInfo: () -> Unit,
    onDeleteForMe: () -> Unit,
    onDeleteForEveryone: () -> Unit,
) {
    val now = System.currentTimeMillis()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Message actions") },
        text = {
            Column {
                if (composerAllowed && message.canReply(connected)) TextButton(onClick = onReply) { Text("↩  Reply") }
                if (message.canCopy()) TextButton(onClick = onCopy) { Text("⧉  Copy") }
                if (composerAllowed && message.canEdit(currentUserId, connected, now)) TextButton(onClick = onEdit) { Text("✎  Edit") }
                if (message.canShowInfo(currentUserId)) TextButton(onClick = onInfo) { Text("ⓘ  Message info") }
                if (message.canDeleteForMe(connected)) TextButton(onClick = onDeleteForMe) { Text("⌫  Delete for me") }
                if (message.canDeleteForEveryone(currentUserId, connected, now)) {
                    TextButton(onClick = onDeleteForEveryone) { Text("⌫  Delete for everyone") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun DeleteMessageDialog(
    confirmation: DeleteConfirmation,
    busy: Boolean,
    error: String?,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { Text(if (confirmation.forEveryone) "Delete for everyone?" else "Delete for me?") },
        text = {
            Column {
                Text(
                    if (confirmation.forEveryone) {
                        "This message will be replaced by a deletion notice for both participants."
                    } else {
                        "This message will disappear from your view only."
                    },
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = !busy) { Text("Cancel") } },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp)) else Text("Delete")
            }
        },
    )
}

@Composable
private fun MessageInfoDialog(message: ChatMessage, receipt: MessageReceipt?, onDismiss: () -> Unit) {
    val matching = receipt?.takeIf { it.matches(message) }
    val delivered = matching?.deliveredAt ?: message.deliveredAt
    val read = matching?.readAt ?: message.readAt
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Message info") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(message.text.ifBlank { if (message.location != null) "Location" else if (message.attachments.isNotEmpty()) "Attachment" else "Message" }, maxLines = 4, modifier = Modifier.padding(12.dp))
                }
                InfoRow("Sent", fullDateTime(message.sentAt) ?: "Pending")
                InfoRow("Delivered", delivered?.let(::fullDateTime) ?: "Not yet delivered")
                InfoRow("Read", read?.let(::fullDateTime) ?: "Not yet read")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun fullDateTime(value: String): String? = parseServerDate(value)?.let {
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(it)
}

@Composable
private fun ChatStatus(
    message: String,
    action: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (action != null) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = action) {
                Text(stringResource(R.string.chat_retry))
            }
        }
    }
}

// The current backend sends offsetless Last Seen values in Asia/Kolkata.
private fun parseLastSeenDate(value: String): Date? =
    parseServerDate(value, offsetlessTimeZoneId = "Asia/Kolkata")

private fun parseServerDate(value: String, offsetlessTimeZoneId: String = "UTC"): Date? {
    val match = Regex(
        """^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$"""
    ).matchEntire(value.trim()) ?: return null
    val base = match.groupValues[1]
    val fraction = match.groupValues[2].padEnd(3, '0').take(3)
    val zone = match.groupValues[3].let {
        if (it.length == 5 && (it.startsWith("+") || it.startsWith("-"))) {
            it.substring(0, 3) + ":" + it.substring(3)
        } else {
            it
        }
    }
    val zonePattern = if (zone.isEmpty()) "" else "XXX"
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS$zonePattern", Locale.US).apply {
            isLenient = false
            if (zone.isEmpty()) timeZone = TimeZone.getTimeZone(offsetlessTimeZoneId)
        }.parse("$base.$fraction$zone")
    }.getOrNull()
}

private fun messageDateLabel(value: String): String =
    parseServerDate(value)?.let(::messageDateLabel) ?: value.take(10)

private fun messageDateLabel(date: Date): String {
    val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val today = java.util.Calendar.getInstance()
    if (day.format(date) == day.format(today.time)) return "Today"
    today.add(java.util.Calendar.DAY_OF_YEAR, -1)
    if (day.format(date) == day.format(today.time)) return "Yesterday"
    return DateFormat.getDateInstance(DateFormat.LONG).format(date)
}

private fun messageTimeLabel(value: String): String =
    parseServerDate(value)?.let(::messageTimeLabel).orEmpty()

private fun messageTimeLabel(date: Date): String =
    DateFormat.getTimeInstance(DateFormat.SHORT).format(date)
