/*
 * ConversationClient loads public conversation sections and manages conversations.
 */
package com.example.sandesh.data.conversations

import android.os.SystemClock
import android.util.Log
import com.example.sandesh.BuildConfig
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.ConversationSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicLong

internal sealed interface ConversationResult {

    data class Success(
        val conversations: List<ConversationSummary>,
        val fromCache: Boolean = false,
    ) : ConversationResult

    data object Unauthorized : ConversationResult

    data class Failure(
        val message: String,
        val allowCached: Boolean = false,
        val accessDenied: Boolean = false,
    ) : ConversationResult
}

internal object ConversationClient {

    const val PAGE_SIZE = 30

    suspend fun getConversations(
        session: SessionRecord,
        pageNumber: Int = 1,
        section: ConversationSection = ConversationSection.Normal,
    ): ConversationResult = withContext(Dispatchers.IO) {
        val privacy = com.example.sandesh.data.privacy.PrivacyMemory.get(session)
        if (section == ConversationSection.Locked && privacy == null) return@withContext ConversationResult.Failure("Privacy access required.", accessDenied = true)
        val trace = SandeshRequestTrace.start(SandeshRequestTrace.Operation.Conversations)

        try {

            val backendOrigin =
                session.backendOrigin.trimEnd('/')

            val url = URL(
                "$backendOrigin/api/conversations" +
                        "?section=${section.wireName}" +
                        "&pageNumber=$pageNumber" +
                        "&pageSize=$PAGE_SIZE"
            )

            val connection =
                url.openConnection(Proxy.NO_PROXY)
                        as HttpURLConnection

            try {

                connection.requestMethod = "GET"
                connection.connectTimeout = 15000
                connection.readTimeout = 15000
                connection.instanceFollowRedirects = false
                connection.useCaches = false

                connection.setRequestProperty(
                    "Accept",
                    "application/json"
                )

                connection.setRequestProperty(
                    "Authorization",
                    "Bearer ${session.token}"
                )

                if (section == ConversationSection.Locked) connection.setRequestProperty("X-Privacy-Token", privacy!!.token)
                trace?.awaitingHeaders()
                val status = connection.responseCode
                trace?.receivedHeaders(status)
                when (status) {

                    200 -> {

                        trace?.readingBody()
                        val response = connection.inputStream
                            .bufferedReader(Charsets.UTF_8)
                            .use { it.readText() }
                        trace?.bodyRead()

                        trace?.parsingBody()
                        val jsonArray = JSONArray(response)

                        val conversations =
                            mutableListOf<ConversationSummary>()

                        for (index in 0 until jsonArray.length()) {

                            val item =
                                jsonArray.getJSONObject(index)

                            val isLocked =
                                item.getBoolean("isLocked")

                            val isArchived =
                                item.getBoolean("isArchived")

                            // Never expose locked chats or rows from the wrong section.
                            if (!section.accepts(isLocked, isArchived)) {
                                throw JSONException(
                                    "Unexpected conversation section"
                                )
                            }

                            val conversation = ConversationSummary(

                                conversationId =
                                    item.getInt("conversationId"),

                                otherUserId =
                                    item.getString("otherUserId"),

                                otherUserName =
                                    item.getString("otherUserName"),

                                otherUserMobileNumber =
                                    item.optionalString(
                                        "otherUserMobileNumber"
                                    ),

                                lastMessage =
                                    item.optionalString(
                                        "lastMessage"
                                    ),

                                lastMessageAt =
                                    item.optionalString(
                                        "lastMessageAt"
                                    ),

                                lastMessageSenderId =
                                    item.optionalString(
                                        "lastMessageSenderId"
                                    ),

                                unreadCount =
                                    item.getInt("unreadCount")
                                        .coerceAtLeast(0),

                                isLocked = isLocked,

                                isArchived = isArchived
                            )

                            conversations.add(conversation)
                        }

                        ConversationResult.Success(
                            conversations
                        )
                    }

                    401 -> ConversationResult.Unauthorized

                    403 -> ConversationResult.Failure(
                        "You do not have access to these chats.", accessDenied = true
                    )

                    429 -> ConversationResult.Failure(
                        "Too many requests. Please try again later."
                    )

                    else -> ConversationResult.Failure(
                        "Unable to load conversations. HTTP $status", allowCached = status in 500..599
                    )
                }

            } finally {

                connection.disconnect()
            }

        } catch (exception: IOException) {

            trace?.failed(exception)
            ConversationResult.Failure(
                "Cannot connect to the server. " +
                        "Check your backend and USB connection.", allowCached = true
            )

        } catch (exception: JSONException) {

            trace?.malformedResponse(exception)
            ConversationResult.Failure(
                "Invalid conversation response from server."
            )
        } catch (exception: Exception) {
            trace?.failed(exception)
            throw exception
        } finally {
            trace?.finish()
        }
    }

