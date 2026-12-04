package com.example.sandesh.data.users

import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.model.UserSummary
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
import java.net.URLEncoder
import java.util.UUID

internal sealed interface UserSearchResult {
    data class Success(val users: List<UserSummary>) : UserSearchResult
    data object Unauthorized : UserSearchResult
    data class InvalidRequest(val message: String) : UserSearchResult
    data class Failure(
        val message: String,
        val retryable: Boolean,
        val networkFailure: Boolean = false,
    ) : UserSearchResult
}

internal sealed interface InvitationResult {
    data class Success(val message: String) : InvitationResult
    data object Unauthorized : InvitationResult
    data class Failure(val message: String) : InvitationResult
}

internal object UserClient {
    suspend fun previewInvitation(session: SessionRecord, mobileNumber: String): InvitationResult =
        withContext(Dispatchers.IO) {
            try {
                val connection = (URL("${session.backendOrigin.trimEnd('/')}/api/invitations/preview")
                    .openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = TimeoutMillis
                    readTimeout = TimeoutMillis
                    instanceFollowRedirects = false
                    useCaches = false
                    doOutput = true
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer ${session.token}")
                }
                try {
                    val body = JSONObject().put("mobileNumber", mobileNumber).toString()
                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    when (connection.responseCode) {
                        200 -> {
                            val response = JSONObject(connection.readResponse())
                            val message = response.optString("message")
                            if (response.optString("status") == "previewed" && message.isNotBlank())
                                InvitationResult.Success(message)
                            else InvitationResult.Failure("Unexpected invitation preview response.")
                        }
                        401 -> InvitationResult.Unauthorized
                        404 -> InvitationResult.Failure("Invitation preview is only available in backend Development mode.")
                        429 -> InvitationResult.Failure("Too many invitations. Please wait and retry.")
                        else -> InvitationResult.Failure(connection.errorMessage("Unable to prepare invitation."))
                    }
                } finally { connection.disconnect() }
            } catch (_: IOException) {
                coroutineContext.ensureActive()
                InvitationResult.Failure("Cannot connect to the server. Try again.")
            } catch (_: JSONException) {
                InvitationResult.Failure("Invalid invitation response.")
            } catch (_: IllegalArgumentException) {
                InvitationResult.Failure("Invalid invitation request.")
            }
        }

    private const val TimeoutMillis = 15_000

    suspend fun searchUsers(
        session: SessionRecord,
        normalizedMobileNumber: String,
    ): UserSearchResult = withContext(Dispatchers.IO) {
        try {
            val query = URLEncoder.encode(normalizedMobileNumber, Charsets.UTF_8.name())
            val connection = (
                    URL("${session.backendOrigin.trimEnd('/')}/api/users/search?q=$query")
                        .openConnection(Proxy.NO_PROXY) as HttpURLConnection
                    ).apply {
                    requestMethod = "GET"
                    connectTimeout = TimeoutMillis
                    readTimeout = TimeoutMillis
                    instanceFollowRedirects = false
                    useCaches = false
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Authorization", "Bearer ${session.token}")
                }
            try {
                when (val status = connection.responseCode) {
                    HttpURLConnection.HTTP_OK ->
                        UserSearchResult.Success(parseUsers(connection.readResponse()))
                    HttpURLConnection.HTTP_UNAUTHORIZED -> UserSearchResult.Unauthorized
                    HttpURLConnection.HTTP_BAD_REQUEST ->
                        UserSearchResult.InvalidRequest(
                            connection.errorMessage("Invalid mobile number."),
                        )
                    HttpURLConnection.HTTP_FORBIDDEN -> UserSearchResult.Failure(
                        "You do not have permission to search for users.",
                        retryable = false,
                    )
                    429 -> UserSearchResult.Failure(
                        "Too many searches. Please wait and try again.",
                        retryable = true,
                    )
                    in 500..599 -> UserSearchResult.Failure(
                        "The server could not search for users right now.",
                        retryable = true,
                    )
                    else -> UserSearchResult.Failure(
                        "Unable to search for users. HTTP $status",
                        retryable = status >= 500,
                    )
                }
            } finally {
                connection.disconnect()
            }
        } catch (exception: IOException) {
            coroutineContext.ensureActive()
            UserSearchResult.Failure(
                "Cannot connect to the server. Check your connection and try again.",
                retryable = true,
                networkFailure = true,
            )
        } catch (exception: JSONException) {
            UserSearchResult.Failure(
                "Invalid user search response from server.",
                retryable = false,
            )
        } catch (exception: IllegalArgumentException) {
            UserSearchResult.Failure(
                "Invalid user search response from server.",
                retryable = false,
            )
        }
    }

    private fun parseUsers(body: String): List<UserSummary> {
        val array = JSONArray(body)
        return buildList(array.length()) {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val id = item.getString("id")
                UUID.fromString(id)
                add(
                    UserSummary(
                        id = id,
                        userName = item.getString("userName"),
                        mobileNumber = item.optionalString("mobileNumber"),
                    ),
                )
            }
        }
    }

    private fun HttpURLConnection.readResponse(): String =
        inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun HttpURLConnection.errorMessage(fallback: String): String {
        val body = errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?.takeIf { it.isNotBlank() }
            ?: return fallback
        return try {
            when {
                body.startsWith("{") ->
                    JSONObject(body).optString("message").ifBlank { fallback }
                body.startsWith("\"") ->
                    JSONObject("{\"message\":$body}").optString("message").ifBlank { fallback }
                else -> body.take(240)
            }
        } catch (_: JSONException) {
            fallback
        }
    }

    private fun JSONObject.optionalString(key: String): String? =
        if (isNull(key)) null else getString(key)
}
