// Owns a conversation's history, drafts, message actions, and send operations.
package com.example.sandesh.ui.chats

import com.example.sandesh.model.Attachment
import com.example.sandesh.model.SharedLocation
import com.example.sandesh.data.attachments.AttachmentCapabilities
import com.example.sandesh.data.attachments.AttachmentDraft
import com.example.sandesh.data.attachments.AttachmentDraftStatus


import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.messages.MessageHistoryCacheRevision
import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.rejectsCachedHistory
import com.example.sandesh.data.messages.MessageMutationResult
import com.example.sandesh.data.messages.MessageSendResult
import com.example.sandesh.data.auth.ContentRevision
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.ReplyPreview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal const val MessageHistoryPageSize = 30
private const val RetainedHistoryLimit = 8
internal const val RecentHistoryPrewarmLimit = 3
private const val RetainedMessagesPerChat = 300
private const val SavedHistoryNotice = "Offline - showing saved history. Reconnect to update."

internal data class ChatSelection(
    val conversationId: Int,
    val participantId: String,
    val participantName: String,
    val participantMobileNumber: String?,
    val isLocked: Boolean,
    val isArchived: Boolean,
) {
    val isNormal: Boolean get() = !isLocked && !isArchived
}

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
    val isRefreshing: Boolean = false,
)

internal fun interface MessageHistoryGateway {
    suspend fun load(
        session: SessionRecord,
        conversationId: Int,
        pageNumber: Int,
        pageSize: Int,
    ): MessageHistoryResult

    fun cacheRevision(session: SessionRecord): MessageHistoryCacheRevision? = null
    suspend fun readCached(
        session: SessionRecord, conversationId: Int, revision: MessageHistoryCacheRevision,
    ): List<ChatMessage>? = null
}

internal fun interface MessageSendGateway {
    suspend fun send(
        session: SessionRecord, conversationId: Int, text: String,
        clientMessageId: UUID, replyToMessageId: Int?,
    ): MessageSendResult
}

internal fun interface MediaSendGateway {
    suspend fun send(session: SessionRecord, conversationId: Int, text: String, clientMessageId: UUID,
                     replyToMessageId: Int?, attachmentIds: List<String>, location: SharedLocation?): MessageSendResult
}

internal interface AttachmentTransferGateway {
    suspend fun capabilities(session: SessionRecord): AttachmentCapabilities
    suspend fun upload(session: SessionRecord, conversationId: Int, draft: AttachmentDraft,
                       limits: AttachmentCapabilities, remainingBytes: Long): Attachment
    suspend fun cancel(session: SessionRecord, attachmentId: String)
}

internal data class ComposerState(
    val text: String = "",
    val sending: Boolean = false,
    val uncertain: Boolean = false,
    val error: String? = null,
    val operationId: UUID? = null,
    val replyToMessageId: Int? = null,
    val replyPreview: ReplyPreview? = null,
    val editingMessageId: Int? = null,
    val attachments: List<AttachmentDraft> = emptyList(),
) {
    override fun toString(): String = "ComposerState(sending=$sending, uncertain=$uncertain)"
}

internal data class LocationSendState(
    val sending: Boolean = false,
    val unconfirmed: Boolean = false,
    val error: String? = null,
)

private class PendingHistoryRead(val conversationId: Int, val completion: Deferred<Unit>)

private class LocationSendAttempt(
    val clientMessageId: UUID,
    val point: SharedLocation,
    val state: LocationSendState = LocationSendState(),
)

