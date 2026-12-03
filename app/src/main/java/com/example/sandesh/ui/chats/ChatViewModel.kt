package com.example.sandesh.ui.chats

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.MessageSendResult
import com.example.sandesh.data.auth.ContentRevision
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.ConversationSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal const val MessageHistoryPageSize = 30

internal data class ChatSelection(
    val conversationId: Int,
    val participantId: String,
    val participantName: String,
    val participantMobileNumber: String?,
    val isLocked: Boolean,
    val isArchived: Boolean,
)

internal data class ChatHistoryState(
    val messages: List<ChatMessage> = emptyList(),
    val loadedPage: Int = 0,
    val hasMore: Boolean = false,
    val isLoading: Boolean = false,
    val isLoadingOlder: Boolean = false,
    val error: String? = null,
    val failedPage: Int? = null,
    val restricted: Boolean = false,
    val fromCache: Boolean = false,
)

internal fun interface MessageHistoryGateway {
    suspend fun load(
        session: SessionRecord,
        conversationId: Int,
        pageNumber: Int,
        pageSize: Int,
    ): MessageHistoryResult
}

internal fun interface MessageSendGateway {
    suspend fun send(session: SessionRecord, conversationId: Int, text: String, clientMessageId: UUID): MessageSendResult
}

internal data class ComposerState(
    val text: String = "",
    val sending: Boolean = false,
    val uncertain: Boolean = false,
    val error: String? = null,
    val operationId: UUID? = null,
) {
    override fun toString(): String = "ComposerState(sending=$sending, uncertain=$uncertain)"
}

