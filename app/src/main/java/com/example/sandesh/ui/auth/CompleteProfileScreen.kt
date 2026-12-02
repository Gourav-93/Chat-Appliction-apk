/*
 * CompleteProfileScreen collects the display name and presents registration progress and recovery.
 */
package com.example.sandesh.ui.auth

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.sandesh.R
import kotlinx.coroutines.delay

@Composable
internal fun CompleteProfileScreen(sendOtp: SendOtpViewModel) {
    val isSubmitting = sendOtp.isCompletingProfile
    val failure = sendOtp.profileFailure
    val restartRequired = failure?.requiresFreshOtp == true
    val invalidName = failure?.invalidName == true
    val feedback = failure?.let { it.message ?: stringResource(it.messageRes) }
    val expiresAt = (sendOtp.verificationOutcome as? VerificationOutcome.ProfileRequired)?.expiresAtMillis
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle

    LaunchedEffect(lifecycle, expiresAt, isSubmitting) {
        if (expiresAt == null || isSubmitting) return@LaunchedEffect
        val waitForExpiry: suspend () -> Unit = {
            var remaining = expiresAt - System.currentTimeMillis()
            while (remaining > 0L) {
                delay(minOf(remaining, 1_000L))
                remaining = expiresAt - System.currentTimeMillis()
            }
            sendOtp.checkProfileExpiration()
        }
        if (lifecycle != null) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { waitForExpiry() }
        } else {
            waitForExpiry()
        }
    }

    Text(
        text = stringResource(R.string.login_profile_required_title),
        modifier = Modifier.fillMaxWidth().padding(bottom = 28.dp).semantics { heading() },
        color = Color.White,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )
    OutlinedTextField(
        value = sendOtp.profileName,
        onValueChange = sendOtp::updateProfileName,
        modifier = Modifier.fillMaxWidth().semantics {
            if (invalidName && feedback != null) error(feedback)
        },
        enabled = !isSubmitting,
        readOnly = restartRequired,
        isError = invalidName,
        label = { Text(stringResource(R.string.login_profile_display_name)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(
            onDone = { if (!restartRequired) sendOtp.completeProfile() }
        ),
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            disabledTextColor = Color.White,
            errorTextColor = Color.White,
            focusedContainerColor = InputBackground,
            unfocusedContainerColor = InputBackground,
            disabledContainerColor = InputBackground,
            errorContainerColor = InputBackground,
            cursorColor = FocusBlue,
            focusedBorderColor = FocusBlue,
            unfocusedBorderColor = InputBorder,
            disabledBorderColor = InputBorder,
            focusedLabelColor = SecondaryText,
            unfocusedLabelColor = SecondaryText,
            disabledLabelColor = SecondaryText,
            errorLabelColor = SecondaryText
        )
    )
    Box(modifier = Modifier.semantics(mergeDescendants = true) {
        liveRegion = LiveRegionMode.Polite
    }) {
        if (feedback != null) {
            Text(
                text = feedback,
                modifier = Modifier.padding(top = 8.dp),
                color = SecondaryText,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
    Button(
        onClick = if (restartRequired) sendOtp::changeNumber else sendOtp::completeProfile,
        enabled = !isSubmitting,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp)
            .heightIn(min = 52.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = RoyalBlue,
            contentColor = Color.White,
            disabledContainerColor = InputBackground,
            disabledContentColor = SecondaryText
        )
    ) {
        val label = when {
            restartRequired -> R.string.login_profile_start_over
            isSubmitting -> R.string.login_profile_submitting
            else -> R.string.login_profile_continue
        }
        Text(stringResource(label), fontWeight = FontWeight.SemiBold)
    }
}
