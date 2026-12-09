// Stores local display preferences and per-account contact names.
package com.example.sandesh.data.preferences

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.sandesh.model.normalizeContactAlias
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/** Device-local display preferences, not authentication or conversation data. */
internal class LocalUiPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("sandesh-ui", Context.MODE_PRIVATE)
    fun darkTheme(): Boolean = prefs.getBoolean("dark-theme", false)
    fun saveDarkTheme(dark: Boolean) { prefs.edit().putBoolean("dark-theme", dark).apply() }
}

/** Same per-account semantics as React contact names, scoped additionally by backend origin.
 *  No tokens, chat history or server profile data are written. noBackupFilesDir excludes cloud backup.
 */
internal class LocalContactNames(context: Context, origin: String, userId: String) {
    private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir,
        "contact-names-" + digest(origin + "\u0000" + userId.lowercase(Locale.ROOT)) + ".json"))
    private var names by mutableStateOf(readNames())

    fun get(contactId: String): String? = names[contactId.lowercase(Locale.ROOT)]

    fun save(contactId: String, value: String): Boolean {
        if (contactId.isBlank() || value.length > 80) return false
        val key = contactId.lowercase(Locale.ROOT)
        val name = normalizeContactAlias(value)
        val next = names.toMutableMap()
        if (name == null) next.remove(key) else next[key] = name
        val json = JSONObject()
        next.forEach { (id, alias) -> json.put(id, alias) }
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) return false
        val stream = try { file.startWrite() } catch (_: Exception) { return false }
        return try {
            stream.write(bytes)
            file.finishWrite(stream)
            names = next.toMap()
            true
        } catch (_: Exception) {
            file.failWrite(stream)
            false
        }
    }

    private fun readNames(): Map<String, String> = try {
        file.openRead().use { input ->
            if (input.channel.size() > MAX_BYTES) emptyMap()
            else {
                val json = JSONObject(input.readBytes().toString(Charsets.UTF_8))
                buildMap {
                    json.keys().forEach { id ->
                        val raw = json.opt(id) as? String
                        raw?.takeIf { it.length <= 80 }?.let(::normalizeContactAlias)?.let {
                            put(id.lowercase(Locale.ROOT), it)
                        }
                    }
                }
            }
        }
    } catch (_: Exception) { emptyMap() }

    private companion object {
        const val MAX_BYTES = 1024 * 1024
        fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