internal class ChatViewModel(
    private val scopeOverride: CoroutineScope? = null,
) : ViewModel() {
    var selection by mutableStateOf<ChatSelection?>(null)
        private set

    var history by mutableStateOf(ChatHistoryState())
        private set

    private val requestScope: CoroutineScope
        get() = scopeOverride ?: viewModelScope

    private var boundSession: SessionRecord? = null
    private var boundUserId: String? = null
    private var boundToken: String? = null
    private var gateway: MessageHistoryGateway? = null
    private var requestJob: Job? = null
    private var requestGeneration = 0L
    private var previousConnectionState = SessionSignalRConnectionState.Disconnected
    private var refreshWhenIdle = false
    private var lastRevision: ContentRevision? = null
    private var sendGeneration = 0L
    private var sendJob: Job? = null
    private val drafts = mutableMapOf<Int, ComposerState>()
    var composer by mutableStateOf(ComposerState())
        private set

    private fun updateComposer(value: ComposerState) {
        composer = value
        selection?.let { selected ->
            if (value == ComposerState()) drafts.remove(selected.conversationId)
            else drafts[selected.conversationId] = value
        }
    }

    fun updateDraft(text: String) {
        if (selection == null || history.restricted || composer.sending || composer.uncertain) return
        if (text.length <= 5000) updateComposer(ComposerState(text = text))
    }

    // Discard is explicit: the UI warns that an uncertain message may already exist on the server.
    fun discardDraft() {
        if (!composer.sending) updateComposer(ComposerState())
    }

    fun sendMessage(sendGateway: MessageSendGateway) {
        val selected = selection ?: return
        val session = boundSession ?: return
        if (composer.sending || history.restricted || history.loadedPage == 0 || selected.isLocked ||
            previousConnectionState != SessionSignalRConnectionState.Connected) return
        val text = composer.text.trim()
        if (text.isEmpty() || text.length > 5000) return
        val operationId = composer.operationId ?: UUID.randomUUID()
        val generation = ++sendGeneration
        val wasUncertain = composer.uncertain
        updateComposer(ComposerState(text, sending = true, uncertain = wasUncertain, operationId = operationId))
        // LAZY avoids assigning an already-completed job over a newer job in synchronous test gateways.
        val job = requestScope.launch(start = CoroutineStart.LAZY) {
            val result = try {
                sendGateway.send(session, selected.conversationId, text, operationId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                MessageSendResult.Unconfirmed("Send not confirmed. Retry uses the same message ID.")
            }
            if (generation != sendGeneration || boundSession !== session || selection != selected) return@launch
            sendJob = null
            when (result) {
                MessageSendResult.Accepted -> {
                    updateComposer(ComposerState())
                    refreshHistory()
                }
                MessageSendResult.Restricted -> {
                    closeConversation()
                    drafts.remove(selected.conversationId)
                }
                MessageSendResult.Disconnected -> updateComposer(composer.copy(
                    sending = false, uncertain = wasUncertain, error = "Not connected. Reconnect and retry."
                ))
                is MessageSendResult.InvalidRequest -> updateComposer(composer.copy(
                    sending = false, uncertain = wasUncertain, error = result.message
                ))
                is MessageSendResult.Unconfirmed -> updateComposer(composer.copy(
                    sending = false, uncertain = true, error = result.message
                ))
            }
        }
        sendJob = job
        job.start()
    }

    private fun stopSend() {
        if (composer.sending) updateComposer(composer.copy(
            sending = false, uncertain = true, error = "Send not confirmed. Retry uses the same message ID."
        ))
        sendGeneration++
        sendJob?.cancel()
        sendJob = null
    }

    fun observeContentRevision(session: SessionRecord, revision: ContentRevision) {
        bindSession(session)
        val previous = lastRevision
        lastRevision = revision
        if (previous == null || previous == revision) return
        if (previous.sensitiveVersion != revision.sensitiveVersion) {
            // Conservative: a lock/clear/delete event may invalidate currently visible data.
            closeConversation()
            drafts.clear()
        } else if (previous.version != revision.version) {
            refreshHistory()
        }
    }

    private fun refreshHistory() {
        if (selection == null || history.restricted ||
            previousConnectionState != SessionSignalRConnectionState.Connected) return
        if (requestJob?.isActive == true) refreshWhenIdle = true
        else loadPage(pageNumber = 1, retainMessages = history.messages.isNotEmpty())
    }

    fun bindSession(session: SessionRecord) {
        if (boundUserId != null &&
            (boundUserId != session.userId || boundToken != session.token)
        ) {
            closeConversation()
            drafts.clear()
            lastRevision = null
        }
        boundUserId = session.userId
        boundToken = session.token
    }

    fun openConversation(
        session: SessionRecord,
        conversation: ConversationSummary,
        historyGateway: MessageHistoryGateway,
    ) {
        val next = ChatSelection(
            conversationId = conversation.conversationId,
            participantId = conversation.otherUserId,
            participantName = conversation.otherUserName,
            participantMobileNumber = conversation.otherUserMobileNumber,
            isLocked = conversation.isLocked,
            isArchived = conversation.isArchived,
        )
        if (selection == next && boundSession === session) return

        bindSession(session)
        stopSend()
        requestJob?.cancel()
        requestJob = null
        refreshWhenIdle = false
        requestGeneration++
        boundUserId = session.userId
        boundToken = session.token
        boundSession = session
        gateway = historyGateway
        selection = next
        composer = if (next.isLocked) ComposerState() else drafts[next.conversationId] ?: ComposerState()
        if (next.isLocked) drafts.remove(next.conversationId)
        history = if (next.isLocked) {
            ChatHistoryState(restricted = true)
        } else {
            ChatHistoryState()
        }
        if (!next.isLocked) loadPage(pageNumber = 1, retainMessages = false)
    }

    fun closeConversation() {
        stopSend()
        composer = ComposerState()
        requestJob?.cancel()
        requestJob = null
        requestGeneration++
        refreshWhenIdle = false
        selection = null
        boundSession = null
        gateway = null
        history = ChatHistoryState()
    }

    fun clearSession() {
        closeConversation()
        boundUserId = null
        boundToken = null
        drafts.clear()
        lastRevision = null
        previousConnectionState = SessionSignalRConnectionState.Disconnected
    }

    fun retry() {
        val current = selection ?: return
        if (requestJob?.isActive == true || current.isLocked) return
        val page = history.failedPage
            ?: if (history.loadedPage > 0) history.loadedPage + 1 else 1
        loadPage(pageNumber = page, retainMessages = history.messages.isNotEmpty())
    }

    fun loadOlder() {
        if (requestJob?.isActive == true || !history.hasMore || history.restricted) return
        loadPage(pageNumber = history.loadedPage + 1, retainMessages = true)
    }

    fun onConnectionStateChanged(state: SessionSignalRConnectionState) {
        val reconnected = state == SessionSignalRConnectionState.Connected &&
                previousConnectionState != SessionSignalRConnectionState.Connected
        previousConnectionState = state
        if (state != SessionSignalRConnectionState.Connected && history.loadedPage > 0) {
            history = history.copy(loadedPage = 0, hasMore = false, fromCache = true, failedPage = 1)
        }
        if (reconnected) refreshHistory()
    }

    private fun loadPage(pageNumber: Int, retainMessages: Boolean) {
        val currentSelection = selection ?: return
        val session = boundSession ?: return
        val currentGateway = gateway ?: return
        if (requestJob?.isActive == true) return

        val generation = ++requestGeneration
        history = history.copy(
            messages = if (retainMessages) history.messages else emptyList(),
            isLoading = pageNumber == 1 && !retainMessages,
            isLoadingOlder = pageNumber > 1 || retainMessages,
            error = null,
            failedPage = null,
            restricted = false,
        )

        val job = requestScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = currentGateway.load(
                    session,
                    currentSelection.conversationId,
                    pageNumber,
                    MessageHistoryPageSize,
                )
                if (!owns(generation, session, currentSelection)) return@launch

                history = when (result) {
                    is MessageHistoryResult.Success -> {
                        // First page is authoritative after reconnect or invalidation.
                        val existing = if (pageNumber > 1 && retainMessages) history.messages else emptyList()
                        val unique = LinkedHashMap<Int, ChatMessage>()
                        existing.forEach { unique[it.id] = it }
                        result.messages.forEach { unique[it.id] = it }
                        val ordered = unique.values.sortedWith(
                            compareBy<ChatMessage> { it.sentAt }.thenBy { it.id }
                        )
                        ChatHistoryState(
                            messages = ordered,
                            loadedPage = pageNumber,
                            hasMore = result.messages.size == MessageHistoryPageSize,
                        )
                    }
                    is MessageHistoryResult.Cached -> ChatHistoryState(
                        messages = result.messages,
                        fromCache = true,
                        failedPage = 1,
                        error = "Offline - showing saved history. Reconnect to update.",
                    )
                    MessageHistoryResult.Disconnected -> history.copy(
                        isLoading = false,
                        isLoadingOlder = false,
                        error = "Live connection is unavailable. Reconnect and try again.",
                        failedPage = pageNumber,
                    )
                    MessageHistoryResult.Restricted -> {
                        stopSend()
                        updateComposer(ComposerState())
                        ChatHistoryState(error = "This conversation requires privacy access that is not available.", restricted = true)
                    }
                    is MessageHistoryResult.InvalidRequest -> history.copy(
                        isLoading = false,
                        isLoadingOlder = false,
                        error = result.message,
                        failedPage = pageNumber,
                    )
                    is MessageHistoryResult.Failure -> history.copy(
                        isLoading = false,
                        isLoadingOlder = false,
                        error = result.message,
                        failedPage = pageNumber,
                    )
                }
            } finally {
                if (generation == requestGeneration) {
                    requestJob = null
                    if (refreshWhenIdle &&
                        previousConnectionState == SessionSignalRConnectionState.Connected &&
                        selection != null &&
                        !history.restricted
                    ) {
                        refreshWhenIdle = false
                        loadPage(pageNumber = 1, retainMessages = history.messages.isNotEmpty())
                    }
                }
            }
        }
        requestJob = job
        job.start()
    }

    private fun owns(
        generation: Long,
        session: SessionRecord,
        expectedSelection: ChatSelection,
    ): Boolean = generation == requestGeneration &&
            boundSession === session &&
            selection == expectedSelection
}
