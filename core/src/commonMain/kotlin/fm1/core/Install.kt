package fm1.core

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/** Official V15's SHA-256. "Back to official" accepts only this file, whatever the list says. */
const val STOCK_SHA = "db1642b2b6fa5c2cccb11ffd13878068bb28601678d3644049f99dc40e7edb8a"

/** What to install. [entryId] is null for a file of the user's own. [listed]: it is on the hub's list. */
data class Target(val title: String, val entryId: String?, val version: String?, val chip: String, val listed: Boolean,
    /** What goes on with it. */
    val patches: Set<PatchKind> = emptySet(),
    /** The live screen found no picture and offered this, for the very firmware that is on the FM-1: anything else than one write of exactly that is off. */
    val fromViewer: Boolean = false) {
    val live get() = PatchKind.LIVE_SCREEN in patches
}

/** Where an install stands, for the screen. */
sealed interface Flow {
    val target: Target?
    data class Preparing(override val target: Target, val text: String, val frac: Float?) : Flow
    sealed interface Prompt : Flow {
        override val target: Target
        val checks: List<Problem>
        /** What goes on with the firmware, in order. */
        val chosen: List<FirmwarePatch>
        val heading: String get() = target.title
        val action: String
        val problems: List<Problem>
    }
    /** A viewer already knows the device and exact target. Defer even the download until the user agrees. */
    class ScreenPrompt internal constructor(override val target: Target, val patch: ScreenPatch,
        override val checks: List<Problem>, internal val source: ScreenSource,
        internal val fetch: suspend ((Long, Long?) -> Unit) -> ByteArray) : Prompt {
        override val chosen get() = listOf(patch)
        override val heading get() = "Patch ${target.title} for live screen?"
        override val action get() = "Patch & show live screen"
        override val problems get() = listOf(
            Problem(Severity.WARN, "screen-patch", (listOf("No picture from ${target.title}. Crate will replace the firmware with ${target.title} ${patch.version} plus live screen and restart your FM-1.",
                PATCHED, "Back up sounds and songs first. They could be erased.") + patch.cautions).joinToString(" ")),
            Problem(Severity.WARN, "power", "Keep the FM-1 powered and the USB cable connected until it restarts. Allow about a minute.")
        ) + checks.filterNot { it.severity != Severity.BLOCK && it.code == "power" }
    }
    /** [stock] is present when V15 must go on first. [available]: every patch there is for this package, see [CatalogEntry.patches]. */
    data class Confirm(override val target: Target, val pkg: FirmwarePackage, override val checks: List<Problem>, val stock: FirmwarePackage?,
        val current: Identity?, val available: List<FirmwarePatch> = emptyList(),
        val portId: Int? = null, val currentProduct: String? = null,
        /** There is no live screen for this one, and Crate can try to make it here ([Installer.makeScreen]). [noScreen]: it tried, and why not. */
        val canMake: Boolean = false, val noScreen: String? = null) : Prompt {
        private fun combined(kinds: Set<PatchKind>) = available.chain(pkg.sha256, kinds)
        override val chosen get() = combined(target.patches).orEmpty()
        /** A switch each. */
        val options: List<PatchOption> get() = available.map { it.kind }.distinct().filter { combined(setOf(it)) != null }
            .map { k -> PatchOption(k, k in target.patches, k in target.patches || combined(target.patches + k) != null) }
        /** The package of an unfinished install has its patches in it already. */
        val resumes get() = target.patches.isNotEmpty() && available.isEmpty()
        override val action get() = when {
            resumes -> "Finish the install"
            stock != null -> "Install both steps"
            chosen.isNotEmpty() -> "Install with ${chosen.joinToString(" and ") { it.kind.title.lowercase() }}"
            else -> "Install on my FM-1"
        }
        override val problems get() = checks + if (chosen.isEmpty()) emptyList() else
            listOf(Problem(Severity.WARN, "patched", (listOf(PATCHED) + chosen.flatMap { it.cautions }).joinToString(" ")))
        internal fun toggled(kind: PatchKind): Confirm {
            val kinds = if (kind in target.patches) target.patches - kind else target.patches + kind
            return if (combined(kinds) == null) this else copy(target = target.copy(patches = kinds))
        }
    }
    data class Running(override val target: Target, val phase: Phase, val text: String, val frac: Float?, val hop: Int, val hops: Int) : Flow {
        /** One bar for the whole install: sending counts for a third of each write. */
        val all: Float get() = (hop - 1 + when (phase) {
            Phase.CHECKING -> 0f
            Phase.STAGING -> (frac ?: 0f) * .33f
            Phase.WAIT_LOADER -> .33f
            Phase.WRITING -> .36f + (frac ?: 0f) * .58f
            Phase.WAIT_RETURN -> .95f
            else -> 1f
        }) / hops
    }
    data class Finished(override val target: Target, val result: UpdateResult, val pkg: FirmwarePackage, val stock: FirmwarePackage?, val onStock: Boolean, val log: List<String>) : Flow
    data class Error(val message: String, override val target: Target? = null) : Flow
}