    suspend fun performAction(
        session: SessionRecord,
        conversationId: Int,
        action: ConversationAction,
    ): ConversationActionResult = withContext(Dispatchers.IO) {
        if (conversationId <= 0) return@withContext ConversationActionResult.Failure("Invalid conversation.")
        try {
            val connection = (URL(session.backendOrigin.trimEnd('/') + action.path(conversationId))
                .openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
                requestMethod = action.method
                connectTimeout = 15_000
                readTimeout = 15_000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer ${session.token}")
                com.example.sandesh.data.privacy.PrivacyMemory.get(session)?.let { setRequestProperty("X-Privacy-Token", it.token) }
            }
            try {
                // These controller actions take no JSON body.
                if (action.method == "POST" || action.method == "PUT") {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(0)
                    connection.outputStream.use { }
                }
                when (val status = connection.responseCode) {
                    200, 204 -> ConversationActionResult.Success
                    401 -> ConversationActionResult.Unauthorized
                    403, 404 -> ConversationActionResult.Failure("This chat is no longer available or requires privacy access.")
                    429 -> ConversationActionResult.Failure("Too many requests. Please try again later.")
                    in 500..599 -> ConversationActionResult.Failure("Server error ($status). Refresh to check whether the action was applied.")
                    else -> ConversationActionResult.Failure("Unable to update chat. HTTP $status")
                }
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            ConversationActionResult.Failure("Connection interrupted. Refresh to check whether the action was applied.")
        }
    }

    suspend fun createConversation(
        session: SessionRecord,
        receiverId: String,
    ): ConversationCreationResult = withContext(Dispatchers.IO) {
        try {
            val connection = (
                    URL("${session.backendOrigin.trimEnd('/')}/api/conversations")
                        .openConnection(Proxy.NO_PROXY) as HttpURLConnection
                    ).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    useCaches = false
                    doOutput = true
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Authorization", "Bearer ${session.token}")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            try {
                val request = JSONObject().put("receiverId", receiverId).toString()
                connection.outputStream.use {
                    it.write(request.toByteArray(Charsets.UTF_8))
                }

                when (val status = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        val response = JSONObject(
                            connection.inputStream.bufferedReader(Charsets.UTF_8)
                                .use { it.readText() },
                        )
                        val conversationId = response.optInt("conversationId", 0)
                        if (conversationId > 0) {
                            ConversationCreationResult.Success(
                                conversationId = conversationId,
                                isLocked = response.optBoolean("isLocked", false),
                                isArchived = response.optBoolean("isArchived", false),
                            )
                        } else {
                            ConversationCreationResult.Failure(
                                "Invalid conversation response from server.",
                                retryable = false,
                            )
                        }
                    }
                    HttpURLConnection.HTTP_UNAUTHORIZED ->
                        ConversationCreationResult.Unauthorized
                    HttpURLConnection.HTTP_BAD_REQUEST ->
                        ConversationCreationResult.InvalidRequest(
                            connection.errorMessage("Unable to start this conversation."),
                        )
                    HttpURLConnection.HTTP_NOT_FOUND ->
                        ConversationCreationResult.InvalidRequest(
                            connection.errorMessage("This user is no longer available."),
                        )
                    HttpURLConnection.HTTP_FORBIDDEN ->
                        ConversationCreationResult.Failure(
                            connection.errorMessage("This conversation is not available."),
                            retryable = false,
                        )
                    HttpURLConnection.HTTP_CONFLICT ->
                        ConversationCreationResult.Failure(
                            connection.errorMessage(
                                "The conversation changed. Please try again.",
                            ),
                            retryable = true,
                        )
                    423 -> ConversationCreationResult.Failure(
                        connection.errorMessage(
                            "This conversation is currently restricted.",
                        ),
                        retryable = false,
                    )
                    429 -> ConversationCreationResult.Failure(
                        "Too many requests. Please wait and try again.",
                        retryable = true,
                    )
                    in 500..599 -> ConversationCreationResult.Failure(
                        connection.errorMessage(
                            "The server could not start the conversation.",
                        ),
                        retryable = true,
                    )
                    else -> ConversationCreationResult.Failure(
                        "Unable to start the conversation. HTTP $status",
                        retryable = status >= 500,
                    )
                }
            } finally {
                connection.disconnect()
            }
        } catch (exception: IOException) {
            coroutineContext.ensureActive()
            ConversationCreationResult.Failure(
                "Cannot connect to the server. Check your connection and try again.",
                retryable = true,
                networkFailure = true,
            )
        } catch (exception: JSONException) {
            ConversationCreationResult.Failure(
                "Invalid conversation response from server.",
                retryable = false,
            )
        }
    }

    private fun HttpURLConnection.errorMessage(fallback: String): String {
        val body = errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?.takeIf { it.isNotBlank() }
            ?: return fallback
        return try {
            when {
                body.startsWith("{") ->
                    JSONObject(body).optString("message").ifBlank { fallback }
                body.startsWith("\"") ->
                    JSONObject("{\"message\":$body}")
                        .optString("message")
                        .ifBlank { fallback }
                else -> body.take(240)
            }
        } catch (_: JSONException) {
            fallback
        }
    }

    private fun JSONObject.optionalString(
        key: String
    ): String? {

        return if (isNull(key)) {
            null
        } else {
            getString(key)
        }
    }
}

