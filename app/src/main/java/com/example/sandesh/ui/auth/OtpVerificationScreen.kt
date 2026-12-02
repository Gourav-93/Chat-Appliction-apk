/*
 * OtpVerificationScreen hosts OTP verification, profile setup, and the native session confirmation dialog.
 */
package com.example.sandesh.ui.auth

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.sandesh.R
import kotlinx.coroutines.delay

@Composable
internal fun OtpVerificationScreen(
    contentPadding: PaddingValues,
    mobileNumber: String,
    sendOtp: SendOtpViewModel
) {
    val outcome = sendOtp.verificationOutcome
    val challenge = outcome as? VerificationOutcome.ConfirmationRequired
    val recoveringProfile = sendOtp.profileFailure?.requiresFreshOtp == true
    BackHandler {
        if (challenge == null) sendOtp.changeNumber()
        else sendOtp.cancelSessionReplacement(challenge)
    }

    LoginScreenLayout(contentPadding) {
        if (outcome is VerificationOutcome.ProfileRequired || recoveringProfile) {
            CompleteProfileScreen(sendOtp)
        } else {
            VerificationForm(mobileNumber, sendOtp, confirmationPending = challenge != null)
        }
        if (!recoveringProfile) {
            TextButton(
                onClick = sendOtp::changeNumber,
                enabled = challenge == null && !sendOtp.isCompletingProfile,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = SecondaryText)
            ) {
                Text(stringResource(R.string.login_change_number))
            }
        }
    }

    if (challenge != null) {
        key(challenge) {
            SessionConfirmationDialog(
                isConfirming = sendOtp.isConfirming,
                onCancel = { sendOtp.cancelSessionReplacement(challenge) },
                onContinue = { sendOtp.confirmSessionReplacement(challenge) }
            )
        }
    }
}

@Composable
private fun VerificationForm(
    mobileNumber: String,
    sendOtp: SendOtpViewModel,
    confirmationPending: Boolean
) {
    val code = sendOtp.verificationCode
    val isBusy = sendOtp.isVerifying || sendOtp.isResending || confirmationPending
    val canVerify = !isBusy && code.length == VerificationCodeLength
    val failure = sendOtp.verificationFailure
    val feedback = when {
        failure != null -> failure.message ?: stringResource(failure.messageRes)
        sendOtp.resendSucceeded -> stringResource(R.string.login_otp_resent)
        else -> null
    }

    val resendDeadline = sendOtp.resendAvailableAt
    var remainingMillis by remember(resendDeadline) {
        mutableLongStateOf((resendDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }
    LaunchedEffect(resendDeadline) {
        while (remainingMillis > 0L) {
            delay(minOf(remainingMillis, 1_000L))
            remainingMillis = (resendDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        }
    }

    VerificationHeading(
        title = stringResource(R.string.login_verify_title),
        subtitle = stringResource(R.string.login_verify_subtitle, mobileNumber)
    )
    OutlinedTextField(
        value = code,
        onValueChange = sendOtp::updateVerificationCode,
        modifier = Modifier.fillMaxWidth(),
        enabled = !isBusy,
        label = { Text(stringResource(R.string.login_verification_code)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { sendOtp.verify() }),
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White,
            unfocusedTextColor = Color.White,
            focusedContainerColor = InputBackground,
            unfocusedContainerColor = InputBackground,
            cursorColor = FocusBlue,
            focusedBorderColor = FocusBlue,
            unfocusedBorderColor = InputBorder,
            focusedLabelColor = SecondaryText,
            unfocusedLabelColor = SecondaryText,
            disabledTextColor = Color.White,
            disabledContainerColor = InputBackground,
            disabledBorderColor = InputBorder,
            disabledLabelColor = SecondaryText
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
        onClick = sendOtp::verify,
        enabled = canVerify,
        modifier = Modifier.fillMaxWidth().padding(top = 24.dp).heightIn(min = 52.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = RoyalBlue,
            contentColor = Color.White,
            disabledContainerColor = InputBackground,
            disabledContentColor = SecondaryText
        )
    ) {
        val label = if (sendOtp.isVerifying) R.string.login_verifying_otp else R.string.login_verify_otp
        Text(stringResource(label), fontWeight = FontWeight.SemiBold)
    }
    TextButton(
        onClick = sendOtp::resend,
        enabled = !isBusy && remainingMillis == 0L,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = SecondaryText,
            disabledContentColor = SecondaryText
        )
    ) {
        val label = when {
            sendOtp.isResending -> stringResource(R.string.login_resending_otp)
            remainingMillis > 0L -> stringResource(
                R.string.login_resend_countdown,
                ((remainingMillis + 999L) / 1_000L).toInt()
            )
            else -> stringResource(R.string.login_resend_otp)
        }
        Text(label)
    }
}

@Composable
private fun SessionConfirmationDialog(
    isConfirming: Boolean,
    onCancel: () -> Unit,
    onContinue: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            dismissOnBackPress = !isConfirming,
            dismissOnClickOutside = !isConfirming
        ),
        containerColor = CardBackground,
        titleContentColor = Color.White,
        textContentColor = SecondaryText,
        title = { Text(stringResource(R.string.login_confirmation_required_title)) },
        text = { Text(stringResource(R.string.login_confirmation_required_message)) },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                enabled = !isConfirming,
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = SecondaryText)
            ) {
                Text(stringResource(R.string.login_cancel_confirmation))
            }
        },
        confirmButton = {
            Button(
                onClick = onContinue,
                enabled = !isConfirming,
                modifier = Modifier.heightIn(min = 48.dp).semantics {
                    liveRegion = LiveRegionMode.Polite
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = RoyalBlue,
                    contentColor = Color.White,
                    disabledContainerColor = InputBackground,
                    disabledContentColor = SecondaryText
                )
            ) {
                val label = if (isConfirming) {
                    R.string.login_confirming_session
                } else {
                    R.string.login_continue_confirmation
                }
                Text(stringResource(label))
            }
        }
    )
}

@Composable
internal fun VerificationHeading(title: String, subtitle: String) {
    Text(
        text = title,
        modifier = Modifier.fillMaxWidth().semantics { heading() },
        color = Color.White,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )
    Text(
        text = subtitle,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 28.dp),
        color = SecondaryText,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center
    )
}
