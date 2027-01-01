@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.toonvank.crate

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fm1.core.*
import kotlinx.coroutines.launch

fun CrateViewModel.toggle(t: Trait) { filter = filter.copy(traits = if (t in filter.traits) filter.traits - t else filter.traits + t) }

private val full: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }

@Composable
fun DiscoverScreen(vm: CrateViewModel, grid: LazyGridState) {
    var tune by remember { mutableStateOf(false) }
    val all = vm.catalog?.fm1 ?: emptyList()
    val plain = vm.filter.query.isBlank() && vm.filter.active == 0
    val scope = rememberCoroutineScope()
    val c = LocalContext.current
    val trending = remember(vm.catalog) { Sort.TRENDING.apply(all).take(12) }
    val fresh = remember(vm.catalog) { Sort.NEW.apply(all).take(12) }
    val gems = remember(vm.catalog, vm.lib) { Sort.GEMS.apply(all).filter { !vm.lib.mark(it.id).tried }.take(12) }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    val pull = rememberPullToRefreshState()
    PullToRefreshBox(vm.refreshing, vm::pullCatalog, Modifier.fillMaxSize(), pull,
        indicator = { PullToRefreshDefaults.Indicator(pull, vm.refreshing, Modifier.align(Alignment.TopCenter).padding(top = top)) }) {
    LazyVerticalGrid(
        GridCells.Adaptive(156.dp), Modifier.fillMaxSize(), grid, PaddingValues(16.dp, top + 8.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = full, key = "top") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Crate", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                FilledTonalIconButton({ vm.open(Screen.Dig) }) { Icon(Icons.Rounded.Casino, "Dig: random firmwares") }
                IconButton({ vm.open(Screen.Settings) }) { Icon(Icons.Rounded.Settings, "Settings") }
            }
        }
        item(span = full, key = "search") {
            TextField(
                vm.filter.query, { vm.filter = vm.filter.copy(query = it) }, Modifier.fillMaxWidth(), singleLine = true, shape = CircleShape,
                placeholder = { Text("Search ${all.size} firmwares") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
                colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                trailingIcon = {
                    Row {
                        if (vm.filter.query.isNotEmpty()) IconButton({ vm.filter = vm.filter.copy(query = "") }) { Icon(Icons.Rounded.Close, "Clear") }
                        IconButton({ tune = true }) { BadgedBox({ if (vm.filter.active > 0) Badge { Text("${vm.filter.active}") } }) { Icon(Icons.Rounded.Tune, "Filters") } }
                    }
                },
            )
        }
        item(span = full, key = "chips") {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(vm.saved) { f -> ElevatedAssistChip({ vm.applyFilter(f) }, { Text(f.name) }, leadingIcon = { Icon(Icons.Rounded.Bolt, null, Modifier.size(18.dp)) }) }
                items(KINDS.entries.toList()) { (k, n) -> FilterChip(vm.filter.kind == k, { vm.filter = vm.filter.copy(kind = if (vm.filter.kind == k) null else k) }, { Text(n) }) }
                items(listOf(Trait.THIS_WEEK, Trait.NOT_TRIED, Trait.STABLE, Trait.NEW_CHIP, Trait.LIVE_SCREEN, Trait.SCREEN_PATCH)) { t -> FilterChip(t in vm.filter.traits, { vm.toggle(t) }, { Text(t.label) }) }
            }
        }
        if (vm.catalog == null) {
            item(span = full) {
                val error = vm.catalogError
                if (error == null) Box(Modifier.fillMaxWidth().padding(64.dp), Alignment.Center) { ContainedLoadingIndicator() }
                else Empty(Icons.Rounded.CloudOff, "No list yet", error, "Try again", vm::loadCatalog)
            }
            return@LazyVerticalGrid
        }
        if (plain) {
            shelf(vm, "Updates for you", "Newer than what you installed", vm.updates.map { it.entry }) { "${vm.lib.lastInstall(it.id)?.version ?: "?"} → ${it.version}" }
            shelf(vm, "Trending", "Growing fastest this week", trending, { vm.sortBy(Sort.TRENDING); scope.launch { grid.animateScrollToItem(if (vm.updates.isEmpty()) 6 else 7) } }) { "↑ ${it.installs7} this week" }
            shelf(vm, "New on the hub", null, fresh) { "Added ${ago(it.added)}" }
            shelf(vm, "Hidden gems", "Few installs, well liked", gems) { "★ ${it.stars ?: 0} · ${short(it.installs)} installs" }
        }
        item(span = full, key = "sort") {
            Column {
                Section(if (plain) "All firmwares" else "${vm.shown.size} found", vm.sort.hint, if (vm.filter.active > 0) "Clear" else null) { vm.filter = Filter(vm.filter.query) }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(Sort.entries) { s -> FilterChip(vm.sort == s, { vm.sortBy(s) }, { Text(s.label) }) } }
            }
        }
        items(vm.shown, key = { it.id }) { e ->
            FirmwareCard(vm, e, Modifier.animateItem(), when (vm.sort) {
                Sort.TRENDING, Sort.WEEK -> "↑ ${short(e.installs7)} this week"
                Sort.INSTALLS -> "${short(e.installs)} installs"
                Sort.STARS, Sort.GEMS -> "★ ${e.stars ?: 0} · ${short(e.installs)} installs"
                Sort.ACTIVE -> "${e.commits7} commits this week"
                Sort.NEW -> "Added ${ago(e.added)}"
                else -> null
            })
        }
        if (vm.shown.isEmpty()) item(span = full) { Empty(Icons.Rounded.SearchOff, "Nothing matches", "Try fewer filters or another word.", "Clear filters") { vm.filter = Filter() } }
        item(span = full, key = "credit") {
            TextButton({ c.web(HUB_URL) }) { Text("Firmware list: The Firmware Hub – thefirmwarehub.com (CC BY 4.0)", style = MaterialTheme.typography.labelSmall) }
        }
    }
    }
    if (tune) FilterSheet(vm) { tune = false }
}

