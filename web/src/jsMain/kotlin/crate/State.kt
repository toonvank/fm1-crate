package crate

import androidx.compose.runtime.*
import fm1.core.*
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import org.w3c.files.File
import kotlin.js.Date
import kotlin.js.Promise

/** Where we are: the part of the address after #/. The browser's back button works on it. */
data class Route(val page: String, val arg: String? = null) {
    override fun toString() = "#/" + page + (arg?.let { "/" + window.asDynamic().encodeURIComponent(it) } ?: "")
    companion object {
        fun parse(h: String): Route {
            Regex("^#fw-(.+)$").find(h)?.let { return Route("fw", it.groupValues[1]) }          // the hub's own links work here too
            val p = h.removePrefix("#").removePrefix("/").split('/', limit = 2)
            return Route(p[0].ifEmpty { "discover" }, p.getOrNull(1)?.let { runCatching { window.asDynamic().decodeURIComponent(it) as String }.getOrNull() })
        }
    }
}

data class SavedFilter(val name: String, val sort: String, val kind: String?, val traits: List<String>)
data class HubState(val email: String? = null, val codeSentTo: String? = null, val state: String? = null, val busy: Boolean = false,
    val ratings: Map<String, Int> = emptyMap(), val scores: Map<String, HubScore> = emptyMap())

/** Everything the pages show, and everything they can do. One for the whole page. */
object Crate {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // ---- where we are ----
    var route by mutableStateOf(Route.parse(window.location.hash)); private set
    private val scrolls = HashMap<String, Double>()
    fun open(r: Route) { window.location.hash = r.toString() }
    fun back() { if (window.history.length > 1) window.history.back() else open(Route("discover")) }
    var message by mutableStateOf<String?>(null); private set
    private var messageJob: Job? = null
    fun say(m: String?) { message = m; messageJob?.cancel(); messageJob = scope.launch { delay(5000); message = null } }
    /** Work whose failure the user should read. */
    fun act(work: suspend () -> Unit) = scope.launch { try { work() } catch (e: CancellationException) { throw e } catch (e: Throwable) { say(e.message ?: "That did not work") } }

    // ---- the list ----
    var catalog by mutableStateOf<Catalog?>(null); private set
    var catalogError by mutableStateOf(false); private set
    val byId by derivedStateOf { catalog?.fm1?.associateBy { it.id } ?: emptyMap() }
    fun entry(id: String?) = id?.let { byId[it] }
    private val texts = Store("texts")
    fun loadCatalog() = scope.launch {
        catalogError = false
        val kept = runCatching { texts.get("catalog") as String? }.getOrNull()
        val screens = runCatching { texts.get("screens") as String? }.getOrNull()
        val patches = runCatching { texts.get("patches") as String? }.getOrNull()
        useScreenPatches(patches)
        if (kept != null) runCatching { catalog = CatalogParser.parse(kept).withScreens(screens) }
        // The hub asks to read it at most once a day.
        val age = now() - (Prefs["catalogAt"]?.toLongOrNull() ?: 0)
        if (catalog == null || age !in 0..DAY) try {
            val t = fetchText("$HUB_URL/catalog.json")
            catalog = CatalogParser.parse(t).withScreens(screens)
            runCatching { texts.put("catalog", t); Prefs["catalogAt"] = now().toString() }
        } catch (e: Throwable) { if (catalog == null) catalogError = true }
        // Which ones have a live screen: an extra, so nothing is said when it does not come.
        if (screens == null || now() - (Prefs["screensAt"]?.toLongOrNull() ?: 0) !in 0..DAY) runCatching {
            val t = fetchText(SCREENS_URL)
            catalog = catalog?.withScreens(t)
            texts.put("screens", t); Prefs["screensAt"] = now().toString()
        }
        if (patches == null || now() - (Prefs["patchesAt"]?.toLongOrNull() ?: 0) !in 0..DAY) runCatching {
            val t = fetchText(PATCHES_URL)
            useScreenPatches(t)
            catalog = catalog?.copy()          // (the pages look again)
            texts.put("patches", t); Prefs["patchesAt"] = now().toString()
        }
    }

