// Presents chat privacy settings, the Secret Code workflow, and protected PIN dialogs.
package com.example.sandesh.ui.chats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.example.sandesh.R
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.auth.SessionSignalRConnectionState
import com.example.sandesh.data.privacy.*
import com.example.sandesh.ui.auth.SendOtpViewModel
import com.example.sandesh.ui.auth.SendOtpViewModel.AuthenticationState
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class PrivacyOperation(val title: String) {
    Setup("Set privacy PIN"), Change("Change privacy PIN"), Unlock("Unlock Locked Chats"),
    Lock("Lock chat"), Remove("Remove chat lock"), Code("Set / change Secret Code"),
    Hide("Hide Locked Chats"), Show("Show Locked Chats"), Disable("Turn off Secret Code")
}
internal data class PrivacyPrompt(val operation: PrivacyOperation, val conversationId: Int? = null)
internal enum class HiddenRemovalReturn { Settings, Refreshing, Unlock }

internal class PrivacyUiState {
    var settings by mutableStateOf<PrivacySettings?>(null)
    var grant by mutableStateOf<PrivacyGrant?>(null)
    var prompt by mutableStateOf<PrivacyPrompt?>(null)
    var showSettings by mutableStateOf(false)
    var hiddenRemovalReturn by mutableStateOf<HiddenRemovalReturn?>(null)
    var busy by mutableStateOf(false)
    private data class Notice(val message: String, val isSuccess: Boolean)

    private var currentNotice by mutableStateOf<Notice?>(null)
    var notice: String?
        get() = currentNotice?.message
        set(value) { currentNotice = value?.let { Notice(it, isSuccess = false) } }

    var reload by mutableIntStateOf(0)
    var refreshingSettings by mutableStateOf(false)
        private set
    var settingsRefreshFailed by mutableStateOf(false)
        private set

    fun refreshSettings() {
        refreshingSettings = true
        settingsRefreshFailed = false
        reload++
    }

    fun finishSettingsRefresh(failed: Boolean) {
        if (!refreshingSettings && failed) return
        refreshingSettings = false
        settingsRefreshFailed = failed
    }

    fun ask(operation: PrivacyOperation, id: Int? = null) { prompt = PrivacyPrompt(operation, id) }

    fun cancelHiddenRemovalReturn(closeSettings: Boolean) {
        if (hiddenRemovalReturn == null) return
        hiddenRemovalReturn = null
        if (prompt?.operation == PrivacyOperation.Show || prompt?.operation == PrivacyOperation.Unlock) {
            prompt = null
        }
        if (closeSettings) showSettings = false
    }

    fun updateSuccessNotice(operation: PrivacyOperation) {
        when (operation) {
            PrivacyOperation.Unlock -> notice = null
            PrivacyOperation.Lock,
            PrivacyOperation.Hide,
            PrivacyOperation.Show,
            PrivacyOperation.Remove -> {
                if (currentNotice?.isSuccess == true) currentNotice = null
            }
            PrivacyOperation.Setup, PrivacyOperation.Change, PrivacyOperation.Disable -> Unit
            else -> currentNotice = Notice("${operation.title}: updated.", isSuccess = true)
        }
    }
}

private enum class ChatLockPage { Settings, HideIntro, Create, Confirm }

