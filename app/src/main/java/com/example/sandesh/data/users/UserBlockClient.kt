// Calls the authenticated REST endpoints for blocking and block status.
package com.example.sandesh.data.users

import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/** Only the current account's outgoing block relationship is ever exposed. */
internal object UserBlockClient {
    suspend fun status(session: SessionRecord, userId: String): BlockResult<Boolean> {
        val path = try { BlockRoutes.status(userId) }
        catch (_: IllegalArgumentException) { return BlockResult.Failure("Invalid contact.") }
        return request(session, "GET", path) { parseStatus(it, userId) }
    }

    suspend fun setBlocked(session: SessionRecord, userId: String, blocked: Boolean): BlockResult<Boolean> {
        val path = try { BlockRoutes.mutation(userId) }
        catch (_: IllegalArgumentException) { return BlockResult.Failure("Invalid contact.") }
        return request(session, if (blocked) "POST" else "DELETE", path) {
            parseStatus(it, userId).also { actual -> require(actual == blocked) }
        }
    }

    suspend fun list(session: SessionRecord): BlockResult<List<BlockedContact>> =
        request(session, "GET", BlockRoutes.list) { body ->
            val array = JSONArray(body)
            List(array.length()) { index ->
                val item = array.getJSONObject(index)
                BlockedContact(BlockRoutes.id(item.getString("userId")), item.getString("userName"),
                    if (item.isNull("mobileNumber")) null else item.getString("mobileNumber"),
                    item.getString("blockedAt"))
            }.distinctBy { it.userId }
        }

    private fun parseStatus(body: String, target: String): Boolean {
        val item = JSONObject(body)
        require(BlockRoutes.id(item.getString("userId")) == BlockRoutes.id(target))
        return item.get("isBlockedByMe") as? Boolean ?: throw IllegalArgumentException("Invalid block status")
    }

    private suspend fun <T> request(session: SessionRecord, method: String, path: String,
                                    parse: (String) -> T): BlockResult<T> = withContext(Dispatchers.IO) {
        try {
            val connection = (URL(session.backendOrigin.trimEnd('/') + path).openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = 15_000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer ${session.token}")
            }
            try {
                val code = connection.responseCode
                when (code) {
                    200 -> BlockResult.Success(parse(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }))
                    401 -> BlockResult.Unauthorized
                    403, 404 -> BlockResult.Failure("Contact or block settings unavailable.", accessDenied = true)
                    400 -> BlockResult.Failure("Invalid block request.")
                    429 -> BlockResult.Failure("Too many requests. Try again.")
                    else -> BlockResult.Failure("Unable to update block settings. HTTP $code")
                }
            } finally { connection.disconnect() }
        } catch (_: IOException) {
            coroutineContext.ensureActive()
            BlockResult.Failure("Cannot reach server. Check your connection and retry.")
        } catch (_: org.json.JSONException) {
            BlockResult.Failure("Invalid block settings response.")
        } catch (_: IllegalArgumentException) {
            BlockResult.Failure("Invalid block settings response.")
        }
    }
}
