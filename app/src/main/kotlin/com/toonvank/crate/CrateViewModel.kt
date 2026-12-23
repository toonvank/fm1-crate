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

/** What the screens know about the hub account. [scores] and [ratings] are only read while signed in. */
data class HubState(val email: String? = null, val codeSentTo: String? = null, val state: String? = null, val busy: Boolean = false,
    val ratings: Map<String, Int> = emptyMap(), val scores: Map<String, HubScore> = emptyMap())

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
    private fun edit(f: (Library) -> Library) { val n = f(lib); if (n == lib) return; val favs = n.ids { it.fav } != lib.ids { it.fav }; keep(n); syncSoon(); if (favs) hubSoon() }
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
    fun toggleFav(id: String) = edit { val on = !it.mark(id).fav; it.flag(id, "fav", on, now()).let { l -> if (on) l.flag(id, "skip", false, now()) else l } }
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

    // ---- the account on The Firmware Hub ----
    private val hubApi = HubApi(session = prefs.getString("hub_session", null)) { prefs.edit().putString("hub_session", it).apply() }
    var hub by mutableStateOf(HubState(email = prefs.getString("hub_email", null))); private set
    private val hubLock = Mutex()
    private var hubJob: Job? = null
    private fun known(k: String) = prefs.getStringSet(k, null)?.toSet() ?: emptySet()
    private fun hubDo(work: suspend () -> Unit) = viewModelScope.launch {
        hubLock.withLock {
            hub = hub.copy(busy = true, state = null)
            runCatching { work() }.onFailure { hub = hub.copy(state = if (it is java.io.IOException) "The hub could not be reached" else it.message ?: "That did not work") }
            hub = hub.copy(busy = false)
        }
    }
    fun hubRequest(mail: String, news: Boolean) = hubDo { withContext(Dispatchers.IO) { hubApi.requestCode(mail, news) }; hub = hub.copy(codeSentTo = mail) }
    fun hubRestart() { hub = hub.copy(codeSentTo = null, state = null) }
    fun hubSignIn(code: String) = hubDo {
        val mail = hub.codeSentTo ?: return@hubDo
        val r = withContext(Dispatchers.IO) { hubApi.signIn(mail, code) }
        val u = r.user ?: error("The hub did not sign you in")
        if (hubApi.session == null) error("The hub did not start a session")
        // What an earlier account held says nothing about this one.
        prefs.edit().putString("hub_email", u.email).remove("hub_favs").remove("hub_hidden").apply()
        hub = hub.copy(email = u.email, codeSentTo = null)
        hubExchange(withContext(Dispatchers.IO) { hubApi.me() })
    }
    fun hubSignOut() = hubDo { withContext(Dispatchers.IO) { runCatching { hubApi.signOut() } }; hubForget(null) }
    private fun hubForget(why: String?) {
        hubApi.session = null
        prefs.edit().remove("hub_session").remove("hub_email").remove("hub_favs").remove("hub_hidden").apply(); hub = HubState(state = why)
    }
    private fun hubSoon() { if (hub.email != null) { hubJob?.cancel(); hubJob = viewModelScope.launch { delay(3000); hubSync() } } }
    fun hubSync() { if (hub.email != null) hubDo { hubExchange(withContext(Dispatchers.IO) { hubApi.me() }) } }
    private suspend fun hubExchange(first: HubReply) {
        val u = first.user ?: return hubForget("The hub signed you out. Sign in again to keep syncing.")
        val hidden = u.hidden.fm1Ids()
        val plan = HubPlan.favs(known("hub_favs"), lib.ids { it.fav }.toSet(), u.favs.fm1Ids())
        val after = withContext(Dispatchers.IO) {
            var l = u
            if (plan.push.isNotEmpty()) l = hubApi.addFavs(plan.push).user ?: l
            for (id in plan.drop) l = hubApi.removeFav(id).user ?: l
            l
        }
        val n = lib.fromHub(plan, hidden - known("hub_hidden"), u.ratings, now())
        if (n != lib) { keep(n); syncSoon() }
        // What the hub took is the new common ground; what it refused is not, and must not count as removed there.
        prefs.edit().putStringSet("hub_favs", after.favs.fm1Ids()).putStringSet("hub_hidden", hidden).apply()
        hub = hub.copy(ratings = after.ratings, scores = first.scores, state = "Synced " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date()))
    }
    fun hubRate(e: CatalogEntry, stars: Int, line: String, public: Boolean) = hubDo {
        val r = withContext(Dispatchers.IO) { hubApi.rate(e.id, stars, line, public) }
        hub = hub.copy(ratings = r.user?.ratings ?: hub.ratings, scores = r.scores.ifEmpty { hub.scores }); message = "Your rating is on the hub"
    }.invokeOnCompletion { hub.state?.let { s -> if (!s.startsWith("Synced")) message = s } }

    // ---- recordings of previews ----
    private val recDir = File(app.filesDir, "recordings")
    var recorder by mutableStateOf<Recorder?>(null); private set
    var savingRecording by mutableStateOf(false); private set
    var recordings by mutableStateOf(emptyList<Recording>()); private set
    var showRecordings by mutableStateOf(false)
    private var recorded: EmuSession? = null
    init {
        viewModelScope.launch {
            recordings = withContext(Dispatchers.IO) { recDir.listFiles { f -> f.extension == "part" }?.forEach { it.delete() }; Recording.all(recDir) }
        }
    }
    fun record(x: EmuSession, title: String, maker: String) {
        if (recorder != null || savingRecording) return
        if (app.filesDir.usableSpace < 300_000_000) { message = "Too little free space to record"; return }
        val at = java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(java.util.Date())
        val r = Recorder(recDir, title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim(' ', '.').take(60).ifEmpty { "FM-1" } + " " + at, title, maker) { error ->
            val all = Recording.all(recDir)
            viewModelScope.launch { recorder = null; recorded?.recorder = null; recorded = null; savingRecording = false; recordings = all; if (error != null) message = error else if (stack.lastOrNull() is Screen.Preview) showRecordings = true else message = "Recording saved, see My FM-1" }
        }
        recorder = r; recorded = x; x.recorder = r
    }
    fun stopRecording() {
        val r = recorder ?: return
        recorded?.recorder = null; recorded = null; recorder = null; savingRecording = true; r.finish()
    }
    fun deleteRecording(r: Recording) = viewModelScope.launch { recordings = withContext(Dispatchers.IO) { r.wav.delete(); r.video?.delete(); Recording.all(recDir) } }
    fun saveRecording(f: File, to: Uri) = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) { runCatching { app.contentResolver.openOutputStream(to, "wt")!!.use { o -> f.inputStream().use { it.copyTo(o) } } }.isSuccess }
        message = if (ok) "Saved" else "That could not be saved there"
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
    private val host = PhoneHost(app, packages, { catalog }, { Simulated.expect(it) }) { r -> edit { it.installed(r) }; rescan() }
    val installer = Installer(AppScope.scope, sim ?: midi, phoneJournal(app), host, { catalog }, { newChip }, ::now)
    val flow get() = host.flow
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
        installer.prepare(Target(e.name, e.id, e.version, e.chip, true)) { p -> withContext(Dispatchers.IO) { packages.download(src, e.sha256!!, e.size, p).readBytes() } }
    }
    fun openFile(u: Uri, preview: Boolean) = viewModelScope.launch {
        withContext(Dispatchers.IO) { runCatching { packages.import(app.contentResolver.openInputStream(u)!!.use { s -> s.readBytes().also { require(it.size <= MAX_FIRMWARE_BYTES) { "too large" } } }) } }
            .onSuccess { (f, p) ->
                rescan()
                val e = catalog?.fm1?.firstOrNull { it.sha256 == p.sha256 }; val name = e?.name ?: p.product
                if (preview) open(Screen.Preview(name, p.sha256, e?.id)) else installer.prepare(Target(name, e?.id, e?.version, e?.chip ?: "any", e != null)) { withContext(Dispatchers.IO) { f.readBytes() } }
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
        loadCatalog(); rescan(); syncNow(); hubSync()
        viewModelScope.launch { midi.devices.map { l -> l.map { it.second }.filter { it.looksLikeFm1() }.map { it.id } }.distinctUntilChanged().collect { ids ->
            if (flow is Flow.Running || sim != null) return@collect
            if (ids.isEmpty()) probe = null else { delay(700); check() }
        } }
        if (sim != null) viewModelScope.launch { delay(1500); check() }
    }
}