    var filter by mutableStateOf(Filter()); private set
    var limit by mutableStateOf(PAGE)
    fun find(f: Filter) { filter = f; limit = PAGE }
    var sort by mutableStateOf(Sort.parse(Prefs["sort"])); private set
    fun sortBy(s: Sort) { sort = s; limit = PAGE; Prefs["sort"] = s.name }
    fun toggle(t: Trait) = find(filter.copy(traits = if (t in filter.traits) filter.traits - t else filter.traits + t))
    var saved by mutableStateOf(runCatching { Json.parseToJsonElement(Prefs["filters"] ?: "[]").jsonArray.map { val o = it.jsonObject
        SavedFilter(o["name"]!!.jsonPrimitive.content, o["sort"]!!.jsonPrimitive.content, o["kind"]?.jsonPrimitive?.contentOrNull, o["traits"]!!.jsonArray.map { t -> t.jsonPrimitive.content }) } }.getOrDefault(emptyList())); private set
    private fun store(l: List<SavedFilter>) { saved = l; Prefs["filters"] = buildJsonArray { for (f in l) addJsonObject { put("name", f.name); put("sort", f.sort); put("kind", f.kind); putJsonArray("traits") { f.traits.forEach { add(it) } } } }.toString() }
    fun saveFilter(name: String) = store(saved.filter { it.name != name } + SavedFilter(name, sort.name, filter.kind, filter.traits.map { it.name }))
    fun deleteFilter(f: SavedFilter) = store(saved - f)
    fun applyFilter(f: SavedFilter) { sortBy(Sort.parse(f.sort)); find(Filter(filter.query, f.kind, f.traits.mapNotNull { n -> Trait.entries.firstOrNull { it.name == n } }.toSet())) }
    val shown by derivedStateOf { catalog?.fm1?.let { sort.apply(filter.apply(it, lib, Date(Date.now() - 7 * 86_400_000.0).toISOString().take(10), stored)).nameFirst(filter.query) } ?: emptyList() }

    // ---- the collection ----
    var lib by mutableStateOf(Prefs["library"]?.let { t -> runCatching { Library.fromJson(t) }.getOrElse { Prefs["library.damaged"] = t; null } } ?: Library()); private set
    val queue by derivedStateOf { lib.queue.mapNotNull { byId[it] } }
    val updates by derivedStateOf { catalog?.let { lib.updates(it) } ?: emptyList() }
    private fun keep(n: Library) { lib = n; Prefs["library"] = n.toJson() }
    private fun edit(f: (Library) -> Library) { val n = f(lib); if (n == lib) return; val favs = n.ids { it.fav } != lib.ids { it.fav }; keep(n); syncSoon(); if (favs) hubSoon() }
    fun toggleWish(id: String) = edit { it.flag(id, "wish", !it.mark(id).wish, now()) }
    fun toggleFav(id: String) = edit { val on = !it.mark(id).fav; it.flag(id, "fav", on, now()).let { l -> if (on) l.flag(id, "skip", false, now()) else l } }
    fun toggleTried(id: String) = edit { it.flag(id, "tried", !it.mark(id).tried, now()) }
    fun skip(id: String) = edit { it.flag(id, "skip", true, now()) }
    fun unskipAll() = edit { l -> l.ids { it.skipped }.fold(l) { a, id -> a.flag(id, "skip", false, now()) } }
    fun rate(id: String, stars: Int) = edit { it.set(id, "rating", if (it.mark(id).rating == stars) "" else stars.toString(), now()).flag(id, "tried", true, now()) }
    fun note(id: String, text: String) = edit { it.set(id, "note", text.trim(), now()) }
    fun move(id: String, to: Int) = edit { it.move(id, to, now()) }
    fun dequeue(id: String) = edit { it.dequeue(id, now()) }
    fun toggleQueue(e: CatalogEntry) { if (lib.mark(e.id).queue != null) dequeue(e.id) else { edit { it.enqueue(e.id, now()) }; act { fetch(e) } } }
    fun queueWishes() {
        val add = lib.ids { it.wish && it.queue == null }.mapNotNull { byId[it] }.filter { it.installable }.sortedBy { it.name.lowercase() }
        edit { l -> add.fold(l) { a, e -> a.enqueue(e.id, now()) } }; add.forEach { act { fetch(it) } }
    }
    /** A shared wishlist, or any text with links to firmwares. */
    fun receive(text: String) {
        val ids = sharedIds(text, catalog?.fm1 ?: return)
        edit { l -> ids.fold(l) { a, id -> a.flag(id, "wish", true, now()) } }
        say(when (ids.size) { 0 -> "No firmware from the hub in that text"; 1 -> "${entry(ids[0])?.name} is on your wishlist"; else -> "${ids.size} firmwares on your wishlist" })
    }
    fun importLibrary(text: String) {
        val o = runCatching { Library.fromJson(text) }.getOrElse { throw Exception("That file is not an FM-1 Crate collection") }
        edit { it.merge(o) }; say("Your collections are joined")
    }

