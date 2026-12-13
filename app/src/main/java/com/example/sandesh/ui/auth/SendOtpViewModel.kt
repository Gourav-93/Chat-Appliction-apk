/*
 * Coordinates OTP sign-in, session ownership, and authorized offline cache writes.
 */
package com.example.sandesh.ui.auth

import com.example.sandesh.model.ChatMessage
import com.example.sandesh.model.ConversationSummary
import com.example.sandesh.model.SharedLocation


import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.sandesh.R
import com.example.sandesh.data.attachments.ImagePreviewCache
import com.example.sandesh.data.auth.SecureSessionStore
import com.example.sandesh.data.auth.SecureSessionStore.Result as StorageResult
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.auth.SessionRevalidation
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.auth.SessionSignalRCoordinator
import com.example.sandesh.data.auth.SessionSignalROwner
import com.example.sandesh.data.messages.MessageHistoryCacheRevision
import com.example.sandesh.data.messages.MessageHistoryResult
import com.example.sandesh.data.messages.MessageMutationResult
import com.example.sandesh.data.messages.OfflineChatCache
import com.example.sandesh.data.messages.rejectsCachedHistory
import com.example.sandesh.data.conversations.ConversationAction
import com.example.sandesh.data.conversations.ConversationActionResult
import com.example.sandesh.data.conversations.ConversationSection
import com.example.sandesh.data.conversations.ConversationClient
import com.example.sandesh.data.conversations.ConversationResult
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import com.example.sandesh.data.messages.MessageSendResult
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val VerificationCodeLength = 6
private const val DevelopmentOtpDisplayMillis = 30_000L
private const val ResendCooldownMillis = 60_000L
private const val ValidationIntervalMillis = 30_000L