@Composable
internal fun PrivacyDialogs(
    session: SessionRecord,
    state: PrivacyUiState,
    sendOtp: SendOtpViewModel,
    foreground: Boolean,
    settingsConfirmed: () -> Boolean,
    onGrant: suspend (PrivacyGrant, () -> Boolean) -> Boolean,
    onExit: (returningAfterShow: Boolean) -> Unit,
    onSetupSuccess: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val latestForeground by rememberUpdatedState(foreground)
    val latestSettingsConfirmed by rememberUpdatedState(settingsConfirmed)

    fun ownsGuidance(): Boolean =
        latestForeground && sendOtp.signalRState.value == SessionSignalRConnectionState.Connected &&
            (sendOtp.authenticationState as? AuthenticationState.Authenticated)?.session === session

    fun ownsLockedAccess(): Boolean =
        ownsGuidance() && PrivacyMemory.get(session)?.let { it === state.grant } == true

    fun confirmedHideSetting(): Boolean? =
        state.settings?.hideLockedChats?.takeIf {
            latestSettingsConfirmed() && !state.refreshingSettings && !state.settingsRefreshFailed
        }
    var page by remember(session) { mutableStateOf(ChatLockPage.Settings) }
    var draft by remember(session) { mutableStateOf("") }
    var confirmation by remember(session) { mutableStateOf("") }
    var hideOnSave by remember(session) { mutableStateOf(false) }
    var draftRequiresGrant by remember(session) { mutableStateOf(false) }
    var showCodeOptions by remember(session) { mutableStateOf(false) }
    val catalog = if (state.showSettings || state.prompt?.operation == PrivacyOperation.Code) rememberEmojiCatalog() else null
    val validator = remember(catalog) { SecretCodeValidator(catalog) }
    val draftError = remember(validator, draft) { validator.error(draft) }
    val confirmationError = remember(validator, confirmation) { validator.error(confirmation) }
    val matches = draftError == null && confirmationError == null &&
        normalizeSecretCode(draft) == normalizeSecretCode(confirmation)

    fun clearDraft() {
        draft = ""
        confirmation = ""
        hideOnSave = false
        draftRequiresGrant = false
    }

    fun backFromSettings() {
        if (state.busy) return
        page = when (page) {
            ChatLockPage.Settings -> {
                clearDraft()
                state.cancelHiddenRemovalReturn(closeSettings = true)
                state.showSettings = false
                ChatLockPage.Settings
            }
            ChatLockPage.HideIntro -> {
                clearDraft()
                ChatLockPage.Settings
            }
            ChatLockPage.Create -> if (hideOnSave) {
                draft = ""
                ChatLockPage.HideIntro
            } else {
                clearDraft()
                ChatLockPage.Settings
            }
            ChatLockPage.Confirm -> {
                confirmation = ""
                ChatLockPage.Create
            }
        }
    }

    val grant = state.grant
    val confirmedHide = confirmedHideSetting()
    LaunchedEffect(state.hiddenRemovalReturn, state.showSettings, state.busy, confirmedHide) {
        if (state.hiddenRemovalReturn != HiddenRemovalReturn.Refreshing || state.busy || confirmedHide == null) {
            return@LaunchedEffect
        }
        if (!state.showSettings || !ownsGuidance()) {
            state.cancelHiddenRemovalReturn(closeSettings = true)
        } else if (!confirmedHide) {
            // Show retires the original grant. Only the normal PIN unlock can reopen the list.
            state.hiddenRemovalReturn = HiddenRemovalReturn.Unlock
            state.ask(PrivacyOperation.Unlock)
        } else {
            state.cancelHiddenRemovalReturn(closeSettings = false)
        }
    }

    LaunchedEffect(foreground, grant, state.showSettings, page) {
        if (!state.showSettings || !foreground || (draftRequiresGrant && grant?.valid() != true)) {
            if (state.showSettings && (!foreground || draftRequiresGrant)) state.prompt = null
            clearDraft()
            page = ChatLockPage.Settings
            showCodeOptions = false
            state.showSettings = false
        }
    }

    if (state.showSettings && foreground && (!draftRequiresGrant || grant?.valid() == true)) {
        PrivacySettingsPage(
            page = page,
            state = state,
            draft = draft,
            confirmation = confirmation,
            draftError = draftError,
            confirmationError = confirmationError,
            matches = matches,
            onDraftChange = { draft = it; confirmation = "" },
            onConfirmationChange = { confirmation = it },
            onBack = ::backFromSettings,
            onHide = {
                val settings = state.settings
                if (!state.busy && !state.refreshingSettings && !state.settingsRefreshFailed && settings?.pinConfigured == true) {
                    if (settings.secretCodeConfigured) {
                        if (state.hiddenRemovalReturn == null ||
                            (state.hiddenRemovalReturn == HiddenRemovalReturn.Settings &&
                                confirmedHideSetting() == true && ownsLockedAccess())
                        ) {
                            state.ask(if (settings.hideLockedChats) PrivacyOperation.Show else PrivacyOperation.Hide)
                        }
                    } else {
                        hideOnSave = true
                        draftRequiresGrant = state.grant != null
                        page = ChatLockPage.HideIntro
                    }
                }
            },
            onSecretCode = {
                val settings = state.settings
                if (!state.busy && !state.refreshingSettings && !state.settingsRefreshFailed && settings?.pinConfigured == true) {
                    if (settings.secretCodeConfigured) {
                        state.cancelHiddenRemovalReturn(closeSettings = false)
                        showCodeOptions = true
                    } else {
                        hideOnSave = false
                        draftRequiresGrant = state.grant != null
                        page = ChatLockPage.Create
                    }
                }
            },
            onContinue = {
                if (!state.busy && (!draftRequiresGrant || state.grant?.valid() == true)) {
                    when (page) {
                        ChatLockPage.HideIntro -> page = ChatLockPage.Create
                        ChatLockPage.Create -> if (validator.error(draft) == null) page = ChatLockPage.Confirm
                        ChatLockPage.Confirm -> if (state.prompt == null &&
                            validator.error(draft) == null &&
                            normalizeSecretCode(draft) == normalizeSecretCode(confirmation)
                        ) {
                            state.ask(PrivacyOperation.Code)
                        }
                        ChatLockPage.Settings -> Unit
                    }
                }
            },
        )
        if (showCodeOptions) {
            AlertDialog(
                onDismissRequest = { showCodeOptions = false },
                title = { Text(stringResource(R.string.privacy_secret_code_label)) },
                text = {
                    Column {
                        TextButton(onClick = {
                            showCodeOptions = false
                            state.ask(PrivacyOperation.Code)
                        }) { Text(stringResource(R.string.privacy_change_secret_code)) }
                        TextButton(onClick = {
                            showCodeOptions = false
                            state.ask(PrivacyOperation.Disable)
                        }) { Text(stringResource(R.string.privacy_turn_off_secret_code)) }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showCodeOptions = false }) { Text(stringResource(R.string.privacy_close_dialog)) }
                },
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            )
        }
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
            val creatingCode = op == PrivacyOperation.Code && state.showSettings && page == ChatLockPage.Confirm

            fun dismissPrompt() {
                if (state.busy) return
                if (op == PrivacyOperation.Show || op == PrivacyOperation.Unlock) {
                    state.cancelHiddenRemovalReturn(closeSettings = false)
                }
                state.prompt = null
            }

            val submitPrivacyOperation: () -> Unit = submit@{
                if (state.busy || state.prompt !== prompt) return@submit
                if (op == PrivacyOperation.Remove && confirmedHideSetting() != false) return@submit
                val guidedShow = op == PrivacyOperation.Show &&
                    state.hiddenRemovalReturn == HiddenRemovalReturn.Settings
                val guidedUnlock = op == PrivacyOperation.Unlock &&
                    state.hiddenRemovalReturn == HiddenRemovalReturn.Unlock
                fun canFinishGuidedUnlock(): Boolean =
                    state.hiddenRemovalReturn == HiddenRemovalReturn.Unlock &&
                        state.prompt === prompt && state.showSettings && ownsGuidance()

                if (guidedShow && (!ownsLockedAccess() || confirmedHideSetting() != true)) return@submit
                if (guidedUnlock && !canFinishGuidedUnlock()) return@submit
                if (creatingCode && (!foreground || (draftRequiresGrant && state.grant?.valid() != true))) return@submit
                val pinOk = pin.length == 4
                if ((op != PrivacyOperation.Setup && op != PrivacyOperation.Remove && !pinOk) ||
                    ((op == PrivacyOperation.Setup || op == PrivacyOperation.Change) && (newPin.length != 4 || newPin != confirm))) {
                    error = "Enter a matching four-digit PIN."; return@submit
                }
                val enteredCode = if (creatingCode) draft else code
                val enteredConfirmation = if (creatingCode) confirmation else codeConfirm
                val normalized = normalizeSecretCode(enteredCode)
                val normalizedConfirm = normalizeSecretCode(enteredConfirmation)
                val shouldHide = if (creatingCode) hideOnSave else hide
                if (op == PrivacyOperation.Code) {
                    val validationError = validator.error(enteredCode)
                    if (validationError != null || normalized != normalizedConfirm) {
                        val issue = validationError ?: validator.error(enteredConfirmation)
                        error = resources.getString(issue?.messageId() ?: R.string.privacy_codes_mismatch)
                        return@submit
                    }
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
                                if (!onGrant(grant) { !guidedUnlock || canFinishGuidedUnlock() }) {
                                    throw IllegalStateException("Live connection unavailable. Try again.")
                                }
                                if (guidedUnlock) state.hiddenRemovalReturn = null
                            }
                            PrivacyOperation.Lock -> {
                                sendOtp.invalidatePrivacyContents(session)
                                PrivacyClient.request(session, "PUT", "/api/conversations/${requireNotNull(prompt.conversationId)}/lock", body("pin" to pin))
                            }
                            PrivacyOperation.Remove -> {
                                val token = PrivacyMemory.get(session)?.token ?: throw IllegalStateException("Unlock Locked Chats first.")
                                PrivacyClient.request(session, "POST", "/api/conversations/${requireNotNull(prompt.conversationId)}/remove-lock", token = token)
                            }
                            PrivacyOperation.Code -> PrivacyClient.request(session, "PUT", "$prefix/secret-code", body("currentPin" to pin, "secretCode" to normalized, "confirmSecretCode" to normalizedConfirm).apply { if (shouldHide) put("hideLockedChats", true) })
                            PrivacyOperation.Hide, PrivacyOperation.Show -> PrivacyClient.request(session, "PUT", "$prefix/hide-locked-chats", body("currentPin" to pin, "enabled" to (op == PrivacyOperation.Hide)))
                            PrivacyOperation.Disable -> PrivacyClient.request(session, "POST", "$prefix/secret-code/disable", body("currentPin" to pin))
                        }
                        if (creatingCode) {
                            pin = ""
                            clearDraft()
                            page = ChatLockPage.Settings
                            state.prompt = null
                            // After a confirmed mutation, discard stale settings before retiring the grant.
                            state.settings = null
                            state.refreshSettings()
                            onExit(false)
                            sendOtp.invalidatePrivacyContents(session)
                        } else {
                            if (op != PrivacyOperation.Unlock && op != PrivacyOperation.Setup) {
                                val returningAfterShow = guidedShow &&
                                    state.hiddenRemovalReturn == HiddenRemovalReturn.Settings &&
                                    state.prompt === prompt && state.showSettings && ownsLockedAccess()
                                if (returningAfterShow) {
                                    pin = ""
                                    state.hiddenRemovalReturn = HiddenRemovalReturn.Refreshing
                                    state.settings = null
                                }
                                onExit(returningAfterShow)
                                sendOtp.invalidatePrivacyContents(session)
                            }
                            val setupCompleted = op == PrivacyOperation.Setup && state.prompt === prompt
                            state.prompt = null
                            state.updateSuccessNotice(op)
                            if (state.showSettings && op in setOf(PrivacyOperation.Hide, PrivacyOperation.Show, PrivacyOperation.Disable, PrivacyOperation.Code)) {
                                state.refreshSettings()
                            } else state.reload++
                            if (setupCompleted) onSetupSuccess()
                        }
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (failure: PrivacyFailure) {
                        if (failure.status == 401) sendOtp.onConversationUnauthorized(session)
                        else error = failure.message
                    } catch (_: Exception) { error = "Unable to complete privacy request. Refresh and try again." }
                    finally { state.busy = false }
                }
            }

            if (op == PrivacyOperation.Remove && !state.busy && confirmedHide != false) {
                if (confirmedHide == true) {
                    HiddenRemovalGuidance(
                        onDismiss = ::dismissPrompt,
                        onSettings = {
                            if (state.prompt === prompt && ownsLockedAccess() && confirmedHideSetting() == true) {
                                state.prompt = null
                                state.hiddenRemovalReturn = HiddenRemovalReturn.Settings
                                state.showSettings = true
                            }
                        },
                    )
                } else {
                    AlertDialog(
                        onDismissRequest = ::dismissPrompt,
                        title = { Text(op.title) },
                        text = {
                            if (state.refreshingSettings) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else Text(stringResource(R.string.privacy_settings_unavailable))
                        },
                        dismissButton = {
                            TextButton(onClick = ::dismissPrompt) { Text(stringResource(R.string.chats_archive_cancel)) }
                        },
                        confirmButton = {
                            TextButton(enabled = !state.refreshingSettings, onClick = state::refreshSettings) {
                                Text(stringResource(R.string.privacy_settings_refresh))
                            }
                        },
                    )
                }
            } else if (creatingCode || op == PrivacyOperation.Setup || op == PrivacyOperation.Unlock ||
                op == PrivacyOperation.Change || op == PrivacyOperation.Disable || op == PrivacyOperation.Lock
            ) {
                var resetConfirmed by remember { mutableStateOf(false) }
                val confirmReset = op == PrivacyOperation.Disable && !resetConfirmed
                if (!creatingCode || (foreground && (!draftRequiresGrant || grant?.valid() == true))) PrivacyPinModal(
                    operation = op,
                    confirmReset = confirmReset,
                    busy = state.busy,
                    error = error,
                    onDismiss = ::dismissPrompt,
                    onConfirm = {
                        if (!state.busy) {
                            if (confirmReset) resetConfirmed = true else submitPrivacyOperation()
                        }
                    },
                ) { fieldColors ->
                    if (op != PrivacyOperation.Setup) {
                        PinField(
                            stringResource(if (op == PrivacyOperation.Change) R.string.privacy_current_pin else R.string.privacy_pin_label),
                            pin, { pin = it }, !state.busy, fieldColors,
                        )
                    }
                    if (op == PrivacyOperation.Setup || op == PrivacyOperation.Change) {
                        PinField(stringResource(R.string.privacy_new_pin), newPin, { newPin = it }, !state.busy, fieldColors)
                        PinField(stringResource(R.string.privacy_confirm_pin), confirm, { confirm = it }, !state.busy, fieldColors)
                    }
                }
            } else {
                AlertDialog(onDismissRequest = ::dismissPrompt,
                    title = { Text(op.title) }, text = {
                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (op == PrivacyOperation.Remove) Text("Remove protection from this chat? Its archive setting will be preserved.")
                            else PinField("Current PIN", pin, { pin = it }, !state.busy)
                            if (op == PrivacyOperation.Code) {
                                OutlinedTextField(code, { code = it }, label = { Text("Secret Code") }, singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(), enabled = !state.busy)
                                OutlinedTextField(codeConfirm, { codeConfirm = it }, label = { Text("Confirm Secret Code") }, singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(), enabled = !state.busy)
                                if (state.settings?.hideLockedChats != true) Row { Checkbox(hide, { hide = it }, enabled = !state.busy); Text("Hide Locked Chats") }
                            }
                            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }, dismissButton = { TextButton(enabled = !state.busy, onClick = ::dismissPrompt) { Text("Cancel") } },
                    confirmButton = {
                        TextButton(enabled = !state.busy, onClick = submitPrivacyOperation) { Text("Confirm") }
                    },
                )
            }
        }
    }
}