    // ---- sync through a file, in the desktop version ----
    var syncPath by mutableStateOf<String?>(null); private set
    var syncState by mutableStateOf<String?>(null); private set
    private val syncLock = Mutex()
    private var syncJob: Job? = null
    private fun syncSoon() { if (syncPath != null) { syncJob?.cancel(); syncJob = scope.launch { delay(2500); syncNow() } } }
    private fun clock() = Date().toLocaleTimeString(arrayOf(), js("({hour:'2-digit',minute:'2-digit'})").unsafeCast<Date.LocaleOptions>())
    fun pickSync(create: Boolean) = act { Desktop.pickSync(create)?.let { syncPath = it; syncNow() } }
    fun dropSync() { Desktop.dropSync(); syncPath = null; syncState = null }
    fun syncNow() = scope.launch {
        if (syncPath == null) return@launch
        syncLock.withLock {
            syncState = try {
                val text = Desktop.readSync()
                val theirs = if (text.isBlank()) Library() else runCatching { Library.fromJson(text) }.getOrElse { error("That file is not an FM-1 Crate collection") }
                val m = lib.merge(theirs)
                if (m != theirs || text.isBlank()) Desktop.writeSync(m.toJson())
                if (m != lib) keep(m)
                "Synced ${clock()}"
            } catch (e: Throwable) { e.message ?: "Sync failed" }
        }
    }

    // ---- the account on The Firmware Hub, in the desktop version: the hub does not let other websites use it ----
    private val hubApi = HubApi(Desktop::hub, null) { Desktop.secret(it) }
    var hub by mutableStateOf(HubState()); private set
    private val hubLock = Mutex()
    private var hubJob: Job? = null
    private fun known(k: String) = Prefs[k]?.split(' ')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
    private fun hubDo(work: suspend () -> Unit) = scope.launch {
        hubLock.withLock {
            hub = hub.copy(busy = true, state = null)
            try { work() } catch (e: Throwable) { hub = hub.copy(state = if (e is HubException) e.message else "The hub could not be reached") }
            hub = hub.copy(busy = false)
        }
    }
    fun hubRequest(mail: String, news: Boolean) = hubDo { hubApi.requestCode(mail, news); hub = hub.copy(codeSentTo = mail) }
    fun hubRestart() { hub = hub.copy(codeSentTo = null, state = null) }
    fun hubSignIn(code: String) = hubDo {
        val r = hubApi.signIn(hub.codeSentTo ?: return@hubDo, code)
        val u = r.user
        if (u == null || hubApi.session == null) throw HubException("The hub did not sign you in", 0)
        Prefs["hub_email"] = u.email; Prefs["hub_favs"] = null; Prefs["hub_hidden"] = null       // an earlier account says nothing about this one
        hub = hub.copy(email = u.email, codeSentTo = null)
        hubExchange(hubApi.me())
    }
    fun hubSignOut() = hubDo { runCatching { hubApi.signOut() }; hubForget(null) }
    private fun hubForget(why: String?) { hubApi.session = null; Desktop.secret(null); for (k in listOf("hub_email", "hub_favs", "hub_hidden")) Prefs[k] = null; hub = HubState(state = why) }
    private fun hubSoon() { if (hub.email != null) { hubJob?.cancel(); hubJob = scope.launch { delay(3000); hubSync() } } }
    fun hubSync() { if (hub.email != null) hubDo { hubExchange(hubApi.me()) } }
    private suspend fun hubExchange(first: HubReply) {
        val u = first.user ?: return hubForget("The hub signed you out. Sign in again to keep syncing.")
        val hidden = u.hidden.fm1Ids()
        val plan = HubPlan.favs(known("hub_favs"), lib.ids { it.fav }.toSet(), u.favs.fm1Ids())
        var after: HubUser = u
        if (plan.push.isNotEmpty()) after = hubApi.addFavs(plan.push).user ?: after
        for (id in plan.drop) after = hubApi.removeFav(id).user ?: after
        val n = lib.fromHub(plan, hidden - known("hub_hidden"), u.ratings, now())
        if (n != lib) { keep(n); syncSoon() }
        Prefs["hub_favs"] = after.favs.fm1Ids().joinToString(" "); Prefs["hub_hidden"] = hidden.joinToString(" ")
        hub = hub.copy(ratings = after.ratings, scores = first.scores, state = "Synced ${clock()}")
    }
    fun hubRate(e: CatalogEntry, stars: Int, line: String, public: Boolean) = hubDo {
        val r = hubApi.rate(e.id, stars, line, public)
        hub = hub.copy(ratings = r.user?.ratings ?: hub.ratings, scores = r.scores.ifEmpty { hub.scores }); say("Your rating is on the hub")
    }

