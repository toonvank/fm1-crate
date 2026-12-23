package com.toonvank.crate

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fm1.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate

enum class Tab(val label: String) { DISCOVER("Discover"), QUEUE("Queue"), SHELF("Collection"), UNIT("My FM-1") }

sealed interface Screen {
    data class Detail(val id: String) : Screen
    data class Preview(val title: String, val sha: String, val id: String?) : Screen
    data object Dig : Screen
    data object Settings : Screen
}

@Serializable
data class SavedFilter(val name: String, val sort: String, val kind: String?, val traits: List<String>)

class CrateViewModel(private val app: Application) : AndroidViewModel(app) {
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val prefs = app.prefs()
    private val libStore = LibraryStore(File(app.filesDir, "library.json"))
    val packages = PackageStore(File(app.filesDir, "packages"))
    private val repo = CatalogRepository(File(app.filesDir, "catalog.json"))
    val sync = SyncFile(app)

    // ---- the list ----
    var catalog by mutableStateOf<Catalog?>(null); private set
    var catalogError by mutableStateOf<String?>(null); private set
    val byId by derivedStateOf { catalog?.fm1?.associateBy { it.id } ?: emptyMap() }
    fun entry(id: String?) = id?.let { byId[it] }
    fun loadCatalog() {
        catalogError = null
        viewModelScope.launch {
            // What is on the phone first, then today's list if it is due.
            withContext(Dispatchers.IO) { repo.cached() }?.let { if (catalog == null) catalog = it }
            withContext(Dispatchers.IO) { runCatching { repo.load() } }.onSuccess { catalog = it }.onFailure { if (catalog == null) catalogError = "The firmware list could not be loaded. Check your connection." }
        }
    }

    var filter by mutableStateOf(Filter())
    var sort by mutableStateOf(Sort.parse(prefs.getString("sort", null))); private set
    fun sortBy(s: Sort) { sort = s; prefs.edit().putString("sort", s.name).apply() }
    var saved by mutableStateOf(runCatching { Json.decodeFromString<List<SavedFilter>>(prefs.getString("filters", "[]")!!) }.getOrDefault(emptyList())); private set
    private fun store(l: List<SavedFilter>) { saved = l; prefs.edit().putString("filters", Json.encodeToString(l)).apply() }
    fun saveFilter(name: String) = store(saved.filter { it.name != name } + SavedFilter(name, sort.name, filter.kind, filter.traits.map { it.name }))
    fun deleteFilter(f: SavedFilter) = store(saved - f)
    fun applyFilter(f: SavedFilter) { sortBy(Sort.parse(f.sort)); filter = Filter(filter.query, f.kind, f.traits.mapNotNull { n -> Trait.entries.firstOrNull { it.name == n } }.toSet()) }
    val shown by derivedStateOf { catalog?.fm1?.let { sort.apply(filter.apply(it, lib, LocalDate.now(), stored)).nameFirst(filter.query) } ?: emptyList() }

