// Renders the chat emoji panel and shortcode suggestions from the bundled catalog.
package com.example.sandesh.ui.chats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.sandesh.R
import com.example.sandesh.ui.theme.ChatsCharcoal
import com.example.sandesh.ui.theme.ChatsDarkAccent
import com.example.sandesh.ui.theme.ChatsMint
import com.example.sandesh.ui.theme.ChatsTeal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberEmojiCatalog(): EmojiCatalog? {
    val context = LocalContext.current.applicationContext
    return produceState<EmojiCatalog?>(null, context) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.assets.open("emoji-catalog.tsv").bufferedReader().useLines(EmojiCatalog::read) }.getOrNull()
        }
    }.value
}

@Composable
internal fun EmojiPickerPanel(
    catalog: EmojiCatalog?,
    darkTheme: Boolean,
    onEmoji: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("smileys_people") }
    var showVariants by remember { mutableStateOf(false) }
    val categories = listOf("smileys_people" to "People", "animals_nature" to "Nature", "food_drink" to "Food",
        "travel_places" to "Travel", "activities" to "Activities", "objects" to "Objects", "symbols" to "Symbols", "flags" to "Flags")
    val entries = remember(catalog, category, query, showVariants) {
        val term = query.trim().replace(' ', '_')
        catalog?.entries.orEmpty().filter { entry ->
            (showVariants || !entry.variant) && if (term.isBlank()) entry.category == category else
                entry.name.contains(query.trim(), true) || (entry.aliases + entry.terms).any { it.contains(term, true) }
        }.distinctBy { it.emoji }
    }
    val scheme = MaterialTheme.colorScheme
    val panelColor = if (darkTheme) scheme.surface else Color.White
    val searchColor = if (darkTheme) scheme.surfaceVariant else ChatsMint
    val textColor = if (darkTheme) scheme.onSurface else ChatsCharcoal
    val accent = if (darkTheme) ChatsDarkAccent else ChatsTeal
    val glyphSize = 23.sp
    val cellWidth = maxOf(48.dp, with(LocalDensity.current) { glyphSize.toDp() } + 8.dp)
    val chipColors = FilterChipDefaults.filterChipColors(
        labelColor = textColor,
        selectedContainerColor = searchColor,
        selectedLabelColor = textColor,
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = panelColor,
        contentColor = textColor,
    ) {
        // A single scroll viewport keeps search, filters and results reachable in short windows.
        LazyVerticalGrid(
            columns = GridCells.Adaptive(cellWidth),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item(key = "search", span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextField(
                        value = query,
                        onValueChange = { query = it.take(100) },
                        singleLine = true,
                        label = { Text("Search emojis") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(24.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = searchColor,
                            unfocusedContainerColor = searchColor,
                            focusedTextColor = textColor,
                            unfocusedTextColor = textColor,
                            focusedLabelColor = textColor,
                            unfocusedLabelColor = textColor,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            cursorColor = accent,
                        ),
                        leadingIcon = {
                            Canvas(Modifier.size(20.dp)) {
                                val unit = size.width / 20f
                                drawCircle(textColor, 5f * unit, Offset(8f * unit, 8f * unit), style = Stroke(1.8f * unit))
                                drawLine(textColor, Offset(12f * unit, 12f * unit), Offset(17f * unit, 17f * unit), 1.8f * unit, StrokeCap.Round)
                            }
                        },
                    )
                    val closeLabel = stringResource(R.string.chat_emoji_close)
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp).semantics { contentDescription = closeLabel },
                    ) {
                        Canvas(Modifier.size(24.dp)) {
                            val unit = size.width / 24f
                            drawLine(textColor, Offset(7f * unit, 7f * unit), Offset(17f * unit, 17f * unit), 1.8f * unit, StrokeCap.Round)
                            drawLine(textColor, Offset(17f * unit, 7f * unit), Offset(7f * unit, 17f * unit), 1.8f * unit, StrokeCap.Round)
                        }
                    }
                }
            }
            item(key = "categories", span = { GridItemSpan(maxLineSpan) }) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(categories, key = { it.first }) { (id, label) ->
                        val selected = category == id && query.isBlank()
                        FilterChip(
                            selected = selected,
                            onClick = { category = id; query = "" },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = chipColors,
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true, selected = selected, selectedBorderColor = accent,
                            ),
                        )
                    }
                    item(key = "variants") {
                        FilterChip(
                            selected = showVariants,
                            onClick = { showVariants = !showVariants },
                            label = { Text("Skin tones / variants") },
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = chipColors,
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true, selected = showVariants, selectedBorderColor = accent,
                            ),
                        )
                    }
                }
            }
            if (catalog == null || entries.isEmpty()) {
                item(key = "catalog-status", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = if (catalog == null) "Emoji catalog unavailable or loading…" else "No matching emojis",
                        modifier = Modifier.padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            } else {
                items(entries, key = { it.emoji }) { entry ->
                    TextButton(
                        onClick = { onEmoji(entry.emoji) },
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = entry.name },
                        contentPadding = PaddingValues(0.dp),
                    ) { Text(entry.emoji, fontSize = glyphSize) }
                }
            }
        }
    }
}

@Composable
internal fun EmojiSuggestionRow(entries: List<EmojiEntry>, onSelect: (EmojiEntry) -> Unit) {
    if (entries.isEmpty()) return
    LazyRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items(entries) { entry ->
            TextButton(onClick = { onSelect(entry) }) { Text(entry.emoji, fontSize = 22.sp, modifier = Modifier.semantics { contentDescription = entry.name }) }
        }
    }
}