/** What an install needs from the machine it runs on. */
interface InstallHost {
    fun show(flow: Flow?)
    /** The kept package with this hash, or null. */
    suspend fun kept(sha256: String): ByteArray?
    /** Keep a package, so an interrupted install can be finished with the same bytes. */
    suspend fun keep(pkg: FirmwarePackage)
    suspend fun stock(): ByteArray
    /** Reasons not to start now, such as an almost empty battery. */
    suspend fun power(): List<Problem> = emptyList()
    /** Stay awake and running from [begin] to [end], whatever the user does. */
    fun begin() {}
    fun progress(text: String, frac: Float?) {}
    fun end() {}
    /** Simulated units want to know what they will be asked to take. */
    fun expect(pkg: FirmwarePackage) {}
    fun installed(r: InstallRecord)
    /** What this firmware had with it the last time, so that an update keeps it. */
    fun patchesOf(entryId: String): Set<PatchKind> = emptySet()
    /** An emulator that can make a live screen for a firmware nobody tried, or none. What it made is kept with [keepScreens], for [useKeptScreens]. */
    val lab: ScreenLab? get() = null
    fun keepScreens(text: String) {}
}

private val MAKING = listOf("Working out where it paints its screen", "Trying it out in Crate's emulator")
private const val PATCHED = "Crate adds this itself: the firmware's maker did not make or check it. Every patched version is tested in an emulator, only a few on a real FM-1."

/**
 * Puts firmware on the FM-1: check and ask, write, tell how it went. The same on every platform.
 * [scope] must outlive the screens: leaving one never stops a write.
 */
