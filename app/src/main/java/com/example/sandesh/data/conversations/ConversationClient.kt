package com.example.sandesh.data.conversations

import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.ConversationSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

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
        pageNumber: Int = 1
    ): ConversationResult = withContext(Dispatchers.IO) {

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

                when (val status = connection.responseCode) {

                    200 -> {

                        val response = connection.inputStream
                            .bufferedReader(Charsets.UTF_8)
                            .use { it.readText() }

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

            ConversationResult.Failure(
                "Cannot connect to the server. " +
                        "Check your backend and USB connection.", allowCached = true
            )

        } catch (exception: JSONException) {

            ConversationResult.Failure(
                "Invalid conversation response from server."
            )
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