@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import fm1.core.CatalogEntry
import fm1.core.shareText

@Composable
fun Title(text: String, sub: String, action: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.headlineLarge)
            Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action()
    }

@Composable
fun Line(vm: CrateViewModel, e: CatalogEntry, sub: String, modifier: Modifier = Modifier, end: @Composable RowScope.() -> Unit = {}) =
    Surface({ vm.open(Screen.Detail(e.id)) }, modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Cover(e, Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)))
            Column(Modifier.weight(1f)) {
                Text(e.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            end()
        }
    }

/** What to try next, in order, already downloaded. Hold a row's handle to move it. */
@Composable
fun QueueScreen(vm: CrateViewModel) {
    val list = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val q = vm.queue
    var drag by remember { mutableStateOf<String?>(null) }
    var dy by remember { mutableFloatStateOf(0f) }
    /** The dragged row went over another one: take its place, and stay under the finger. */
    fun over(id: String) {
        val rows = list.layoutInfo.visibleItemsInfo
        val me = rows.firstOrNull { it.key == id } ?: return
        val mid = (me.offset + dy + me.size / 2).toInt()
        val other = rows.firstOrNull { it.key != id && it.key != "title" && mid in it.offset..(it.offset + it.size) } ?: return
        // Over the big card: this one is up next now, and leaves the rows.
        if (other.key == "next") { drag = null; vm.move(id, 0); return }
        val to = vm.queue.indexOfFirst { it.id == other.key }
        if (to >= 0) { dy += me.offset - other.offset; vm.move(id, to) }
    }
    LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(16.dp, 0.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "title") { Title("Queue", if (q.isEmpty()) "Line up what to try next" else "${q.size} to try · ${q.count { it.sha256 in vm.stored }} ready offline") }
        if (q.isEmpty()) {
            item {
                val wishes = vm.lib.ids { it.wish }.count { vm.entry(it)?.installable == true }
                Empty(
                    Icons.AutoMirrored.Rounded.PlaylistPlay, "Nothing queued", "Queued firmwares are downloaded right away, so you can install them anywhere.",
                    if (wishes > 0) "Queue my wishlist ($wishes)" else "Find some",
                ) { if (wishes > 0) vm.queueWishes() else vm.tab = Tab.DISCOVER }
            }
            return@LazyColumn
        }
        item(key = "next") {
            val e = q.first()
            Panel(color = MaterialTheme.colorScheme.primaryContainer) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(e, Modifier.size(104.dp).clip(RoundedCornerShape(28.dp)))
                    Column(Modifier.weight(1f)) {
                        Text("Up next", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text(e.name, style = MaterialTheme.typography.headlineSmall, maxLines = 2, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        vm.downloads[e.id]?.let { p -> LinearWavyProgressIndicator({ p }, Modifier.fillMaxWidth()) }
                    }
                    IconButton({ vm.dequeue(e.id) }) { Icon(Icons.Rounded.Close, "Take ${e.name} out") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ vm.install(e) }, Modifier.weight(1f)) { Icon(Icons.Rounded.Usb, null); Spacer(Modifier.width(8.dp)); Text("Install") }
                    if (Emulator.available) FilledTonalButton({ vm.preview(e) }, Modifier.weight(1f)) { Icon(Icons.Rounded.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Try it") }
                }
            }
        }
        itemsIndexed(q.drop(1), key = { _, e -> e.id }) { n, e ->
            val i = n + 1
            val state = vm.downloads[e.id]?.let { "Downloading ${(it * 100).toInt()}%" } ?: if (e.sha256 in vm.stored) "Ready offline" else "Downloads when you install"
            Line(
                vm, e, state,
                (if (drag == e.id) Modifier.zIndex(1f).offset { IntOffset(0, dy.toInt()) } else Modifier.animateItem()).semantics {
                    customActions = listOf(CustomAccessibilityAction("Move up") { vm.move(e.id, i - 1); true }, CustomAccessibilityAction("Move down") { vm.move(e.id, i + 1); true })
                },
            ) {
                IconButton({ vm.dequeue(e.id) }) { Icon(Icons.Rounded.Close, "Take ${e.name} out") }
                Icon(Icons.Rounded.DragHandle, "Hold to move", Modifier.size(40.dp).padding(8.dp).pointerInput(e.id) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { drag = e.id; dy = 0f; haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                        onDragEnd = { drag = null }, onDragCancel = { drag = null },
                    ) { change, d -> change.consume(); if (drag == e.id) { dy += d.y; over(e.id) } }
                })
            }
        }
    }
}

