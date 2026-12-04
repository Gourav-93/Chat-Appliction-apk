/*
 * CompleteProfileScreen renders display-name entry, registration progress, and recovery in the light auth theme.
 */
package com.example.sandesh.ui.auth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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

    val colors = MaterialTheme.colorScheme
    val displayName = stringResource(R.string.login_profile_display_name)
    val placeholderColor = colors.onBackground.copy(alpha = 0.68f)

    ProfileIcon()
    Text(
        text = stringResource(R.string.login_profile_required_title),
        modifier = Modifier.fillMaxWidth().padding(top = 28.dp).semantics { heading() },
        color = colors.onBackground,
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center
    )
    Text(
        text = stringResource(R.string.login_profile_name_label),
        modifier = Modifier.fillMaxWidth().padding(top = 36.dp, bottom = 8.dp),
        color = colors.onBackground,
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Normal,
        textAlign = TextAlign.Start,
    )
    OutlinedTextField(
        value = sendOtp.profileName,
        onValueChange = sendOtp::updateProfileName,
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).semantics {
            contentDescription = displayName
            if (invalidName && feedback != null) error(feedback)
        },
        enabled = !isSubmitting,
        readOnly = restartRequired,
        isError = invalidName,
        placeholder = { Text(displayName, modifier = Modifier.clearAndSetSemantics {}) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(
            onDone = { if (!restartRequired) sendOtp.completeProfile() }
        ),
        shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.onBackground,
            unfocusedTextColor = colors.onBackground,
            disabledTextColor = colors.onBackground,
            errorTextColor = colors.onBackground,
            focusedContainerColor = colors.secondary,
            unfocusedContainerColor = colors.secondary,
            disabledContainerColor = colors.secondary,
            errorContainerColor = colors.secondary,
            cursorColor = colors.primary,
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = Color.Transparent,
            disabledBorderColor = Color.Transparent,
            focusedPlaceholderColor = placeholderColor,
            unfocusedPlaceholderColor = placeholderColor,
            disabledPlaceholderColor = placeholderColor,
            errorPlaceholderColor = placeholderColor
        )
    )
    Box(modifier = Modifier.semantics(mergeDescendants = true) {
        liveRegion = LiveRegionMode.Polite
    }) {
        if (feedback != null) {
            Text(
                text = feedback,
                modifier = Modifier.padding(top = 8.dp),
                color = colors.error,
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
            .heightIn(min = 56.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(24.dp),
        elevation = null,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
            disabledContainerColor = colors.secondary,
            disabledContentColor = colors.onBackground
        )
    ) {
        val label = when {
            restartRequired -> R.string.login_profile_start_over
            isSubmitting -> R.string.login_profile_submitting
            else -> R.string.login_profile_continue
        }
        Text(stringResource(label), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ProfileIcon() {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .padding(top = 28.dp)
            .size(96.dp)
            .background(colors.secondary, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(58.dp)) {
            val strokeWidth = 2.dp.toPx()
            drawCircle(
                color = colors.primary,
                radius = size.minDimension * 0.18f,
                center = Offset(center.x, size.height * 0.31f),
                style = Stroke(strokeWidth)
            )
            val shoulders = Path().apply {
                moveTo(size.width * 0.16f, size.height * 0.84f)
                lineTo(size.width * 0.16f, size.height * 0.77f)
                cubicTo(
                    size.width * 0.16f, size.height * 0.49f,
                    size.width * 0.84f, size.height * 0.49f,
                    size.width * 0.84f, size.height * 0.77f
                )
                lineTo(size.width * 0.84f, size.height * 0.84f)
            }
            drawPath(shoulders, colors.primary, style = Stroke(strokeWidth, cap = StrokeCap.Round))
        }
    }
}