    // ---- packages on this computer ----
    val packages = Packages()
    var stored by mutableStateOf(emptySet<String>()); private set
    var loading by mutableStateOf(emptySet<String>()); private set
    private val oneAtATime = Mutex()
    private suspend fun rescan() { runCatching { stored = packages.all() } }
    suspend fun fetch(e: CatalogEntry): ByteArray {
        loading = loading + e.id
        try { return oneAtATime.withLock { packages.fetch(e) }.also { stored = stored + e.sha256!! } }
        catch (x: VerifyException) { throw Exception("${e.name}: ${x.message}") }
        catch (x: CancellationException) { throw x }
        catch (x: Throwable) { throw Exception("${e.name} could not be downloaded. Check your connection.") }
        finally { loading = loading - e.id }
    }
    fun clearPackages() = act { val keep = queue.mapNotNull { it.sha256 }.toSet() + STOCK_SHA + listOfNotNull(installer.interrupted()?.sha256); for (s in packages.all()) if (s !in keep) packages.delete(s); rescan() }

    // ---- the FM-1 ----
    var newChip by mutableStateOf(when (Prefs["chip"]) { "new" -> true; "old" -> false; else -> null }); private set
    fun chip(v: Boolean?) { newChip = v; Prefs["chip"] = when (v) { true -> "new"; false -> "old"; null -> null } }
    val midi = WebMidi()
    val midiHub = MidiHub(midi, scope)
    var flow by mutableStateOf<Flow?>(null); private set
    private var awake: dynamic = null
    private var release: (() -> Unit)? = null
    private val host = object : InstallHost {
        override fun show(flow: Flow?) { this@Crate.flow = flow }
        override suspend fun kept(sha256: String) = packages.get(sha256)
        override suspend fun keep(pkg: FirmwarePackage) = packages.put(pkg)
        override suspend fun stock() = packages.stock(catalog)
        override suspend fun power(): List<Problem> {
            val got = runCatching { dyn<Any>(window.navigator.asDynamic().getBattery()) }.getOrNull() ?: return emptyList()
            val b = got.asDynamic()
            return PhonePower.check((b.level as Double * 100).toInt(), b.charging as Boolean)
        }
        override fun begin() {
            midiHub.install()
            if (onDesktop) Desktop.busy(true)
            window.onbeforeunload = { it.preventDefault(); "The FM-1 is being written" }
            scope.launch { runCatching { val w: Any = dyn(window.navigator.asDynamic().wakeLock.request("screen")); if (window.onbeforeunload == null) w.asDynamic().release() else awake = w } }
        }
        override fun end() { midiHub.installed(); if (onDesktop) Desktop.busy(false); window.onbeforeunload = null; runCatching { awake?.release() }; awake = null; release?.invoke(); release = null; scope.launch { rescan() } }
        override fun installed(r: InstallRecord) = edit { it.installed(r) }
        override fun patchesOf(entryId: String) = lib.patchesOf(entryId)
        override val lab get() = WebLab.takeIf { it.available }
        override fun keepScreens(text: String) { Prefs["screens"] = text }
    }
    init { useKeptScreens(Prefs["screens"]) }
    val installer = Installer(scope, midi, InstallJournal(::now, { Prefs["install"] }) { Prefs["install"] = it }, host, { catalog }, { newChip }, ::now)

