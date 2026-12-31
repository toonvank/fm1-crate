package crate

import androidx.compose.runtime.*
import fm1.core.*
import kotlinx.browser.window
import kotlinx.coroutines.await
import org.jetbrains.compose.web.attributes.*
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text

@Composable
fun Discover() {
    val c = Crate
    var tune by remember { mutableStateOf(false) }
    val all = c.catalog?.fm1 ?: emptyList()
    val plain = c.filter.query.isBlank() && c.filter.active == 0
    Div({ classes("searchbar") }) {
        Label(null, { classes("search") }) {
            Icon("search")
            Input(InputType.Search) { id("search"); value(c.filter.query); placeholder("Search ${if (all.isEmpty()) "" else "${all.size} "}firmwares"); attr("aria-label", "Search"); attr("autocomplete", "off"); onInput { c.find(c.filter.copy(query = it.value)) } }
            Span({ classes("kbd") }) { Text("/") }
        }
        Btn(if (c.filter.active > 0) "Filters (${c.filter.active})" else "Filters", "tune") { tune = true }
        Btn("Dig", "dig") { c.open(Route("dig")) }
    }
    Div({ classes("chips") }) {
        for (f in c.saved) Chip("⚡ ${f.name}", false) { c.applyFilter(f) }
        for ((k, n) in KINDS) Chip(n, c.filter.kind == k) { c.find(c.filter.copy(kind = if (c.filter.kind == k) null else k)) }
        for (t in listOf(Trait.THIS_WEEK, Trait.NOT_TRIED, Trait.STABLE, Trait.NEW_CHIP, Trait.LIVE_SCREEN, Trait.SCREEN_PATCH)) Chip(t.label, t in c.filter.traits) { c.toggle(t) }
    }
    if (c.catalog == null) { if (c.catalogError) Empty("warn", "No list yet", "The firmware list could not be loaded. Check your connection.", "Try again") { c.loadCatalog() } else Div({ classes("center") }) { Spinner() }; return }
    if (plain) {
        val trending = remember(c.catalog) { Sort.TRENDING.apply(all).take(14) }
        val fresh = remember(c.catalog) { Sort.NEW.apply(all).take(14) }
        val gems = remember(c.catalog, c.lib) { Sort.GEMS.apply(all).filter { !c.lib.mark(it.id).tried }.take(14) }
        Shelf("Updates for you", "Newer than what you installed", c.updates.map { it.entry }) { "${c.lib.lastInstall(it.id)?.version ?: "?"} → ${it.version}" }
        Shelf("Trending", "Growing fastest this week", trending) { "↑ ${it.installs7} this week" }
        Shelf("New on the hub", null, fresh) { "Added ${ago(it.added)}" }
        Shelf("Hidden gems", "Few installs, well liked", gems) { "★ ${it.stars ?: 0} · ${short(it.installs)} installs" }
    }
    Section(if (plain) "All firmwares" else "${c.shown.size} found", c.sort.hint) {
        Div({ classes("row") }) {
            if (!plain) Btn("Clear", "close") { c.find(Filter()) }
            Select({ classes("select"); attr("aria-label", "Order"); onChange { c.sortBy(Sort.parse(it.value)) } }) { for (s in Sort.entries) Option(s.name, { if (s == c.sort) selected() }) { Text(s.label) } }
        }
    }
    if (c.shown.isEmpty()) Empty("search", "Nothing matches", "Try fewer filters or another word.", "Clear filters") { c.find(Filter()) }
    Div({ classes("grid") }) {
        for (e in c.shown.take(c.limit)) Card(e, when (c.sort) {
            Sort.TRENDING, Sort.WEEK -> "↑ ${short(e.installs7)} this week"
            Sort.INSTALLS -> "${short(e.installs)} installs"
            Sort.STARS, Sort.GEMS -> "★ ${e.stars ?: 0} · ${short(e.installs)} installs"
            Sort.ACTIVE -> "${e.commits7} commits this week"
            Sort.NEW -> "Added ${ago(e.added)}"
            else -> null
        })
    }
    // More cards as the end comes near, so the page opens at once.
    if (c.limit < c.shown.size) key(c.limit, c.shown.size) { Div({ classes("center"); ref { el ->
        val look = { entries: dynamic -> if (entries[0].isIntersecting as Boolean) c.limit += Crate.PAGE }
        val o = js("new IntersectionObserver(look, {rootMargin: '900px'})"); o.observe(el); onDispose { o.disconnect() }
    } }) { Spinner() } }
    if (tune) Filters { tune = false }
}

