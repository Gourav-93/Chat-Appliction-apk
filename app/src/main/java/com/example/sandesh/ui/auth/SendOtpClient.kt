/*
 * SendOtpClient handles authentication requests and the in-memory browser identity.
 */
package com.example.sandesh.ui.auth

import android.icu.text.SimpleDateFormat
import android.util.JsonReader
import android.util.JsonToken
import android.util.MalformedJsonException
import com.example.sandesh.R
import com.example.sandesh.data.conversations.SandeshRequestTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URI
import java.text.ParsePosition
import java.util.Locale

private const val BrowserCookie = "sandesh-browser"
private const val TimeoutMillis = 15_000
private val DevelopmentOtpPattern = Regex("[0-9]{6}")
private val UnusableOtpMessages = setOf(
    "OTP has expired.",
    "OTP not found or already used.",
    "Invalid OTP format."
)
private val IsoTimestamp = Regex(
    """([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:\.([0-9]{1,7}))?(Z|[+-][0-9]{2}:[0-9]{2})"""
)

internal sealed interface SendOtpResult {
    class Sent(val developmentOtp: String?) : SendOtpResult
}

internal sealed interface VerifyOtpResult

internal data class OtpRequestFailure(
    val messageRes: Int,
    val message: String? = null,
    val otpInvalidated: Boolean = false
) : SendOtpResult, VerifyOtpResult

internal sealed interface VerificationOutcome : VerifyOtpResult {
    class SignedIn(
        val token: String,
        val userId: String,
        val userName: String,
        val mobileNumber: String?,
        val expiresAtMillis: Long
    ) : VerificationOutcome

    class ProfileRequired(
        val registrationToken: String,
        val expiresAtMillis: Long
    ) : VerificationOutcome

    class ConfirmationRequired(val confirmationToken: String) : VerificationOutcome
}

internal sealed interface CompleteProfileResult {
    class Completed(val login: VerificationOutcome.SignedIn) : CompleteProfileResult

    class Failed(
        val messageRes: Int,
        val message: String? = null,
        val requiresFreshOtp: Boolean = false,
        val invalidName: Boolean = false
    ) : CompleteProfileResult
}

internal sealed interface SessionValidationResult {
    data object Active : SessionValidationResult
    data object MalformedResponse : SessionValidationResult
}

internal sealed interface LogoutResult {
    data object LoggedOut : LogoutResult
}

internal sealed interface SessionRequestFailure : SessionValidationResult, LogoutResult {
    data object Unauthorized : SessionRequestFailure
    data object InvalidBearerToken : SessionRequestFailure
    data object ConnectionFailure : SessionRequestFailure
    data object Timeout : SessionRequestFailure
    data class ServerFailure(val status: Int) : SessionRequestFailure
    data class UnexpectedResponse(val status: Int) : SessionRequestFailure
}

