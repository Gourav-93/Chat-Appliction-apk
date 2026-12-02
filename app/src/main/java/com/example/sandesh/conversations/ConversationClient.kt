/*
 * ConversationClient loads and parses the normal conversation list.
 */
package com.example.sandesh.data.conversations

import android.os.SystemClock
import android.util.Log
import com.example.sandesh.BuildConfig
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.ConversationSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
        val conversations: List<ConversationSummary>
    ) : ConversationResult

    data object Unauthorized : ConversationResult

    data class Failure(
        val message: String
    ) : ConversationResult
}

internal object ConversationClient {

    const val PAGE_SIZE = 30

    suspend fun getConversations(
        session: SessionRecord,
        pageNumber: Int = 1
    ): ConversationResult = withContext(Dispatchers.IO) {
        val trace = SandeshRequestTrace.start(SandeshRequestTrace.Operation.Conversations)

        try {

            val backendOrigin =
                session.backendOrigin.trimEnd('/')

            val url = URL(
                "$backendOrigin/api/conversations" +
                        "?section=normal" +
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

                            // Normal dashboard must not expose
                            // locked or archived conversations.
                            if (isLocked || isArchived) {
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
                        "You do not have access to these chats."
                    )

                    429 -> ConversationResult.Failure(
                        "Too many requests. Please try again later."
                    )

                    else -> ConversationResult.Failure(
                        "Unable to load conversations. HTTP $status"
                    )
                }

            } finally {

                connection.disconnect()
            }

        } catch (exception: IOException) {

            trace?.failed(exception)
            ConversationResult.Failure(
                "Cannot connect to the server. " +
                        "Check your backend and USB connection."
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