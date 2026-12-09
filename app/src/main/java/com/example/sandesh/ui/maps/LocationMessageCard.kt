// Displays a shared location snapshot or an accessible external-map fallback.
package com.example.sandesh.ui.maps

import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.example.sandesh.R
import com.example.sandesh.model.SharedLocation
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal
import kotlinx.coroutines.delay

@Composable
internal fun LocationMessageCard(
    point: SharedLocation,
    darkTheme: Boolean,
    cardColor: Color?,
    snapshots: LocationMapSnapshots?,
    requestSnapshot: Boolean,
    authorized: () -> Boolean,
    onMessageLongClick: (() -> Unit)?,
) {
    val context = LocalContext.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    val scheme = MaterialTheme.colorScheme
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val titleColor = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val surface = cardColor ?: if (darkTheme) scheme.surfaceVariant else ChatsMint
    val sharedLocation = stringResource(R.string.chat_location_shared)
    val openMaps = stringResource(R.string.chat_location_open_in_maps)
    val noMapApp = stringResource(R.string.chat_location_no_maps_app)
    val canOpen = point.isValid() && authorized()
    val currentAuthorization by rememberUpdatedState(authorized)
    val currentlyRequested by rememberUpdatedState(requestSnapshot)
    var bitmap by remember(snapshots, point, darkTheme, canOpen) {
        mutableStateOf<Bitmap?>(if (canOpen) snapshots?.cached(point, darkTheme) else null)
    }

    LaunchedEffect(snapshots, point, darkTheme, requestSnapshot, canOpen) {
        if (snapshots == null || !requestSnapshot || !canOpen || bitmap != null) return@LaunchedEffect
        // Briefly visible rows from a fast fling should not start native rendering.
        delay(160L)
        snapshots.load(context, point, darkTheme) {
            currentlyRequested && currentAuthorization()
        }?.let { bitmap = it }
    }

    fun canLaunchExternal() = lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true &&
        currentAuthorization()

    val image = bitmap.takeIf { canOpen }
    Column(
        Modifier.widthIn(max = 248.dp).fillMaxWidth()
            .clip(RoundedCornerShape(10.dp)).background(surface)
            .combinedClickable(
                enabled = canOpen || onMessageLongClick != null,
                role = Role.Button,
                onClickLabel = openMaps.takeIf { canOpen },
                onLongClick = onMessageLongClick,
                onClick = {
                    if (canOpen && canLaunchExternal()) {
                        val uri = "geo:${point.latitude},${point.longitude}?q=${point.latitude},${point.longitude}".toUri()
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                            .onFailure { Toast.makeText(context, noMapApp, Toast.LENGTH_SHORT).show() }
                    }
                },
            ),
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Reserve the map area before loading, while letting fallback text grow with font scaling.
            Spacer(Modifier.fillMaxWidth().aspectRatio(LocationSnapshotAspectRatio))
            if (image != null) {
                Image(
                    bitmap = remember(image) { image.asImageBitmap() },
                    contentDescription = sharedLocation,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                Box(
                    Modifier.offset(y = (-11).dp).size(34.dp).background(accent, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { LocationControlIcon(LocationControl.Pin, if (darkTheme) ChatsCharcoal else Color.White) }
                LocationSnapshotCredits(
                    color = titleColor,
                    modifier = Modifier.align(Alignment.BottomStart).background(if (darkTheme) scheme.surface else Color.White),
                    authorized = ::canLaunchExternal,
                )
            } else {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    LocationControlIcon(LocationControl.Pin, accent)
                    Text(sharedLocation, style = MaterialTheme.typography.titleSmall, color = titleColor, textAlign = TextAlign.Center)
                    if (!canOpen) {
                        Text(
                            stringResource(R.string.chat_location_message_unavailable),
                            style = MaterialTheme.typography.bodySmall,
                            color = titleColor,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocationSnapshotCredits(color: Color, modifier: Modifier, authorized: () -> Boolean) {
    val uriHandler = LocalUriHandler.current
    Text(
        buildAnnotatedString {
            OpenFreeMapProvider.attributions.forEachIndexed { index, credit ->
                if (index > 0) append(" · ")
                withLink(LinkAnnotation.Url(
                    credit.url,
                    TextLinkStyles(style = SpanStyle(color = color, textDecoration = TextDecoration.Underline)),
                    linkInteractionListener = {
                        if (authorized()) runCatching { uriHandler.openUri(credit.url) }
                    },
                )) { append(credit.label) }
            }
        },
        modifier = modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelSmall,
    )
}
