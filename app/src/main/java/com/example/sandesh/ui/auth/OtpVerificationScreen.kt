/*
 * OtpVerificationScreen hosts code entry, profile setup, and the authentication dialogs.
 */
package com.example.sandesh.ui.auth

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.sandesh.R
import kotlinx.coroutines.delay

private val SendOtpViewModel.showsProfileForm: Boolean
    get() = verificationOutcome is VerificationOutcome.ProfileRequired ||
        profileFailure?.requiresFreshOtp == true

@Composable
internal fun OtpVerificationScreen(
    contentPadding: PaddingValues,
    mobileNumber: String,
    sendOtp: SendOtpViewModel
) {
    val challenge = sendOtp.verificationOutcome as? VerificationOutcome.ConfirmationRequired
    val showingProfile = sendOtp.showsProfileForm
    val onBack: () -> Unit = {
        if (challenge == null) sendOtp.changeNumber()
        else sendOtp.cancelSessionReplacement(challenge)
    }
    BackHandler(onBack = onBack)

    LightAuthLayout(contentPadding, topPadding = 12.dp) {
        val colors = MaterialTheme.colorScheme
        val backLabel = stringResource(R.string.login_change_number)
        IconButton(
            onClick = onBack,
            enabled = challenge == null && (!showingProfile || !sendOtp.isCompletingProfile),
            modifier = Modifier
                .align(Alignment.Start)
                .offset(x = (-8).dp)
                .size(48.dp)
                .semantics { contentDescription = backLabel }
        ) {
            Canvas(Modifier.size(28.dp)) {
                val arrow = Path().apply {
                    moveTo(size.width * 0.50f, size.height * 0.18f)
                    lineTo(size.width * 0.16f, center.y)
                    lineTo(size.width * 0.50f, size.height * 0.82f)
                    moveTo(size.width * 0.16f, center.y)
                    lineTo(size.width * 0.88f, center.y)
                }
                drawPath(
                    arrow,
                    colors.onBackground,
                    style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }
        }
        if (showingProfile) {
            CompleteProfileScreen(sendOtp)
        } else {
            VerificationForm(mobileNumber, sendOtp, confirmationPending = challenge != null)
        }
        sendOtp.developmentOtp?.let { otp ->
            DevelopmentOtpDialog(otp = otp, onDismiss = sendOtp::dismissDevelopmentOtp)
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

    val colors = MaterialTheme.colorScheme
    val countryCode = stringResource(R.string.login_country_code)
    val nationalNumber = mobileNumber.removePrefix(countryCode)
    val displayNumber = if (nationalNumber != mobileNumber && nationalNumber.length == 10) {
        "$countryCode ${nationalNumber.take(5)} ${nationalNumber.takeLast(5)}"
    } else {
        mobileNumber
    }

    Text(
        text = stringResource(R.string.login_verify_title),
        modifier = Modifier.fillMaxWidth().padding(top = 52.dp).semantics { heading() },
        color = colors.onBackground,
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Medium
    )
    Text(
        text = stringResource(R.string.login_verify_subtitle),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        color = colors.onBackground.copy(alpha = 0.72f),
        style = MaterialTheme.typography.bodyMedium
    )
    Text(
        text = displayNumber,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        color = colors.primary,
        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
        fontWeight = FontWeight.Medium
    )
    VerificationCodeField(sendOtp, enabled = !isBusy)
    Box(modifier = Modifier.semantics(mergeDescendants = true) {
        liveRegion = LiveRegionMode.Polite
    }) {
        if (feedback != null) {
            Text(
                text = feedback,
                modifier = Modifier.padding(top = 8.dp),
                color = if (failure != null) colors.error else colors.onBackground.copy(alpha = 0.72f),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
    TextButton(
        onClick = sendOtp::resend,
        enabled = !isBusy && remainingMillis == 0L,
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = colors.primary,
            disabledContentColor = colors.primary
        )
    ) {
        val remainingSeconds = ((remainingMillis + 999L) / 1_000L).toInt()
        val label = when {
            sendOtp.isResending -> stringResource(R.string.login_resending_otp)
            remainingMillis > 0L -> stringResource(
                R.string.login_resend_countdown,
                remainingSeconds / 60,
                remainingSeconds % 60
            )
            else -> stringResource(R.string.login_resend_otp)
        }
        Canvas(Modifier.size(18.dp)) {
            val strokeWidth = 1.5.dp.toPx()
            drawCircle(
                colors.primary,
                radius = size.minDimension / 2f - strokeWidth,
                style = Stroke(strokeWidth)
            )
            val hands = Path().apply {
                moveTo(center.x, size.height * 0.24f)
                lineTo(center.x, center.y)
                lineTo(size.width * 0.70f, size.height * 0.62f)
            }
            drawPath(hands, colors.primary, style = Stroke(strokeWidth, cap = StrokeCap.Round))
        }
        Text(label, modifier = Modifier.padding(start = 8.dp), fontWeight = FontWeight.Medium)
    }
    Button(
        onClick = sendOtp::verify,
        enabled = canVerify,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 56.dp),
        shape = RoundedCornerShape(24.dp),
        elevation = null,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
            disabledContainerColor = colors.secondary,
            disabledContentColor = colors.onBackground
        )
    ) {
        val label = if (sendOtp.isVerifying) R.string.login_verifying_otp else R.string.login_verify_otp
        Text(stringResource(label), fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun VerificationCodeField(sendOtp: SendOtpViewModel, enabled: Boolean) {
    val code = sendOtp.verificationCode
    val colors = MaterialTheme.colorScheme
    val codeLabel = stringResource(R.string.login_verification_code)
    val boxShape = RoundedCornerShape(10.dp)
    val digitStyle = MaterialTheme.typography.headlineSmall
    var focused by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf(TextRange(code.length)) }
    val visibleSelection = TextRange(
        selection.start.coerceAtMost(code.length),
        selection.end.coerceAtMost(code.length)
    )
    val activeIndex = visibleSelection.end.coerceAtMost(VerificationCodeLength - 1)

    BasicTextField(
        value = TextFieldValue(code, visibleSelection),
        onValueChange = { input ->
            if (input.text != code) sendOtp.updateVerificationCode(input.text)
            val accepted = sendOtp.verificationCode
            selection = if (input.text == accepted) input.selection else TextRange(accepted.length)
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 32.dp)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = codeLabel },
        enabled = enabled,
        singleLine = true,
        textStyle = digitStyle.copy(color = Color.Transparent, textDirection = TextDirection.Ltr),
        cursorBrush = SolidColor(Color.Transparent),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { sendOtp.verify() }),
        decorationBox = { innerTextField ->
            Box(contentAlignment = Alignment.CenterStart) {
                // The editor handles IME actions and paste for the whole row. The boxes only render its state.
                Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterStart) {
                    innerTextField()
                }
                Row(
                    modifier = Modifier.fillMaxWidth().background(colors.background).clearAndSetSemantics {},
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    repeat(VerificationCodeLength) { index ->
                        val isActive = enabled && focused && index == activeIndex
                        val isSelected = enabled && focused && index in visibleSelection.min until visibleSelection.max
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 60.dp)
                                .background(if (isSelected) colors.secondary else colors.background, boxShape)
                                .border(
                                    width = if (isActive) 2.dp else 1.dp,
                                    color = if (isActive) colors.primary else colors.primary.copy(alpha = 0.22f),
                                    shape = boxShape
                                )
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = code.getOrNull(index)?.toString().orEmpty(),
                                color = colors.onBackground,
                                style = digitStyle,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    )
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