private fun SecretCodeError.messageId(): Int = when (this) {
    SecretCodeError.Blank, SecretCodeError.TooShort -> R.string.privacy_code_minimum
    SecretCodeError.TooLong -> R.string.privacy_code_maximum
    SecretCodeError.Malformed -> R.string.privacy_code_malformed
}

@Composable
private fun PrivacySettingsPage(
    page: ChatLockPage,
    state: PrivacyUiState,
    draft: String,
    confirmation: String,
    draftError: SecretCodeError?,
    confirmationError: SecretCodeError?,
    matches: Boolean,
    onDraftChange: (String) -> Unit,
    onConfirmationChange: (String) -> Unit,
    onBack: () -> Unit,
    onHide: () -> Unit,
    onSecretCode: () -> Unit,
    onContinue: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val accent = if (dark) ChatsDarkAccent else ChatsTeal
    val foreground = if (dark) scheme.onSurface else ChatsCharcoal
    val input = if (dark) scheme.surfaceContainerHighest else ChatsMint
    val title = when (page) {
        ChatLockPage.Settings -> R.string.privacy_settings_title
        ChatLockPage.HideIntro -> R.string.privacy_hide_locked_chats
        ChatLockPage.Create -> R.string.privacy_create_secret_code
        ChatLockPage.Confirm -> R.string.privacy_confirm_secret_code
    }
    val confirming = page == ChatLockPage.Confirm
    val button = when (page) {
        ChatLockPage.Settings -> null
        ChatLockPage.HideIntro -> R.string.privacy_create_secret_code
        ChatLockPage.Create -> R.string.privacy_code_next
        ChatLockPage.Confirm -> R.string.privacy_code_done
    }
    val canContinue = !state.busy && when (page) {
        ChatLockPage.Settings -> false
        ChatLockPage.HideIntro -> true
        ChatLockPage.Create -> draftError == null
        ChatLockPage.Confirm -> matches
    }

    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
            securePolicy = SecureFlagPolicy.SecureOn,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = if (dark) ChatsCharcoal else Color.White,
            contentColor = foreground,
        ) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val back = stringResource(R.string.chat_back)
                        IconButton(
                            onClick = onBack,
                            enabled = !state.busy,
                            modifier = Modifier.size(48.dp).semantics { contentDescription = back },
                            colors = IconButtonDefaults.iconButtonColors(contentColor = accent),
                        ) { ChatsIcon(ChatsGlyph.Back) }
                        Text(
                            stringResource(title),
                            Modifier.weight(1f).padding(horizontal = 8.dp).semantics { heading() },
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                    HorizontalDivider(color = scheme.outlineVariant)
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val viewportHeight = maxHeight
                        val scroll = key(page) { rememberScrollState() }
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = viewportHeight)
                                .padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            when (page) {
                                ChatLockPage.Settings -> {
                                    val settings = state.settings
                                    when {
                                        state.refreshingSettings || (settings == null && state.busy) ->
                                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent)
                                        settings == null || state.settingsRefreshFailed -> {
                                            Text(
                                                stringResource(R.string.privacy_settings_unavailable),
                                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                                color = scheme.error,
                                            )
                                            TextButton(
                                                onClick = state::refreshSettings,
                                                enabled = !state.busy,
                                                colors = ButtonDefaults.textButtonColors(contentColor = accent),
                                            ) { Text(stringResource(R.string.privacy_settings_refresh)) }
                                        }
                                        else -> {
                                            val enabled = !state.busy && settings.pinConfigured
                                            Row(
                                                Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                                    value = settings.hideLockedChats,
                                                    enabled = enabled,
                                                    role = Role.Switch,
                                                    onValueChange = { onHide() },
                                                ).padding(vertical = 8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                PrivacySettingText(
                                                    R.string.privacy_hide_locked_chats,
                                                    R.string.privacy_hide_locked_description,
                                                    Modifier.weight(1f),
                                                )
                                                Switch(
                                                    checked = settings.hideLockedChats,
                                                    onCheckedChange = null,
                                                    enabled = enabled,
                                                    colors = SwitchDefaults.colors(
                                                        checkedThumbColor = if (dark) ChatsCharcoal else Color.White,
                                                        checkedTrackColor = accent,
                                                        uncheckedTrackColor = input,
                                                        uncheckedThumbColor = scheme.onSurfaceVariant,
                                                        uncheckedBorderColor = scheme.outlineVariant,
                                                    ),
                                                )
                                            }
                                            Row(
                                                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                                    .clickable(enabled = enabled, role = Role.Button, onClick = onSecretCode)
                                                    .padding(vertical = 8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                PrivacySettingText(
                                                    R.string.privacy_secret_code_label,
                                                    R.string.privacy_secret_code_description,
                                                    Modifier.weight(1f),
                                                )
                                                Text(
                                                    stringResource(if (settings.secretCodeConfigured) R.string.privacy_setting_on else R.string.privacy_setting_off),
                                                    color = accent,
                                                    style = MaterialTheme.typography.labelLarge,
                                                )
                                            }
                                        }
                                    }
                                }
                                ChatLockPage.HideIntro -> {
                                    HideLockedChatsIllustration(input, accent)
                                    Text(
                                        stringResource(R.string.privacy_hide_intro_heading),
                                        modifier = Modifier.semantics { heading() },
                                        style = MaterialTheme.typography.headlineSmall,
                                    )
                                    Text(
                                        stringResource(R.string.privacy_hide_intro_description),
                                        color = scheme.onSurfaceVariant,
                                    )
                                }
                                ChatLockPage.Create, ChatLockPage.Confirm -> {
                                    Text(stringResource(R.string.privacy_create_code_description), color = scheme.onSurfaceVariant)
                                    val value = if (confirming) confirmation else draft
                                    val issue = if (confirming) confirmationError else draftError
                                    val feedback = when {
                                        value.isEmpty() -> null
                                        confirming && matches -> R.string.privacy_codes_match
                                        confirming && issue != SecretCodeError.TooLong && issue != SecretCodeError.Malformed ->
                                            R.string.privacy_codes_mismatch
                                        else -> issue?.messageId()
                                    }
                                    val hasError = feedback != null && !(confirming && matches)
                                    OutlinedTextField(
                                        value = value,
                                        onValueChange = if (confirming) onConfirmationChange else onDraftChange,
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !state.busy,
                                        singleLine = true,
                                        shape = RoundedCornerShape(16.dp),
                                        label = { Text(stringResource(R.string.privacy_secret_code_label)) },
                                        visualTransformation = PasswordVisualTransformation(),
                                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                                        isError = hasError,
                                        supportingText = {
                                            val message = feedback ?: if (!confirming) R.string.privacy_code_helper else null
                                            if (message != null) {
                                                Text(
                                                    stringResource(message),
                                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                                    color = when {
                                                        hasError -> scheme.error
                                                        confirming && matches -> accent
                                                        else -> scheme.onSurfaceVariant
                                                    },
                                                )
                                            }
                                        },
                                        trailingIcon = if (feedback != null) ({
                                            CompositionLocalProvider(LocalContentColor provides if (hasError) scheme.error else accent) {
                                                if (hasError) ChatsIcon(ChatsGlyph.Close) else SecretCodeMatchIcon()
                                            }
                                        }) else null,
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedContainerColor = input,
                                            unfocusedContainerColor = input,
                                            errorContainerColor = input,
                                            focusedTextColor = foreground,
                                            unfocusedTextColor = foreground,
                                            errorTextColor = foreground,
                                            focusedLabelColor = accent,
                                            focusedBorderColor = accent,
                                            cursorColor = accent,
                                            selectionColors = TextSelectionColors(accent, accent.copy(alpha = 0.32f)),
                                        ),
                                    )
                                }
                            }
                            if (button != null) {
                                Spacer(Modifier.weight(1f))
                                Button(
                                    onClick = onContinue,
                                    enabled = canContinue,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = accent,
                                        contentColor = if (dark) ChatsCharcoal else Color.White,
                                    ),
                                ) { Text(stringResource(button)) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacySettingText(title: Int, description: Int, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HideLockedChatsIllustration(container: Color, accent: Color) {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides accent) {
            Column(
                Modifier.width(152.dp).background(container, RoundedCornerShape(24.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().background(accent.copy(alpha = 0.14f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ChatsIcon(ChatsGlyph.Search)
                    Box(Modifier.weight(1f).height(4.dp).background(accent.copy(alpha = 0.35f), RoundedCornerShape(2.dp)))
                }
                repeat(2) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChatsIcon(ChatsGlyph.Lock)
                        Box(Modifier.weight(1f).height(4.dp).background(accent.copy(alpha = 0.35f), RoundedCornerShape(2.dp)))
                    }
                }
            }
        }
    }
}

@Composable
private fun SecretCodeMatchIcon() {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        drawLine(color, Offset(size.width * 0.2f, size.height * 0.53f), Offset(size.width * 0.42f, size.height * 0.73f),
            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.42f, size.height * 0.73f), Offset(size.width * 0.8f, size.height * 0.3f),
            strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
    }
}

