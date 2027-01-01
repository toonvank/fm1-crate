package com.toonvank.crate

import android.app.Application
import android.media.AudioDeviceInfo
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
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
            catalog?.let { c -> catalog = withContext(Dispatchers.IO) { repo.screens(c) } }
        }
    }

    /** Discover was pulled down: today's list when the hub may be asked again, else what is kept and how old it is. */
    var refreshing by mutableStateOf(false); private set
    fun pullCatalog() {
        if (refreshing) return
        refreshing = true
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { repo.pull().let { it.said to repo.screens(it.catalog) } } }
                .onSuccess { (said, list) -> catalog = list; catalogError = null; message = said }
                .onFailure { message = "The firmware list could not be loaded. Check your connection." }
            refreshing = false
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

    // ---- recordings of the FM-1 over USB ----
    private val recDir = File(app.filesDir, "recordings")
    var recorder by mutableStateOf<Recorder?>(null); private set
    var savingRecording by mutableStateOf(false); private set
    var recordings by mutableStateOf(emptyList<Recording>()); private set
    /** The take the studio was opened on; null when it is closed. */
    var studio by mutableStateOf<String?>(null); private set
    fun openStudio(name: String? = recordings.firstOrNull()?.name) { studio = name }
    fun closeStudio() { studio = null }
    private var usbJob: Job? = null
    init {
        viewModelScope.launch {
            recordings = withContext(Dispatchers.IO) { recDir.listFiles { f -> f.extension == "part" }?.forEach { it.delete() }; Recording.all(recDir) }
        }
    }
    fun record(input: AudioDeviceInfo) {
        if (flow != null || tab != Tab.UNIT || recorder != null || savingRecording) return
        if (app.filesDir.usableSpace < 300_000_000) { message = "Too little free space to record"; return }
        val what = if (probe is Probe.Running) onUnit?.name?.takeIf { !it.startsWith("Unknown firmware") } else null
        val at = java.text.SimpleDateFormat("yyyy-MM-dd HH.mm.ss", java.util.Locale.US).format(java.util.Date())
        val name = what.orEmpty().replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim(' ', '.').take(60).ifEmpty { "FM-1" } + " " + at
        val r = Recorder(recDir, name) { error ->
            val all = Recording.all(recDir)
            viewModelScope.launch {
                usbJob?.cancel(); usbJob = null; recorder = null; savingRecording = false; recordings = all
                // What went wrong with the input says more than an empty file.
                if (error != null) { if (message == null) message = error }
                else if (message == null && tab == Tab.UNIT && stack.isEmpty() && flow == null) openStudio(name)
                else if (message == null) message = "Recording saved in My FM-1 › Studio"
            }
        }
        recorder = r
        usbJob = viewModelScope.launch {
            try { withContext(Dispatchers.IO) { captureUsb(input, r) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "USB recording stopped." }
            finally { r.finish() }
        }
    }
    /** The reader closes the take when it has left its loop. */
    fun stopRecording() {
        if (recorder == null) return
        recorder = null; savingRecording = true; usbJob?.cancel()
    }
    fun deleteRecording(r: Recording) = viewModelScope.launch { recordings = withContext(Dispatchers.IO) { r.wav.delete(); r.video?.delete(); Recording.all(recDir) } }
    /** What is being made for sharing, and how far it is. */
    var exporting by mutableStateOf<Pair<String, Float>?>(null); private set
    private val outDir = File(app.cacheDir, "shared")
    fun export(r: Recording, cut: fm1.core.Cut, video: Boolean, peaks: FloatArray, text: androidx.compose.ui.text.TextMeasurer, then: (File) -> Unit) {
        if (exporting != null) return
        val what = if (video) "Filming the tape" else "Writing the sound"; exporting = what to 0f
        viewModelScope.launch {
            val f = File(outDir, r.name + if (video) " tape.mp4" else " cut.wav")
            runCatching { withContext(Dispatchers.Default) {
                outDir.mkdirs(); outDir.listFiles()?.forEach { it.delete() }
                val p: (Float) -> Unit = { v -> exporting = what to v }
                if (video) exportVideo(r.wav, cut, peaks, r.name.replace(Regex(" \\d{4}-\\d\\d-\\d\\d .*"), ""), text, f, p) else exportWav(r.wav, cut, f, p)
            } }.onSuccess { then(f) }.onFailure { message = "That did not work: ${it.message}" }
            exporting = null
        }
    }
    fun keepCut(r: Recording, cut: fm1.core.Cut, then: (String) -> Unit) = viewModelScope.launch {
        var n = 2; val base = r.name.replace(Regex(" cut \\d+$"), ""); while (File(recDir, "$base cut $n.wav").exists()) n++
        val name = "$base cut $n"
        runCatching { withContext(Dispatchers.IO) { exportWav(r.wav, cut, File(recDir, "$name.wav")) {}; Recording.all(recDir) } }.onSuccess { recordings = it; then(name) }.onFailure { message = "That could not be saved: ${it.message}" }
    }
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
    private val midi = (app as CrateApp).midi
    val midiHub = (app as CrateApp).hub
    private val sim = Simulated.transport(AppScope.scope)
    private val host = PhoneHost(app, packages, { catalog }, midiHub, { Simulated.expect(it) }, { lib.patchesOf(it) }) { r -> edit { it.installed(r) }; rescan() }
    val installer = Installer(AppScope.scope, sim ?: midi, phoneJournal(app), host, { catalog }, { newChip }, ::now)
    val flow get() = host.flow
    var probe by mutableStateOf<Probe?>(null); private set
    private var checkedPort: Int? = null
    var probing by mutableStateOf(false); private set
    var others by mutableStateOf(emptyList<DeviceDesc>()); private set
    fun check(chosen: DeviceDesc? = null) {
        if (probing || flow != null) return
        probing = true
        viewModelScope.launch {
            try {
                installer.inspect { transport ->
                    if (chosen != null) {
                        if (!answersAsFm1(transport, chosen.id)) { message = "${chosen.name} did not answer as an FM-1"; return@inspect }
                        transport.learned(chosen)
                    }
                    val p = probeDevice(transport)
                    if (flow != null) return@inspect
                    probe = p
                    if ((p as? Probe.Running)?.identity?.text != watchOnce) watchOnce = null
                    checkedPort = if (p is Probe.Running) transport.present { it.looksLikeFm1() }?.id else null
                    if (p is Probe.Running) { edit { it.reconcile(p.identity.text, catalog, now()) }; installer.forgetInterrupted() }
                }
            } finally { probing = false; keepAsking() }
        }
    }
    /** An FM-1 that does not answer is asked again by itself, without a word, for as long as it is there. */
    private var asking: Job? = null
    private fun keepAsking() {
        asking?.cancel()
        asking = viewModelScope.launch {
            while (probe is Probe.Silent || probe is Probe.Locked) {
                delay(3000)
                if (probing || flow != null || !(app as CrateApp).front) continue
                var p: Probe = Probe.Silent
                installer.inspect { p = probeDevice(it, tries = 3) }
                if (p != probe && !probing && flow == null) { if (p is Probe.Silent || p is Probe.Locked || p is Probe.NotFound) probe = p else check() }
            }
        }
    }
    /** What is on the unit: only if the history agrees with what the unit says (many firmwares share an identity). */
    val onUnit: InstallRecord? get() {
        val p = probe as? Probe.Running ?: return lib.current
        return lib.current?.takeIf { Identities.matches(p.identity.text, it.product) }
    }

    fun install(e: CatalogEntry, with: Set<PatchKind> = emptySet()) {
        val src = e.packageSource ?: return
        installer.prepare(Target(e.name, e.id, e.version, e.chip, true, with)) { p -> withContext(Dispatchers.IO) { packages.download(src, e.sha256!!, e.size, p).readBytes() } }
    }
    fun offerScreen(offer: ScreenOffer) {
        if (flow != null || probing || tab != Tab.UNIT || stack.isNotEmpty()) return
        val e = offer.entry
        val src = e.packageSource ?: return
        installer.prepareScreen(offer) { p -> withContext(Dispatchers.IO) { packages.download(src, e.sha256!!, e.size, p).readBytes() } }
    }
    private var watchOnce: String? = null
    fun showPatched(f: Flow.Finished) {
        if (flow !== f) return
        watchOnce = (f.result as UpdateResult.Success).identity
        probe = null
        tab = Tab.UNIT
        stack.clear()
        installer.dismiss()
    }
    fun startWatching(id: Identity): Boolean = (watchOnce == id.text).also { watchOnce = null }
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
    /** The clock a preview starts at: what this firmware came to on this phone last time. */
    fun clock(sha: String) = if (fullSpeed) 240 else clocks.getInt(sha, 120)
    fun clocked(sha: String, mhz: Int) { if (!fullSpeed) clocks.edit().apply { if (mhz != 120) putInt(sha, mhz) else remove(sha) }.apply() }
    private val clocks = app.getSharedPreferences("clocks", 0)
    /** The screen of a preview was touched before: no need to say that it can be. */
    var touched: Boolean get() = prefs.getBoolean("touched", false); set(v) { if (v != touched) prefs.edit().putBoolean("touched", v).apply() }
    var alerts by mutableStateOf(prefs.getBoolean("alerts", true)); private set
    fun alerts(on: Boolean) { alerts = on; prefs.edit().putBoolean("alerts", on).apply() }

    // ---- where we are ----
    var tab by mutableStateOf(Tab.DISCOVER)
    val stack = mutableStateListOf<Screen>()
    fun open(s: Screen) { if (stack.lastOrNull() != s) stack.add(s) }
    fun back() { stack.removeLastOrNull() }

    init {
        loadCatalog(); rescan(); syncNow(); hubSync()
        if (sim == null) viewModelScope.launch {
            midi.devices.map { ports -> ports.map { it.second } }.distinctUntilChanged().collectLatest { devices ->
                others = devices.filterNot { it.looksLikeFm1() }
                if (flow != null) return@collectLatest
                if (devices.size == others.size) probe = Probe.NotFound
                else {
                    delay(700)
                    while (probing) delay(100)
                    if (probe !is Probe.Running || devices.singleOrNull { it.looksLikeFm1() }?.id != checkedPort) check()
                }
            }
        }
        viewModelScope.launch {
            var wasOpen = false
            snapshotFlow { flow != null }.collect { open ->
                if (wasOpen && !open) check()
                wasOpen = open
            }
        }
        if (sim != null) viewModelScope.launch { delay(1500); check() }
    }
}