private enum class Shelf(val label: String) { WISH("Wishlist"), FAV("Favourites"), TRIED("Tried"), HISTORY("History") }

private val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }

@Composable
fun ShelfScreen(vm: CrateViewModel) {
    var s by remember { mutableStateOf(Shelf.WISH) }
    val context = LocalContext.current
    val ids = when (s) {
        Shelf.WISH -> vm.lib.ids { it.wish }
        Shelf.FAV -> vm.lib.ids { it.fav }
        Shelf.TRIED -> vm.lib.ids { it.tried }
        Shelf.HISTORY -> emptyList()
    }
    val list = ids.mapNotNull { vm.entry(it) }.sortedWith(compareByDescending<CatalogEntry> { vm.lib.mark(it.id).rating }.thenBy { it.name.lowercase() })
    LazyVerticalGrid(
        GridCells.Adaptive(156.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = full, key = "title") {
            Title("Collection", "${vm.lib.ids { it.tried }.size} tried of ${vm.byId.size}") {
                if (vm.syncOn) IconButton(vm::syncNow) { if (vm.syncing) LoadingIndicator(Modifier.size(28.dp)) else Icon(Icons.Rounded.CloudDone, "Sync now") }
                else IconButton({ vm.open(Screen.Settings) }) { Icon(Icons.Rounded.CloudOff, "Set up sync") }
            }
        }
        item(span = full, key = "tabs") { LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(Shelf.entries) { t -> FilterChip(s == t, { s = t }, { Text(t.label) }) } } }
        if (s == Shelf.HISTORY) {
            items(vm.lib.history.asReversed(), span = { GridItemSpan(maxLineSpan) }) { r ->
                val e = vm.entry(r.entryId)
                if (e != null) Line(vm, e, listOfNotNull(date(r.at), version(r.version)).joinToString(" · "))
                else ListItem({ Text(r.name) }, supportingContent = { Text(date(r.at)) }, leadingContent = { Icon(Icons.Rounded.Piano, null) })
            }
            if (vm.lib.history.isEmpty()) item(span = full) { Empty(Icons.Rounded.History, "No installs yet", "Everything you put on your FM-1 is kept here.") }
            return@LazyVerticalGrid
        }
        if (s == Shelf.WISH && list.isNotEmpty()) item(span = full, key = "wish-actions") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(vm::queueWishes) { Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, null); Spacer(Modifier.width(8.dp)); Text("Queue all") }
                FilledTonalButton({ context.share(shareText(list)) }) { Icon(Icons.Rounded.Share, null); Spacer(Modifier.width(8.dp)); Text("Share") }
            }
        }
        items(list, key = { it.id }) { e -> val m = vm.lib.mark(e.id); FirmwareCard(vm, e, Modifier.animateItem(), if (m.rating > 0) "★".repeat(m.rating) else m.note.ifEmpty { null }) }
        if (list.isEmpty()) item(span = full) {
            when (s) {
                Shelf.WISH -> Empty(Icons.Rounded.BookmarkBorder, "Your wishlist is empty", "Hold any firmware to keep it here.", "Dig for some") { vm.open(Screen.Dig) }
                Shelf.FAV -> Empty(Icons.Rounded.FavoriteBorder, "No favourites yet", "Tap the heart on a firmware you love. You hear about its new versions.")
                else -> Empty(Icons.Rounded.CheckCircleOutline, "Nothing tried yet", "What you install or rate is kept here.")
            }
        }
    }
}
