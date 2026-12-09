// Handles chat privacy prompts, PIN verification, and Secret Code settings.
package com.example.sandesh.ui.chats

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.privacy.*
import com.example.sandesh.ui.auth.SendOtpViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class PrivacyOperation(val title: String) {
    Setup("Set privacy PIN"), Change("Change privacy PIN"), Unlock("Unlock Locked Chats"),
    Lock("Lock chat"), Remove("Remove chat lock"), Code("Set / change Secret Code"),
    Hide("Hide Locked Chats"), Show("Show Locked Chats"), Disable("Turn off Secret Code")
}
internal data class PrivacyPrompt(val operation: PrivacyOperation, val conversationId: Int? = null)
internal class PrivacyUiState {
    var settings by mutableStateOf<PrivacySettings?>(null)
    var grant by mutableStateOf<PrivacyGrant?>(null)
    var prompt by mutableStateOf<PrivacyPrompt?>(null)
    var showSettings by mutableStateOf(false)
    var busy by mutableStateOf(false)
    private data class Notice(val message: String, val isSuccess: Boolean)

    private var currentNotice by mutableStateOf<Notice?>(null)
    var notice: String?
        get() = currentNotice?.message
        set(value) { currentNotice = value?.let { Notice(it, isSuccess = false) } }

    var reload by mutableIntStateOf(0)
    fun ask(operation: PrivacyOperation, id: Int? = null) { prompt = PrivacyPrompt(operation, id) }

    fun updateSuccessNotice(operation: PrivacyOperation) {
        when (operation) {
            PrivacyOperation.Unlock -> notice = null
            PrivacyOperation.Lock,
            PrivacyOperation.Remove -> {
                if (currentNotice?.isSuccess == true) currentNotice = null
            }
            else -> currentNotice = Notice("${operation.title}: updated.", isSuccess = true)
        }
    }
}