    /** Only one page may talk to the FM-1. Held from the first question to the end of the install. */
    private suspend fun claim(): Boolean {
        if (release != null) return true
        val locks = window.navigator.asDynamic().locks ?: return true
        val got = CompletableDeferred<Boolean>()
        locks.request("crate-fm1", js("({ifAvailable:true})")) { l: dynamic ->
            if (l == null) { got.complete(false); null } else Promise<Unit> { done, _ -> release = { done(Unit) }; got.complete(true) }
        }
        return withContext(NonCancellable) { got.await() }
    }
    private fun prepare(start: () -> Unit) = act {
        midi.connect(); midiOn = true
        check(claim()) { "Crate is busy with the FM-1 in another tab" }
        start()
    }
    fun install(e: CatalogEntry, with: Set<PatchKind> = emptySet()) = prepare { installer.prepare(Target(e.name, e.id, e.version, e.chip, true, with)) { fetch(e) } }
    fun offerScreen(offer: ScreenOffer) = prepare {
        if (route.page == "unit" && flow == null && !probing) installer.prepareScreen(offer) { fetch(offer.entry) }
        else if (flow == null) { release?.invoke(); release = null }
    }
    private var watchOnce: String? = null
    fun showPatched(f: Flow.Finished) {
        if (flow !== f) return
        watchOnce = (f.result as UpdateResult.Success).identity
        probe = null
        open(Route("unit"))
        closeInstall()
    }
    fun startWatching(id: Identity): Boolean = (watchOnce == id.text).also { watchOnce = null }
    fun installStock() = prepare { installer.prepareStock() }
    fun resumeInstall() = prepare { installer.resume() }
    fun retryInstall() = prepare { installer.retry() }
    fun confirmInstall() = prepare { installer.confirm() }
    fun closeInstall() {
        installer.dismiss()
        if (!installer.busy) {
            release?.invoke(); release = null
            if (midiOn) check()
        }
    }
    fun openFile(f: File, preview: Boolean) = act {
        val p = runCatching { check(f.size.toLong() <= MAX_FIRMWARE_BYTES); FirmwarePackage.parse(dyn<org.khronos.webgl.ArrayBuffer>(f.asDynamic().arrayBuffer()).bytes()) }.getOrElse { throw Exception("That is not an FM-1 firmware (.fwsc)") }
        packages.put(p); rescan()
        val e = catalog?.fm1?.firstOrNull { it.sha256 == p.sha256 }
        if (preview) open(Route("try", e?.id ?: "sha:${p.sha256}:${p.product}"))
        else prepare { installer.prepare(Target(e?.name ?: p.product, e?.id, e?.version, e?.chip ?: "any", e != null)) { p.raw } }
    }

    var probe by mutableStateOf<Probe?>(null); private set
    private var checkedPort: Int? = null
    /** What the MIDI port of the FM-1 is called. */
    var midiName: String? = null; private set
    var probing by mutableStateOf(false); private set
    var midiOn by mutableStateOf(false); private set
    /** Connected MIDI devices we do not take for an FM-1. */
    var others by mutableStateOf(emptyList<DeviceDesc>()); private set
    private suspend fun inspect(block: suspend (Transport) -> Unit) = installer.inspect { transport ->
        try {
            check(claim()) { "Crate is busy with the FM-1 in another tab" }
            currentCoroutineContext().ensureActive()
            block(transport)
        } finally { if (flow == null) { release?.invoke(); release = null } }
    }
    suspend fun mirror(id: Identity, draw: (IntArray) -> Unit) = inspect { mirrorScreen(it, id, onUnit?.hasScreenPatch == true, draw = draw) }