internal class SendOtpClient(
    origin: String,
    private val allowDevelopmentOtp: Boolean
) {
    private val browserUri = URI.create(origin).resolve("/api/auth/browser")
    private val sendOtpUri = browserUri.resolve("/api/auth/send-otp")
    private val verifyOtpUri = browserUri.resolve("/api/auth/verify-otp")
    private val completeProfileUri = browserUri.resolve("/api/auth/complete-profile")
    private val sessionUri = browserUri.resolve("/api/auth/session")
    private val logoutUri = browserUri.resolve("/api/auth/logout")
    private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER)
    private val requestLock = Mutex()

    suspend fun sendOtp(mobileNumber: String): SendOtpResult = withBrowserSession(
        uri = sendOtpUri,
        body = JSONObject().put("mobileNumber", mobileNumber),
        onFailure = { messageRes, _ -> OtpRequestFailure(messageRes) }
    ) { response ->
        when (response.status) {
            HttpURLConnection.HTTP_OK -> {
                if (response.message == null) {
                    OtpRequestFailure(R.string.login_otp_response_error)
                } else {
                    val developmentOtp = if (allowDevelopmentOtp) {
                        response.json?.string("developmentOtp")?.takeIf(DevelopmentOtpPattern::matches)
                    } else {
                        null
                    }
                    SendOtpResult.Sent(developmentOtp)
                }
            }
            HttpURLConnection.HTTP_BAD_REQUEST ->
                OtpRequestFailure(R.string.login_otp_request_error, response.message)
            423 -> OtpRequestFailure(R.string.login_otp_session_locked, response.message)
            429 -> OtpRequestFailure(R.string.login_otp_rate_limit, response.message)
            HttpURLConnection.HTTP_UNAVAILABLE -> OtpRequestFailure(R.string.login_otp_delivery_error)
            else -> OtpRequestFailure(R.string.login_otp_request_error)
        }
    }

    suspend fun verifyOtp(
        mobileNumber: String,
        otp: String,
        confirmationToken: String? = null
    ): VerifyOtpResult = withBrowserSession(
        uri = verifyOtpUri,
        body = JSONObject()
            .put("mobileNumber", mobileNumber)
            .put("otp", otp)
            .put("confirmExistingSession", confirmationToken != null)
            .apply {
                if (confirmationToken != null) put("confirmationToken", confirmationToken)
            },
        onFailure = { messageRes, _ -> OtpRequestFailure(messageRes) }
    ) { response ->
        when (response.status) {
            HttpURLConnection.HTTP_OK -> response.json?.let(::parseVerification)
                ?: OtpRequestFailure(R.string.login_otp_response_error)
            HttpURLConnection.HTTP_CONFLICT -> parseConflict(response)
            HttpURLConnection.HTTP_BAD_REQUEST -> OtpRequestFailure(
                R.string.login_otp_verify_error,
                response.message,
                otpInvalidated = confirmationToken != null && response.message?.let {
                    it in UnusableOtpMessages
                } == true
            )
            HttpURLConnection.HTTP_UNAUTHORIZED ->
                OtpRequestFailure(R.string.login_otp_verify_error, response.message)
            423 -> OtpRequestFailure(R.string.login_otp_session_locked, response.message)
            429 -> OtpRequestFailure(R.string.login_otp_rate_limit, response.message)
            in 500..599 -> OtpRequestFailure(R.string.login_otp_verify_server_error)
            else -> OtpRequestFailure(R.string.login_otp_verify_error)
        }
    }

    suspend fun completeProfile(registrationToken: String, userName: String): CompleteProfileResult =
        withBrowserSession(
            uri = completeProfileUri,
            body = JSONObject()
                .put("registrationToken", registrationToken)
                .put("userName", userName),
            onFailure = { messageRes, requestStarted ->
                if (requestStarted) uncertainProfileCompletion()
                else CompleteProfileResult.Failed(messageRes)
            }
        ) { response ->
            when (response.status) {
                HttpURLConnection.HTTP_OK -> response.json?.let(::parseLogin)?.let {
                    CompleteProfileResult.Completed(it)
                } ?: uncertainProfileCompletion()
                HttpURLConnection.HTTP_BAD_REQUEST -> CompleteProfileResult.Failed(
                    R.string.login_profile_request_error,
                    response.message,
                    invalidName = response.message == "Name must contain 1 to 100 characters after trimming."
                )
                HttpURLConnection.HTTP_UNAUTHORIZED -> CompleteProfileResult.Failed(
                    R.string.login_profile_invalid_registration, requiresFreshOtp = true
                )
                HttpURLConnection.HTTP_CONFLICT -> CompleteProfileResult.Failed(
                    R.string.login_profile_registration_conflict, response.message, requiresFreshOtp = true
                )
                HttpURLConnection.HTTP_GONE -> CompleteProfileResult.Failed(
                    R.string.login_profile_expired, requiresFreshOtp = true
                )
                423 -> CompleteProfileResult.Failed(
                    R.string.login_profile_session_conflict, requiresFreshOtp = true
                )
                429 -> CompleteProfileResult.Failed(R.string.login_profile_rate_limit, response.message)
                else -> uncertainProfileCompletion()
            }
        }

    suspend fun validateSession(accessToken: String): SessionValidationResult =
        withBearerToken(
            accessToken,
            onFailure = { it },
            traceOperation = SandeshRequestTrace.Operation.SessionValidation
        ) { trace ->
            withConnection(sessionUri, "GET", accessToken = accessToken) { connection ->
                trace?.awaitingHeaders()
                val status = connection.responseCode
                trace?.receivedHeaders(status)
                when (status) {
                    HttpURLConnection.HTTP_OK -> {
                        // JsonReader reads and validates the body together.
                        trace?.readingBody()
                        if (readActiveSession(connection, trace)) {
                            trace?.bodyRead()
                            SessionValidationResult.Active
                        } else {
                            trace?.malformedResponse()
                            SessionValidationResult.MalformedResponse
                        }
                    }
                    else -> sessionRequestFailure(status)
                }
            }
        }

    suspend fun logout(accessToken: String): LogoutResult =
        withBearerToken(accessToken, onFailure = { it }) {
            withConnection(logoutUri, "POST", accessToken = accessToken) { connection ->
                when (val status = connection.responseCode) {
                    HttpURLConnection.HTTP_NO_CONTENT -> LogoutResult.LoggedOut
                    else -> sessionRequestFailure(status)
                }
            }
        }

    private suspend fun <T> withBearerToken(
        accessToken: String,
        onFailure: (SessionRequestFailure) -> T,
        traceOperation: SandeshRequestTrace.Operation? = null,
        request: (SandeshRequestTrace?) -> T
    ): T = withContext(Dispatchers.IO) {
        // Reject unsafe header values before the HTTP stack can include them in an exception.
        if (accessToken.isEmpty() || accessToken.any { it !in '!'..'~' }) {
            return@withContext onFailure(SessionRequestFailure.InvalidBearerToken)
        }
        currentCoroutineContext().ensureActive()
        val trace = traceOperation?.let { SandeshRequestTrace.start(it) }
        try {
            request(trace)
        } catch (exception: SocketTimeoutException) {
            trace?.failed(exception)
            onFailure(SessionRequestFailure.Timeout)
        } catch (exception: IOException) {
            trace?.failed(exception)
            onFailure(SessionRequestFailure.ConnectionFailure)
        } catch (exception: Exception) {
            trace?.failed(exception)
            throw exception
        } finally {
            trace?.finish()
        }
    }

    private fun sessionRequestFailure(status: Int): SessionRequestFailure = when (status) {
        HttpURLConnection.HTTP_UNAUTHORIZED -> SessionRequestFailure.Unauthorized
        in 500..599 -> SessionRequestFailure.ServerFailure(status)
        else -> SessionRequestFailure.UnexpectedResponse(status)
    }

    private fun readActiveSession(
        connection: HttpURLConnection,
        trace: SandeshRequestTrace?
    ): Boolean {
        return try {
            JsonReader(connection.inputStream.reader(Charsets.UTF_8)).use { reader ->
                if (reader.peek() != JsonToken.BEGIN_OBJECT) return false
                reader.beginObject()
                var isActive: Boolean? = null
                while (reader.hasNext()) {
                    if (reader.nextName() == "isActive") {
                        if (isActive != null || reader.peek() != JsonToken.BOOLEAN) return false
                        isActive = reader.nextBoolean()
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endObject()
                isActive == true && reader.peek() == JsonToken.END_DOCUMENT
            }
        } catch (exception: MalformedJsonException) {
            trace?.malformedResponse(exception)
            false
        } catch (exception: EOFException) {
            trace?.malformedResponse(exception)
            false
        }
    }

    suspend fun resetBrowserIdentity() {
        requestLock.withLock {
            cookies.cookieStore.removeAll()
        }
    }

    private fun uncertainProfileCompletion() = CompleteProfileResult.Failed(
        R.string.login_profile_uncertain, requiresFreshOtp = true
    )

    private suspend fun <T> withBrowserSession(
        uri: URI,
        body: JSONObject,
        onFailure: (Int, Boolean) -> T,
        parseResponse: (Response) -> T
    ): T = requestLock.withLock {
        withContext(Dispatchers.IO) {
            var requestStarted = false
            try {
                val browser = post(browserUri, browserCookieFor(browserUri))
                if (browser.status != HttpURLConnection.HTTP_NO_CONTENT) {
                    return@withContext onFailure(R.string.login_otp_session_error, false)
                }
                val cookie = browserCookieFor(uri)
                    ?: return@withContext onFailure(R.string.login_otp_session_error, false)
                currentCoroutineContext().ensureActive()
                requestStarted = true
                parseResponse(post(uri, cookie, body))
            } catch (_: SocketTimeoutException) {
                onFailure(R.string.login_otp_timeout, requestStarted)
            } catch (_: IOException) {
                onFailure(R.string.login_otp_connection_error, requestStarted)
            }
        }
    }

    private fun parseVerification(json: JSONObject): VerificationOutcome? {
        return when (json.string("status")) {
            "signedIn" -> json.optJSONObject("login")?.let(::parseLogin)
            "profileRequired" -> {
                val token = json.nonBlankString("registrationToken") ?: return null
                val expiresAt = parseFutureTimestamp(json.string("registrationExpiresAt")) ?: return null
                VerificationOutcome.ProfileRequired(token, expiresAt)
            }
            else -> null
        }
    }

    private fun parseLogin(json: JSONObject): VerificationOutcome.SignedIn? {
        val token = json.nonBlankString("token") ?: return null
        val userId = json.nonBlankString("userId") ?: return null
        val userName = json.string("userName") ?: return null
        val mobileNumber = json.string("mobileNumber")
        if (!json.isNull("mobileNumber") && mobileNumber == null) return null
        val expiresAt = parseFutureTimestamp(json.string("expiresAt")) ?: return null
        return VerificationOutcome.SignedIn(token, userId, userName, mobileNumber, expiresAt)
    }

    private fun parseConflict(response: Response): VerifyOtpResult {
        val json = response.json ?: return OtpRequestFailure(R.string.login_otp_response_error)
        if (json.opt("requiresConfirmation") == true) {
            val token = json.nonBlankString("confirmationToken")
                ?: return OtpRequestFailure(R.string.login_otp_response_error)
            return VerificationOutcome.ConfirmationRequired(token)
        }
        val message = response.message ?: return OtpRequestFailure(R.string.login_otp_response_error)
        return OtpRequestFailure(R.string.login_otp_verify_error, message)
    }

    private fun parseFutureTimestamp(value: String?): Long? {
        val match = value?.let(IsoTimestamp::matchEntire) ?: return null
        val (dateTime, fraction, zone) = match.destructured
        // ASP.NET may emit seven fractional digits. The Android formatter uses milliseconds.
        val normalized = "$dateTime.${fraction.padEnd(3, '0').take(3)}$zone"
        val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).apply {
            isLenient = false
        }
        val position = ParsePosition(0)
        val time = formatter.parse(normalized, position)?.time ?: return null
        return time.takeIf { position.index == normalized.length && it > System.currentTimeMillis() }
    }

    private fun browserCookieFor(uri: URI): String? {
        return cookies.get(uri, emptyMap())["Cookie"]
            ?.asSequence()
            ?.flatMap { it.split(';').asSequence() }
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("$BrowserCookie=") && it.substringAfter('=').isNotBlank() }
    }

    private fun post(uri: URI, cookie: String?, body: JSONObject? = null): Response =
        withConnection(uri, "POST", cookie = cookie, body = body) { connection ->
            val status = connection.responseCode

            if (uri == browserUri && status == HttpURLConnection.HTTP_NO_CONTENT) {
                val setCookies = connection.headerFields.entries
                    .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
                    .flatMap { it.value }
                    .filter { it.substringBefore('=').trim() == BrowserCookie }
                if (setCookies.isNotEmpty()) {
                    cookies.put(uri, mapOf("Set-Cookie" to setCookies))
                }
            }

            val stream = when (status) {
                HttpURLConnection.HTTP_OK -> connection.inputStream
                HttpURLConnection.HTTP_BAD_REQUEST, HttpURLConnection.HTTP_UNAUTHORIZED,
                HttpURLConnection.HTTP_CONFLICT, 423, 429 -> connection.errorStream
                else -> null
            }
            val json = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                try {
                    JSONObject(reader.readText())
                } catch (_: JSONException) {
                    null
                }
            }
            Response(status, json)
        }

    private inline fun <T> withConnection(
        uri: URI,
        method: String,
        cookie: String? = null,
        body: JSONObject? = null,
        accessToken: String? = null,
        readResponse: (HttpURLConnection) -> T
    ): T {
        val connection = uri.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.connectTimeout = TimeoutMillis
            connection.readTimeout = TimeoutMillis
            connection.setRequestProperty("Accept", "application/json")
            if (cookie != null) connection.setRequestProperty("Cookie", cookie)
            if (accessToken != null) {
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache, no-store")
                connection.setRequestProperty("Authorization", "Bearer $accessToken")
            }
            if (method == "POST") {
                val payload = body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
                connection.doOutput = true
                // Stream the entity so a sent POST body is unavailable for automatic replay.
                connection.setFixedLengthStreamingMode(payload.size)
                if (body != null) connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(payload) }
            }
            return readResponse(connection)
        } finally {
            connection.disconnect()
        }
    }

    private class Response(val status: Int, val json: JSONObject?) {
        val message: String?
            get() = json?.nonBlankString("message")
    }
}

private fun JSONObject.string(key: String): String? = opt(key) as? String

private fun JSONObject.nonBlankString(key: String): String? =
    string(key)?.takeIf { it.isNotBlank() }