@Composable
private fun PrivacyPinModal(
    operation: PrivacyOperation,
    confirmReset: Boolean,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    fields: @Composable (TextFieldColors) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val darkTheme = scheme.surface.luminance() < 0.5f
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val foreground = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val input = if (darkTheme) scheme.surfaceContainerHighest else ChatsMint
    val setupPin = operation == PrivacyOperation.Setup
    val changePin = operation == PrivacyOperation.Change
    val title = when {
        setupPin -> R.string.privacy_set_pin
        operation == PrivacyOperation.Lock -> R.string.privacy_lock_chat_title
        operation == PrivacyOperation.Unlock -> R.string.privacy_unlock_title
        changePin -> R.string.privacy_change_pin
        confirmReset -> R.string.privacy_reset_code_title
        else -> R.string.privacy_verify_pin_title
    }
    val description = when {
        setupPin -> null
        operation == PrivacyOperation.Lock -> R.string.privacy_lock_chat_description
        operation == PrivacyOperation.Unlock -> R.string.privacy_unlock_description
        changePin -> R.string.privacy_change_pin_description
        operation == PrivacyOperation.Code -> R.string.privacy_save_code_pin_description
        confirmReset -> R.string.privacy_reset_code_description
        else -> R.string.privacy_verify_pin_description
    }
    val action = when {
        setupPin -> R.string.privacy_set_pin_action
        operation == PrivacyOperation.Lock -> R.string.privacy_lock_chat_title
        operation == PrivacyOperation.Unlock -> R.string.privacy_unlock_action
        changePin -> R.string.privacy_change_pin_action
        confirmReset -> R.string.privacy_continue_to_pin
        else -> R.string.privacy_verify_and_save
    }

    ConversationConfirmationModal(
        title = stringResource(title),
        glyph = ChatsGlyph.Lock,
        actionLabel = stringResource(action),
        onDismiss = onDismiss,
        onConfirm = onConfirm,
        busy = busy,
        showCancel = setupPin || operation == PrivacyOperation.Lock,
        scrollKey = confirmReset,
        securePolicy = if (operation == PrivacyOperation.Code) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
    ) {
        description?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
        if (confirmReset) {
            PrivacyNote(R.string.privacy_reset_code_note)
        } else {
            fields(
                OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = input,
                    unfocusedContainerColor = input,
                    disabledContainerColor = input,
                    focusedTextColor = foreground,
                    unfocusedTextColor = foreground,
                    focusedLabelColor = accent,
                    unfocusedLabelColor = foreground,
                    focusedBorderColor = accent,
                    unfocusedBorderColor = Color.Transparent,
                    disabledBorderColor = Color.Transparent,
                    cursorColor = accent,
                ),
            )
        }
        if (error != null) {
            Text(error, color = scheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent)
    }
}

