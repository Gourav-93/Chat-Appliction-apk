/*
 * SendOtpViewModel coordinates OTP sign-in, session restoration, and logout.
 */
package com.example.sandesh.ui.auth

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore
import com.example.sandesh.data.auth.SecureSessionStore.Result as StorageResult
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val VerificationCodeLength = 6
private const val DevelopmentOtpDisplayMillis = 30_000L
private const val ResendCooldownMillis = 60_000L
private const val ValidationIntervalMillis = 30_000L

internal class SendOtpViewModel(
    private val client: SendOtpClient,
    private val sessionStore: SecureSessionStore,
    private val backendOrigin: String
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
        var accessToken: String?
    ) {
        val manual = accessToken != null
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
                is StorageResult.Success -> {
                    val session = result.value
                    publishSession(session, elapsedDeadline(session), Validation.Pending, storageGeneration)
                }
                StorageResult.NoStoredSession, StorageResult.RestorationBlocked, StorageResult.OriginMismatch ->
                    authenticationState = AuthenticationState.Unauthenticated()
                StorageResult.CorruptedRecord, StorageResult.KeyUnavailable, StorageResult.UnsupportedFormat,
                StorageResult.InvalidSession ->
                    authenticationState = AuthenticationState.StorageRecovery(Recovery.Unusable)
                StorageResult.RestorationStateUnknown, StorageResult.TemporaryFailure,
                StorageResult.StaleOperation, StorageResult.InvalidationFailed ->
                    authenticationState = AuthenticationState.StorageRecovery(Recovery.Read)
            }
        }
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
        authenticationState = state
        lastValidationAt = if (validation == Validation.Confirmed) SystemClock.elapsedRealtime() else null
        scheduleExpiry(state)
        if (validation == Validation.Pending) validateSession(state)
    }

    // Match the client's header safety check before granting local access to a restored token.
    private fun hasUsableBearer(session: SessionRecord): Boolean =
        session.token.isNotEmpty() && session.token.all { it in '!'..'~' }

    fun onForeground() {
        dismissExpiredDevelopmentOtp()
        checkSessionExpiration()
        val current = authenticationState as? AuthenticationState.Authenticated ?: return
        validateSession(current)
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

    private fun validateSession(state: AuthenticationState.Authenticated) {
        if (validationJob?.isActive == true) return
        val now = SystemClock.elapsedRealtime()
        if (lastValidationAt?.let { now - it < ValidationIntervalMillis } == true) return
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
                SessionValidationResult.Active -> authenticationState =
                    AuthenticationState.Authenticated(
                        session, current.elapsedDeadline, Validation.Confirmed, current.storageGeneration
                    )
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
        val generation = ++sessionGeneration
        validationJob?.cancel()
        validationJob = null
        expiryJob?.cancel()
        expiryJob = null
        return generation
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
                ?: sessionStore.currentGeneration()
    ) {
        val intent = InvalidationIntent(stopSessionWork(), storageGeneration, accessToken)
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
