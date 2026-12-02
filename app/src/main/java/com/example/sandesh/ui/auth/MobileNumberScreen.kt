/*
 * MobileNumberScreen validates Indian mobile numbers and provides the shared Sandesh authentication layout.
 */
package com.example.sandesh.ui.auth

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.sandesh.R
import java.util.Calendar

private val PageBackground = Color(0xFF080E1C)
internal val CardBackground = Color(0xFF111D31)
private val CardBorder = Color(0xFF293854)
internal val InputBackground = Color(0xFF0B1425)
internal val InputBorder = Color(0xFF34435C)
internal val RoyalBlue = Color(0xFF155DFC)
internal val FocusBlue = Color(0xFF3B82F6)
internal val SecondaryText = Color(0xFF90A1B9)
private val FieldLabel = Color(0xFFE2E8F0)
private val ErrorBorder = Color(0xFFFB2C36)
private val ErrorText = Color(0xFFFF6467)
private val MobileNumberPattern = Regex("[6-9][0-9]{9}")

@Composable
internal fun MobileNumberScreen(
    contentPadding: PaddingValues,
    sendOtp: SendOtpViewModel? = null
) {
    var mobileNumber by rememberSaveable { mutableStateOf("") }
    var errorResource by rememberSaveable { mutableStateOf<Int?>(null) }
    val errorMessage = errorResource?.let { stringResource(it) }
    val countryCode = stringResource(R.string.login_country_code)
    val appName = stringResource(R.string.app_name)
    val isSending = sendOtp?.isSending == true
    val requestFailure = sendOtp?.failure
    val feedback = errorMessage ?: requestFailure?.let { failure ->
        failure.message ?: stringResource(failure.messageRes)
    }

    fun submit() {
        if (sendOtp?.isSending == true) return
        errorResource = when {
            mobileNumber.isEmpty() -> R.string.login_mobile_required
            !MobileNumberPattern.matches(mobileNumber) -> R.string.login_mobile_invalid
            else -> null
        }
        if (errorResource == null) sendOtp?.submit("$countryCode$mobileNumber")
    }

    LoginScreenLayout(contentPadding) {
        Text(
            text = stringResource(R.string.login_welcome, appName),
            modifier = Modifier.fillMaxWidth().semantics { heading() },
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(R.string.login_subtitle),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 28.dp),
            color = SecondaryText,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center
        )
        MobileNumberField(
            number = mobileNumber,
            prefix = countryCode,
            errorMessage = errorMessage,
            enabled = !isSending,
            onNumberChange = { input ->
                if (sendOtp?.isSending != true) {
                    mobileNumber = input.filter { it in '0'..'9' }.take(10)
                    errorResource = null
                    sendOtp?.clearFailure()
                }
            },
            onDone = ::submit
        )
        Box(
            modifier = Modifier.semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            }
        ) {
            if (feedback != null) {
                Text(
                    text = feedback,
                    modifier = Modifier.padding(top = 8.dp),
                    color = ErrorText,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        Button(
            onClick = ::submit,
            enabled = !isSending,
            modifier = Modifier.fillMaxWidth().padding(top = 24.dp).heightIn(min = 52.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = RoyalBlue,
                contentColor = Color.White
            )
        ) {
            val label = if (isSending) R.string.login_sending_otp else R.string.login_send_otp
            Text(stringResource(label), fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun LoginScreenLayout(contentPadding: PaddingValues, content: @Composable () -> Unit) {
    val appName = stringResource(R.string.app_name)
    val currentYear = Calendar.getInstance().get(Calendar.YEAR)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(PageBackground)
            .drawBehind {
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(Color(0x212563EB), Color.Transparent),
                        center = Offset(size.width * 0.75f, size.height * 0.2f),
                        radius = (size.maxDimension * 0.55f).coerceAtLeast(1f)
                    )
                )
            }
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding)
            .imePadding()
    ) {
        val viewportHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = viewportHeight)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            SandeshBrand(appName)

            Surface(
                modifier = Modifier
                    .padding(vertical = 24.dp)
                    .widthIn(max = 448.dp)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = CardBackground,
                border = BorderStroke(1.dp, CardBorder)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    content()
                }
            }

            Text(
                text = stringResource(R.string.login_footer, currentYear, appName),
                color = SecondaryText,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun MobileNumberField(
    number: String,
    prefix: String,
    errorMessage: String?,
    enabled: Boolean,
    onNumberChange: (String) -> Unit,
    onDone: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val label = stringResource(R.string.login_mobile_label)
    val accessibleLabel = stringResource(R.string.login_mobile_accessible_label, label, prefix)
    val shape = RoundedCornerShape(12.dp)
    val borderColor = when {
        errorMessage != null -> ErrorBorder
        focused -> FocusBlue
        else -> InputBorder
    }
    val inputStyle = MaterialTheme.typography.bodyLarge

    Text(
        text = label,
        modifier = Modifier.padding(bottom = 8.dp).clearAndSetSemantics {},
        color = FieldLabel,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.Medium
    )
    BasicTextField(
        value = number,
        onValueChange = onNumberChange,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = accessibleLabel
                if (errorMessage != null) error(errorMessage)
            },
        textStyle = inputStyle.copy(color = Color.White),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        cursorBrush = SolidColor(FocusBlue),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .heightIn(min = 56.dp)
                    .background(InputBackground, shape)
                    .border(if (focused) 2.dp else 1.dp, borderColor, shape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = prefix,
                    modifier = Modifier.clearAndSetSemantics {},
                    color = Color.White,
                    style = inputStyle,
                    fontWeight = FontWeight.Medium
                )
                Box(Modifier.size(width = 1.dp, height = 24.dp).background(InputBorder))
                Box(Modifier.weight(1f)) {
                    if (number.isEmpty()) {
                        Text(
                            text = stringResource(R.string.login_mobile_placeholder),
                            modifier = Modifier.clearAndSetSemantics {},
                            color = SecondaryText,
                            style = inputStyle,
                            maxLines = 1
                        )
                    }
                    innerTextField()
                }
            }
        }
    )
}

@Composable
private fun SandeshBrand(appName: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(44.dp).background(RoyalBlue, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.size(25.dp)) {
                scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
                    val bubble = Path().apply {
                        moveTo(21f, 11.5f)
                        cubicTo(21f, 16.2f, 17f, 20f, 12f, 20f)
                        cubicTo(10.4f, 20f, 9.1f, 19.7f, 7.8f, 19f)
                        lineTo(3f, 21f)
                        lineTo(4.5f, 16.4f)
                        cubicTo(3.5f, 15f, 3f, 13.4f, 3f, 11.5f)
                        cubicTo(3f, 6.8f, 7f, 3f, 12f, 3f)
                        cubicTo(17f, 3f, 21f, 6.8f, 21f, 11.5f)
                        close()
                    }
                    drawPath(
                        bubble,
                        Color.White,
                        style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    for (x in 8..16 step 4) {
                        drawCircle(Color.White, radius = 1f, center = Offset(x.toFloat(), 11.5f))
                    }
                }
            }
        }
        Text(
            text = appName,
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
    }
}
