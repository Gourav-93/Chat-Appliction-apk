// Presents the themed New Chat phone lookup and conversation result.
package com.example.sandesh.ui.chats

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.UserSummary
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NewChatScreen(
    contentPadding: PaddingValues,
    session: SessionRecord,
    viewModel: NewChatViewModel,
    onBack: () -> Unit,
) {
    val state = viewModel.state
    val focusManager = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val darkTheme = colors.surface.luminance() < 0.5f
    val background = if (darkTheme) ChatsCharcoal else Color.White
    val foreground = if (darkTheme) colors.onSurface else ChatsCharcoal
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val inputColor = if (darkTheme) colors.surfaceContainerHighest else ChatsMint
    val inputEnabled = state !is NewChatUiState.CreatingConversation && state != NewChatUiState.Inviting
    val inputError = (state as? NewChatUiState.InvalidInput)?.message
    fun submitSearch() {
        if (!viewModel.canSearch) return
        focusManager.clearFocus()
        viewModel.search(session)
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(background)
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding)
            .imePadding(),
        containerColor = background,
        contentColor = foreground,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.new_chat_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = background,
                    navigationIconContentColor = accent,
                    titleContentColor = accent,
                ),
                navigationIcon = {
                    val backLabel = stringResource(R.string.chat_back)
                    IconButton(
                        onClick = onBack,
                        enabled = state !is NewChatUiState.CreatingConversation,
                        modifier = Modifier.size(48.dp).semantics { contentDescription = backLabel },
                        colors = IconButtonDefaults.iconButtonColors(contentColor = accent),
                    ) { ChatsIcon(ChatsGlyph.Back) }
                },
            )
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val mobileNumberLabel = stringResource(R.string.new_chat_mobile_label)
                TextField(
                    value = viewModel.mobileNumberInput,
                    onValueChange = viewModel::editMobileNumber,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = mobileNumberLabel },
                    enabled = inputEnabled,
                    singleLine = true,
                    shape = RoundedCornerShape(24.dp),
                    placeholder = { Text(mobileNumberLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                        Row(
                            modifier = Modifier.padding(start = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(R.string.login_country_code),
                                color = accent,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Box(Modifier.height(24.dp).width(1.dp).background(accent.copy(alpha = 0.4f)))
                        }
                    },
                    isError = inputError != null,
                    supportingText = inputError?.let { message ->
                        { Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    },
                    trailingIcon = {
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            if (viewModel.mobileNumber.isNotEmpty() && inputEnabled) {
                                val clearLabel = stringResource(R.string.new_chat_clear_mobile)
                                IconButton(
                                    onClick = { viewModel.updateMobileNumber("") },
                                    modifier = Modifier.size(48.dp).semantics { contentDescription = clearLabel },
                                    colors = IconButtonDefaults.iconButtonColors(contentColor = accent),
                                ) { ChatsIcon(ChatsGlyph.Close) }
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = inputColor,
                        unfocusedContainerColor = inputColor,
                        disabledContainerColor = inputColor,
                        errorContainerColor = inputColor,
                        focusedTextColor = foreground,
                        unfocusedTextColor = foreground,
                        errorTextColor = foreground,
                        focusedPlaceholderColor = colors.onSurfaceVariant,
                        unfocusedPlaceholderColor = colors.onSurfaceVariant,
                        cursorColor = accent,
                        selectionColors = TextSelectionColors(accent, accent.copy(alpha = 0.32f)),
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        errorIndicatorColor = Color.Transparent,
                    ),
                )
                Button(
                    onClick = ::submitSearch,
                    enabled = viewModel.canSearch,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = if (darkTheme) ChatsCharcoal else Color.White,
                        disabledContainerColor = accent.copy(alpha = 0.16f).compositeOver(background),
                        disabledContentColor = colors.onSurfaceVariant,
                    ),
                ) { Text(stringResource(R.string.new_chat_search_action)) }

                when (state) {
                    NewChatUiState.Idle,
                    NewChatUiState.Unauthorized,
                    is NewChatUiState.ConversationCreated -> NewChatStatus(
                        message = stringResource(R.string.new_chat_hint),
                        accent = accent,
                    )
                    is NewChatUiState.InvalidInput -> Unit
                    NewChatUiState.Searching -> NewChatStatus(
                        message = stringResource(R.string.new_chat_searching),
                        accent = accent,
                        progress = true,
                    )
                    NewChatUiState.UserNotFound -> {
                        NewChatNotFound(accent, foreground)
                        if (invitationPreviewEnabled()) {
                            TextButton(
                                onClick = { viewModel.invite(session) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                colors = ButtonDefaults.textButtonColors(contentColor = accent),
                            ) { Text("Invite User") }
                        }
                    }
                    NewChatUiState.Inviting -> NewChatStatus("Preparing invitation...", accent, progress = true)
                    is NewChatUiState.InvitationPreview -> {
                        NewChatStatus(state.message + if (state.succeeded) " No SMS was sent." else "", accent)
                        if (!state.succeeded && invitationPreviewEnabled()) {
                            TextButton(
                                onClick = { viewModel.invite(session) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                colors = ButtonDefaults.textButtonColors(contentColor = accent),
                            ) { Text("Retry invitation") }
                        }
                    }
                    is NewChatUiState.UserFound -> UserResultCard(
                        user = state.user,
                        creating = false,
                        darkTheme = darkTheme,
                        accent = accent,
                        onClick = { viewModel.createConversation(session, state.user) },
                    )
                    is NewChatUiState.CreatingConversation -> UserResultCard(
                        user = state.user,
                        creating = true,
                        darkTheme = darkTheme,
                        accent = accent,
                        onClick = {},
                    )
                    is NewChatUiState.NetworkError -> NewChatError(state.message, true, accent) {
                        viewModel.retry(session)
                    }
                    is NewChatUiState.ServerError -> NewChatError(state.message, state.canRetry, accent) {
                        viewModel.retry(session)
                    }
                }
            }
        }
    }
}