private fun LazyGridScope.shelf(vm: CrateViewModel, title: String, sub: String?, list: List<CatalogEntry>, more: (() -> Unit)? = null, line: (CatalogEntry) -> String) {
    if (list.isEmpty()) return
    item(span = full, key = "shelf-$title") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Section(title, sub, if (more != null) "See all" else null) { more?.invoke() }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(list, key = { it.id }) { FirmwareCard(vm, it, Modifier.width(156.dp), line(it)) } }
        }
    }
}

@Composable
private fun FilterSheet(vm: CrateViewModel, close: () -> Unit) {
    var name by remember { mutableStateOf("") }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), Arrangement.spacedBy(12.dp)) {
            Text("Filters", style = MaterialTheme.typography.headlineSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (t in Trait.entries) FilterChip(t in vm.filter.traits, { vm.toggle(t) }, { Text(t.label) }) }
            Text("Order", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (s in Sort.entries) FilterChip(vm.sort == s, { vm.sortBy(s) }, { Text(s.label) }) }
            Text("Save as your own filter", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it.take(24) }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Late night ambient") }, shape = CircleShape)
                FilledIconButton({ vm.saveFilter(name.trim()); name = "" }, enabled = name.isNotBlank()) { Icon(Icons.Rounded.Check, "Save filter") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in vm.saved) InputChip(false, { vm.applyFilter(f) }, { Text(f.name) }, trailingIcon = { Icon(Icons.Rounded.Close, "Delete ${f.name}", Modifier.size(18.dp).clickable { vm.deleteFilter(f) }) })
            }
            Button(close, Modifier.fillMaxWidth()) { Text("Show ${vm.shown.size} firmwares") }
        }
    }
}

/** Flip through firmwares you have not judged yet, like records in a crate. */
@Composable
fun DigScreen(vm: CrateViewModel) {
    val pile = remember(vm.catalog) {
        (vm.catalog?.fm1 ?: emptyList()).filter { e -> val m = vm.lib.mark(e.id); !m.any && !m.skipped && !(vm.newChip == true && e.chip == "old") }.shuffled()
    }
    val pager = rememberPagerState { pile.size }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Column {
                Text("Dig", style = MaterialTheme.typography.headlineSmall)
                Text("${pile.size} you have not judged yet", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (pile.isEmpty()) {
            Empty(Icons.Rounded.DoneAll, "You have been through them all", "Bring back the ones you passed on.", "Start again") { vm.unskipAll(); vm.back() }
            return@Column
        }
        val lying = lying()
        val cards = @Composable { size: Modifier ->
            HorizontalPager(pager, size, contentPadding = PaddingValues(horizontal = 28.dp), pageSpacing = 12.dp) { p ->
                val e = pile[p]
                val words = @Composable {
                    Text(e.name, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${e.author} · ${kindName(e)}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    Text(e.what, style = MaterialTheme.typography.bodyMedium, maxLines = if (lying) 7 else 5, overflow = TextOverflow.Ellipsis)
                }
                Surface({ vm.open(Screen.Detail(e.id)) }, Modifier.fillMaxSize().padding(vertical = 8.dp), shape = RoundedCornerShape(36.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    if (lying) Row(verticalAlignment = Alignment.CenterVertically) {
                        Cover(e, Modifier.fillMaxHeight().aspectRatio(1f, true).clip(RoundedCornerShape(36.dp)))
                        Column(Modifier.padding(20.dp), Arrangement.spacedBy(6.dp)) { words() }
                    } else Column {
                        Cover(e, Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(36.dp)))
                        Column(Modifier.padding(20.dp), Arrangement.spacedBy(6.dp)) { words() }
                    }
                }
            }
        }
        val e = pile[pager.currentPage.coerceIn(pile.indices)]
        fun next() { scope.launch { if (pager.currentPage < pile.lastIndex) pager.animateScrollToPage(pager.currentPage + 1) } }
        val choices = @Composable {
            FilledTonalIconButton({ vm.skip(e.id); next() }, Modifier.size(if (lying) 52.dp else 64.dp)) { Icon(Icons.Rounded.Close, "Pass") }
            if (e.installable && Emulator.available) FilledTonalIconButton({ vm.preview(e) }, Modifier.size(if (lying) 52.dp else 64.dp)) {
                val p = vm.downloads[e.id]
                if (p != null) CircularWavyProgressIndicator({ p }, Modifier.size(28.dp)) else Icon(Icons.Rounded.PlayArrow, "Try it")
            }
            if (e.installable) FilledTonalIconButton({ if (vm.lib.mark(e.id).queue == null) vm.toggleQueue(e); next() }, Modifier.size(if (lying) 52.dp else 64.dp)) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Queue") }
            FilledIconButton({ if (!vm.lib.mark(e.id).wish) vm.toggleWish(e.id); next() }, Modifier.size(if (lying) 60.dp else 80.dp)) { Icon(Icons.Rounded.Bookmark, "Wishlist", Modifier.size(32.dp)) }
        }
        if (lying) Row(Modifier.weight(1f)) {
            cards(Modifier.weight(1f))
            Column(Modifier.fillMaxHeight().padding(end = 16.dp), Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { choices() }
        } else {
            cards(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { choices() }
        }
    }
}