// Shared by the two GET clients so their debug timelines use the same phases and clock.
internal class SandeshRequestTrace private constructor(private val operation: Operation) {
    enum class Operation(val label: String) {
        Conversations("conversations"),
        SessionValidation("session_validation")
    }

    private enum class Phase(val label: String) {
        Setup("setup"),
        AwaitHeaders("await_headers"),
        HeadersReceived("headers_received"),
        ReadBody("read_body"),
        BodyRead("body_read"),
        ParseBody("parse_body")
    }

    private val requestId = nextRequestId.incrementAndGet()
    private val startedAt = SystemClock.elapsedRealtime()
    private var phase = Phase.Setup
    private var status: Int? = null
    private var outcome = "completed"
    private var exceptionClass: String? = null
    private var causeClass: String? = null

    init {
        log("start")
    }

    fun awaitingHeaders() {
        phase = Phase.AwaitHeaders
    }

    fun receivedHeaders(status: Int) {
        if (status == -1) {
            outcome = "missing_http_status"
            return
        }
        this.status = status
        phase = Phase.HeadersReceived
        log("headers")
    }

    fun readingBody() {
        phase = Phase.ReadBody
    }

    fun bodyRead() {
        phase = Phase.BodyRead
        log("body_read")
    }

    fun parsingBody() {
        phase = Phase.ParseBody
    }

    fun malformedResponse(exception: Exception? = null) {
        outcome = "malformed_response"
        if (exception != null) recordException(exception)
    }

    fun failed(exception: Exception) {
        recordException(exception)
        outcome = when (exception) {
            is CancellationException -> "cancelled"
            is SocketTimeoutException -> when (phase) {
                Phase.ReadBody -> "body_read_timeout"
                // responseCode can connect and wait for headers in the same call.
                Phase.AwaitHeaders -> "pre_header_timeout_undetermined"
                else -> "timeout"
            }
            is ConnectException -> "connection_failure"
            is UnknownHostException -> "dns_failure"
            is IOException -> "io_failure"
            else -> "unexpected_exception"
        }
    }

    fun finish() {
        log("finish", " outcome=$outcome exception=${exceptionClass ?: "-"} cause=${causeClass ?: "-"}")
    }

    private fun recordException(exception: Exception) {
        // Messages and stack traces can contain request or response data.
        exceptionClass = exception.javaClass.name
        causeClass = exception.cause?.javaClass?.name
    }

    private fun log(event: String, details: String = "") {
        val now = SystemClock.elapsedRealtime()
        Log.d(
            Tag,
            "operation=${operation.label} requestId=$requestId event=$event phase=${phase.label} " +
                    "tMs=$now elapsedMs=${now - startedAt} status=${status ?: "-"}$details"
        )
    }

    companion object {
        private const val Tag = "SandeshNet"
        private val nextRequestId = AtomicLong()

        fun start(operation: Operation): SandeshRequestTrace? =
            if (BuildConfig.DEBUG) SandeshRequestTrace(operation) else null
    }
}

internal sealed interface ConversationCreationResult {
    data class Success(
        val conversationId: Int,
        val isLocked: Boolean = false,
        val isArchived: Boolean = false,
    ) : ConversationCreationResult
    data object Unauthorized : ConversationCreationResult
    data class InvalidRequest(val message: String) : ConversationCreationResult
    data class Failure(
        val message: String,
        val retryable: Boolean,
        val networkFailure: Boolean = false,
    ) : ConversationCreationResult
}