@Composable
private fun Shelf(title: String, sub: String?, list: List<CatalogEntry>, line: (CatalogEntry) -> String) {
    if (list.isEmpty()) return
    Section(title, sub); Div({ classes("shelf") }) { for (e in list) Card(e, line(e)) }
}

@Composable
private fun Filters(close: () -> Unit) = Dialog(close) {
    val c = Crate
    var name by remember { mutableStateOf("") }
    Head("Filters") { IconBtn("Close", "close") { close() } }
    Div({ classes("chips", "wrap") }) { for (t in Trait.entries) Chip(t.label, t in c.filter.traits) { c.toggle(t) } }
    H3 { Text("Order") }
    Div({ classes("chips", "wrap") }) { for (s in Sort.entries) Chip(s.label, c.sort == s) { c.sortBy(s) } }
    H3 { Text("Save as your own filter") }
    Form(attrs = { classes("row"); onSubmit { it.preventDefault(); if (name.isNotBlank()) { c.saveFilter(name.trim()); name = "" } } }) {
        Input(InputType.Text) { classes("field"); value(name); placeholder("Late night ambient"); maxLength(24); onInput { name = it.value } }
        Btn("Save", "check", off = name.isBlank()) { c.saveFilter(name.trim()); name = "" }
    }
    if (c.saved.isNotEmpty()) Div({ classes("chips", "wrap") }) { for (f in c.saved) Span({ classes("pair") }) { Chip(f.name, false) { c.applyFilter(f) }; IconBtn("Delete ${f.name}", "close") { c.deleteFilter(f) } } }
    Btn("Show ${c.shown.size} firmwares", kind = "main wide") { close() }
}