    // ---- the collection ----
    var lib by mutableStateOf(libStore.load()); private set
    val queue by derivedStateOf { lib.queue.mapNotNull { byId[it] } }
    val updates by derivedStateOf { catalog?.let { lib.updates(it) } ?: emptyList() }
    private fun now() = System.currentTimeMillis()
    private fun edit(f: (Library) -> Library) { val n = f(lib); if (n == lib) return; keep(n); syncSoon() }
    private fun keep(n: Library) { lib = n; viewModelScope.launch(disk) { libStore.save(n) } }
    fun toggleWish(id: String) = edit { it.flag(id, "wish", !it.mark(id).wish, now()) }
    /** Text shared to the app: put the firmwares it links to on the wishlist. Waits for the list when the app has just started. */
    fun receive(text: String) = viewModelScope.launch {
        val c = snapshotFlow { catalog }.filterNotNull().first()
        val ids = sharedIds(text, c.fm1)
        edit { l -> ids.fold(l) { a, id -> a.flag(id, "wish", true, now()) } }
        if (ids.size == 1) open(Screen.Detail(ids[0])) else if (ids.isNotEmpty()) { stack.clear(); tab = Tab.SHELF }
        message = when (ids.size) { 0 -> "No firmware from the hub in that text"; 1 -> "On your wishlist"; else -> "${ids.size} firmwares on your wishlist" }
    }
    fun toggleFav(id: String) = edit { it.flag(id, "fav", !it.mark(id).fav, now()) }
    fun toggleTried(id: String) = edit { it.flag(id, "tried", !it.mark(id).tried, now()) }
    fun skip(id: String) = edit { it.flag(id, "skip", true, now()) }
    fun unskipAll() = edit { l -> l.ids { it.skipped }.fold(l) { a, id -> a.flag(id, "skip", false, now()) } }
    fun rate(id: String, stars: Int) = edit { it.set(id, "rating", if (it.mark(id).rating == stars) "" else stars.toString(), now()).flag(id, "tried", true, now()) }
    fun note(id: String, text: String) = edit { it.set(id, "note", text.trim(), now()) }
    fun move(id: String, to: Int) = edit { it.move(id, to, now()) }
    fun dequeue(id: String) = edit { it.dequeue(id, now()) }
    fun toggleQueue(e: CatalogEntry) { if (lib.mark(e.id).queue != null) dequeue(e.id) else { edit { it.enqueue(e.id, now()) }; fetch(e) } }
    fun queueWishes() { val add = lib.ids { it.wish && it.queue == null }.mapNotNull { byId[it] }.filter { it.installable }.sortedBy { it.name.lowercase() }; edit { l -> add.fold(l) { a, e -> a.enqueue(e.id, now()) } }; add.forEach(::fetch) }