@Composable
private fun HiddenRemovalGuidance(onDismiss: () -> Unit, onSettings: () -> Unit) {
    ConversationConfirmationModal(
        title = stringResource(R.string.privacy_remove_lock_title),
        glyph = ChatsGlyph.EyeOff,
        actionLabel = stringResource(R.string.privacy_go_to_settings),
        onDismiss = onDismiss,
        onConfirm = onSettings,
        showCancel = true,
        securePolicy = SecureFlagPolicy.SecureOn,
    ) {
        Text(
            stringResource(R.string.privacy_remove_hidden_lock_description),
            style = MaterialTheme.typography.bodyMedium,
        )
        PrivacyNote(R.string.privacy_remove_hidden_lock_note)
    }
}

@Composable
private fun PrivacyNote(message: Int) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val accent = if (dark) ChatsDarkAccent else ChatsTeal
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (dark) scheme.surfaceContainerHighest else ChatsMint,
        contentColor = if (dark) scheme.onSurface else ChatsCharcoal,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompositionLocalProvider(LocalContentColor provides accent) {
                    ChatsIcon(ChatsGlyph.ShieldCheck)
                }
                Text(
                    stringResource(R.string.privacy_reset_code_note_title),
                    color = accent,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            Text(
                stringResource(message),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun PinField(
    label: String,
    value: String,
    update: (String) -> Unit,
    enabled: Boolean,
    colors: TextFieldColors? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { update(it.filter { c -> c in '0'..'9' }.take(4)) },
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.fillMaxWidth(),
        shape = if (colors == null) OutlinedTextFieldDefaults.shape else RoundedCornerShape(16.dp),
        colors = colors ?: OutlinedTextFieldDefaults.colors(),
    )
}