/** One firmware at a time that you have not judged yet, like records in a crate. */
@Composable
fun Dig() {
    val c = Crate
    val pile = remember(c.catalog) { (c.catalog?.fm1 ?: emptyList()).filter { e -> val m = c.lib.mark(e.id); !m.any && !m.skipped && !(c.newChip == true && e.chip == "old") }.shuffled() }
    var at by remember(pile) { mutableStateOf(digAt?.let { id -> pile.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: 0) }
    val e = pile.getOrNull(at)
    Head("Dig", "${(pile.size - at).coerceAtLeast(0)} you have not judged yet") { Btn("Back", "back") { c.open(Route("discover")) } }
    if (c.catalog == null) return
    if (e == null) { Empty("check", "You have been through them all", "Bring back the ones you passed on.", "Start again") { c.unskipAll(); c.open(Route("discover")) }; return }
    digAt = e.id
    fun next(f: () -> Unit) { f(); at++; digAt = pile.getOrNull(at)?.id }
    fun act(k: String) = when (k) {
        "ArrowLeft" -> next { c.skip(e.id) }
        "ArrowRight" -> next { if (!c.lib.mark(e.id).wish) c.toggleWish(e.id) }
        "ArrowDown" -> if (e.installable) next { if (c.lib.mark(e.id).queue == null) c.toggleQueue(e) } else {}
        else -> {}
    }
    Keys(e.id) { k, down -> if (down && k.startsWith("Arrow") && k != "ArrowUp") { act(k); true } else false }
    key(e.id) { A(page(e), { classes("dig") }) { Cover(e, kind = "big"); Div { H2 { Text(e.name) }; Span({ classes("by") }) { Text("${e.author} · ${kindName(e)}") }; P { Text(e.what) } } } }
    Div({ classes("digbar") }) {
        Btn("Pass", "close") { act("ArrowLeft") }
        if (e.installable) Btn("Try it", "play") { c.open(Route("try", e.id)) }
        if (e.installable) Btn("Queue", "queue") { act("ArrowDown") }
        Btn("Wishlist", "mark", "main") { act("ArrowRight") }
    }
    P({ classes("hint", "mid") }) { Text("Arrow keys work too: left to pass, right for the wishlist, down for the queue") }
}
private var digAt: String? = null

/** Keyboard input for the page on show, unless someone is typing or a dialog is open. [on] tells whether it used the key. */
@Composable
fun Keys(of: Any?, on: (String, Boolean) -> Boolean) {
    val f = rememberUpdatedState(on)
    DisposableEffect(of) {
        fun handler(down: Boolean): (org.w3c.dom.events.Event) -> Unit = h@{ ev ->
            val k = ev.asDynamic(); val t = ev.target.asDynamic()
            if (down && (k.ctrlKey == true || k.metaKey == true || k.altKey == true || k.repeat == true || (t?.closest != null && t.closest("input:not([type=range]),textarea,select,dialog") != null))) return@h
            if (f.value(k.key as String, down)) ev.preventDefault()
        }
        val d = handler(true); val u = handler(false)
        window.addEventListener("keydown", d); window.addEventListener("keyup", u)
        onDispose { window.removeEventListener("keydown", d); window.removeEventListener("keyup", u) }
    }
}

@Composable
fun Detail(id: String) {
    val c = Crate
    val e = c.entry(id)
    if (e == null) { if (c.catalog == null) Div({ classes("center") }) { Spinner() } else Empty("info", "Not on the hub", "This firmware is not on the list, or was taken off it.", "Discover others") { c.open(Route("discover")) }; return }
    val m = c.lib.mark(id)
    Div({ classes("backrow") }) { Btn("Back", "back") { c.back() } }
    Div({ classes("detail") }) {
        Div({ classes("side") }) {
            Cover(e, kind = "big")
            Div({ classes("chips", "wrap") }) {
                for ((n, u) in listOf("Editor" to e.editor, "Video" to e.video, "Cheat sheet" to e.cheat, "Website" to e.site, "Source" to e.repo?.let { "https://github.com/$it" }, "Release" to e.release, "Report a bug" to e.talk)) Link(u, n, "chip")
            }
        }
        Div({ classes("body") }) {
            Div({ classes("title") }) { Div { H1 { Text(e.name) }; Span({ classes("by") }) { Text("by ${e.author} · ${kindName(e)}") } }; IconBtn("Favourite", "heart", m.fav, "large") { c.toggleFav(id) } }
            Div({ classes("row", "actions") }) {
                val on = c.onUnit
                if (e.installable) {
                    Btn(if (on?.entryId == id && on.sha256.isNotEmpty() && on.releaseSha != e.sha256) "Update" else "Install", "usb", "main large") { c.install(e) }
                    Btn("Try it", "play", "large") { c.open(Route("try", id)) }
                } else Link(e.makerPage, "Install from the maker's page", "btn main large")
            }
            if (e.installable) e.patchHint?.let { P({ classes("hint") }) { Text(it) } }
            Div({ classes("row", "actions") }) {
                Btn("Wishlist", "mark", if (m.wish) "on" else "", fill = m.wish) { c.toggleWish(id) }
                if (e.installable) Btn(if (m.queue != null) "Queued" else "Queue", "queue", if (m.queue != null) "on" else "") { c.toggleQueue(e) }
                Btn("Copy link", "link") { c.act { window.navigator.clipboard.writeText("$HUB_URL/#fw-$id").await(); c.say("Link copied") } }
            }
            if (e.chip == "old") Panel("bad") { P { Text("Does not save on newer FM-1s: it only knows the flash chip of units sold before autumn 2026." + if (c.newChip == null) " Tell Crate which one you have in Settings." else "") } }
            P({ classes("what") }) { Text(e.what) }
            Div({ classes("tagrow") }) {
                version(e.version)?.let { Tag(it) }; if (e.beta) Tag("beta"); ago(e.published ?: e.date)?.let { Tag("updated $it") }; Tag("${short(e.installs)} installs"); if (e.installs7 > 0) Tag("↑ ${short(e.installs7)} this week")
                e.stars?.let { Tag("★ ${short(it)}") }; e.license?.let { Tag(it) }; if (e.builtFromSource) Tag("built from source"); if (e.sendsScreen) Tag("live screen"); if (e.usbKeyboard) Tag("can act as a USB keyboard")
                for (k in e.patches.map { it.kind }.distinct()) Tag("+ ${k.title.lowercase()}")
            }
            if (e.bigScreen != null) Panel {
                H3 { Text("On your monitor") }
                P { Text("The version here does not send its screen to a computer. Patrick F. Kellogg made a Big Screen version of ${version(e.bigScreen)} that does. Download it there and install it with “Install a .fwsc file” on My FM-1.") }
                Link(e.bigScreenPage, "Get the Big Screen version", "btn")
            }
            Panel {
                H3 { Text("Your verdict") }
                Stars(m.rating) { c.rate(id, it) }
                HubRating(e)
                key(id) {
                    var note by remember { mutableStateOf(m.note) }
                    TextArea(note) { classes("field"); attr("rows", "3"); maxLength(2000); placeholder("Notes, favourite patches, what to try next"); onInput { note = it.value }; onBlur { c.note(id, note) } }
                }
                val runs = c.lib.history.filter { it.entryId == id }
                if (runs.isEmpty()) Chip(if (m.tried) "✓ Tried" else "Mark as tried", m.tried) { c.toggleTried(id) }
                else P({ classes("hint") }) { Text("Installed ${runs.size}×, last ${date(runs.last().at)}${version(runs.last().version)?.let { " ($it)" } ?: ""}") }
            }
        }
    }
    val more = remember(id, c.catalog) { c.catalog?.fm1?.filter { it.author == e.author && it.id != id } ?: emptyList() }
    if (more.isNotEmpty()) { Section("More by ${e.author}"); Div({ classes("shelf") }) { for (x in more) Card(x) } }
}

@Composable
fun Queue() {
    val c = Crate; val q = c.queue
    var drag by remember { mutableStateOf<String?>(null) }
    Head("Queue", if (q.isEmpty()) "Line up what to try next" else "${q.size} to try · ${q.count { it.sha256 in c.stored }} ready offline")
    if (q.isEmpty()) {
        val wishes = c.lib.ids { it.wish }.count { c.entry(it)?.installable == true }
        Empty("queue", "Nothing queued", "Queued firmwares are downloaded right away, so you can install them anywhere.", if (wishes > 0) "Queue my wishlist ($wishes)" else "Find some") { if (wishes > 0) c.queueWishes() else c.open(Route("discover")) }
        return
    }
    val e = q.first()
    Div({ classes("next") }) {
        A(page(e)) { Cover(e, kind = "mid") }
        Div { Span({ classes("by") }) { Text("Up next") }; H2 { Text(e.name) }; P { Text(e.what) }
            Div({ classes("row") }) { Btn("Install", "usb", "main") { c.install(e) }; Btn("Try it", "play") { c.open(Route("try", e.id)) }; IconBtn("Take ${e.name} out", "close") { c.dequeue(e.id) } } }
    }
    Div({ classes("lines") }) {
        q.forEachIndexed { i, x -> if (i > 0) key(x.id) {
            Div({
                classes("drag"); if (drag == x.id) classes("held"); draggable(Draggable.True)
                onDragStart { drag = x.id; it.dataTransfer?.setData("text/plain", x.name) }; onDragEnd { drag = null }
                onDragOver { it.preventDefault() }; onDragEnter { drag?.let { d -> if (d != x.id) c.move(d, i) } }; onDrop { it.preventDefault() }
            }) {
                Row(x, if (x.id in c.loading) "Downloading…" else if (x.sha256 in c.stored) "Ready offline" else "Downloads when you install") {
                    IconBtn("Move ${x.name} up", "up") { c.move(x.id, i - 1) }; IconBtn("Move ${x.name} down", "down", off = i == q.lastIndex) { c.move(x.id, i + 1) }; IconBtn("Take ${x.name} out", "close") { c.dequeue(x.id) }
                }
            }
        } }
    }
}

private enum class Shelves(val label: String) { WISH("Wishlist"), FAV("Favourites"), TRIED("Tried"), HISTORY("History") }
private var lastShelf = Shelves.WISH

@Composable
fun Collection() {
    val c = Crate
    var s by remember { mutableStateOf(lastShelf) }
    var paste by remember { mutableStateOf(false) }
    val list = when (s) { Shelves.WISH -> c.lib.ids { it.wish }; Shelves.FAV -> c.lib.ids { it.fav }; Shelves.TRIED -> c.lib.ids { it.tried }; else -> emptyList() }
        .mapNotNull { c.entry(it) }.sortedWith(compareByDescending<CatalogEntry> { c.lib.mark(it.id).rating }.thenBy { it.name.lowercase() })
    Head("Collection", "${c.lib.ids { it.tried }.size} tried of ${c.byId.size}") { if (c.syncPath != null) Btn(c.syncState ?: "Syncing…", "restart") { c.syncNow() } else Btn("Move it between devices", "share") { c.open(Route("settings")) } }
    Div({ classes("chips") }) { for (x in Shelves.entries) Chip(x.label, s == x) { s = x; lastShelf = x } }
    if (s == Shelves.HISTORY) {
        if (c.lib.history.isEmpty()) Empty("unit", "No installs yet", "Everything you put on your FM-1 is kept here.")
        Div({ classes("lines") }) { for (r in c.lib.history.asReversed()) {
            val e = c.entry(r.entryId)
            if (e != null) Row(e, listOfNotNull(date(r.at), version(r.version)).joinToString(" · ")) else Div({ classes("line") }) { Div({ classes("plain") }) { Cover(null, r.name, "small"); Div { B { Text(r.name) }; Span { Text(date(r.at)) } } } }
        } }
        return
    }
    if (s == Shelves.WISH) Div({ classes("row", "bar-row") }) {
        if (list.isNotEmpty()) { Btn("Queue all", "queue") { c.queueWishes() }; Btn("Copy to share", "share") { c.act { window.navigator.clipboard.writeText(shareText(list)).await(); c.say("Your wishlist is copied, as text with links") } } }
        Btn("Add a shared list", "add") { paste = true }
    }
    if (list.isEmpty()) when (s) {
        Shelves.WISH -> Empty("mark", "Your wishlist is empty", "Press the bookmark on any firmware to keep it here.", "Dig for some") { c.open(Route("dig")) }
        Shelves.FAV -> Empty("heart", "No favourites yet", "Press the heart on a firmware you love.")
        else -> Empty("check", "Nothing tried yet", "What you install or rate is kept here.")
    }
    Div({ classes("grid") }) { for (e in list) { val m = c.lib.mark(e.id); Card(e, if (m.rating > 0) "★".repeat(m.rating) else m.note.ifEmpty { null }) } }
    if (paste) Dialog({ paste = false }) {
        var t by remember { mutableStateOf("") }
        Head("Add a shared list") { IconBtn("Close", "close") { paste = false } }
        P { Text("Paste a wishlist someone shared, or any text with links to the hub or to makers' repositories.") }
        TextArea(t) { classes("field"); attr("rows", "8"); onInput { t = it.value } }
        Btn("Add to my wishlist", kind = "main wide", off = t.isBlank()) { c.receive(t); paste = false }
    }
}

@Composable
fun MyUnit() {
    val c = Crate
    val p = c.probe; val r = c.onUnit; val e = c.entry(r?.entryId); val left = remember(p, c.flow) { c.installer.interrupted() }
    Head("My FM-1", when {
        !c.midi.supported -> "This browser cannot reach it"
        c.probing -> "Looking…"
        p is Probe.Running -> "Connected"
        p is Probe.InUpdateMode -> "Waiting for firmware"
        p is Probe.Multiple -> "Several MIDI ports found"
        p is Probe.Silent -> "Connected, but not answering yet"
        p is Probe.Locked -> "In use by another app"
        !c.midiOn -> "Not looked for yet"
        else -> "Not connected"
    }) { if (c.midi.supported) Btn(if (c.midiOn) "Check again" else "Connect", "usb", if (c.midiOn) "" else "main", off = c.probing) { c.check() } }
    if (!c.midi.supported) Panel("warn") { H3 { Text("Installing needs Web MIDI") }; P { Text("Open this page in Chrome, Edge or Firefox on a computer, or use the desktop or Android app. Everything else works here.") }; Link("https://github.com/toonvank/fm1-crate/releases/latest", "Get the app", "btn") }
    else if (!c.midiOn) Panel { P { Text("Connect the FM-1 with a USB data cable, switch it on and press Connect. Your browser then asks whether this page may use MIDI devices: that is how firmware gets on the FM-1.") } }
    if (left != null && p !is Probe.Running) Panel("bad") { H3 { Text("${left.title} was not finished") }; P { Text("Leave the FM-1 switched on and connected, then finish the install.") }; Btn("Finish the install", kind = "main") { c.resumeInstall() } }
    if (c.flow == null) {
        val usb = remember { UsbRecorderState() }
        if (p is Probe.Running && !c.probing) UsbScreen(p.identity) { usb.recording != null || usb.busy }
        if (c.midiOn) MidiPanel(c.midiHub)
        UsbRecorder(usb)
    }
    Takes()
    if (r != null) Div({ classes("next") }) {
        if (e != null) A(page(e)) { Cover(e, kind = "mid") } else Cover(null, r.name, "mid")
        Div {
            Span({ classes("by") }) { Text(if (p is Probe.Running) "On it now" else "Last known") }; H2 { Text(r.name) }
            P({ classes("hint") }) { Text(listOfNotNull(version(r.version), "since ${date(r.at)}", r.product).joinToString(" · ")) }
            if (e != null) { Stars(c.lib.mark(e.id).rating) { c.rate(e.id, it) }; Div({ classes("row") }) { Btn("Details", "info") { c.open(Route("fw", e.id)) }; Link(e.editor, "Editor", "btn") } }
        }
    }
    if (c.midiOn && p !is Probe.Running && !c.probing) Panel { for (l in Recovery.forProbe(p, false, left != null)) P { Text(l) }; Link("$HUB_URL/tools/rescue/", "Rescue guide") }
    if (c.midiOn && p is Probe.NotFound && !c.probing && c.others.isNotEmpty()) Panel {
        H3 { Text("Is your FM-1 one of these?") }
        P { Text("Some firmwares give the FM-1 a name of their own. Choose it here, and Crate asks it to be sure and remembers the name.") }
        for (d in c.others) Btn("${d.name} is my FM-1", "usb") { c.check(d) }
    }
    if (c.updates.isNotEmpty()) { Section("New versions"); Div({ classes("lines") }) { for (u in c.updates) Row(u.entry, "${u.from ?: "?"} → ${u.entry.version}") { Btn("Update", kind = "main") { c.install(u.entry) } } } }
    Section("More")
    Div({ classes("tiles") }) {
        if (c.midi.supported) Tile("restart", "Back to the official V15", "M-VAVE's own file, checked byte for byte") { c.installStock() }
        if (c.midi.supported) Tile("file", "Install a .fwsc file", "Your own build, or one that is not on the hub") { pickFile(".fwsc") { c.openFile(it, false) } }
        Tile("play", "Try a .fwsc file", "Runs on this computer, without an FM-1") { pickFile(".fwsc") { c.openFile(it, true) } }
    }
}
@Composable
private fun Tile(icon: String, title: String, sub: String, onClick: () -> Unit) = Button({ classes("tile"); type(ButtonType.Button); onClick { onClick() } }) { Icon(icon); Div { B { Text(title) }; Span { Text(sub) } } }