    // ---- sync ----
    var syncState by mutableStateOf<String?>(null); private set
    var syncing by mutableStateOf(false); private set
    var syncOn by mutableStateOf(sync.uri != null); private set
    private var syncJob: Job? = null
    private fun syncSoon() { if (syncOn) { syncJob?.cancel(); syncJob = viewModelScope.launch { delay(2500); syncNow() } } }
    fun connectSync(u: Uri) { sync.connect(u); syncOn = true; syncNow() }
    fun disconnectSync() { sync.disconnect(); syncOn = false; syncState = null }
    fun syncNow() {
        if (!syncOn) return
        viewModelScope.launch {
            syncing = true
            withContext(Dispatchers.IO) { runCatching { sync.sync(lib) } }
                .onSuccess { r -> val m = lib.merge(r); if (m != lib) keep(m); syncState = "Synced " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date()); queue.forEach(::fetch) }
                .onFailure { syncState = it.message ?: "Sync failed" }
            syncing = false
        }
    }

    // ---- packages on the phone ----
    var stored by mutableStateOf(emptySet<String>()); private set
    val downloads = mutableStateMapOf<String, Float>()
    var message by mutableStateOf<String?>(null)
    private val oneAtATime = Mutex()
    private fun rescan() { viewModelScope.launch { stored = withContext(Dispatchers.IO) { packages.all().map { it.name.removeSuffix(".fwsc") }.toSet() } } }
    fun fetch(e: CatalogEntry, then: (() -> Unit)? = null) {
        val sha = e.sha256 ?: return; val src = e.packageSource ?: return
        if (sha in stored) { then?.invoke(); return }
        if (e.id in downloads) return
        downloads[e.id] = 0f
        viewModelScope.launch {
            val r = oneAtATime.withLock { withContext(Dispatchers.IO) { runCatching { packages.download(src, sha, e.size) { n, all -> val f = n.toFloat() / (all ?: e.size ?: 1L); viewModelScope.launch { if (e.id in downloads) downloads[e.id] = f } } } } }
            downloads.remove(e.id)
            r.onSuccess { stored = stored + sha; then?.invoke() }.onFailure { message = "${e.name}: ${it.message}" }
        }
    }
    val storedBytes get() = packages.all().sumOf { it.length() }
    fun clearPackages() { val keep = queue.mapNotNull { it.sha256 }.toSet() + STOCK_SHA + listOfNotNull(installer.interrupted()?.sha256); packages.all().forEach { if (it.name.removeSuffix(".fwsc") !in keep) it.delete() }; rescan() }

    // ---- the FM-1 ----
    /** true: the newer flash chip (sold since autumn 2026), false: the first one, null: not known. */
    var newChip by mutableStateOf(when (prefs.getString("chip", null)) { "new" -> true; "old" -> false; else -> null }); private set
    fun chip(v: Boolean?) { newChip = v; prefs.edit().putString("chip", when (v) { true -> "new"; false -> "old"; null -> null }).apply() }
    private val midi = MidiTransport(app)
    private val sim = Simulated.transport(AppScope.scope)
    val installer = Installer(app, sim ?: midi, packages, { catalog }, { newChip }, { Simulated.expect(it) }) { r -> edit { it.installed(r) }; rescan() }
    var probe by mutableStateOf<Probe?>(null); private set
    var probing by mutableStateOf(false); private set
    fun check() {
        if (probing || installer.busy) return
        probing = true
        viewModelScope.launch {
            try {
                val p = probeDevice(installer.transport); probe = p
                if (p is Probe.Running) { edit { it.reconcile(p.identity.text, catalog, now()) }; if (!installer.busy) installer.forgetInterrupted() }
            } finally { probing = false }
        }
    }
    /** What is on the unit: only if the history agrees with what the unit says (many firmwares share an identity). */
    val onUnit: InstallRecord? get() = (probe as? Probe.Running)?.let { p -> lib.current?.takeIf { Identities.matches(p.identity.text, it.product) } } ?: lib.current

    fun install(e: CatalogEntry) {
        val src = e.packageSource ?: return
        installer.prepare(Target(e.name, e.id, e.version, e.chip, true)) { p -> packages.download(src, e.sha256!!, e.size, p) }
    }
    fun openFile(u: Uri, preview: Boolean) = viewModelScope.launch {
        withContext(Dispatchers.IO) { runCatching { packages.import(app.contentResolver.openInputStream(u)!!.use { s -> s.readBytes().also { require(it.size <= MAX_FIRMWARE_BYTES) { "too large" } } }) } }
            .onSuccess { (f, p) ->
                rescan()
                val e = catalog?.fm1?.firstOrNull { it.sha256 == p.sha256 }; val name = e?.name ?: p.product
                if (preview) open(Screen.Preview(name, p.sha256, e?.id)) else installer.prepare(Target(name, e?.id, e?.version, e?.chip ?: "any", e != null)) { f }
            }.onFailure { message = "That is not an FM-1 firmware (.fwsc)" }
    }
    fun preview(e: CatalogEntry) = fetch(e) { open(Screen.Preview(e.name, e.sha256!!, e.id)) }
    var fullSpeed by mutableStateOf(prefs.getBoolean("fullspeed", false)); private set
    fun speed(full: Boolean) { fullSpeed = full; prefs.edit().putBoolean("fullspeed", full).apply() }
    var alerts by mutableStateOf(prefs.getBoolean("alerts", true)); private set
    fun alerts(on: Boolean) { alerts = on; prefs.edit().putBoolean("alerts", on).apply() }

    // ---- where we are ----
    var tab by mutableStateOf(Tab.DISCOVER)
    val stack = mutableStateListOf<Screen>()
    fun open(s: Screen) { if (stack.lastOrNull() != s) stack.add(s) }
    fun back() { stack.removeLastOrNull() }

    init {
        loadCatalog(); rescan(); syncNow()
        viewModelScope.launch { midi.devices.map { l -> l.map { it.second }.filter { it.looksLikeFm1() }.map { it.id } }.distinctUntilChanged().collect { ids ->
            if (installer.flow is Flow.Running || sim != null) return@collect
            if (ids.isEmpty()) probe = null else { delay(700); check() }
        } }
        if (sim != null) viewModelScope.launch { delay(1500); check() }
    }
}
