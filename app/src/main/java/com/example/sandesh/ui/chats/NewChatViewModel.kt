// Manages New Chat number entry, user lookup, and conversation creation.
package com.example.sandesh.ui.chats

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.conversations.ConversationClient
import com.example.sandesh.data.conversations.ConversationCreationResult
import com.example.sandesh.data.users.UserClient
import com.example.sandesh.data.users.InvitationResult
import com.example.sandesh.data.users.UserSearchResult
import com.example.sandesh.model.UserSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val IndianCountryCode = "+91"
private const val IndianMobileStart = "[6-9]"
private val IndianNationalNumber = Regex("$IndianMobileStart[0-9]{9}")
private val IndianNationalNumberEdit = Regex("$IndianMobileStart[0-9]{0,9}")

internal fun invitationPreviewEnabled(): Boolean =
    com.example.sandesh.BuildConfig.DEBUG && com.example.sandesh.BuildConfig.ENABLE_INVITATION_PREVIEW

internal sealed interface MobileNumberNormalization {
    data object Empty : MobileNumberNormalization
    data class Invalid(val message: String) : MobileNumberNormalization
    data class Valid(
        val nationalNumber: String,
        val e164: String,
    ) : MobileNumberNormalization
}

internal fun normalizeIndianMobileNumber(input: String): MobileNumberNormalization {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return MobileNumberNormalization.Empty

    if (trimmed.any { character ->
            !character.isDigit() && !character.isWhitespace() &&
                    character != '-' && character != '+'
        }
    ) {
        return MobileNumberNormalization.Invalid(
            "Use digits, spaces, or hyphens only.",
        )
    }

    val compact = trimmed.filterNot { it.isWhitespace() || it == '-' }
    val nationalNumber = when {
        compact.startsWith("+") -> {
            if (!compact.startsWith(IndianCountryCode)) {
                return MobileNumberNormalization.Invalid(
                    "Only Indian mobile numbers with country code +91 are supported.",
                )
            }
            compact.removePrefix(IndianCountryCode)
        }
        else -> compact
    }

    if (!nationalNumber.all(Char::isDigit)) {
        return MobileNumberNormalization.Invalid("Enter a valid mobile number.")
    }
    if (nationalNumber.length != 10) {
        return MobileNumberNormalization.Invalid(
            "Enter exactly 10 digits after +91.",
        )
    }
    if (!IndianNationalNumber.matches(nationalNumber)) {
        return MobileNumberNormalization.Invalid(
            "Enter a valid 10-digit Indian mobile number.",
        )
    }

    return MobileNumberNormalization.Valid(
        nationalNumber = nationalNumber,
        e164 = "$IndianCountryCode$nationalNumber",
    )
}

internal sealed interface NewChatUiState {
    data object Idle : NewChatUiState
    data class InvalidInput(val message: String) : NewChatUiState
    data object Searching : NewChatUiState
    data class UserFound(val user: UserSummary) : NewChatUiState
    data object UserNotFound : NewChatUiState
    data object Inviting : NewChatUiState
    data class InvitationPreview(val message: String, val succeeded: Boolean) : NewChatUiState
    data class CreatingConversation(val user: UserSummary) : NewChatUiState
    data class ConversationCreated(
        val conversationId: Int,
        val user: UserSummary,
        val isLocked: Boolean,
        val isArchived: Boolean,
    ) : NewChatUiState
    data class NetworkError(val message: String) : NewChatUiState
    data class ServerError(val message: String, val canRetry: Boolean) : NewChatUiState
    data object Unauthorized : NewChatUiState
}

internal interface NewChatGateway {
    suspend fun previewInvitation(session: SessionRecord, mobileNumber: String): InvitationResult =
        UserClient.previewInvitation(session, mobileNumber)

    suspend fun searchUsers(
        session: SessionRecord,
        normalizedMobileNumber: String,
    ): UserSearchResult

    suspend fun createConversation(
        session: SessionRecord,
        receiverId: String,
    ): ConversationCreationResult
}

private object DefaultNewChatGateway : NewChatGateway {
    override suspend fun searchUsers(
        session: SessionRecord,
        normalizedMobileNumber: String,
    ): UserSearchResult = UserClient.searchUsers(session, normalizedMobileNumber)

    override suspend fun createConversation(
        session: SessionRecord,
        receiverId: String,
    ): ConversationCreationResult =
        ConversationClient.createConversation(session, receiverId)
}