    fun check(chosen: DeviceDesc? = null) = act {
        if (probing || flow != null) return@act
        probing = true
        try {
            midi.connect(); midiOn = true
            inspect {
                if (chosen != null) {
                    if (!answersAsFm1(it, chosen.id)) { say("${chosen.name} did not answer as an FM-1"); return@inspect }
                    it.learned(chosen)
                }
                val p = probeDevice(it)
                if (flow != null) return@inspect
                probe = p
                if ((p as? Probe.Running)?.identity?.text != watchOnce) watchOnce = null
                val port = if (p is Probe.Running) it.present { d -> d.looksLikeFm1() } else null
                checkedPort = port?.id; midiName = port?.name
                if (p is Probe.Running) { edit { l -> l.reconcile(p.identity.text, catalog, now()) }; installer.forgetInterrupted() }
            }
        } finally { probing = false; keepAsking() }
    }
    /** An FM-1 that does not answer is asked again by itself, without a word, for as long as it is there. */
    private var asking: Job? = null
    private fun keepAsking() {
        asking?.cancel()
        asking = scope.launch {
            while (probe is Probe.Silent || probe is Probe.Locked) {
                delay(3000)
                if (probing || flow != null || document.asDynamic().visibilityState != "visible") continue
                var p: Probe = Probe.Silent
                runCatching { inspect { p = probeDevice(it, tries = 3) } }
                if (p != probe && !probing && flow == null) { if (p is Probe.Silent || p is Probe.Locked || p is Probe.NotFound) probe = p else check() }
            }
        }
    }
    val onUnit: InstallRecord? get() {
        val p = probe as? Probe.Running ?: return lib.current
        return lib.current?.takeIf { Identities.matches(p.identity.text, it.product) }
    }

    var fullSpeed by mutableStateOf(Prefs["fullspeed"] == "1"); private set
    fun speed(full: Boolean) { fullSpeed = full; Prefs["fullspeed"] = if (full) "1" else null }

    fun start() {
        HOST = "computer"
        loadCatalog()
        window.addEventListener("hashchange", {
            if (route.page == "discover") scrolls["discover"] = window.scrollY
            route = Route.parse(window.location.hash)
            val y = if (route.page == "discover") scrolls["discover"] ?: 0.0 else 0.0
            window.setTimeout({ window.scrollTo(0.0, y) }, 0)
        })
        // Another tab changed the collection: both changes stay.
        window.addEventListener("storage", { e -> if (e.asDynamic().key == "crate.library") runCatching { lib = lib.merge(Library.fromJson(e.asDynamic().newValue as String)) } })
        scope.launch {
            rescan()
            if (onDesktop) {
                syncPath = Desktop.syncPath(); syncNow()
                val s = Desktop.secret()
                if (s != null && Prefs["hub_email"] != null) { hubApi.session = s; hub = hub.copy(email = Prefs["hub_email"]); hubSync() }
            }
            if (midi.remembered()) runCatching { midi.connect(); midiOn = true }.onFailure { console.warn("MIDI: ${it.message}") }
            midi.devices.collectLatest { l ->
                others = l.filter { !it.looksLikeFm1() }
                if (flow != null) return@collectLatest
                if (l.none { it.looksLikeFm1() }) probe = if (midiOn) Probe.NotFound else null
                else {
                    delay(700)
                    while (probing) delay(100)
                    if (probe !is Probe.Running || l.singleOrNull { it.looksLikeFm1() }?.id != checkedPort) check()
                }
            }
        }
        document.addEventListener("visibilitychange", { if (document.asDynamic().visibilityState == "visible") syncNow() })
    }
    const val PAGE = 48
    private const val DAY = 24L * 3600 * 1000
}