internal class ChatViewModel(
    private val scopeOverride: CoroutineScope? = null,
    private val nowMillis: () -> Long = System::currentTimeMillis,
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
    private val retainedHistory = LinkedHashMap<Int, List<ChatMessage>>(RetainedHistoryLimit, 0.75f, true)
    private var retainedHistoryOwner: SessionRecord? = null
    private var retainedHistoryRevision: MessageHistoryCacheRevision? = null
    private var displayedHistoryRevision: MessageHistoryCacheRevision? = null
    private val prewarmAttempts = mutableSetOf<Int>()
    private var pendingHistoryRead: PendingHistoryRead? = null
    private var historyReadGeneration = 0L
    private var openingJob: Job? = null
    var openingConversationId by mutableStateOf<Int?>(null)
        private set
    private var previousConnectionState = SessionSignalRConnectionState.Disconnected
    private var refreshWhenIdle = false
    private var lastRevision: ContentRevision? = null
    private var sendGeneration = 0L
    private var sendJob: Job? = null
    private var locationSendOwner: SessionRecord? = null
    private var locationSendJob: Job? = null
    private val locationSends = mutableStateMapOf<Int, LocationSendAttempt>()
    val locationSendState: LocationSendState?
        get() = selection?.takeIf { locationSendOwner === boundSession }?.let {
            locationSends[it.conversationId]?.state
        }
    private var mutationJob: Job? = null
    private var mutationGeneration = 0L
    private var editDraftBackup: ComposerState? = null
    private val locallyDeletedForMe = mutableSetOf<Int>()
    private val locallyDeletedForEveryone = mutableSetOf<Int>()
    private val locallyEdited = mutableMapOf<Int, ChatMessage>()
    private var privateAuthorized = false
    private val drafts = mutableMapOf<Int, ComposerState>()
    var composer by mutableStateOf(ComposerState())
        private set
    var actions by mutableStateOf(MessageActionState())
        private set

    private fun updateComposer(value: ComposerState) {
        composer = value
        selection?.let { selected ->
            if (selected.isLocked || value == ComposerState()) drafts.remove(selected.conversationId)
            else drafts[selected.conversationId] = value
        }
    }

    fun updateDraft(text: String) {
        if (selection == null || history.restricted || composer.sending || composer.uncertain) return
        if (text.length <= 5000) updateComposer(composer.copy(text = text, error = null, operationId = null))
    }

    fun addAttachment(expectedSession: SessionRecord, conversationId: Int, item: AttachmentDraft): Boolean {
        if (boundSession !== expectedSession || selection?.conversationId != conversationId ||
            history.restricted || composer.sending || composer.uncertain || composer.editingMessageId != null ||
            composer.attachments.any { it.key == item.key }) return false
        updateComposer(composer.copy(attachments = composer.attachments + item, operationId = null, error = null))
        return true
    }

    fun removeAttachment(key: String) {
        if (!composer.sending && !composer.uncertain) updateComposer(composer.copy(
            attachments = composer.attachments.filterNot { it.key == key }, operationId = null, error = null))
    }

    fun sendDirectLocation(
        session: SessionRecord,
        selected: ChatSelection,
        point: SharedLocation,
        mediaGateway: MediaSendGateway,
        authorized: () -> Boolean,
    ): Boolean {
        if (!point.isValid() || locationSends[selected.conversationId] != null) return false
        return startLocationSend(session, selected, LocationSendAttempt(UUID.randomUUID(), point), mediaGateway, authorized)
    }

    fun retryDirectLocation(
        session: SessionRecord,
        selected: ChatSelection,
        mediaGateway: MediaSendGateway,
        authorized: () -> Boolean,
    ) {
        val pending = locationSends[selected.conversationId] ?: return
        startLocationSend(session, selected, pending, mediaGateway, authorized)
    }

    fun dismissDirectLocation(session: SessionRecord, selected: ChatSelection) {
        if (selection !== selected || boundSession !== session || locationSendOwner !== session) return
        val pending = locationSends[selected.conversationId] ?: return
        if (!pending.state.sending) locationSends.remove(selected.conversationId)
    }

    private fun startLocationSend(
        session: SessionRecord,
        selected: ChatSelection,
        pending: LocationSendAttempt,
        mediaGateway: MediaSendGateway,
        authorized: () -> Boolean,
    ): Boolean {
        fun canDispatch() =
            boundSession === session && locationSendOwner === session && selection === selected &&
                selected.conversationId > 0 && pending.point.isValid() &&
                (!selected.isLocked || privateAuthorized) && !history.restricted && !history.fromCache &&
                history.loadedPage > 0 && previousConnectionState == SessionSignalRConnectionState.Connected &&
                !composer.sending && !composer.uncertain && composer.editingMessageId == null &&
                composer.attachments.isEmpty() && authorized()

        val id = selected.conversationId
        if (locationSendJob != null || pending.state.sending || !canDispatch()) return false

        // The immutable payload and client ID belong to this operation, independently of the composer.
        val attempt = LocationSendAttempt(pending.clientMessageId, pending.point, pending.state.copy(sending = true))
        locationSends[id] = attempt
        fun ownsAttempt() = boundSession === session && locationSendOwner === session && selection === selected &&
            locationSends[id] === attempt
        fun finish(state: LocationSendState) {
            if (!ownsAttempt()) return
            locationSendJob = null
            locationSends[id] = LocationSendAttempt(attempt.clientMessageId, attempt.point, state)
        }

        val job = requestScope.launch(start = CoroutineStart.LAZY) {
            if (!ownsAttempt()) return@launch
            if (!canDispatch()) {
                finish(LocationSendState(unconfirmed = pending.state.unconfirmed))
                return@launch
            }
            val result = try {
                mediaGateway.send(session, id, "", attempt.clientMessageId, null, emptyList(), attempt.point)
            } catch (cancelled: CancellationException) {
                finish(LocationSendState(unconfirmed = true))
                throw cancelled
            } catch (_: Exception) {
                MessageSendResult.Unconfirmed("Location send not confirmed.")
            }
            if (!ownsAttempt()) return@launch
            when (result) {
                MessageSendResult.Accepted -> {
                    locationSendJob = null
                    locationSends.remove(id)
                    refreshHistory()
                }
                MessageSendResult.Restricted -> {
                    // Close the chat immediately. Existing privacy invalidation owns draft cleanup.
                    locationSends.remove(id)
                    locationSendJob = null
                    closeConversation()
                }
                is MessageSendResult.Unconfirmed -> finish(LocationSendState(unconfirmed = true))
                is MessageSendResult.InvalidRequest -> finish(
                    LocationSendState(unconfirmed = pending.state.unconfirmed, error = result.message)
                )
                MessageSendResult.Disconnected, MessageSendResult.PendingAttachmentsUnavailable ->
                    finish(LocationSendState(unconfirmed = pending.state.unconfirmed))
            }
        }
        locationSendJob = job
        if (!job.start()) finish(LocationSendState(unconfirmed = pending.state.unconfirmed))
        return true
    }

    // Discard is explicit: the UI warns that an uncertain message may already exist on the server.
    fun discardDraft() {
        if (!composer.sending) updateComposer(ComposerState())
    }

    fun selectMessage(message: ChatMessage) {
        if (!composer.sending && !composer.uncertain && composer.editingMessageId == null &&
            history.messages.any { it.id == message.id }
        ) actions = MessageActionState(selected = message)
    }

    fun dismissMessageActions() { if (!actions.busy) actions = MessageActionState() }

    fun beginReply(message: ChatMessage) {
        val session = boundSession ?: return
        if (composer.sending || composer.uncertain) return
        if (!message.canReply(previousConnectionState == SessionSignalRConnectionState.Connected)) return
        editDraftBackup = null
        updateComposer(composer.copy(
            replyToMessageId = message.id,
            replyPreview = message.replyPreviewForComposer(session.userId),
            editingMessageId = null,
            operationId = null,
            error = null,
            uncertain = false,
        ))
        actions = MessageActionState()
    }

    fun cancelReply() {
        if (!composer.sending && !composer.uncertain) updateComposer(composer.copy(replyToMessageId = null, replyPreview = null, operationId = null))
    }

    fun beginEdit(message: ChatMessage) {
        val session = boundSession ?: return
        if (composer.sending || composer.uncertain) return
        if (!message.canEdit(session.userId, previousConnectionState == SessionSignalRConnectionState.Connected, nowMillis())) return
        editDraftBackup = composer.takeIf { it.editingMessageId == null }
        updateComposer(ComposerState(text = message.text, editingMessageId = message.id))
        actions = MessageActionState()
    }

    fun cancelEdit() {
        if (composer.sending || composer.editingMessageId == null) return
        updateComposer(editDraftBackup ?: ComposerState())
        editDraftBackup = null
    }

    fun showMessageInfo(message: ChatMessage) {
        val session = boundSession ?: return
        if (message.canShowInfo(session.userId)) actions = MessageActionState(infoMessageId = message.id)
    }

    fun requestDelete(message: ChatMessage, forEveryone: Boolean) {
        val session = boundSession ?: return
        val connected = previousConnectionState == SessionSignalRConnectionState.Connected
        val allowed = if (forEveryone) message.canDeleteForEveryone(session.userId, connected, nowMillis())
        else message.canDeleteForMe(connected)
        if (allowed) actions = MessageActionState(deleteConfirmation = DeleteConfirmation(message, forEveryone))
    }

    fun cancelDelete() { if (!actions.busy) actions = MessageActionState() }

    fun submitComposer(sendGateway: MessageSendGateway, mutationGateway: MessageMutationGateway,
                       mediaGateway: MediaSendGateway? = null, transferGateway: AttachmentTransferGateway? = null) {
        if (locationSendState?.sending == true) return
        if (composer.editingMessageId != null) saveEdit(mutationGateway)
        else sendMessage(sendGateway, mediaGateway, transferGateway)
    }

    fun sendMessage(sendGateway: MessageSendGateway, mediaGateway: MediaSendGateway? = null,
                    transferGateway: AttachmentTransferGateway? = null) {
        val selected = selection ?: return
        val session = boundSession ?: return
        if (locationSendState?.sending == true || composer.sending || history.restricted || history.loadedPage == 0 ||
            (selected.isLocked && !privateAuthorized) ||
            previousConnectionState != SessionSignalRConnectionState.Connected) return
        val text = composer.text.trim()
        val attachments = composer.attachments
        val hasAttachments = attachments.isNotEmpty()
        if ((text.isEmpty() && !hasAttachments) || text.length > 5000 || (hasAttachments && mediaGateway == null) ||
            (attachments.any { it.uploaded == null } && transferGateway == null)) return
        val operationId = composer.operationId ?: UUID.randomUUID()
        val replyId = composer.replyToMessageId
        val replyPreview = composer.replyPreview
        val generation = ++sendGeneration
        val wasUncertain = composer.uncertain
        updateComposer(ComposerState(
            text = text, sending = true, uncertain = wasUncertain, operationId = operationId,
            replyToMessageId = replyId, replyPreview = replyPreview, attachments = attachments,
        ))
        // LAZY avoids assigning an already-completed job over a newer job in synchronous test gateways.
        val job = requestScope.launch(start = CoroutineStart.LAZY) {
            val uploadedDrafts = attachments.toMutableList()
            if (uploadedDrafts.any { it.uploaded == null }) {
                val transfer = transferGateway
                if (transfer == null) {
                    if (generation == sendGeneration) updateComposer(composer.copy(
                        sending = false, error = "Attachment upload is unavailable."
                    ))
                    return@launch
                }
                val limits = try { transfer.capabilities(session) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    if (generation == sendGeneration && boundSession === session && selection == selected) {
                        updateComposer(composer.copy(sending = false, error = "Unable to validate attachments. Try again."))
                    }
                    return@launch
                }
                for (index in uploadedDrafts.indices) {
                    val draft = uploadedDrafts[index]
                    if (draft.uploaded != null) continue
                    uploadedDrafts[index] = draft.copy(status = AttachmentDraftStatus.Uploading, error = null)
                    if (generation == sendGeneration && boundSession === session && selection == selected) {
                        updateComposer(composer.copy(attachments = uploadedDrafts.toList()))
                    }
                    val uploaded = try {
                        transfer.upload(
                            session, selected.conversationId, draft, limits,
                            limits.maxTotalBytes - uploadedDrafts.mapNotNull { it.uploaded }.sumOf { it.fileSize }
                        )
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        uploadedDrafts[index] = draft.copy(
                            status = AttachmentDraftStatus.Failed,
                            error = failure.message ?: "Upload failed. Try again."
                        )
                        if (generation == sendGeneration && boundSession === session && selection == selected) {
                            sendJob = null
                            updateComposer(composer.copy(
                                sending = false, uncertain = false, attachments = uploadedDrafts.toList(),
                                error = uploadedDrafts[index].error
                            ))
                        }
                        return@launch
                    }
                    uploadedDrafts[index] = draft.copy(
                        status = AttachmentDraftStatus.Uploaded, uploaded = uploaded, error = null
                    )
                    if (generation == sendGeneration && boundSession === session && selection == selected) {
                        updateComposer(composer.copy(attachments = uploadedDrafts.toList()))
                    }
                }
            }
            val result = try {
                if (hasAttachments) mediaGateway!!.send(
                    session, selected.conversationId, text, operationId, replyId,
                    uploadedDrafts.mapNotNull { it.uploaded?.id }, location = null
                ) else sendGateway.send(session, selected.conversationId, text, operationId, replyId)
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
                MessageSendResult.PendingAttachmentsUnavailable -> {
                    val transfer = transferGateway
                    uploadedDrafts.mapNotNull { it.uploaded?.id }.forEach { id ->
                        try { transfer?.cancel(session, id) } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { Unit }
                    }
                    updateComposer(composer.copy(
                        sending = false, uncertain = false,
                        attachments = uploadedDrafts.map {
                            it.copy(status = AttachmentDraftStatus.RetryRequired, uploaded = null, error = null)
                        },
                        error = "Pending files expired. Send again to re-upload them."
                    ))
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

    private fun saveEdit(gateway: MessageMutationGateway) {
        val selected = selection ?: return
        val session = boundSession ?: return
        val messageId = composer.editingMessageId ?: return
        val text = composer.text.trim()
        if (text.length !in 1..5000 || mutationJob?.isActive == true ||
            previousConnectionState != SessionSignalRConnectionState.Connected) return
        val generation = ++mutationGeneration
        updateComposer(composer.copy(sending = true, error = null))
        val job = requestScope.launch(start = CoroutineStart.LAZY) {
            val result = try { gateway.edit(session, messageId, text) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { MessageMutationResult.Unconfirmed("Edit not confirmed. Refresh before retrying.") }
            if (generation != mutationGeneration || boundSession !== session || selection != selected) return@launch
            mutationJob = null
            when (result) {
                is MessageMutationResult.Edited -> {
                    applyEdited(result.message)
                    updateComposer(editDraftBackup ?: ComposerState())
                    editDraftBackup = null
                    refreshHistory()
                }
                MessageMutationResult.Restricted -> closeConversation()
                MessageMutationResult.Disconnected -> updateComposer(composer.copy(sending = false, error = "Not connected. Reconnect and retry."))
                is MessageMutationResult.Rejected -> updateComposer(composer.copy(sending = false, error = result.message))
                is MessageMutationResult.Unconfirmed -> updateComposer(composer.copy(sending = false, error = result.message))
                MessageMutationResult.Deleted -> updateComposer(composer.copy(sending = false))
            }
        }
        mutationJob = job
        job.start()
    }

    fun confirmDelete(gateway: MessageMutationGateway) {
        val confirmation = actions.deleteConfirmation ?: return
        val selected = selection ?: return
        val session = boundSession ?: return
        if (actions.busy || mutationJob?.isActive == true) return
        val generation = ++mutationGeneration
        actions = actions.copy(busy = true, error = null)
        val job = requestScope.launch(start = CoroutineStart.LAZY) {
            val result = try { gateway.delete(session, selected.conversationId, confirmation.message.id, confirmation.forEveryone) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { MessageMutationResult.Unconfirmed("Deletion not confirmed. Refresh before retrying.") }
            if (generation != mutationGeneration || boundSession !== session || selection != selected) return@launch
            mutationJob = null
            when (result) {
                MessageMutationResult.Deleted -> {
                    applyDeleted(confirmation.message.id, confirmation.forEveryone)
                    actions = MessageActionState()
                    refreshHistory()
                }
                MessageMutationResult.Restricted -> closeConversation()
                MessageMutationResult.Disconnected -> actions = actions.copy(busy = false, error = "Not connected. Reconnect and retry.")
                is MessageMutationResult.Rejected -> actions = actions.copy(busy = false, error = result.message)
                is MessageMutationResult.Unconfirmed -> actions = actions.copy(busy = false, error = result.message)
                is MessageMutationResult.Edited -> actions = actions.copy(busy = false)
            }
        }
        mutationJob = job
        job.start()
    }

    private fun applyEdited(edited: ChatMessage) {
        if (selection?.conversationId != edited.conversationId || edited.id in locallyDeletedForEveryone) return
        locallyEdited[edited.id] = edited
        history = history.copy(messages = history.messages.map { message ->
            when {
                message.id == edited.id && !message.isDeletedForEveryone -> edited
                message.replyToMessageId == edited.id -> message.copy(replyPreview = edited.replyPreviewForComposer(boundSession?.userId.orEmpty()))
                else -> message
            }
        })
    }

    private fun applyDeleted(messageId: Int, forEveryone: Boolean) {
        locallyEdited.remove(messageId)
        if (forEveryone) locallyDeletedForEveryone += messageId else locallyDeletedForMe += messageId
        history = history.copy(messages = history.messages.mapNotNull { message ->
            when {
                message.id == messageId && !forEveryone -> null
                message.id == messageId -> message.copy(
                    text = "", type = 0, isDeletedForEveryone = true, editedAt = null,
                    replyToMessageId = null, replyPreview = null, attachments = emptyList(), location = null,
                )
                message.replyToMessageId == messageId -> message.copy(replyPreview = ReplyPreview(
                    text = if (forEveryone) "This message was deleted" else "Message unavailable"
                ))
                else -> message
            }
        })
    }

    private fun stopSend() {
        if (composer.sending) updateComposer(composer.copy(
            sending = false, uncertain = true, error = "Send not confirmed. Retry uses the same message ID."
        ))
        sendGeneration++
        sendJob?.cancel()
        sendJob = null
    }

    private fun stopLocationSend(keepPending: Boolean) {
        selection?.conversationId?.let { id ->
            val attempt = locationSends[id]
            if (!keepPending) locationSends.remove(id)
            else if (attempt?.state?.sending == true) {
                // An invocation may already have reached SignalR. Retain its ID for an explicit retry.
                locationSends[id] = LocationSendAttempt(
                    attempt.clientMessageId, attempt.point, LocationSendState(unconfirmed = true),
                )
            }
        }
        val job = locationSendJob
        locationSendJob = null
        job?.cancel()
    }

    private fun stopMutation() {
        mutationGeneration++
        mutationJob?.cancel()
        mutationJob = null
        editDraftBackup = null
        actions = MessageActionState()
    }

    private fun scopeRetainedHistory(session: SessionRecord, revision: MessageHistoryCacheRevision?) {
        if (retainedHistoryOwner === session && retainedHistoryRevision == revision) return
        cancelHistoryRead()
        retainedHistory.clear()
        prewarmAttempts.clear()
        retainedHistoryOwner = session
        retainedHistoryRevision = revision
    }

    private fun cancelHistoryRead() {
        historyReadGeneration++
        pendingHistoryRead?.completion?.cancel()
        pendingHistoryRead = null
    }

    private fun retainHistory(conversationId: Int, messages: List<ChatMessage>) {
        retainedHistory[conversationId] = messages.takeLast(RetainedMessagesPerChat)
        if (retainedHistory.size > RetainedHistoryLimit) retainedHistory.remove(retainedHistory.keys.first())
    }

    private fun retainOpenHistory() {
        val session = boundSession ?: return
        val selected = selection?.takeIf { it.isNormal } ?: return
        val revision = displayedHistoryRevision ?: return
        if (history.restricted || gateway?.cacheRevision(session) != revision) return
        scopeRetainedHistory(session, revision)
        retainHistory(selected.conversationId, history.messages)
    }

    suspend fun prewarmRecentHistory(
        session: SessionRecord,
        conversationIds: List<Int>,
        historyGateway: MessageHistoryGateway,
        isEligible: (Int) -> Boolean,
    ) {
        val revision = historyGateway.cacheRevision(session) ?: return
        scopeRetainedHistory(session, revision)
        val caller = currentCoroutineContext()[Job]
        for (id in conversationIds.take(RecentHistoryPrewarmLimit)) {
            if (selection != null || openingConversationId != null ||
                historyGateway.cacheRevision(session) != revision || prewarmAttempts.size >= RecentHistoryPrewarmLimit
            ) return
            if (!isEligible(id) || id in retainedHistory || !prewarmAttempts.add(id)) continue
            prepareHistory(session, id, revision, historyGateway, prioritize = false) { caller?.isActive != false && isEligible(id) }
        }
    }

    private suspend fun prepareHistory(
        session: SessionRecord,
        conversationId: Int,
        revision: MessageHistoryCacheRevision,
        historyGateway: MessageHistoryGateway,
        prioritize: Boolean,
        isEligible: () -> Boolean,
    ) {
        if (retainedHistoryOwner !== session || retainedHistoryRevision != revision ||
            conversationId in retainedHistory || !isEligible()
        ) return

        val pending = pendingHistoryRead?.takeIf { it.conversationId == conversationId } ?: run {
            if (pendingHistoryRead != null && !prioritize) return
            cancelHistoryRead()
            val generation = historyReadGeneration
            val completion = requestScope.async(start = CoroutineStart.LAZY) {
                try {
                    val messages = try {
                        historyGateway.readCached(session, conversationId, revision)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    currentCoroutineContext().ensureActive()
                    // A prepared read never replaces history accepted while the disk read was running.
                    if (messages != null && generation == historyReadGeneration &&
                        historyGateway.cacheRevision(session) == revision && isEligible() &&
                        conversationId !in retainedHistory
                    ) retainHistory(conversationId, messages)
                } finally {
                    if (generation == historyReadGeneration) pendingHistoryRead = null
                }
            }
            PendingHistoryRead(conversationId, completion).also { pendingHistoryRead = it }
        }
        try {
            pending.completion.await()
        } catch (_: CancellationException) {
            // A higher-priority read can supersede this work without cancelling its caller.
            currentCoroutineContext().ensureActive()
        }
    }

    fun cancelPendingConversationOpen() {
        val id = openingConversationId ?: return
        val job = openingJob
        openingJob = null
        openingConversationId = null
        job?.cancel()
        if (pendingHistoryRead?.conversationId == id) cancelHistoryRead()
    }

    fun observeHistoryCacheRevision(session: SessionRecord, revision: MessageHistoryCacheRevision?) {
        scopeRetainedHistory(session, revision)
        if (boundSession !== session || !history.fromCache ||
            displayedHistoryRevision == null || displayedHistoryRevision == revision
        ) return

        // Revocation covers a cached conversation already on screen as well as retained entries.
        requestJob?.cancel()
        requestJob = null
        requestGeneration++
        refreshWhenIdle = false
        displayedHistoryRevision = null
        history = ChatHistoryState(failedPage = 1, error = "Chat access changed. Please refresh.")
        refreshHistory()
    }

    fun observeContentRevision(session: SessionRecord, revision: ContentRevision) {
        bindSession(session)
        val previous = lastRevision
        lastRevision = revision
        if (previous == null || previous == revision) return
        if (previous.sensitiveVersion != revision.sensitiveVersion) {
            // Conservative: a lock/clear/delete event may invalidate currently visible data.
            displayedHistoryRevision = null
            retainedHistory.clear()
            closeConversation()
            drafts.clear()
            locationSends.clear()
        } else if (previous.version != revision.version) {
            refreshHistory()
        }
    }

    private fun refreshHistory() {
        if (selection == null || history.restricted ||
            previousConnectionState != SessionSignalRConnectionState.Connected) return
        if (requestJob?.isActive == true) refreshWhenIdle = true
        else loadPage(pageNumber = 1, retainMessages = history.fromCache || history.messages.isNotEmpty())
    }

    fun bindSession(session: SessionRecord) {
        if (locationSendOwner !== session) {
            stopLocationSend(keepPending = false)
            locationSends.clear()
            locationSendOwner = session
        }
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
        privacyAuthorized: Boolean = false,
        canOpen: () -> Boolean = { true },
    ) {
        val next = ChatSelection(
            conversationId = conversation.conversationId,
            participantId = conversation.otherUserId,
            participantName = conversation.otherUserName,
            participantMobileNumber = conversation.otherUserMobileNumber,
            isLocked = conversation.isLocked,
            isArchived = conversation.isArchived,
        )
        if (!canOpen()) return
        if (selection == next && boundSession === session) {
            cancelPendingConversationOpen()
            return
        }
        if (openingConversationId == next.conversationId && retainedHistoryOwner === session) return
        cancelPendingConversationOpen()
        val revision = historyGateway.cacheRevision(session)
        scopeRetainedHistory(session, revision)
        if (!next.isNormal || revision == null || next.conversationId in retainedHistory) {
            if (pendingHistoryRead != null) cancelHistoryRead()
            publishConversation(session, next, historyGateway, privacyAuthorized)
            return
        }

        // Keep the current destination visible until this local lookup completes.
        openingConversationId = next.conversationId
        val job = requestScope.launch(start = CoroutineStart.LAZY) {
            try {
                prepareHistory(session, next.conversationId, revision, historyGateway, prioritize = true, isEligible = canOpen)
                currentCoroutineContext().ensureActive()
                if (canOpen() && historyGateway.cacheRevision(session) == revision) {
                    publishConversation(session, next, historyGateway, privacyAuthorized)
                }
            } finally {
                if (openingJob === currentCoroutineContext()[Job]) {
                    openingJob = null
                    openingConversationId = null
                }
            }
        }
        openingJob = job
        job.start()
    }

    private fun publishConversation(
        session: SessionRecord,
        next: ChatSelection,
        historyGateway: MessageHistoryGateway,
        privacyAuthorized: Boolean,
    ) {
        retainOpenHistory()
        bindSession(session)
        stopSend()
        stopLocationSend(keepPending = selection?.isLocked == false)
        stopMutation()
        requestJob?.cancel()
        requestJob = null
        refreshWhenIdle = false
        requestGeneration++
        boundUserId = session.userId
        boundToken = session.token
        boundSession = session
        gateway = historyGateway
        selection = next
        privateAuthorized = privacyAuthorized && next.isLocked
        composer = if (next.isLocked) ComposerState() else drafts[next.conversationId] ?: ComposerState()
        if (next.isLocked) {
            drafts.remove(next.conversationId)
            locationSends.remove(next.conversationId)
        }
        val revision = historyGateway.cacheRevision(session)
        scopeRetainedHistory(session, revision)
        val saved = if (next.isNormal && revision != null) retainedHistory[next.conversationId] else null
        displayedHistoryRevision = revision.takeIf { saved != null }
        history = when {
            next.isLocked && !privateAuthorized -> ChatHistoryState(restricted = true)
            saved != null -> ChatHistoryState(messages = saved, fromCache = true, failedPage = 1)
            else -> ChatHistoryState()
        }
        if (!history.restricted) loadPage(pageNumber = 1, retainMessages = saved != null)
    }

    fun closeConversation() {
        cancelPendingConversationOpen()
        retainOpenHistory()
        displayedHistoryRevision = null
        stopSend()
        stopLocationSend(keepPending = selection?.isLocked == false)
        stopMutation()
        locallyDeletedForMe.clear()
        locallyDeletedForEveryone.clear()
        locallyEdited.clear()
        composer = ComposerState()
        requestJob?.cancel()
        requestJob = null
        requestGeneration++
        refreshWhenIdle = false
        selection = null
        privateAuthorized = false
        boundSession = null
        gateway = null
        history = ChatHistoryState()
    }

    fun clearSession() {
        closeConversation()
        boundUserId = null
        boundToken = null
        cancelHistoryRead()
        retainedHistory.clear()
        prewarmAttempts.clear()
        retainedHistoryOwner = null
        retainedHistoryRevision = null
        drafts.clear()
        locationSends.clear()
        locationSendOwner = null
        lastRevision = null
        previousConnectionState = SessionSignalRConnectionState.Disconnected
    }

    fun retry() {
        val current = selection ?: return
        if (requestJob?.isActive == true || (current.isLocked && !privateAuthorized)) return
        val page = history.failedPage
            ?: if (history.loadedPage > 0) history.loadedPage + 1 else 1
        loadPage(pageNumber = page, retainMessages = history.fromCache || history.messages.isNotEmpty())
    }

    fun loadOlder() {
        if (requestJob?.isActive == true || !history.hasMore || history.restricted) return
        loadPage(pageNumber = history.loadedPage + 1, retainMessages = true)
    }

    fun onConnectionStateChanged(state: SessionSignalRConnectionState) {
        val reconnected = state == SessionSignalRConnectionState.Connected &&
                previousConnectionState != SessionSignalRConnectionState.Connected
        previousConnectionState = state
        if (state != SessionSignalRConnectionState.Connected && selection?.isLocked == true) {
            closeConversation()
            return
        }
        if (state != SessionSignalRConnectionState.Connected && locationSendJob != null) {
            stopLocationSend(keepPending = true)
        }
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
        val cacheRevision = if (currentSelection.isNormal) currentGateway.cacheRevision(session) else null
        history = history.copy(
            messages = if (retainMessages) history.messages else emptyList(),
            isLoading = pageNumber == 1 && !retainMessages,
            isLoadingOlder = pageNumber > 1 || (retainMessages && !history.fromCache),
            isRefreshing = pageNumber == 1 && retainMessages,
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
                if (result != MessageHistoryResult.Restricted && cacheRevision != null &&
                    currentGateway.cacheRevision(session) != cacheRevision
                ) {
                    observeHistoryCacheRevision(session, currentGateway.cacheRevision(session))
                    if (owns(generation, session, currentSelection)) {
                        history = history.copy(isLoading = false, isLoadingOlder = false, isRefreshing = false, failedPage = pageNumber,
                            error = "Chat access changed. Please refresh.")
                    }
                    return@launch
                }

                if (pageNumber == 1 && currentSelection.isNormal && result.rejectsCachedHistory) {
                    retainedHistory.remove(currentSelection.conversationId)
                    displayedHistoryRevision = null
                    if (history.fromCache) history = ChatHistoryState()
                }

                history = when (result) {
                    is MessageHistoryResult.Success -> {
                        // First page is authoritative after reconnect or invalidation.
                        val existing = if (pageNumber > 1 && retainMessages) history.messages else emptyList()
                        val unique = LinkedHashMap<Int, ChatMessage>()
                        existing.forEach { unique[it.id] = it }
                        result.messages.forEach { incoming ->
                            if (incoming.id !in locallyDeletedForMe) {
                                val protected = when {
                                    incoming.id in locallyDeletedForEveryone -> incoming.copy(
                                        text = "", type = 0, isDeletedForEveryone = true, editedAt = null,
                                        replyToMessageId = null, replyPreview = null, attachments = emptyList(), location = null,
                                    )
                                    locallyEdited[incoming.id] != null && !incoming.isDeletedForEveryone -> locallyEdited.getValue(incoming.id)
                                    else -> incoming
                                }
                                unique[incoming.id] = protected
                            }
                        }
                        locallyDeletedForMe.forEach(unique::remove)
                        val ordered = unique.values.map { message ->
                            when {
                                message.replyToMessageId in locallyDeletedForMe -> message.copy(replyPreview = ReplyPreview(text = "Message unavailable"))
                                message.replyToMessageId in locallyDeletedForEveryone -> message.copy(replyPreview = ReplyPreview(text = "This message was deleted"))
                                else -> locallyEdited[message.replyToMessageId]?.let { edited ->
                                    message.copy(replyPreview = edited.replyPreviewForComposer(session.userId))
                                } ?: message
                            }
                        }.sortedWith(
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
                        error = SavedHistoryNotice,
                    )
                    MessageHistoryResult.Disconnected -> history.copy(
                        isLoading = false,
                        isLoadingOlder = false,
                        isRefreshing = false,
                        error = if (history.fromCache) SavedHistoryNotice else "Live connection is unavailable. Reconnect and try again.",
                        failedPage = pageNumber,
                    )
                    MessageHistoryResult.Restricted -> {
                        displayedHistoryRevision = null
                        retainedHistory.clear()
                        stopSend()
                        stopLocationSend(keepPending = false)
                        updateComposer(ComposerState())
                        ChatHistoryState(error = "This conversation requires privacy access that is not available.", restricted = true)
                    }
                    is MessageHistoryResult.InvalidRequest -> history.copy(
                        isLoading = false,
                        isLoadingOlder = false,
                        isRefreshing = false,
                        error = result.message,
                        failedPage = pageNumber,
                    )
                    is MessageHistoryResult.Failure -> history.copy(
                        isLoading = false,
                        isLoadingOlder = false,
                        isRefreshing = false,
                        error = if (history.fromCache && result.allowCached) SavedHistoryNotice else result.message,
                        failedPage = pageNumber,
                    )
                }
                if (result is MessageHistoryResult.Success) {
                    displayedHistoryRevision = cacheRevision
                    retainOpenHistory()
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
                        loadPage(pageNumber = 1, retainMessages = history.fromCache || history.messages.isNotEmpty())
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