internal class NewChatViewModel(
    private val gateway: NewChatGateway = DefaultNewChatGateway,
    private val scopeOverride: CoroutineScope? = null,
    private val invitationEnabled: () -> Boolean = ::invitationPreviewEnabled,
) : ViewModel() {
    var mobileNumberInput by mutableStateOf(TextFieldValue())
        private set

    val mobileNumber: String
        get() = mobileNumberInput.text

    var state by mutableStateOf<NewChatUiState>(NewChatUiState.Idle)
        private set

    private var rejectedNumberEdit by mutableStateOf(false)

    val canSearch: Boolean
        get() = !rejectedNumberEdit && IndianNationalNumber.matches(mobileNumber) &&
            state != NewChatUiState.Searching && state !is NewChatUiState.CreatingConversation &&
            state != NewChatUiState.Inviting

    private val requestScope: CoroutineScope
        get() = scopeOverride ?: viewModelScope

    private var requestJob: Job? = null
    private var requestGeneration = 0L
    private var selectedUser: UserSummary? = null
    private var lastAction: Action? = null
    private var activeSearchQuery: String? = null
    private var boundUserId: String? = null
    private var boundToken: String? = null

    private enum class Action { Search, Create }

    fun bind(session: SessionRecord) {
        if (boundUserId == session.userId && boundToken == session.token) return
        clearSession()
        boundUserId = session.userId
        boundToken = session.token
    }

    fun updateMobileNumber(input: String) {
        editMobileNumber(TextFieldValue(input, selection = TextRange(input.length)))
    }

    fun editMobileNumber(input: TextFieldValue) {
        if (state is NewChatUiState.CreatingConversation || state == NewChatUiState.Inviting) return

        val accepted = mobileNumberInput
        val cursor = accepted.selection.start
        if (accepted.selection.collapsed &&
            IndianNationalNumber.matches(accepted.text) &&
            input.text.length == accepted.text.length + 1 &&
            input.text[cursor] in '0'..'9' &&
            input.text.removeRange(cursor, cursor + 1) == accepted.text
        ) return

        if (input.text == accepted.text) {
            mobileNumberInput = input
            return
        }

        requestJob?.cancel()
        requestJob = null
        activeSearchQuery = null
        requestGeneration++
        selectedUser = null
        lastAction = null

        if (input.text.isEmpty() || IndianNationalNumberEdit.matches(input.text)) {
            mobileNumberInput = input
        } else {
            when (val normalized = normalizeIndianMobileNumber(input.text)) {
                is MobileNumberNormalization.Valid -> {
                    val nationalNumber = normalized.nationalNumber
                    val firstToken = input.text.firstOrNull { !it.isWhitespace() && it != '-' }
                    val prefixLength = if (firstToken == '+') IndianCountryCode.length - 1 else 0
                    fun nationalOffset(offset: Int): Int =
                        (input.text.take(offset).count { it in '0'..'9' } - prefixLength)
                            .coerceIn(0, nationalNumber.length)

                    mobileNumberInput = TextFieldValue(
                        text = nationalNumber,
                        selection = TextRange(nationalOffset(input.selection.start), nationalOffset(input.selection.end)),
                    )
                }
                else -> {
                    // Keep the last accepted edit visible but prevent it from being searched after a rejected paste.
                    rejectedNumberEdit = true
                    val message = (normalized as? MobileNumberNormalization.Invalid)?.message
                        ?: "Enter a valid 10-digit Indian mobile number."
                    state = NewChatUiState.InvalidInput(message)
                    return
                }
            }
        }
        rejectedNumberEdit = false
        state = NewChatUiState.Idle
    }

    fun search(session: SessionRecord) {
        if (rejectedNumberEdit || state is NewChatUiState.CreatingConversation || state == NewChatUiState.Inviting) return
        val normalized = when (val result = normalizeIndianMobileNumber(mobileNumber)) {
            MobileNumberNormalization.Empty -> {
                state = NewChatUiState.InvalidInput("Enter a mobile number.")
                return
            }
            is MobileNumberNormalization.Invalid -> {
                state = NewChatUiState.InvalidInput(result.message)
                return
            }
            is MobileNumberNormalization.Valid -> result.e164
        }

        if (requestJob?.isActive == true && activeSearchQuery == normalized) return
        if (normalizeIndianMobileNumber(session.mobileNumber.orEmpty()).let {
                it is MobileNumberNormalization.Valid && it.e164 == normalized
            }
        ) {
            state = NewChatUiState.InvalidInput(
                "You cannot start a chat with yourself.",
            )
            return
        }

        requestJob?.cancel()
        val generation = ++requestGeneration
        activeSearchQuery = normalized
        selectedUser = null
        lastAction = Action.Search
        state = NewChatUiState.Searching

        requestJob = requestScope.launch {
            try {
                when (val result = gateway.searchUsers(session, normalized)) {
                    is UserSearchResult.Success -> {
                        if (generation != requestGeneration) return@launch
                        val user = result.users.firstOrNull()
                        when {
                            user == null -> state = NewChatUiState.UserNotFound
                            user.id.equals(session.userId, ignoreCase = true) ->
                                state = NewChatUiState.InvalidInput(
                                    "You cannot start a chat with yourself.",
                                )
                            else -> {
                                selectedUser = user
                                state = NewChatUiState.UserFound(user)
                            }
                        }
                    }
                    UserSearchResult.Unauthorized ->
                        publish(generation, NewChatUiState.Unauthorized)
                    is UserSearchResult.InvalidRequest ->
                        publish(generation, NewChatUiState.InvalidInput(result.message))
                    is UserSearchResult.Failure -> publish(
                        generation,
                        if (result.networkFailure) {
                            NewChatUiState.NetworkError(result.message)
                        } else {
                            NewChatUiState.ServerError(
                                result.message,
                                result.retryable,
                            )
                        },
                    )
                }
            } finally {
                if (generation == requestGeneration) {
                    requestJob = null
                    activeSearchQuery = null
                }
            }
        }
    }

    fun invite(session: SessionRecord) {
        if (!invitationEnabled() || requestJob?.isActive == true) return
        val current = state
        if (current != NewChatUiState.UserNotFound &&
            !(current is NewChatUiState.InvitationPreview && !current.succeeded)) return
        val number = (normalizeIndianMobileNumber(mobileNumber) as? MobileNumberNormalization.Valid)?.e164 ?: return
        val generation = ++requestGeneration
        state = NewChatUiState.Inviting
        requestJob = requestScope.launch {
            try {
                val next = when (val result = gateway.previewInvitation(session, number)) {
                    is InvitationResult.Success -> NewChatUiState.InvitationPreview(result.message, true)
                    is InvitationResult.Failure -> NewChatUiState.InvitationPreview(result.message, false)
                    InvitationResult.Unauthorized -> NewChatUiState.Unauthorized
                }
                publish(generation, next)
            } finally { if (generation == requestGeneration) requestJob = null }
        }
    }

    fun createConversation(session: SessionRecord, user: UserSummary) {
        if (requestJob?.isActive == true || user.id.equals(session.userId, true)) return

        val generation = ++requestGeneration
        selectedUser = user
        lastAction = Action.Create
        state = NewChatUiState.CreatingConversation(user)

        requestJob = requestScope.launch {
            try {
                when (val result = gateway.createConversation(session, user.id)) {
                    is ConversationCreationResult.Success ->
                        publish(
                            generation,
                            NewChatUiState.ConversationCreated(
                                result.conversationId,
                                user,
                                result.isLocked,
                                result.isArchived,
                            ),
                        )
                    ConversationCreationResult.Unauthorized ->
                        publish(generation, NewChatUiState.Unauthorized)
                    is ConversationCreationResult.InvalidRequest ->
                        publish(
                            generation,
                            NewChatUiState.ServerError(result.message, false),
                        )
                    is ConversationCreationResult.Failure -> publish(
                        generation,
                        if (result.networkFailure) {
                            NewChatUiState.NetworkError(result.message)
                        } else {
                            NewChatUiState.ServerError(
                                result.message,
                                result.retryable,
                            )
                        },
                    )
                }
            } finally {
                if (generation == requestGeneration) requestJob = null
            }
        }
    }

    fun retry(session: SessionRecord) {
        when (lastAction) {
            Action.Search -> search(session)
            Action.Create -> selectedUser?.let { createConversation(session, it) }
            null -> Unit
        }
    }

    fun onScreenClosed() {
        if (state is NewChatUiState.CreatingConversation) return

        requestJob?.cancel()
        requestJob = null
        requestGeneration++
        activeSearchQuery = null
        mobileNumberInput = TextFieldValue()
        rejectedNumberEdit = false
        selectedUser = null
        lastAction = null
        state = NewChatUiState.Idle
    }

    fun consumeConversationCreated() {
        if (state is NewChatUiState.ConversationCreated) {
            state = NewChatUiState.Idle
            selectedUser = null
            lastAction = null
        }
    }

    fun clearSession() {
        requestJob?.cancel()
        requestJob = null
        requestGeneration++
        activeSearchQuery = null
        boundUserId = null
        boundToken = null
        mobileNumberInput = TextFieldValue()
        rejectedNumberEdit = false
        selectedUser = null
        lastAction = null
        state = NewChatUiState.Idle
    }

    private fun publish(generation: Long, newState: NewChatUiState) {
        if (generation == requestGeneration) state = newState
    }
}
