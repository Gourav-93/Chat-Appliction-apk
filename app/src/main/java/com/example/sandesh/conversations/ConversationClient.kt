package com.example.sandesh.data.conversations

import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.ConversationSummary
import kotlinx.coroutines.Dispatchers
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

            ConversationResult.Failure(
                "Cannot connect to the server. " +
                        "Check your backend and USB connection."
            )

        } catch (exception: JSONException) {

            ConversationResult.Failure(
                "Invalid conversation response from server."
            )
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