@Composable
internal fun PrivacyDialogs(session: SessionRecord, state: PrivacyUiState, sendOtp: SendOtpViewModel,
                            onGrant: suspend (PrivacyGrant) -> Boolean, onExit: () -> Unit) {
    val scope = rememberCoroutineScope()
    if (state.showSettings && state.prompt == null) {
        AlertDialog(onDismissRequest = { if (!state.busy) state.showSettings = false },
            title = { Text("Chat Lock settings") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val settings = state.settings
                    if (settings == null) {
                        Text("Privacy settings unavailable. Refresh to try again.")
                        TextButton(onClick = { state.reload++ }) { Text("Refresh") }
                    } else {
                        TextButton(onClick = { state.ask(if (settings.pinConfigured) PrivacyOperation.Change else PrivacyOperation.Setup) }) {
                            Text(if (settings.pinConfigured) "Change privacy PIN" else "Set privacy PIN")
                        }
                        if (settings.pinConfigured) {
                            TextButton(onClick = { state.ask(PrivacyOperation.Code) }) {
                                Text(if (settings.secretCodeConfigured) "Change Secret Code" else "Create Secret Code")
                            }
                            TextButton(onClick = { state.ask(if (!settings.secretCodeConfigured) PrivacyOperation.Code else if (settings.hideLockedChats) PrivacyOperation.Show else PrivacyOperation.Hide) }) {
                                Text(if (settings.hideLockedChats) "Show Locked Chats" else "Hide Locked Chats")
                            }
                            if (settings.secretCodeConfigured) TextButton(onClick = { state.ask(PrivacyOperation.Disable) }) { Text("Turn off Secret Code") }
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { state.showSettings = false }) { Text("Done") } })
    }
    state.prompt?.let { prompt ->
        key(prompt) {
            var pin by remember { mutableStateOf("") }
            var newPin by remember { mutableStateOf("") }
            var confirm by remember { mutableStateOf("") }
            var code by remember { mutableStateOf("") }
            var codeConfirm by remember { mutableStateOf("") }
            var hide by remember { mutableStateOf(false) }
            var error by remember { mutableStateOf<String?>(null) }
            val op = prompt.operation
            AlertDialog(onDismissRequest = { if (!state.busy) state.prompt = null },
                title = { Text(op.title) }, text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (op == PrivacyOperation.Remove) Text("Remove protection from this chat? Its archive setting will be preserved.")
                        else if (op != PrivacyOperation.Setup) PinField(if (op == PrivacyOperation.Unlock || op == PrivacyOperation.Lock) "Privacy PIN" else "Current PIN", pin, { pin = it }, !state.busy)
                        if (op == PrivacyOperation.Setup || op == PrivacyOperation.Change) {
                            PinField("New PIN", newPin, { newPin = it }, !state.busy)
                            PinField("Confirm PIN", confirm, { confirm = it }, !state.busy)
                        }
                        if (op == PrivacyOperation.Code) {
                            OutlinedTextField(code, { code = it.take(200) }, label = { Text("Secret Code") }, singleLine = true,
                                visualTransformation = PasswordVisualTransformation(), enabled = !state.busy)
                            OutlinedTextField(codeConfirm, { codeConfirm = it.take(200) }, label = { Text("Confirm Secret Code") }, singleLine = true,
                                visualTransformation = PasswordVisualTransformation(), enabled = !state.busy)
                            if (state.settings?.hideLockedChats != true) Row { Checkbox(hide, { hide = it }, enabled = !state.busy); Text("Hide Locked Chats") }
                        }
                        if (op == PrivacyOperation.Disable) Text("Locked Chats will become visible as a protected folder again. Chats stay locked.")
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }, dismissButton = { TextButton(enabled = !state.busy, onClick = { state.prompt = null }) { Text("Cancel") } },
                confirmButton = { TextButton(enabled = !state.busy, onClick = {
                    val pinOk = pin.length == 4
                    if ((op != PrivacyOperation.Setup && op != PrivacyOperation.Remove && !pinOk) ||
                        ((op == PrivacyOperation.Setup || op == PrivacyOperation.Change) && (newPin.length != 4 || newPin != confirm))) {
                        error = "Enter a matching four-digit PIN."; return@TextButton
                    }
                    val normalized = java.text.Normalizer.normalize(code, java.text.Normalizer.Form.NFC)
                    val normalizedConfirm = java.text.Normalizer.normalize(codeConfirm, java.text.Normalizer.Form.NFC)
                    if (op == PrivacyOperation.Code && (normalized.isBlank() || normalized != normalizedConfirm || normalized.codePointCount(0, normalized.length) > 100)) {
                        error = "Enter matching Secret Codes of up to 100 Unicode characters."; return@TextButton
                    }
                    state.busy = true; error = null
                    scope.launch {
                        try {
                            fun body(vararg fields: Pair<String, Any>): JSONObject = JSONObject().apply { fields.forEach { (k,v) -> put(k,v) } }
                            val prefix = "/api/privacy"
                            when (op) {
                                PrivacyOperation.Setup -> PrivacyClient.request(session, "PUT", "$prefix/pin", body("pin" to newPin, "confirmPin" to confirm))
                                PrivacyOperation.Change -> PrivacyClient.request(session, "POST", "$prefix/pin/change", body("currentPin" to pin, "newPin" to newPin, "confirmPin" to confirm))
                                PrivacyOperation.Unlock -> {
                                    val grant = PrivacyClient.grant(requireNotNull(PrivacyClient.request(session, "POST", "$prefix/locked-list-access", body("pin" to pin))))
                                    if (!onGrant(grant)) throw IllegalStateException("Live connection unavailable. Try again.")
                                }
                                PrivacyOperation.Lock -> {
                                    sendOtp.invalidatePrivacyContents(session)
                                    PrivacyClient.request(session, "PUT", "/api/conversations/${requireNotNull(prompt.conversationId)}/lock", body("pin" to pin))
                                }
                                PrivacyOperation.Remove -> {
                                    val token = PrivacyMemory.get(session)?.token ?: throw IllegalStateException("Unlock Locked Chats first.")
                                    PrivacyClient.request(session, "POST", "/api/conversations/${requireNotNull(prompt.conversationId)}/remove-lock", token = token)
                                }
                                PrivacyOperation.Code -> PrivacyClient.request(session, "PUT", "$prefix/secret-code", body("currentPin" to pin, "secretCode" to normalized, "confirmSecretCode" to normalizedConfirm).apply { if (hide) put("hideLockedChats", true) })
                                PrivacyOperation.Hide, PrivacyOperation.Show -> PrivacyClient.request(session, "PUT", "$prefix/hide-locked-chats", body("currentPin" to pin, "enabled" to (op == PrivacyOperation.Hide)))
                                PrivacyOperation.Disable -> PrivacyClient.request(session, "POST", "$prefix/secret-code/disable", body("currentPin" to pin))
                            }
                            if (op != PrivacyOperation.Unlock && op != PrivacyOperation.Setup) { onExit(); sendOtp.invalidatePrivacyContents(session) }
                            state.prompt = null
                            state.updateSuccessNotice(op)
                            state.reload++
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (failure: PrivacyFailure) {
                            if (failure.status == 401) sendOtp.onConversationUnauthorized(session)
                            else error = failure.message
                        } catch (_: Exception) { error = "Unable to complete privacy request. Refresh and try again." }
                        finally { state.busy = false }
                    }
                }) { Text("Confirm") } })
        }
    }
}

@Composable private fun PinField(label: String, value: String, update: (String) -> Unit, enabled: Boolean) {
    OutlinedTextField(value, { update(it.filter { c -> c in '0'..'9' }.take(4)) }, label = { Text(label) },
        singleLine = true, enabled = enabled, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth())
}
