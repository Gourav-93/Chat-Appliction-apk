package com.example.sandesh.ui.chats

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
internal fun EmojiPickerDialog(catalog: EmojiCatalog?, onEmoji: (String) -> Unit, onDismiss: () -> Unit) {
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
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Emoji picker") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = query, onValueChange = { query = it.take(100) }, singleLine = true,
                label = { Text("Search emojis") }, modifier = Modifier.fillMaxWidth())
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(categories) { (id, label) ->
                    FilterChip(selected = category == id && query.isBlank(), onClick = { category = id; query = "" }, label = { Text(label) })
                }
            }
            FilterChip(selected = showVariants, onClick = { showVariants = !showVariants }, label = { Text("Skin tones / variants") })
            if (catalog == null) Text("Emoji catalog unavailable or loading…")
            else if (entries.isEmpty()) Text("No matching emojis")
            else LazyVerticalGrid(columns = GridCells.Adaptive(48.dp), modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(entries) { entry ->
                    TextButton(onClick = { onEmoji(entry.emoji) }, modifier = Modifier.height(48.dp).semantics { contentDescription = entry.name },
                        contentPadding = PaddingValues(0.dp)) { Text(entry.emoji, fontSize = 23.sp) }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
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
