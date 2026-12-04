package com.example.sandesh.ui.chats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding)
            .imePadding(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.new_chat_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        enabled = state !is NewChatUiState.CreatingConversation,
                        modifier = Modifier.semantics {
                            contentDescription = "Back"
                        },
                    ) {
                        Text("←", style = MaterialTheme.typography.headlineSmall)
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val creatingConversation = state is NewChatUiState.CreatingConversation || state == NewChatUiState.Inviting
            OutlinedTextField(
                value = viewModel.mobileNumber,
                onValueChange = viewModel::updateMobileNumber,
                modifier = Modifier.fillMaxWidth(),
                enabled = !creatingConversation,
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                label = { Text(stringResource(R.string.new_chat_mobile_label)) },
                prefix = if (viewModel.mobileNumber.trimStart().startsWith("+")) {
                    null
                } else {
                    { Text(stringResource(R.string.login_country_code)) }
                },
                placeholder = { Text(stringResource(R.string.login_mobile_placeholder)) },
                isError = state is NewChatUiState.InvalidInput,
                supportingText = {
                    (state as? NewChatUiState.InvalidInput)?.message?.let { Text(it) }
                },
                trailingIcon = {
                    if (viewModel.mobileNumber.isNotEmpty() && !creatingConversation) {
                        IconButton(
                            onClick = { viewModel.updateMobileNumber("") },
                            modifier = Modifier.semantics {
                                contentDescription = "Clear mobile number"
                            },
                        ) {
                            Text("×", style = MaterialTheme.typography.titleLarge)
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Phone,
                    imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        focusManager.clearFocus()
                        viewModel.search(session)
                    },
                ),
            )

            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    focusManager.clearFocus()
                    viewModel.search(session)
                },
                enabled = state !is NewChatUiState.Searching && !creatingConversation,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.new_chat_search_action))
            }
            Spacer(Modifier.height(24.dp))

            when (state) {
                NewChatUiState.Idle,
                is NewChatUiState.InvalidInput,
                NewChatUiState.Unauthorized,
                is NewChatUiState.ConversationCreated -> Text(
                    text = stringResource(R.string.new_chat_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                NewChatUiState.Searching -> NewChatStatus(
                    progress = true,
                    message = stringResource(R.string.new_chat_searching),
                )
                NewChatUiState.UserNotFound -> {
                    NewChatStatus(message = stringResource(R.string.new_chat_not_found))
                    if (com.example.sandesh.BuildConfig.DEBUG) {
                        Button(onClick = { viewModel.invite(session) }) { Text("Invite User") }
                    }
                }
                NewChatUiState.Inviting -> NewChatStatus(progress = true, message = "Preparing invitation...")
                is NewChatUiState.InvitationPreview -> {
                    NewChatStatus(message = state.message + if (state.succeeded) " No SMS was sent." else "")
                    if (!state.succeeded && com.example.sandesh.BuildConfig.DEBUG) {
                        TextButton(onClick = { viewModel.invite(session) }) { Text("Retry invitation") }
                    }
                }
                is NewChatUiState.UserFound -> UserResultCard(
                    user = state.user,
                    creating = false,
                    onClick = { viewModel.createConversation(session, state.user) },
                )
                is NewChatUiState.CreatingConversation -> UserResultCard(
                    user = state.user,
                    creating = true,
                    onClick = {},
                )
                is NewChatUiState.NetworkError -> NewChatError(
                    message = state.message,
                    canRetry = true,
                    onRetry = { viewModel.retry(session) },
                )
                is NewChatUiState.ServerError -> NewChatError(
                    message = state.message,
                    canRetry = state.canRetry,
                    onRetry = { viewModel.retry(session) },
                )
            }
        }
    }
}

@Composable
private fun NewChatStatus(
    progress: Boolean = false,
    message: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (progress) {
            CircularProgressIndicator(modifier = Modifier.size(32.dp))
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun NewChatError(
    message: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
        )
        if (canRetry) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.new_chat_retry))
            }
        }
    }
}

@Composable
private fun UserResultCard(
    user: UserSummary,
    creating: Boolean,
    onClick: () -> Unit,
) {
    val displayName = user.userName.ifBlank {
        user.mobileNumber ?: stringResource(R.string.new_chat_unknown_user)
    }
    Surface(
        onClick = onClick,
        enabled = !creating,
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = "Start chat with $displayName"
                role = Role.Button
            },
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 2.dp,
    ) {
        ListItem(
            colors = ListItemDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
            leadingContent = {
                Surface(
                    modifier = Modifier.size(48.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = displayName.firstOrNull()?.uppercase() ?: "?",
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            },
            headlineContent = {
                Text(
                    text = displayName,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = user.mobileNumber?.let { number ->
                {
                    Text(
                        text = number,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            trailingContent = {
                if (creating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.new_chat_start_action),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("›", color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
        )
    }
}