internal class SendOtpViewModel(
    private val client: SendOtpClient,
    private val sessionStore: SecureSessionStore,
    private val backendOrigin: String,
    private val allowLocalDebugHttp: Boolean = false,
    private val offlineCache: OfflineChatCache? = null,
) : ViewModel() {
    private enum class Request(val canCreateSession: Boolean = false) {
        Send, Verify(true), Resend, Confirm(true), CompleteProfile(true)
    }

    enum class Validation { Pending, Confirmed, Unavailable }
    enum class Recovery { Read, Unusable, Save, Invalidate }

    private enum class ServerLogout { Confirmed, Unauthorized, Unconfirmed }

    sealed interface AuthenticationState {
        data object Restoring : AuthenticationState
        class Unauthenticated(
            val noticeRes: Int? = null,
            val cleanupIncomplete: Boolean = false
        ) : AuthenticationState
        data object Authenticating : AuthenticationState
        data object Saving : AuthenticationState
        // This route owns a verified saved or restored record.
        class Authenticated(
            val session: SessionRecord,
            val elapsedDeadline: Long,
            val validation: Validation,
            val storageGeneration: Long
        ) : AuthenticationState
        data object Invalidating : AuthenticationState
        data object LoggingOut : AuthenticationState
        class StorageRecovery(val reason: Recovery) : AuthenticationState
    }

    private class PendingSession(
        val session: SessionRecord,
        val elapsedDeadline: Long,
        val storageGeneration: Long,
        val coordinatorGeneration: Long
    )

    private class InvalidationIntent(
        val coordinatorGeneration: Long,
        var storageGeneration: Long,
        var accessToken: String?,
        val sessionReplaced: Boolean
    ) {
        val manual = accessToken != null
        var restorationBlocked = false
        var localResult: SecureSessionStore.Invalidation? = null
        var serverLogout = ServerLogout.Unconfirmed
    }

    var authenticationState by mutableStateOf<AuthenticationState>(AuthenticationState.Restoring)
        private set

    private var sessionGeneration = 0L
    private var pendingSession: PendingSession? = null
    private var invalidationIntent: InvalidationIntent? = null
    private var validationJob: Job? = null
    private var lastValidationAt: Long? = null
    private var expiryJob: Job? = null
    internal val imagePreviews = ImagePreviewCache(
        viewModelScope, offlineCache,
        dashboardMembershipWrite = { session, revision ->
            dashboardCacheWrite.takeIf { messageHistoryCacheRevision(session) == revision }
        },
        onUnauthorized = { session -> onConversationUnauthorized(session) },
        onInvalidationRequired = { session ->
            if ((authenticationState as? AuthenticationState.Authenticated)?.session === session) {
                invalidateOfflineContents()
            }
        },
    )

    private val signalRCoordinator = SessionSignalRCoordinator(
        revalidate = { token ->
            when (client.validateSession(token)) {
                SessionValidationResult.Active -> SessionRevalidation.Active
                SessionRequestFailure.Unauthorized -> SessionRevalidation.Unauthorized
                SessionRequestFailure.InvalidBearerToken -> SessionRevalidation.InvalidBearer
                SessionRequestFailure.ConnectionFailure,
                SessionRequestFailure.Timeout,
                is SessionRequestFailure.ServerFailure,
                is SessionRequestFailure.UnexpectedResponse,
                SessionValidationResult.MalformedResponse -> SessionRevalidation.TemporaryFailure
            }
        },
        onSessionReplaced = { owner ->
            viewModelScope.launch { handleSignalRSessionReplaced(owner) }
        },
        onAuthenticationFailure = { owner ->
            viewModelScope.launch { handleSignalRAuthenticationFailure(owner) }
        },
        onMessageDeleted = { owner, conversationId, messageId ->
            viewModelScope.launch {
                val current = authenticationState as? AuthenticationState.Authenticated ?: return@launch
                if (!owner.matches(signalROwner(current.session))) return@launch
                invalidateMessageImages(current.session, conversationId, messageId)
            }
        },
    )

    val signalRState = signalRCoordinator.state
    val contentRevision = signalRCoordinator.contentRevision
    internal class PreparedDashboard(
        val session: SessionRecord,
        val sensitiveRevision: Long,
        val cacheRevision: Long,
        val pages: List<List<ConversationSummary>>?,
    )

    private var preparedDashboard: PreparedDashboard? = null
    var preparingRestoredDashboard by mutableStateOf(false)
        private set
    // Retiring disk access also retires any saved rows already visible in the dashboard.
    var dashboardCacheRevision by mutableLongStateOf(0L)
        private set
    private var dashboardCacheWrite: Job? = null
    val chatActivity = signalRCoordinator.activity
    private var chatForeground = false

    fun setChatForeground(value: Boolean) { chatForeground = value }

    private var activeRequest by mutableStateOf<Request?>(null)
    private var requestJob: Job? = null
    private var requestGeneration = 0L

    val isSending: Boolean get() = activeRequest == Request.Send
    val isVerifying: Boolean get() = activeRequest == Request.Verify
    val isResending: Boolean get() = activeRequest == Request.Resend
    val isConfirming: Boolean get() = activeRequest == Request.Confirm
    val isCompletingProfile: Boolean get() = activeRequest == Request.CompleteProfile

    var failure by mutableStateOf<OtpRequestFailure?>(null)
        private set

    var verificationNumber by mutableStateOf<String?>(null)
        private set

    var verificationCode by mutableStateOf("")
        private set

    var verificationFailure by mutableStateOf<OtpRequestFailure?>(null)
        private set

    var verificationOutcome by mutableStateOf<VerificationOutcome?>(null)
        private set

    var profileName by mutableStateOf("")
        private set

    var profileFailure by mutableStateOf<CompleteProfileResult.Failed?>(null)
        private set

    var resendSucceeded by mutableStateOf(false)
        private set

    var resendAvailableAt by mutableLongStateOf(0L)
        private set

    var developmentOtp by mutableStateOf<String?>(null)
        private set

    private var developmentOtpExpiresAt = 0L
    private var developmentOtpTimeout: Job? = null

    init {
        viewModelScope.launch {
            contentRevision.collect { revision ->
                if (offlineCache?.observeSensitiveRevision(revision.sensitiveVersion) == true) {
                    imagePreviews.reset()
                    dashboardCacheRevision++
                    offlineCache.flushInvalidation()
                }
            }
        }
        // A restored offline session may not have a SignalR owner yet. Also recover after
        // the coordinator's bounded retry schedule ends, without forcing a new OTP login.
        viewModelScope.launch {
            while (true) {
                delay(ValidationIntervalMillis)
                if (chatForeground && signalRState.value == SessionSignalRConnectionState.Disconnected) {
                    val current = authenticationState as? AuthenticationState.Authenticated ?: continue
                    validateSession(current, force = true)
                }
            }
        }
        restoreSession()
    }

    fun submit(mobileNumber: String) {
        if (authenticationState !is AuthenticationState.Unauthenticated || activeRequest != null) return
        clearFailure()

        launchRequest(Request.Send, { client.sendOtp(mobileNumber) }) { result, _ ->
            when (result) {
                is OtpRequestFailure -> {
                    failure = result
                    authenticationState = AuthenticationState.Unauthenticated()
                }
                is SendOtpResult.Sent -> {
                    verificationNumber = mobileNumber
                    acceptSentOtp(result)
                }
            }
        }
    }

    fun clearFailure() {
        failure = null
    }

    fun updateVerificationCode(input: String) {
        if (activeRequest != null || verificationOutcome != null) return
        verificationCode = input.filter { it in '0'..'9' }.take(VerificationCodeLength)
        clearVerificationFeedback()
    }

    fun verify() {
        val number = verificationNumber ?: return
        val code = verificationCode
        if (activeRequest != null || verificationOutcome != null || code.length != VerificationCodeLength) return
        clearVerificationFeedback()

        launchRequest(Request.Verify, { client.verifyOtp(number, code) }, ::handleVerificationResult)
    }

    fun cancelSessionReplacement(challenge: VerificationOutcome.ConfirmationRequired) {
        if (activeRequest != null || verificationOutcome !== challenge) return
        verificationOutcome = null
    }

    fun confirmSessionReplacement(challenge: VerificationOutcome.ConfirmationRequired) {
        val number = verificationNumber ?: return
        val code = verificationCode
        // Consent applies only to the challenge displayed when the user pressed Continue.
        if (activeRequest != null || verificationOutcome !== challenge ||
            code.length != VerificationCodeLength
        ) return

        clearVerificationFeedback()
        launchRequest(
            Request.Confirm,
            { client.verifyOtp(number, code, confirmationToken = challenge.confirmationToken) },
            ::handleVerificationResult
        )
    }

    fun resend() {
        val number = verificationNumber ?: return
        if (activeRequest != null || verificationOutcome != null ||
            SystemClock.elapsedRealtime() < resendAvailableAt
        ) return

        dismissDevelopmentOtp()
        clearVerificationFeedback()
        launchRequest(Request.Resend, { client.sendOtp(number) }) { result, _ ->
            when (result) {
                is OtpRequestFailure -> verificationFailure = result
                is SendOtpResult.Sent -> {
                    acceptSentOtp(result)
                    resendSucceeded = true
                }
            }
        }
    }

    fun updateProfileName(input: String) {
        if (activeRequest != null || verificationOutcome !is VerificationOutcome.ProfileRequired) return
        profileName = input
        profileFailure = null
    }

    fun checkProfileExpiration() {
        val registration = verificationOutcome as? VerificationOutcome.ProfileRequired ?: return
        if (!isCompletingProfile && registration.expiresAtMillis <= System.currentTimeMillis()) {
            verificationOutcome = null
            profileFailure = CompleteProfileResult.Failed(
                R.string.login_profile_expired, requiresFreshOtp = true
            )
        }
    }

    fun completeProfile() {
        if (activeRequest != null) return
        checkProfileExpiration()
        val registration = verificationOutcome as? VerificationOutcome.ProfileRequired ?: return
        val name = normalizeProfileName(profileName)
        if (name.length !in 1..100) {
            profileFailure = CompleteProfileResult.Failed(
                R.string.login_profile_name_error, invalidName = true
            )
            return
        }

        profileFailure = null
        launchRequest(
            Request.CompleteProfile,
            { client.completeProfile(registration.registrationToken, name) }
        ) { result, storageGeneration ->
            when (result) {
                is CompleteProfileResult.Completed -> completeAuthentication(result.login, storageGeneration)
                is CompleteProfileResult.Failed -> {
                    profileFailure = result
                    if (result.requiresFreshOtp) verificationOutcome = null
                }
            }
        }
    }

    fun changeNumber() {
        if (authenticationState != AuthenticationState.Authenticating || isConfirming || isCompletingProfile) return
        requestGeneration++
        requestJob?.cancel()
        requestJob = null
        activeRequest = null
        resetForms()
        authenticationState = AuthenticationState.Unauthenticated()
    }

    private fun resetForms() {
        clearFailure()
        dismissDevelopmentOtp()
        clearVerificationFeedback()
        clearProfileForm()
        verificationCode = ""
        verificationOutcome = null
        resendAvailableAt = 0L
        verificationNumber = null
    }

    private suspend fun handleVerificationResult(result: VerifyOtpResult, storageGeneration: Long) {
        when (result) {
            is OtpRequestFailure -> {
                // A failed confirmation requires fresh verification and consent before any retry.
                verificationOutcome = null
                if (result.otpInvalidated) verificationCode = ""
                verificationFailure = result
            }
            is VerificationOutcome.SignedIn -> completeAuthentication(result, storageGeneration)
            is VerificationOutcome.ProfileRequired -> {
                dismissDevelopmentOtp()
                resendAvailableAt = 0L
                verificationCode = ""
                verificationOutcome = result
            }
            is VerificationOutcome.ConfirmationRequired -> {
                dismissDevelopmentOtp()
                verificationOutcome = result
            }
        }
    }

    private fun acceptSentOtp(result: SendOtpResult.Sent) {
        verificationCode = ""
        resendAvailableAt = SystemClock.elapsedRealtime() + ResendCooldownMillis
        result.developmentOtp?.let(::showDevelopmentOtp)
    }

    private fun clearProfileForm() {
        profileName = ""
        profileFailure = null
    }

    private fun clearVerificationFeedback() {
        verificationFailure = null
        resendSucceeded = false
    }

    private fun <T> launchRequest(kind: Request, fetch: suspend () -> T, handle: suspend (T, Long) -> Unit) {
        val generation = ++requestGeneration
        val startingStorageGeneration = sessionStore.currentGeneration()
        activeRequest = kind
        authenticationState = AuthenticationState.Authenticating
        requestJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val storageGeneration = if (kind.canCreateSession) {
                    // The confirmation branch reaches this only after Continue, never on display or Cancel.
                    val boundary = sessionStore.blockRestorationForReplacement(
                        backendOrigin, startingStorageGeneration
                    )
                    if (generation != requestGeneration) return@launch
                    if (boundary !is StorageResult.Success) {
                        resetForms()
                        authenticationState = AuthenticationState.StorageRecovery(Recovery.Read)
                        return@launch
                    }
                    boundary.value
                } else {
                    startingStorageGeneration
                }
                val result = fetch()
                if (generation == requestGeneration) handle(result, storageGeneration)
            } finally {
                if (generation == requestGeneration) {
                    activeRequest = null
                    requestJob = null
                }
            }
        }
        requestJob?.start()
    }

    private suspend fun completeAuthentication(login: VerificationOutcome.SignedIn, storageGeneration: Long) {
        val session = SessionRecord(
            login.token, login.userId, login.userName, login.mobileNumber, login.expiresAtMillis, backendOrigin
        )
        resetForms()
        if (!hasUsableBearer(session)) {
            authenticationState = AuthenticationState.StorageRecovery(Recovery.Unusable)
            return
        }
        val candidate = PendingSession(session, elapsedDeadline(session), storageGeneration, ++sessionGeneration)
        pendingSession = candidate
        authenticationState = AuthenticationState.Saving
        persistSession(candidate)
    }

    private suspend fun persistSession(candidate: PendingSession, reconcile: Boolean = false) {
        try {
            if (reconcile) {
                val observedGeneration = sessionStore.currentGeneration()
                val stored = sessionStore.restore(backendOrigin, observedGeneration)
                if (pendingSession !== candidate || candidate.coordinatorGeneration != sessionGeneration) return
                // Never adopt a fresh storage generation for an old candidate after a competing mutation.
                if (observedGeneration != candidate.storageGeneration || stored == StorageResult.StaleOperation ||
                    (stored is StorageResult.Success && !sameSession(stored.value, candidate.session))
                ) {
                    pendingSession = null
                    authenticationState = AuthenticationState.StorageRecovery(Recovery.Read)
                    return
                }
            }

            if (sessionStore.currentGeneration() != candidate.storageGeneration) {
                pendingSession = null
                authenticationState = AuthenticationState.StorageRecovery(Recovery.Read)
                return
            }
            if (remainingMillis(candidate.session, candidate.elapsedDeadline) <= 0L) {
                invalidateSession(storageGeneration = candidate.storageGeneration)
                return
            }
            val saved = sessionStore.save(candidate.session, backendOrigin, candidate.storageGeneration)
            if (pendingSession !== candidate || candidate.coordinatorGeneration != sessionGeneration) return
            if (saved is StorageResult.Success) {
                pendingSession = null
                if (sessionStore.currentGeneration() == candidate.storageGeneration + 1L) {
                    publishSession(
                        candidate.session, candidate.elapsedDeadline, Validation.Confirmed, candidate.storageGeneration + 1L
                    )
                } else {
                    authenticationState = AuthenticationState.StorageRecovery(Recovery.Read)
                }
            } else {
                authenticationState = AuthenticationState.StorageRecovery(Recovery.Save)
            }
        } catch (cancelled: CancellationException) {
            // A commit can finish before cancellation is delivered. Retry first inspects the store.
            if (pendingSession === candidate && candidate.coordinatorGeneration == sessionGeneration) {
                authenticationState = AuthenticationState.StorageRecovery(Recovery.Save)
            }
            throw cancelled
        }
    }

    private fun sameSession(first: SessionRecord, second: SessionRecord): Boolean =
        first.token == second.token && first.userId == second.userId && first.userName == second.userName &&
                first.mobileNumber == second.mobileNumber && first.expiresAtMillis == second.expiresAtMillis

    private fun restoreSession() {
        val generation = ++sessionGeneration
        val storageGeneration = sessionStore.currentGeneration()
        authenticationState = AuthenticationState.Restoring
        viewModelScope.launch {
            val result = sessionStore.restore(backendOrigin, storageGeneration)
            if (generation != sessionGeneration) return@launch
            if (sessionStore.currentGeneration() != storageGeneration) {
                authenticationState = AuthenticationState.StorageRecovery(Recovery.Read)
                return@launch
            }
            when (result) {
                is StorageResult.Success -> publishRestoredSession(result.value, generation, storageGeneration)
                StorageResult.NoStoredSession, StorageResult.RestorationBlocked, StorageResult.OriginMismatch -> {
                    retireOfflineCache()
                    authenticationState = AuthenticationState.Unauthenticated()
                }
                StorageResult.CorruptedRecord, StorageResult.KeyUnavailable, StorageResult.UnsupportedFormat,
                StorageResult.InvalidSession ->
                    authenticationState = AuthenticationState.StorageRecovery(Recovery.Unusable)
                StorageResult.RestorationStateUnknown, StorageResult.TemporaryFailure,
                StorageResult.StaleOperation, StorageResult.InvalidationFailed ->
                    authenticationState = AuthenticationState.StorageRecovery(Recovery.Read)
            }
        }
    }

    private suspend fun publishRestoredSession(session: SessionRecord, generation: Long, storageGeneration: Long) {
        preparingRestoredDashboard = true
        try {
            val deadline = elapsedDeadline(session)
            publishSession(session, deadline, Validation.Pending, storageGeneration)
            val revision = contentRevision.value.sensitiveVersion
            if (generation != sessionGeneration || !ownsOfflineRequest(session, revision)) return
            val cacheRevision = dashboardCacheRevision
            // Server validation starts with publishSession. Only the local lookup gates the launch frame.
            val pages = try {
                readDashboardConversations(session, revision, cacheRevision)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val currentRevision = contentRevision.value.sensitiveVersion
            val currentCacheRevision = dashboardCacheRevision
            if (generation == sessionGeneration && sessionStore.currentGeneration() == storageGeneration &&
                ownsOfflineRequest(session, currentRevision)
            ) {
                // A miss or a revoked result still completes this startup lookup.
                val eligible = pages.takeIf { revision == currentRevision && cacheRevision == currentCacheRevision }
                preparedDashboard = PreparedDashboard(session, currentRevision, currentCacheRevision, eligible)
            }
        } finally {
            if (generation == sessionGeneration) preparingRestoredDashboard = false
        }
    }

    fun preparedDashboardFor(session: SessionRecord, sensitiveRevision: Long): PreparedDashboard? =
        preparedDashboard?.takeIf {
            it.session === session && it.sensitiveRevision == sensitiveRevision &&
                it.cacheRevision == dashboardCacheRevision && ownsOfflineRequest(session, sensitiveRevision) &&
                !com.example.sandesh.data.privacy.PrivacyMemory.active(session)
        }

    fun consumePreparedDashboard(prepared: PreparedDashboard) {
        if (preparedDashboard === prepared) preparedDashboard = null
    }

    fun retryStorage() {
        val recovery = authenticationState as? AuthenticationState.StorageRecovery ?: return
        when (recovery.reason) {
            Recovery.Read, Recovery.Unusable -> restoreSession()
            Recovery.Save -> {
                val candidate = pendingSession ?: return
                authenticationState = AuthenticationState.Saving
                viewModelScope.launch { persistSession(candidate, reconcile = true) }
            }
            Recovery.Invalidate -> invalidationIntent?.let(::runInvalidation)
        }
    }

    fun discardStoredSession() {
        val recovery = authenticationState as? AuthenticationState.StorageRecovery ?: return
        if (recovery.reason != Recovery.Invalidate) invalidateSession()
    }

    private fun publishSession(
        session: SessionRecord,
        deadline: Long,
        validation: Validation,
        storageGeneration: Long
    ) {
        if (remainingMillis(session, deadline) <= 0L) {
            invalidateSession(storageGeneration = storageGeneration)
            return
        }
        if (!hasUsableBearer(session)) {
            authenticationState = AuthenticationState.StorageRecovery(Recovery.Unusable)
            return
        }

        val state = AuthenticationState.Authenticated(session, deadline, validation, storageGeneration)
        offlineCache?.bind(session, contentRevision.value.sensitiveVersion)
        authenticationState = state
        lastValidationAt = if (validation == Validation.Confirmed) SystemClock.elapsedRealtime() else null
        scheduleExpiry(state)
        if (validation == Validation.Pending) {
            validateSession(state)
        } else {
            signalRCoordinator.bind(signalROwner(session))
        }
    }

    // Match the client's header safety check before granting local access to a restored token.
    private fun hasUsableBearer(session: SessionRecord): Boolean =
        session.token.isNotEmpty() && session.token.all { it in '!'..'~' }

    private fun signalROwner(session: SessionRecord) = SessionSignalROwner(
        userId = session.userId,
        accessToken = session.token,
        backendOrigin = session.backendOrigin,
        allowLocalDebugHttp = allowLocalDebugHttp
    )

    private fun handleSignalRSessionReplaced(expectedOwner: SessionSignalROwner) {
        val current = authenticationState as? AuthenticationState.Authenticated ?: return
        if (!signalROwner(current.session).matches(expectedOwner)) return
        invalidateSession(
            storageGeneration = current.storageGeneration,
            sessionReplaced = true
        )
    }

    private fun handleSignalRAuthenticationFailure(expectedOwner: SessionSignalROwner) {
        val current = authenticationState as? AuthenticationState.Authenticated ?: return
        if (!signalROwner(current.session).matches(expectedOwner)) return
        invalidateSession(storageGeneration = current.storageGeneration)
    }

    fun onForeground() {
        dismissExpiredDevelopmentOtp()
        checkSessionExpiration()
        val current = authenticationState as? AuthenticationState.Authenticated ?: return
        val signalRDisconnected = signalRState.value == SessionSignalRConnectionState.Disconnected
        validateSession(current, force = current.validation == Validation.Confirmed && signalRDisconnected)
    }

    fun checkSessionExpiration() {
        val current = authenticationState as? AuthenticationState.Authenticated ?: return
        val deadline = minOf(current.elapsedDeadline, elapsedDeadline(current.session))
        if (remainingMillis(current.session, deadline) <= 0L) {
            invalidateSession()
        } else if (deadline < current.elapsedDeadline) {
            val adjusted = AuthenticationState.Authenticated(
                current.session, deadline, current.validation, current.storageGeneration
            )
            authenticationState = adjusted
            scheduleExpiry(adjusted)
        }
    }

    private fun scheduleExpiry(state: AuthenticationState.Authenticated) {
        expiryJob?.cancel()
        val generation = sessionGeneration
        expiryJob = viewModelScope.launch {
            while (generation == sessionGeneration) {
                val remaining = remainingMillis(state.session, state.elapsedDeadline)
                if (remaining <= 0L) {
                    invalidateSession()
                    return@launch
                }
                delay(remaining)
            }
        }
    }

    private fun elapsedDeadline(session: SessionRecord): Long {
        val elapsed = SystemClock.elapsedRealtime()
        return elapsed + (session.expiresAtMillis - System.currentTimeMillis()).coerceIn(0L, Long.MAX_VALUE - elapsed)
    }

    private fun remainingMillis(session: SessionRecord, deadline: Long): Long = minOf(
        session.expiresAtMillis - System.currentTimeMillis(), deadline - SystemClock.elapsedRealtime()
    )

    private fun validateSession(state: AuthenticationState.Authenticated, force: Boolean = false) {
        if (validationJob?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        if (!force && lastValidationAt?.let { now - it < ValidationIntervalMillis } == true) return
        lastValidationAt = now
        val generation = sessionGeneration
        val session = state.session
        validationJob = viewModelScope.launch {
            val result = client.validateSession(session.token)
            val current = authenticationState as? AuthenticationState.Authenticated ?: return@launch
            if (generation != sessionGeneration || current.session !== session) return@launch
            if (remainingMillis(session, current.elapsedDeadline) <= 0L) {
                invalidateSession()
                return@launch
            }
            when (result) {
                SessionRequestFailure.Unauthorized -> invalidateSession()
                SessionRequestFailure.InvalidBearerToken -> {
                    stopSessionWork()
                    authenticationState = AuthenticationState.StorageRecovery(Recovery.Unusable)
                }
                SessionValidationResult.Active -> {
                    authenticationState = AuthenticationState.Authenticated(
                        session, current.elapsedDeadline, Validation.Confirmed, current.storageGeneration
                    )
                    signalRCoordinator.bind(signalROwner(session))
                }
                SessionRequestFailure.ConnectionFailure, SessionRequestFailure.Timeout,
                is SessionRequestFailure.ServerFailure, is SessionRequestFailure.UnexpectedResponse,
                SessionValidationResult.MalformedResponse -> authenticationState =
                    AuthenticationState.Authenticated(
                        session, current.elapsedDeadline, Validation.Unavailable, current.storageGeneration
                    )
            }
        }
    }

    private fun stopSessionWork(): Long {
        (authenticationState as? AuthenticationState.Authenticated)?.session?.let { com.example.sandesh.data.privacy.PrivacyMemory.clear(it) }
        retireOfflineCache()
        val generation = ++sessionGeneration
        validationJob?.cancel()
        validationJob = null
        expiryJob?.cancel()
        expiryJob = null
        signalRCoordinator.stop()
        return generation
    }

    private fun retireOfflineCache() {
        dashboardCacheWrite?.cancel()
        dashboardCacheWrite = null
        preparedDashboard = null
        preparingRestoredDashboard = false
        offlineCache?.retire()
        imagePreviews.reset()
        dashboardCacheRevision++
        viewModelScope.launch { offlineCache?.flushInvalidation() }
    }

    private fun invalidateOfflineContents() {
        dashboardCacheWrite?.cancel()
        dashboardCacheWrite = null
        preparedDashboard = null
        offlineCache?.invalidateContents()
        imagePreviews.reset()
        dashboardCacheRevision++
        viewModelScope.launch { offlineCache?.flushInvalidation() }
    }

    private fun ownsOfflineRequest(session: SessionRecord, revision: Long): Boolean {
        val current = authenticationState as? AuthenticationState.Authenticated ?: return false
        return current.session === session && remainingMillis(session, current.elapsedDeadline) > 0L &&
                contentRevision.value.sensitiveVersion == revision
    }

    fun revokePrivacy(expectedSession: SessionRecord, grant: com.example.sandesh.data.privacy.PrivacyGrant) {
        viewModelScope.launch {
            try { com.example.sandesh.data.privacy.PrivacyClient.revoke(expectedSession, grant) }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { /* The server deadline still applies. */ }
        }
    }

    suspend fun authorizePrivacy(expectedSession: SessionRecord, token: String): Boolean {
        val owner = currentActivityOwner(expectedSession) ?: return false
        return signalRCoordinator.authorizePrivacy(owner, token) && currentActivityOwner(expectedSession) != null
    }

    suspend fun invalidatePrivacyContents(expectedSession: SessionRecord) {
        val owner = currentActivityOwner(expectedSession) ?: return
        invalidateOfflineContents()
        offlineCache?.flushInvalidation()
        signalRCoordinator.invalidateAfterConversationAction(owner)
    }

    suspend fun readDashboardConversations(
        session: SessionRecord, sensitiveRevision: Long, cacheRevision: Long,
    ): List<List<ConversationSummary>>? {
        checkSessionExpiration()
        val cache = offlineCache ?: return null
        fun canRead() = dashboardCacheRevision == cacheRevision && ownsOfflineRequest(session, sensitiveRevision) &&
                !com.example.sandesh.data.privacy.PrivacyMemory.active(session)

        // A securely restored session may use its previously authorized Normal snapshot while validation runs.
        if (!canRead()) return null
        cache.observeSensitiveRevision(sensitiveRevision)
        val ticket = withContext(Dispatchers.IO) { cache.ticket(session) } ?: return null
        val pages = cache.readDashboardConversations(ticket)
        currentCoroutineContext().ensureActive()
        return pages.takeIf { canRead() && cache.isCurrent(ticket) }
    }

    suspend fun loadConversations(
        expectedSession: SessionRecord, page: Int, section: ConversationSection,
    ): ConversationResult {
        checkSessionExpiration()
        val revision = contentRevision.value.sensitiveVersion
        if (!ownsOfflineRequest(expectedSession, revision)) return ConversationResult.Unauthorized
        offlineCache?.observeSensitiveRevision(revision)
        val cacheRevision = dashboardCacheRevision
        val result = ConversationClient.getConversations(expectedSession, page, section)
        currentCoroutineContext().ensureActive()
        val accessChanged = ConversationResult.Failure("Chat access changed. Please refresh.")
        if (!ownsOfflineRequest(expectedSession, revision)) return accessChanged
        if (result == ConversationResult.Unauthorized ||
            (result is ConversationResult.Failure && result.accessDenied)
        ) {
            invalidateOfflineContents()
            return result
        }
        return if (dashboardCacheRevision == cacheRevision) result else accessChanged
    }

    suspend fun saveDashboardConversations(
        session: SessionRecord, sensitiveRevision: Long, liveRevision: Long,
        pages: List<List<ConversationSummary>>,
    ) {
        val cache = offlineCache ?: return
        val current = authenticationState as? AuthenticationState.Authenticated ?: return
        val cacheRevision = dashboardCacheRevision
        fun isLatest() = dashboardCacheRevision == cacheRevision && contentRevision.value.let {
            it.version == liveRevision && it.sensitiveVersion == sensitiveRevision
        } && remainingMillis(session, current.elapsedDeadline) > 0L &&
                !com.example.sandesh.data.privacy.PrivacyMemory.active(session)

        if (current.session !== session || !isLatest()) return
        // An accepted Normal-list write also authorizes history storage. Finish it if navigation cancels the list.
        dashboardCacheWrite?.cancel()
        val write = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val ticket = withContext(Dispatchers.IO) { cache.ticket(session) } ?: return@launch
            cache.saveConversations(ticket, pages, ::isLatest)
        }
        dashboardCacheWrite = write
        write.start()
        write.join()
    }

    suspend fun performConversationAction(
        expectedSession: SessionRecord, conversationId: Int, action: ConversationAction,
    ): ConversationActionResult {
        val owner = currentActivityOwner(expectedSession) ?: return ConversationActionResult.Unauthorized
        // Retire cached previews/history before a destructive request, even if its response is lost.
        invalidateOfflineContents()
        offlineCache?.flushInvalidation()
        if (currentActivityOwner(expectedSession) == null) return ConversationActionResult.Unauthorized
        val result = ConversationClient.performAction(expectedSession, conversationId, action)
        currentCoroutineContext().ensureActive()
        if (currentActivityOwner(expectedSession) == null) return ConversationActionResult.Unauthorized
        invalidateOfflineContents()
        // Do not depend on SignalR delivering the server's invalidation event.
        signalRCoordinator.invalidateAfterConversationAction(owner)
        return result
    }

    fun messageHistoryCacheRevision(session: SessionRecord): MessageHistoryCacheRevision? {
        val revision = contentRevision.value.sensitiveVersion
        if (!ownsOfflineRequest(session, revision) || com.example.sandesh.data.privacy.PrivacyMemory.active(session)) {
            return null
        }
        return MessageHistoryCacheRevision(revision, dashboardCacheRevision)
    }

    suspend fun readCachedMessageHistory(
        session: SessionRecord, conversationId: Int, revision: MessageHistoryCacheRevision,
    ): List<ChatMessage>? {
        checkSessionExpiration()
        val cache = offlineCache ?: return null
        if (messageHistoryCacheRevision(session) != revision) return null
        cache.observeSensitiveRevision(revision.sensitiveRevision)
        val ticket = withContext(Dispatchers.IO) { cache.ticket(session) } ?: return null
        // Prewarming and explicit opens use the same encrypted Normal membership and ticket checks.
        if (messageHistoryCacheRevision(session) != revision || !cache.isCurrent(ticket)) return null
        val messages = cache.readHistory(ticket, conversationId)
        currentCoroutineContext().ensureActive()
        return messages.takeIf { messageHistoryCacheRevision(session) == revision && cache.isCurrent(ticket) }
    }

    suspend fun loadMessageHistory(
        expectedSession: SessionRecord,
        conversationId: Int,
        pageNumber: Int,
        pageSize: Int,
        cacheNormalHistory: Boolean,
    ): MessageHistoryResult {
        checkSessionExpiration()
        val revision = contentRevision.value
        val cacheRevision = dashboardCacheRevision
        fun ownsRequest() = ownsOfflineRequest(expectedSession, revision.sensitiveVersion) &&
            dashboardCacheRevision == cacheRevision
        if (!ownsRequest()) return MessageHistoryResult.Disconnected
        val cache = offlineCache
        cache?.observeSensitiveRevision(revision.sensitiveVersion)
        val historyRevision = if (cacheNormalHistory) messageHistoryCacheRevision(expectedSession) else null

        val result = signalRCoordinator.requestMessages(
            signalROwner(expectedSession), conversationId, pageNumber, pageSize
        )
        currentCoroutineContext().ensureActive()
        if (!ownsOfflineRequest(expectedSession, revision.sensitiveVersion)) return MessageHistoryResult.Disconnected
        if (result == MessageHistoryResult.Restricted) {
            // Do not keep dashboard previews or history after access is denied.
            invalidateOfflineContents()
            return result
        }
        if (!ownsRequest()) return MessageHistoryResult.Disconnected

        if (pageNumber == 1 && result.rejectsCachedHistory && cache != null && historyRevision != null) {
            // Retire only this snapshot so reopening the chat cannot replay a refused fallback.
            imagePreviews.discardConversation(expectedSession, conversationId)
            fun canDiscard() = messageHistoryCacheRevision(expectedSession) == historyRevision
            val ticket = withContext(Dispatchers.IO) { cache.ticket(expectedSession) }
            if (ticket != null) cache.removeHistory(ticket, conversationId, ::canDiscard)
        }

        if (result is MessageHistoryResult.Success && cache != null && historyRevision != null) {
            imagePreviews.reconcile(expectedSession, conversationId, result.messages)
            fun canSave() = messageHistoryCacheRevision(expectedSession) == historyRevision &&
                contentRevision.value == revision
            // A fast history response may finish before the Normal dashboard membership reaches disk.
            while (canSave()) {
                val write = dashboardCacheWrite ?: break
                write.join()
                if (dashboardCacheWrite === write) break
            }
            if (canSave()) {
                val ticket = withContext(Dispatchers.IO) { cache.ticket(expectedSession) }
                if (ticket != null) cache.saveHistory(ticket, conversationId, pageNumber, result.messages, ::canSave)
            }
        }
        return if (ownsRequest()) result else MessageHistoryResult.Disconnected
    }

    suspend fun sendTextMessage(
        expectedSession: SessionRecord,
        conversationId: Int,
        text: String,
        clientMessageId: UUID,
        replyToMessageId: Int? = null,
        attachmentIds: List<String> = emptyList(),
        location: SharedLocation? = null,
    ): MessageSendResult {
        checkSessionExpiration()
        val current = authenticationState as? AuthenticationState.Authenticated
            ?: return MessageSendResult.Disconnected
        if (current.session !== expectedSession) return MessageSendResult.Disconnected
        return signalRCoordinator.sendTextMessage(
            signalROwner(expectedSession), conversationId, text, clientMessageId, replyToMessageId, attachmentIds, location
        )
    }

    suspend fun editMessage(
        expectedSession: SessionRecord, messageId: Int, text: String
    ): MessageMutationResult {
        val owner = currentActivityOwner(expectedSession) ?: return MessageMutationResult.Disconnected
        val ticket = if (com.example.sandesh.data.privacy.PrivacyMemory.active(expectedSession)) null else offlineCache?.ticket(expectedSession)
        val result = signalRCoordinator.editMessage(owner, messageId, text)
        if (result is MessageMutationResult.Edited && ticket != null) {
            offlineCache?.updateEditedMessage(ticket, result.message)
        }
        return result
    }

    suspend fun deleteMessage(
        expectedSession: SessionRecord,
        conversationId: Int,
        messageId: Int,
        forEveryone: Boolean,
    ): MessageMutationResult {
        val owner = currentActivityOwner(expectedSession) ?: return MessageMutationResult.Disconnected
        val ticket = if (com.example.sandesh.data.privacy.PrivacyMemory.active(expectedSession)) null else offlineCache?.ticket(expectedSession)
        val result = signalRCoordinator.deleteMessage(owner, messageId, forEveryone)
        if (result == MessageMutationResult.Deleted && currentActivityOwner(expectedSession) != null) {
            invalidateMessageImages(expectedSession, conversationId, messageId)
            if (ticket != null) offlineCache?.applyMessageDeletion(ticket, conversationId, messageId, forEveryone)
        }
        return result
    }

    private suspend fun invalidateMessageImages(session: SessionRecord, conversationId: Int, messageId: Int) {
        imagePreviews.discardMessage(session, conversationId, messageId)
        val cache = offlineCache ?: return
        val ticket = cache.ticket(session) ?: return
        // If targeted deletion fails, retire the encryption generation rather than reusing that file.
        if (!cache.removeMessageImages(ticket, conversationId, messageId) && cache.isCurrent(ticket)) {
            invalidateOfflineContents()
        }
    }

    internal fun canUseMedia(expectedSession: SessionRecord): Boolean =
        currentActivityOwner(expectedSession) != null && signalRState.value == SessionSignalRConnectionState.Connected

    private fun currentActivityOwner(expectedSession: SessionRecord): SessionSignalROwner? {
        checkSessionExpiration()
        val current = authenticationState as? AuthenticationState.Authenticated ?: return null
        if (current.session !== expectedSession) return null
        return signalROwner(expectedSession)
    }

    // Block requests use the same authenticated session ownership checks as other chat APIs.
    private suspend fun <T> ownedBlockRequest(session: SessionRecord,
                                              request: suspend () -> com.example.sandesh.data.users.BlockResult<T>): com.example.sandesh.data.users.BlockResult<T> {
        if (currentActivityOwner(session) == null) return com.example.sandesh.data.users.BlockResult.Unauthorized
        val result = request()
        currentCoroutineContext().ensureActive()
        if (currentActivityOwner(session) == null) return com.example.sandesh.data.users.BlockResult.Unauthorized
        if (result == com.example.sandesh.data.users.BlockResult.Unauthorized) onConversationUnauthorized(session)
        return result
    }

    suspend fun getBlockStatus(session: SessionRecord, userId: String) = ownedBlockRequest(session) {
        com.example.sandesh.data.users.UserBlockClient.status(session, userId)
    }

    suspend fun setUserBlocked(session: SessionRecord, userId: String, blocked: Boolean) = ownedBlockRequest(session) {
        com.example.sandesh.data.users.UserBlockClient.setBlocked(session, userId, blocked)
    }

    suspend fun loadBlockedUsers(session: SessionRecord) = ownedBlockRequest(session) {
        com.example.sandesh.data.users.UserBlockClient.list(session)
    }

    suspend fun markConversationRead(session: SessionRecord, id: Int): Boolean {
        if (!chatForeground) return false
        val owner = currentActivityOwner(session) ?: return false
        return signalRCoordinator.markRead(owner, id)
    }

    suspend fun retryDeliveryReceipts(session: SessionRecord): Boolean {
        if (!chatForeground) return false
        val owner = currentActivityOwner(session) ?: return false
        return signalRCoordinator.retryDeliveryReceipts(owner)
    }

    suspend fun sendTyping(session: SessionRecord, id: Int, typing: Boolean): Boolean {
        if (typing && !chatForeground) return false
        val owner = currentActivityOwner(session) ?: return false
        return signalRCoordinator.setTyping(owner, id, typing)
    }

    suspend fun getParticipantPresence(session: SessionRecord, userId: String): com.example.sandesh.model.UserPresencePayload? {
        if (!chatForeground) return null
        val owner = currentActivityOwner(session) ?: return null
        return signalRCoordinator.getPresence(owner, userId)
    }

    fun onConversationUnauthorized(
        expectedSession: SessionRecord
    ) {
        val current = authenticationState
                as? AuthenticationState.Authenticated
            ?: return

        if (current.session !== expectedSession) return

        invalidateSession()
    }

    fun confirmLogout(expectedSession: SessionRecord) {
        val current = authenticationState as? AuthenticationState.Authenticated ?: return
        if (current.session !== expectedSession) return
        invalidateSession(accessToken = current.session.token)
    }

    private fun invalidateSession(
        accessToken: String? = null,
        storageGeneration: Long =
            (authenticationState as? AuthenticationState.Authenticated)?.storageGeneration
                ?: sessionStore.currentGeneration(),
        sessionReplaced: Boolean = false
    ) {
        val intent = InvalidationIntent(
            stopSessionWork(), storageGeneration, accessToken, sessionReplaced
        )
        invalidationIntent = intent
        // Fence OTP work before the cookie reset waits for the client's request lock.
        requestGeneration++
        requestJob?.cancel()
        requestJob = null
        activeRequest = null
        pendingSession = null
        resetForms()
        runInvalidation(intent)
    }

    private fun runInvalidation(intent: InvalidationIntent) {
        if (!ownsInvalidation(intent)) return
        authenticationState = if (intent.manual) AuthenticationState.LoggingOut else AuthenticationState.Invalidating
        viewModelScope.launch {
            try {
                if (intent.sessionReplaced && !intent.restorationBlocked) {
                    when (val blocked = sessionStore.blockRestorationForReplacement(
                        backendOrigin, intent.storageGeneration
                    )) {
                        is StorageResult.Success -> {
                            intent.storageGeneration = blocked.value
                            intent.restorationBlocked = true
                        }
                        StorageResult.InvalidationFailed -> {
                            // The store advances its generation before attempting the durable marker.
                            intent.storageGeneration = sessionStore.currentGeneration()
                            authenticationState = AuthenticationState.StorageRecovery(Recovery.Invalidate)
                            return@launch
                        }
                        else -> {
                            authenticationState = AuthenticationState.StorageRecovery(Recovery.Invalidate)
                            return@launch
                        }
                    }
                }
                val local = intent.localResult ?: clearLocalSession(intent)
                if (!ownsInvalidation(intent)) return@launch
                if (local == null) {
                    authenticationState = AuthenticationState.StorageRecovery(Recovery.Invalidate)
                    return@launch
                }
                intent.localResult = local

                client.resetBrowserIdentity()
                if (!ownsInvalidation(intent)) return@launch
                val token = intent.accessToken
                if (token != null) {
                    // Consume the in-memory token before dispatch so recovery cannot replay logout.
                    intent.accessToken = null
                    val result = client.logout(token)
                    if (!ownsInvalidation(intent)) return@launch
                    intent.serverLogout = when (result) {
                        LogoutResult.LoggedOut -> ServerLogout.Confirmed
                        SessionRequestFailure.Unauthorized -> ServerLogout.Unauthorized
                        SessionRequestFailure.InvalidBearerToken, SessionRequestFailure.ConnectionFailure,
                        SessionRequestFailure.Timeout, is SessionRequestFailure.ServerFailure,
                        is SessionRequestFailure.UnexpectedResponse -> ServerLogout.Unconfirmed
                    }
                }
                val notice = if (!intent.manual) {
                    R.string.login_session_ended
                } else {
                    when (intent.serverLogout) {
                        ServerLogout.Confirmed -> R.string.login_logout_complete
                        ServerLogout.Unauthorized -> R.string.login_logout_unauthorized
                        ServerLogout.Unconfirmed -> R.string.login_logout_unconfirmed
                    }
                }
                invalidationIntent = null
                authenticationState = AuthenticationState.Unauthenticated(notice, !local.cleanupComplete)
            } catch (cancelled: CancellationException) {
                // Clear is safe to retry when its commit is uncertain. A dispatched POST is never retried.
                if (ownsInvalidation(intent)) {
                    authenticationState = AuthenticationState.StorageRecovery(Recovery.Invalidate)
                }
                throw cancelled
            }
        }
    }

    private suspend fun clearLocalSession(intent: InvalidationIntent): SecureSessionStore.Invalidation? {
        var result = sessionStore.clear(backendOrigin, intent.storageGeneration)
        if (!ownsInvalidation(intent)) return null
        if (result == StorageResult.StaleOperation) {
            val observedGeneration = sessionStore.currentGeneration()
            // Leave an eligible record alone unless it belongs to this explicit logout.
            when (val stored = sessionStore.restore(backendOrigin, observedGeneration)) {
                is StorageResult.Success -> if (stored.value.token != intent.accessToken) return null
                StorageResult.NoStoredSession, StorageResult.RestorationBlocked -> Unit
                else -> return null
            }
            if (!ownsInvalidation(intent)) return null
            intent.storageGeneration = observedGeneration
            result = sessionStore.clear(backendOrigin, observedGeneration)
        }
        if (!ownsInvalidation(intent)) return null
        if (result == StorageResult.InvalidationFailed) {
            // The store advances this generation even when no durable clear could be verified.
            intent.storageGeneration++
        }
        return if (result is StorageResult.Success) result.value else null
    }

    private fun ownsInvalidation(intent: InvalidationIntent): Boolean =
        invalidationIntent === intent && sessionGeneration == intent.coordinatorGeneration

    override fun onCleared() {
        signalRCoordinator.shutdown()
        super.onCleared()
    }

    fun dismissDevelopmentOtp() {
        developmentOtpTimeout?.cancel()
        developmentOtpTimeout = null
        developmentOtp = null
        developmentOtpExpiresAt = 0L
    }

    fun dismissExpiredDevelopmentOtp() {
        if (developmentOtp != null && SystemClock.elapsedRealtime() >= developmentOtpExpiresAt) {
            dismissDevelopmentOtp()
        }
    }

    private fun showDevelopmentOtp(otp: String) {
        developmentOtpExpiresAt = SystemClock.elapsedRealtime() + DevelopmentOtpDisplayMillis
        developmentOtp = otp
        developmentOtpTimeout = viewModelScope.launch {
            delay(DevelopmentOtpDisplayMillis)
            dismissDevelopmentOtp()
        }
    }
}

// Match .NET String.Trim boundary whitespace while preserving the name as entered internally.
private fun normalizeProfileName(name: String): String = name.trim { character ->
    when (character) {
        in '\u0009'..'\u000D', ' ', '\u0085', '\u00A0', '\u1680',
        in '\u2000'..'\u200A', '\u2028', '\u2029', '\u202F', '\u205F', '\u3000' -> true
        else -> false
    }
}
