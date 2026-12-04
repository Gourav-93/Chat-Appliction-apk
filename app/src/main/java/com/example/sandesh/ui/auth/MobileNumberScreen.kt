/*
 * MobileNumberScreen presents phone sign-in and provides the shared Sandesh authentication layout.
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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.lightColorScheme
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
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
private val MobileNumberPattern = Regex("[6-9][0-9]{9}")
private val MobileNumberColors = lightColorScheme(
    primary = Color(0xFF087F75),
    onPrimary = Color.White,
    secondary = Color(0xFFDDF2EC),
    background = Color.White,
    onBackground = Color(0xFF102027)
)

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

    LightAuthLayout(contentPadding) {
        val colors = MaterialTheme.colorScheme
        MobileNumberBrand(appName)
        Text(
            text = stringResource(R.string.login_phone_number_title),
            modifier = Modifier.fillMaxWidth().padding(top = 72.dp, bottom = 8.dp),
            color = colors.onBackground,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Normal,
            textAlign = TextAlign.Start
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
            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
            }
        ) {
            if (feedback != null) {
                Text(
                    text = feedback,
                    modifier = Modifier.padding(top = 8.dp),
                    color = colors.error,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        Text(
            text = stringResource(R.string.login_subtitle),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            color = colors.onBackground.copy(alpha = 0.72f),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Normal,
            textAlign = TextAlign.Center
        )
        Button(
            onClick = ::submit,
            enabled = !isSending,
            modifier = Modifier.fillMaxWidth().padding(top = 28.dp).heightIn(min = 56.dp),
            shape = RoundedCornerShape(24.dp),
            elevation = null,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
                disabledContainerColor = colors.secondary,
                disabledContentColor = colors.onBackground
            )
        ) {
            val label = if (isSending) R.string.login_sending_otp else R.string.login_continue
            Text(stringResource(label), fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            if (!isSending) {
                Canvas(Modifier.padding(start = 10.dp).size(20.dp)) {
                    val arrow = Path().apply {
                        moveTo(size.width * 0.16f, center.y)
                        lineTo(size.width * 0.82f, center.y)
                        moveTo(size.width * 0.53f, size.height * 0.22f)
                        lineTo(size.width * 0.82f, center.y)
                        lineTo(size.width * 0.53f, size.height * 0.78f)
                    }
                    drawPath(
                        arrow,
                        colors.onPrimary,
                        style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }
        }
    }
}

@Composable
internal fun LightAuthLayout(
    contentPadding: PaddingValues,
    topPadding: Dp? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    MaterialTheme(colorScheme = MobileNumberColors) {
        val colors = MaterialTheme.colorScheme
        Box(Modifier.fillMaxSize().background(colors.background)) {
            // Draw the wave behind the gesture bar and keep the form inside the safe area.
            Canvas(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.16f)) {
                val (width, height) = size
                val wave = Path().apply {
                    moveTo(0f, height * 0.49f)
                    cubicTo(
                        width * 0.18f, height * 0.39f,
                        width * 0.30f, height * 0.74f,
                        width * 0.49f, height * 0.60f
                    )
                    cubicTo(
                        width * 0.67f, height * 0.48f,
                        width * 0.78f, -height * 0.04f,
                        width, height * 0.10f
                    )
                    lineTo(width, height)
                    lineTo(0f, height)
                    close()
                }
                drawPath(wave, colors.secondary.copy(alpha = 0.65f))
            }
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .consumeWindowInsets(contentPadding)
                    .imePadding(),
                contentAlignment = Alignment.TopCenter
            ) {
                val topSpacing = topPadding ?: ((maxHeight - 340.dp) * 0.24f).coerceIn(24.dp, 76.dp)
                Column(
                    modifier = Modifier
                        .widthIn(max = 448.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 24.dp, end = 24.dp, top = topSpacing, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun MobileNumberBrand(appName: String) {
    val primary = MaterialTheme.colorScheme.primary
    Box(Modifier.size(80.dp), contentAlignment = Alignment.BottomCenter) {
        Box(
            modifier = Modifier.size(64.dp).background(primary, RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center
        ) {
            SandeshChatBubble(Modifier.size(44.dp), filled = true)
        }
        Canvas(Modifier.matchParentSize()) {
            val rays = Path().apply {
                moveTo(size.width * 0.78f, size.height * 0.13f)
                lineTo(size.width * 0.81f, size.height * 0.05f)
                moveTo(size.width * 0.86f, size.height * 0.16f)
                lineTo(size.width * 0.92f, size.height * 0.10f)
                moveTo(size.width * 0.90f, size.height * 0.23f)
                lineTo(size.width * 0.99f, size.height * 0.20f)
            }
            drawPath(rays, primary, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
        }
    }
    Text(
        text = appName,
        modifier = Modifier.padding(top = 4.dp),
        color = primary,
        style = MaterialTheme.typography.headlineLarge.copy(fontSize = 40.sp, lineHeight = 46.sp),
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )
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
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    val borderColor = when {
        errorMessage != null -> colors.error
        focused -> colors.primary
        else -> colors.primary.copy(alpha = 0.14f)
    }
    val inputStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp)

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
        textStyle = inputStyle.copy(color = colors.onBackground),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        cursorBrush = SolidColor(colors.primary),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .background(colors.secondary, shape)
                    .border(if (focused) 2.dp else 1.dp, borderColor, shape)
                    .padding(horizontal = 22.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = prefix,
                    modifier = Modifier.clearAndSetSemantics {},
                    color = colors.onBackground,
                    style = inputStyle,
                    fontWeight = FontWeight.Bold
                )
                Box(
                    Modifier.size(width = 1.dp, height = 28.dp)
                        .background(colors.primary.copy(alpha = 0.38f))
                )
                Box(Modifier.weight(1f)) {
                    if (number.isEmpty()) {
                        Text(
                            text = label,
                            modifier = Modifier.clearAndSetSemantics {},
                            color = colors.onBackground.copy(alpha = 0.8f),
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
            SandeshChatBubble(Modifier.size(25.dp))
        }
        Text(
            text = appName,
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun SandeshChatBubble(modifier: Modifier, filled: Boolean = false) {
    val dotsColor = if (filled) MaterialTheme.colorScheme.primary else Color.White
    Canvas(modifier) {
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
                style = if (filled) {
                    Fill
                } else {
                    Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                }
            )
            for (x in 8..16 step 4) {
                drawCircle(dotsColor, radius = 1f, center = Offset(x.toFloat(), 11.5f))
            }
        }
    }
}
