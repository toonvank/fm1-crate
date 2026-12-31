@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.toonvank.crate

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistAddCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fm1.core.CatalogEntry
import fm1.core.releaseSha
import fm1.core.patchHint
import fm1.core.patches

@Composable
private fun Label(icon: ImageVector, text: String) { Icon(icon, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text(text) }

@Composable
fun DetailScreen(vm: CrateViewModel, id: String) {
    val e = vm.entry(id)
    if (e == null) {
        Column(Modifier.systemBarsPadding()) {
            IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Empty(Icons.Rounded.Inventory2, "No longer on the hub", "This firmware was taken off the list.")
        }
        return
    }
    val lying = lying()
    // The same facts both ways: a note being typed survives turning the phone.
    val facts = remember(id) { movableContentOf { vm.entry(id)?.let { Facts(vm, it) } } }
    if (lying) Row(Modifier.fillMaxSize()) {
        Box { Cover(e, Modifier.fillMaxHeight().aspectRatio(1f, true).clip(RoundedCornerShape(topEnd = 40.dp, bottomEnd = 40.dp))); Corner(vm, id, Modifier.matchParentSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End))) { facts() }
    } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        Box { Cover(e, Modifier.fillMaxWidth().height(380.dp).clip(RoundedCornerShape(bottomStart = 40.dp, bottomEnd = 40.dp))); Corner(vm, id, Modifier.matchParentSize().statusBarsPadding()) }
        facts()
    }
}

/** On the picture: back, and favourite. */
@Composable
private fun Corner(vm: CrateViewModel, id: String, modifier: Modifier) = Row(modifier.padding(12.dp), Arrangement.SpaceBetween) {
    val fav = vm.lib.mark(id).fav
    FilledTonalIconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
    FilledTonalIconToggleButton(fav, { vm.toggleFav(id) }) { Icon(if (fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "Favourite") }
}

@Composable
private fun Facts(vm: CrateViewModel, e: CatalogEntry) {
    val c = LocalContext.current; val id = e.id; val m = vm.lib.mark(id)
    Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), Arrangement.spacedBy(14.dp)) {
        Column {
            Text(e.name, style = MaterialTheme.typography.headlineLarge)
            Text("by ${e.author} · ${kindName(e)}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        }
        if (e.installable) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val on = vm.onUnit
            Button({ vm.install(e) }, Modifier.weight(1f).height(56.dp)) { Label(Icons.Rounded.Usb, if (on?.entryId == id && on.sha256.isNotEmpty() && on.releaseSha != e.sha256) "Update" else "Install") }
            if (Emulator.available) FilledTonalButton({ vm.preview(e) }, Modifier.weight(1f).height(56.dp)) {
                val p = vm.downloads[id]
                if (p != null) { CircularWavyProgressIndicator({ p }, Modifier.size(24.dp)); Spacer(Modifier.width(8.dp)); Text("Try it") } else Label(Icons.Rounded.PlayArrow, "Try it")
            }
        } else Button({ c.web(e.makerPage) }, Modifier.fillMaxWidth().height(56.dp)) { Label(Icons.AutoMirrored.Rounded.OpenInNew, "Install from the maker's page") }
        if (e.installable) e.patchHint?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ToggleButton(m.wish, { vm.toggleWish(id) }, Modifier.weight(1f)) { Label(if (m.wish) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, "Wishlist") }
            if (e.installable) ToggleButton(m.queue != null, { vm.toggleQueue(e) }, Modifier.weight(1f)) { Label(if (m.queue != null) Icons.AutoMirrored.Rounded.PlaylistAddCheck else Icons.AutoMirrored.Rounded.PlaylistAdd, "Queue") }
        }
        if (e.chip == "old") Panel(color = MaterialTheme.colorScheme.errorContainer) {
            Text("Does not save on newer FM-1s: it only knows the flash chip of units sold before autumn 2026." + if (vm.newChip == null) " Tell Crate which one you have in Settings." else "")
        }
        Text(e.what, style = MaterialTheme.typography.bodyLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            version(e.version)?.let { Tag(it) }
            if (e.beta) Tag("beta")
            ago(e.published ?: e.date)?.let { Tag("updated $it") }
            Tag("${short(e.installs)} installs")
            if (e.installs7 > 0) Tag("↑ ${short(e.installs7)} this week")
            e.stars?.let { Tag("★ ${short(it)}") }
            e.license?.let { Tag(it) }
            if (e.builtFromSource) Tag("built from source")
            if (e.sendsScreen) Tag("live screen")
            for (k in e.patches.map { it.kind }.distinct()) Tag("+ ${k.title.lowercase()}")
            if (e.usbKeyboard) Tag("can act as a USB keyboard")
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val links = listOf("Editor" to e.editor, "Video" to e.video, "Cheat sheet" to e.cheat, "Website" to e.site, "Source" to e.repo?.let { "https://github.com/$it" }, "Release" to e.release, "Report a bug" to e.talk)
            for ((n, u) in links) if (u != null) AssistChip({ c.web(u) }, { Text(n) })
        }
        if (e.bigScreen != null) Panel {
            Text("On a big screen", style = MaterialTheme.typography.titleMedium)
            Text("The version here does not send its screen over USB. Patrick F. Kellogg made a Big Screen version of ${version(e.bigScreen)} that does. Download it there and install it with “Install a .fwsc file” on My FM-1.")
            FilledTonalButton({ c.web(e.bigScreenPage) }) { Text("Get the Big Screen version") }
        }
        Panel {
            Text("Your verdict", style = MaterialTheme.typography.titleMedium)
            Stars(m.rating) { vm.rate(id, it) }
            HubRating(vm, e)
            var note by remember(id, m.note) { mutableStateOf(m.note) }
            OutlinedTextField(
                note, { note = it.take(2000) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), placeholder = { Text("Notes, favourite patches, what to try next") },
                trailingIcon = { if (note.trim() != m.note) IconButton({ vm.note(id, note) }) { Icon(Icons.Rounded.Check, "Save note") } },
            )
            val runs = vm.lib.history.filter { it.entryId == id }
            if (runs.isEmpty()) FilterChip(m.tried, { vm.toggleTried(id) }, { Text(if (m.tried) "Tried" else "Mark as tried") }, leadingIcon = { if (m.tried) Icon(Icons.Rounded.Check, null) })
            else Text("Installed ${runs.size}×, last ${date(runs.last().at)}${version(runs.last().version)?.let { " ($it)" } ?: ""}", style = MaterialTheme.typography.bodySmall)
        }
        val more = remember(id, vm.catalog) { vm.catalog?.fm1?.filter { it.author == e.author && it.id != id } ?: emptyList() }
        if (more.isNotEmpty()) {
            Section("More by ${e.author}")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(more, { it.id }) { FirmwareCard(vm, it, Modifier.width(150.dp)) } }
        }
    }
}
