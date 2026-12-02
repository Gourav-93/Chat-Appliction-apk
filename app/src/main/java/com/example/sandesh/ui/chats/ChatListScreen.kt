package com.example.sandesh.ui.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.conversations.ConversationClient
import com.example.sandesh.data.conversations.ConversationResult
import com.example.sandesh.model.ConversationSummary

@Composable
internal fun ChatListScreen(
    contentPadding: PaddingValues,
    session: SessionRecord,
    onLogout: () -> Unit,
    onUnauthorized: () -> Unit,
    onNewChat: () -> Unit,
    refreshKey: Int = 0,
    highlightedConversationId: Int? = null,
    sessionNotice: String? = null
) {

    var pageNumber by remember(session) {
        mutableIntStateOf(1)
    }

    var refreshCount by remember(session) {
        mutableIntStateOf(0)
    }

    var result by remember(session) {
        mutableStateOf<ConversationResult?>(null)
    }

    val unauthorized by rememberUpdatedState(
        onUnauthorized
    )

    // Fetch conversations when screen opens,
    // page changes or refresh is requested.

    LaunchedEffect(
        session,
        pageNumber,
        refreshCount,
        refreshKey
    ) {

        result = null

        val response =
            ConversationClient.getConversations(
                session = session,
                pageNumber = pageNumber
            )

        if (response == ConversationResult.Unauthorized) {

            unauthorized()

        } else {

            result = response
        }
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

                        result = null

                        refreshCount++
                    },

                    enabled = result != null
                ) {

                    Text("Refresh")
                }

                TextButton(
                    onClick = onLogout
                ) {

                    Text("Logout")
                }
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

            HorizontalDivider()

            Text(
                text = "Chats",

                modifier = Modifier.padding(16.dp),

                style = MaterialTheme
                    .typography.titleLarge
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
                        }
                    }
                }

                is ConversationResult.Success -> {

                    val conversations =
                        currentResult.conversations

                    if (
                        highlightedConversationId != null &&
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

                    if (conversations.isEmpty()) {

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(24.dp),

                            contentAlignment = Alignment.Center
                        ) {

                            Text(
                                text = if (pageNumber == 1) {
                                    "No conversations yet."
                                } else {
                                    "No more conversations."
                                }
                            )
                        }

                    } else {

                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {

                            items(
                                items = conversations,

                                key = {
                                    it.conversationId
                                }

                            ) { conversation ->

                                ConversationRow(
                                    conversation = conversation,
                                    highlighted = conversation.conversationId ==
                                            highlightedConversationId,
                                )

                                HorizontalDivider(
                                    modifier = Modifier.padding(
                                        start = 76.dp
                                    )
                                )
                            }
                        }
                    }

                    // Pagination Controls

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),

                        horizontalArrangement =
                            Arrangement.SpaceBetween,

                        verticalAlignment =
                            Alignment.CenterVertically
                    ) {

                        TextButton(
                            enabled = pageNumber > 1,

                            onClick = {

                                result = null

                                pageNumber--
                            }
                        ) {

                            Text("Previous")
                        }

                        Text(
                            text = "Page $pageNumber"
                        )

                        TextButton(
                            enabled = conversations.size ==
                                    ConversationClient.PAGE_SIZE,

                            onClick = {

                                result = null

                                pageNumber++
                            }
                        ) {

                            Text("Next")
                        }
                    }
                }
            }
            }

            FloatingActionButton(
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

@Composable
private fun ConversationRow(
    conversation: ConversationSummary,
    highlighted: Boolean,
) {

    val contactName =
        conversation.otherUserName.ifBlank {

            conversation.otherUserMobileNumber
                ?: "Unknown user"
        }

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
    }
}