class Installer(private val scope: CoroutineScope, val transport: Transport, private val journal: InstallJournal, private val host: InstallHost,
    private val catalog: () -> Catalog?, private val newChip: () -> Boolean?, private val now: () -> Long, private val timing: Timing = Timing()) {
    @Volatile var flow: Flow? = null
        private set(v) { field = v; host.show(v) }
    private var job: Job? = null
    private val port = Mutex()
    /** The screen viewer and manual checks must release their link before any install can open it. */
    suspend fun inspect(block: suspend (Transport) -> Unit) = port.withLock {
        if (flow == null) block(transport)
    }
    val busy get() = flow is Flow.Running || flow is Flow.Preparing
    fun dismiss() { if (flow !is Flow.Running) { job?.cancel(); flow = null } }

    /** Check everything and ask, with the switches of [Target.patches] on. Nothing is written before [confirm]. */
    fun prepare(t: Target, get: suspend ((Long, Long?) -> Unit) -> ByteArray) = prepare(t.copy(patches = emptySet(), fromViewer = false), null, false, t.patches, get)

    /** The viewer calls this only after giving up its MIDI port. A prompt is never permission to write. */
    fun prepareScreen(offer: ScreenOffer, get: suspend ((Long, Long?) -> Unit) -> ByteArray) {
        if (flow != null) return
        val e = offer.entry
        val t = Target(e.name, e.id, e.version, e.chip, true, setOf(PatchKind.LIVE_SCREEN), fromViewer = true)
        flow = Flow.Preparing(t, "No picture. Checking the live screen patch…", null)
        job = scope.launch {
            try {
                val power = host.power()
                ensureActive()
                flow = Flow.ScreenPrompt(t, requireNotNull(e.screenPatch), power, offer.source, get)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { ensureActive(); flow = Flow.Error(e.message ?: "Could not check the live screen patch.", t) }
        }
    }

    private fun prepare(t: Target, source: ScreenSource?, resuming: Boolean, wanted: Set<PatchKind> = emptySet(), get: suspend ((Long, Long?) -> Unit) -> ByteArray) {
        if (flow is Flow.Running) return
        job?.cancel()
        flow = Flow.Preparing(t, "Getting the firmware", null)
        job = scope.launch {
            try {
                val pkg = FirmwarePackage.parse(get { n, all -> if (all != null) progress(t, n.toFloat() / all) })
                ensureActive()
                flow = Flow.Preparing(t, "Looking for your FM-1", null)
                val entry = if (t.listed) catalog()?.entries?.singleOrNull { it.id == t.entryId && it.sha256 == pkg.sha256 && it.product == pkg.product && it.version == t.version } else null
                val can = !resuming && pkg.ownLoader && entry?.sendsScreen != true
                // (a file of your own: a patch made here, or the list's when it has these very bytes)
                val available = (if (can) entry?.patches.orEmpty() else emptyList())
                    .ifEmpty { listOfNotNull((madeScreen(pkg.sha256) ?: testedScreen(pkg.sha256, pkg.product).takeIf { entry == null }).takeIf { can }) }
                val (p, portId, product) = port.withLock { probePort(transport, checkScreen = available.isNotEmpty()) }
                val id = when (p) { is Probe.Running -> p.identity; is Probe.InUpdateMode -> Identity(p.identity ?: "ota-unknown"); else -> null }
                val open = p is Probe.Running && p.open
                if (source != null && (source.release(catalog())?.screenPatch?.let { it in available } != true || product == null || product != source.product ||
                        id != source.identity || portId == null || portId != source.port))
                    throw VerifyException("The FM-1 no longer reports the firmware you confirmed, or the release changed. Nothing was written.")
                if (resuming && t.patches.isNotEmpty() && (p !is Probe.InUpdateMode || patchThatMade(pkg.sha256) == null))
                    throw VerifyException("The FM-1 is no longer waiting for this patch. Check My FM-1 again.")
                val viaStock = p is Probe.Running && !p.identity.isStock && !Preflight.isStockProduct(pkg.product) && (open || !pkg.ownLoader)
                val jedec = when (newChip()) { true -> 0xB36014; false -> 0x856014; null -> null }
                val notes = ArrayList(when (p) {
                    Probe.Multiple -> listOf(Problem(Severity.BLOCK, "multiple", MULTIPLE))
                    Probe.Silent -> listOf(Problem(Severity.BLOCK, "no-answer", "The firmware on your FM-1 does not answer. Hold OCT− while switching it on, or while plugging it in if it is on USB power. The screen stays black. Then install again: that works whatever is on it."))
                    Probe.Locked -> listOf(Problem(Severity.BLOCK, "no-answer", "Another app has the FM-1's MIDI port. Close other music and MIDI apps and installer pages, or unplug the FM-1 and plug it in again."))
                    else -> Preflight.check(if (viaStock) Identity("FM-1_015") else id, pkg, t.chip, jedec, (p as? Probe.InUpdateMode)?.mboot, open && !viaStock)
                })
                if (Preflight.isStockProduct(pkg.product) && pkg.sha256 != STOCK_SHA)
                    notes.add(Problem(Severity.BLOCK, "unverified-stock", "This file claims a stock identity. Use Back to the official V15 for a verified copy."))
                if (p is Probe.Running && !p.identity.isStock && !open && !Preflight.isStockProduct(pkg.product) && pkg.ownLoader)
                    notes.add(Problem(Severity.INFO, "direct", "One write. If the firmware on your FM-1 refuses it, nothing is written and Crate goes by way of the official V15 instead."))
                if (viaStock) {
                    notes.add(0, Problem(Severity.WARN, "via-stock", "Two writes: 1. Official V15 → 2. ${t.title}. " + (if (open) "Your FM-1 runs M-VAVE's FM1 Open, or a firmware built on it, which only makes way for the official V15." else "${t.title} comes with M-VAVE's own update loader, which the firmware on your FM-1 would refuse.") + " Crate checks V15 before replacing it with ${t.title}."))
                    if (id?.text == pkg.product) notes.add(Problem(Severity.WARN, "same-version", "The FM-1 already reports ${pkg.product}. Continue only if you intend to reinstall or update it."))
                }
                if (p is Probe.Running && !p.identity.isStock) notes.add(Problem(Severity.WARN, "leaving", "Back up sounds and songs with the current firmware's editor first. Switching firmware can erase them."))
                if (!t.listed && pkg.sha256 != STOCK_SHA) notes.add(Problem(Severity.WARN, "unlisted", "This file is not on The Firmware Hub's list, so nobody has checked it. Install it only if you trust where it came from."))
                notes += host.power()
                val stock = if (viaStock && !Preflight.blocked(notes)) {
                    flow = Flow.Preparing(t, "Getting official V15 for the first of two writes", null)
                    stockPackage()
                } else null
                ensureActive()
                val before = if (source == null && !resuming && t.entryId != null) wanted + host.patchesOf(t.entryId) else emptySet()
                // One that was tried before the app was made, and did not pass: the test here is the same one.
                val refusal = screenRefusal(pkg.sha256).takeIf { can && source == null && available.isEmpty() }
                val canMake = can && source == null && host.lab != null && available.isEmpty() && refusal == null && !Preflight.isStockProduct(pkg.product) && !Preflight.blocked(notes)
                val ready = before.fold(Flow.Confirm(t, pkg, notes, stock, id, available, portId, product, canMake, refusal)) { f, k -> f.toggled(k) }
                // A viewer has already confirmed this specific release. Never fall through to a normal install.
                if (source == null || Preflight.blocked(notes)) flow = ready else install(ready)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { ensureActive(); flow = Flow.Error(e.message ?: "Something went wrong", t) }
        }
    }
    private fun progress(t: Target, f: Float) { scope.launch { (flow as? Flow.Preparing)?.let { if (it.target == t && it.text == "Getting the firmware") flow = Flow.Preparing(t, it.text, f) } } }

    /** Whoever fetched it, only the one pinned file counts as official. */
    private suspend fun stockPackage() = FirmwarePackage.parse(host.stock()).also { if (it.sha256 != STOCK_SHA) throw VerifyException("That is not M-VAVE's official V15") }
    fun prepareStock() = prepare(Target("Official V15", Library.STOCK_ID, "15", "any", true)) { stockPackage().raw }

    /** Flip one of the switches ([Flow.Confirm.options]). */
    fun toggle(kind: PatchKind) {
        val f = flow as? Flow.Confirm ?: return
        if (!Preflight.blocked(f.problems)) flow = f.toggled(kind)
    }

    /**
     * Works out a live screen for a firmware that has none on the list, and tries it in the emulator: minutes. Then asks again, with its switch on, or says why not.
     * Nothing goes to the FM-1.
     */
    fun makeScreen() {
        val f = flow as? Flow.Confirm ?: return
        val lab = host.lab ?: return
        if (!f.canMake) return
        job?.cancel()
        val t = f.target
        flow = Flow.Preparing(t, MAKING[0], 0f)
        job = scope.launch {
            val next = try {
                val patch = makeScreenPatch(lab, t.entryId.takeIf { t.listed }, t.version, f.pkg, newChip() == true) { p ->
                    if (flow is Flow.Preparing) flow = Flow.Preparing(t, MAKING[if (p < .4f) 0 else 1], p)
                }
                keepScreen(patch, requireNotNull(patch.kept)); host.keepScreens(keptScreens)
                f.copy(available = listOf(patch), canMake = false).toggled(PatchKind.LIVE_SCREEN)
            } catch (e: CancellationException) { throw e
            } catch (e: NoScreen) { f.copy(canMake = false, noScreen = e.message)
            } catch (e: Exception) { f.copy(canMake = false, noScreen = "the emulator could not run it") }
            ensureActive()
            flow = next
        }
    }

    fun confirm() {
        val f = flow as? Flow.Prompt ?: return
        if (Preflight.blocked(f.problems)) return
        if (f is Flow.ScreenPrompt) return prepare(f.target, f.source, false, get = f.fetch)
        if (f is Flow.Confirm) install(f)
    }

    private fun install(f: Flow.Confirm) {
        try {
            val patches = f.chosen
            check(patches.map { it.kind }.toSet() == f.target.patches || f.resumes && patchThatMade(f.pkg.sha256) != null)
            check(!f.target.fromViewer || f.stock == null && f.current != null && f.portId != null)
            val target = if (patches.isEmpty()) f.target else f.target.copy(title = (listOf(f.target.title) + patches.map { it.kind.title }).joinToString(" · "))
            run(target, patches.fold(f.pkg) { p, x -> x.apply(p) }, f.stock, f.current, f.portId, f.currentProduct.takeIf { f.target.patches.isNotEmpty() })
        } catch (e: Exception) { flow = Flow.Error(e.message ?: "The patch could not be verified.", f.target) }
    }
    fun retry() {
        val f = flow as? Flow.Finished ?: return
        if (f.target.fromViewer) { if (interrupted()?.sha256 == f.pkg.sha256) resume() else dismiss(); return }
        run(f.target, f.pkg, f.stock)
    }

    /** An install the app did not see the end of: the same package finishes it. */
    fun interrupted(): JournalEntry? = journal.pending()
    fun resume() {
        val j = interrupted() ?: return
        val patches = patchesIn(j.sha256); val patch = patches.lastOrNull()
        val e = catalog()?.entries?.firstOrNull { it.sha256 == (patch?.original ?: j.sha256) }
        prepare(Target(j.title, patch?.entryId ?: e?.id ?: if (j.sha256 == STOCK_SHA) Library.STOCK_ID else null,
            patch?.version ?: e?.version, e?.chip ?: "any", e != null || j.sha256 == STOCK_SHA || patch != null, patches.map { it.kind }.toSet()), null, true) {
            host.kept(j.sha256)?.takeIf { sha256Hex(it) == j.sha256 } ?: throw VerifyException("The package of that install is no longer here. Choose the same firmware again, or the official V15")
        }
    }
    fun forgetInterrupted() = journal.clear()

    private fun run(t: Target, pkg: FirmwarePackage, stock: FirmwarePackage?, expected: Identity? = null, portId: Int? = null, product: String? = null) {
        if (flow is Flow.Running) return
        var first = stock
        var hops = if (first != null) 2 else 1
        var hop = 1; var phase = Phase.CHECKING; var text = "Starting"; var frac: Float? = null
        val log = ArrayList<String>()
        fun push() { flow = Flow.Running(t, phase, text, frac, hop, hops); host.progress(text, frac) }
        flow = Flow.Running(t, phase, text, null, hop, hops)
        job = scope.launch { port.withLock {
            try {
                host.begin()
                host.keep(pkg); stock?.let { host.keep(it) }
                val on: (UpdateEvent) -> Unit = { ev ->
                    when (ev) {
                        is UpdateEvent.PhaseChanged -> { phase = ev.phase; text = ev.text; frac = null; log += ev.text; journal.update(ev.phase, log, ev.text) }
                        is UpdateEvent.Progress -> frac = ev.done.toFloat() / ev.total
                        is UpdateEvent.Log -> log += ev.line
                    }
                    push()
                }
                fun record(id: String?, name: String, version: String?, p: FirmwarePackage) = host.installed(InstallRecord(id, name, version, p.product, p.sha256, now()))
                var onStock = false
                suspend fun byWayOf(stock: FirmwarePackage) = when (val r = Switcher(transport, stock, pkg, t.chip, timing, expected = expected, expectedPort = portId, onHop = { h, p ->
                    if (h == 2 && hop == 1) record(Library.STOCK_ID, "Official V15", "15", stock)
                    hop = h; journal.begin(p, if (h == 1) "Official V15" else t.title); host.expect(p); phase = Phase.CHECKING; frac = null
                    text = if (h == 1) "First the official V15, to switch safely. ${t.title} comes next" else "Now ${t.title}"; push()
                }, onEvent = { _, e -> on(e) }).run()) {
                    is SwitchResult.Done -> UpdateResult.Success(r.identity, r.verified)
                    is SwitchResult.StockFailed -> r.result
                    is SwitchResult.StoppedOnStock -> { onStock = r.result is UpdateResult.Refused; r.result }
                }
                var result = if (stock != null) byWayOf(stock)
                else {
                    journal.begin(pkg, t.title); host.expect(pkg)
                    UpdateSession(transport, pkg, t.chip, timing = timing, expected = expected, expectedPort = portId,
                        expectedProduct = product, exact = t.patches.isNotEmpty(), onEvent = on).run()
                }
                // A refusal stalls staging. Never start a different write on a lost link or a protocol error.
                val custom = expected != null && !expected.isStock && !expected.isLoader && !Preflight.isStockProduct(pkg.product)
                if (!t.fromViewer && stock == null && custom && result is UpdateResult.Failed && result.stagingStalled) {
                    log += result.message; text = "The FM-1 refused the direct way, so the official V15 goes first"; push()
                    result = byWayOf(stockPackage().also { first = it; hops = 2; host.keep(it) })
                }
                if (!(result is UpdateResult.Failed && result.resumable)) journal.clear()
                // Only what the unit itself confirmed goes into the history.
                if (result is UpdateResult.Success && result.verified) record(t.entryId, t.title, t.version, pkg)
                flow = Flow.Finished(t, result, pkg, if (hop == 1) first else null, onStock, log)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { flow = Flow.Error("The install stopped: ${e.message}", t)
            } finally { host.end() }
        } }
    }
}
