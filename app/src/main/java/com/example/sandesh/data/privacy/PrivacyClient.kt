package com.example.sandesh.data.privacy

import android.os.SystemClock
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal class PrivacyFailure(val status: Int, message: String) : Exception(message)
internal class PrivacyGrant(val token: String, val deadline: Long) {
    fun valid() = SystemClock.elapsedRealtime() < deadline
    override fun toString() = "PrivacyGrant(<redacted>)"
}

internal class PrivacyRenewalFence(
    private val owner: SessionRecord,
    private val privacyToken: String,
) {
    fun accepts(currentOwner: SessionRecord?, currentGrant: PrivacyGrant?, foreground: Boolean): Boolean =
        foreground && currentOwner === owner && currentGrant?.token == privacyToken && currentGrant.valid()

    override fun toString() = "PrivacyRenewalFence(<redacted>)"
}

// Memory only. Never persist a capability or use one for another login.
internal object PrivacyMemory {
    private var owner: SessionRecord? = null
    private var grant: PrivacyGrant? = null
    @Synchronized fun set(session: SessionRecord, value: PrivacyGrant) { owner = session; grant = value }
    @Synchronized fun get(session: SessionRecord): PrivacyGrant? = grant?.takeIf { owner === session && it.valid() }
    @Synchronized fun active(session: SessionRecord): Boolean = owner === session && grant != null
    @Synchronized fun clear(session: SessionRecord) { if (owner === session) { owner = null; grant = null } }
}
internal data class PrivacySettings(val pinConfigured: Boolean, val secretCodeConfigured: Boolean,
                                    val hideLockedChats: Boolean, val hasLockedChats: Boolean, val hasArchivedChats: Boolean)

internal object PrivacyClient {
    suspend fun request(session: SessionRecord, method: String, path: String, body: JSONObject? = null,
                        token: String? = null): JSONObject? = withContext(Dispatchers.IO) {
        val conn = URL(session.backendOrigin.trimEnd('/') + path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            conn.requestMethod = method; conn.connectTimeout = 15000; conn.readTimeout = 15000
            conn.instanceFollowRedirects = false; conn.useCaches = false
            conn.setRequestProperty("Authorization", "Bearer ${session.token}")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Cache-Control", "no-store")
            token?.let { conn.setRequestProperty("X-Privacy-Token", it) }
            if (body != null) {
                conn.doOutput = true; conn.setRequestProperty("Content-Type", "application/json")
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                try { conn.outputStream.use { it.write(bytes) } } finally { bytes.fill(0) }
            } else if (method == "POST" || method == "PUT") {
                conn.doOutput = true; conn.setFixedLengthStreamingMode(0); conn.outputStream.use { }
            }
            val status = conn.responseCode
            if (status !in 200..299) {
                val error = runCatching { JSONObject(conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()) }.getOrNull()
                throw PrivacyFailure(status, error?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: if (status == 429) "Too many attempts. Try again later." else "Privacy request failed (HTTP $status).")
            }
            if (status == 204) null else conn.inputStream.bufferedReader().use { it.readText() }.takeIf { it.isNotBlank() }?.let(::JSONObject)
        } finally { conn.disconnect() }
    }
    suspend fun settings(session: SessionRecord): PrivacySettings {
        val status = requireNotNull(request(session, "GET", "/api/privacy"))
        val settings = requireNotNull(request(session, "GET", "/api/privacy/chat-lock-settings"))
        val sections = requireNotNull(request(session, "GET", "/api/conversations/sections"))
        return PrivacySettings(status.getBoolean("pinConfigured"), settings.getBoolean("secretCodeConfigured"),
            settings.getBoolean("hideLockedChats"), sections.getBoolean("hasLockedChats"), sections.getBoolean("hasArchivedChats"))
    }
    fun grant(response: JSONObject, existingToken: String? = null): PrivacyGrant {
        val token = existingToken ?: response.getString("token")
        require(token.matches(Regex("[0-9A-Fa-f]{64}")))
        val raw = response.getString("expiresAt")
        // .NET emits UTC ISO dates, sometimes with seven fractional digits.
        val match = Regex("^(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d+))?(?:Z|\\+00:00)$").matchEntire(raw)
            ?: error("Invalid privacy expiration")
        val millis = match.groupValues[2].padEnd(3, '0').take(3)
        val expiry = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC"); isLenient = false
        }.parse(match.groupValues[1] + "." + millis)?.time ?: error("Invalid privacy expiration")
        val remaining = (expiry - System.currentTimeMillis()).coerceAtMost(300_000L)
        require(remaining > 0)
        return PrivacyGrant(token, SystemClock.elapsedRealtime() + remaining)
    }
    suspend fun revoke(session: SessionRecord, grant: PrivacyGrant) {
        request(session, "POST", "/api/privacy/session/lock", JSONObject().put("token", grant.token))
    }
}