@Composable
private fun NewChatStatus(message: String, accent: Color, progress: Boolean = false) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (progress) {
            CircularProgressIndicator(Modifier.size(24.dp), color = accent, strokeWidth = 2.dp)
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun NewChatNotFound(accent: Color, foreground: Color) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides accent) { ChatsIcon(ChatsGlyph.UserSearch) }
        Text(
            stringResource(R.string.new_chat_not_found_title),
            style = MaterialTheme.typography.titleMedium,
            color = foreground,
            textAlign = TextAlign.Center,
        )
        Text(
            stringResource(R.string.new_chat_not_found),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun NewChatError(message: String, canRetry: Boolean, accent: Color, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        if (canRetry) {
            TextButton(
                onClick = onRetry,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = accent),
            ) { Text(stringResource(R.string.new_chat_retry)) }
        }
    }
}

@Composable
private fun UserResultCard(
    user: UserSummary,
    creating: Boolean,
    darkTheme: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val displayName = user.userName.ifBlank {
        user.mobileNumber ?: stringResource(R.string.new_chat_unknown_user)
    }
    val displayNumber = user.mobileNumber?.let { number ->
        val normalized = normalizeIndianMobileNumber(number) as? MobileNumberNormalization.Valid
        if (normalized == null) number else {
            val countryCode = stringResource(R.string.login_country_code)
            val national = normalized.nationalNumber
            "$countryCode ${national.take(5)} ${national.takeLast(5)}"
        }
    }
    val actionLabel = stringResource(R.string.new_chat_start_chat_with, displayName)
    val cardColor = if (darkTheme) colors.surface else Color.White
    Surface(
        onClick = onClick,
        enabled = !creating,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
            contentDescription = actionLabel
            role = Role.Button
        },
        color = cardColor,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        ListItem(
            colors = ListItemDefaults.colors(
                containerColor = cardColor,
                headlineColor = if (darkTheme) colors.onSurface else ChatsCharcoal,
                supportingColor = colors.onSurfaceVariant,
            ),
            leadingContent = {
                Surface(
                    modifier = Modifier.size(48.dp),
                    shape = CircleShape,
                    color = if (darkTheme) colors.surfaceContainerHighest else ChatsMint,
                    contentColor = accent,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(displayName.firstOrNull()?.uppercase() ?: "?", style = MaterialTheme.typography.titleMedium)
                    }
                }
            },
            headlineContent = { Text(displayName) },
            supportingContent = displayNumber?.let { number -> { Text(number) } },
            trailingContent = {
                if (creating) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = accent, strokeWidth = 2.dp)
                } else {
                    CompositionLocalProvider(LocalContentColor provides accent) { ChatsIcon(ChatsGlyph.Chat) }
                }
            },
        )
    }
}
