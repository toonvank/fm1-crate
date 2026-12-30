package fm1.core

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/** Official V15's SHA-256. "Back to official" accepts only this file, whatever the list says. */
const val STOCK_SHA = "db1642b2b6fa5c2cccb11ffd13878068bb28601678d3644049f99dc40e7edb8a"

/** What to install. [entryId] is null for a file of the user's own. [listed]: it is on the hub's list. */
data class Target(val title: String, val entryId: String?, val version: String?, val chip: String, val listed: Boolean)

/** Where an install stands, for the screen. */
sealed interface Flow {
    val target: Target?
    data class Preparing(override val target: Target, val text: String, val frac: Float?) : Flow
    /** [stock]: the unit runs another custom firmware, so V15 goes on first. */
    data class Confirm(override val target: Target, val pkg: FirmwarePackage, val problems: List<Problem>, val stock: FirmwarePackage?, val current: Identity?) : Flow {
        val action get() = if (stock == null) "Install on my FM-1" else "Install both steps"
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
}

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

    /** Check everything and ask. Nothing is written before [confirm]. */
    fun prepare(t: Target, get: suspend ((Long, Long?) -> Unit) -> ByteArray) {
        if (flow is Flow.Running) return
        job?.cancel()
        flow = Flow.Preparing(t, "Getting the firmware", null)
        job = scope.launch {
            try {
                val pkg = FirmwarePackage.parse(get { n, all -> if (all != null) progress(t, n.toFloat() / all) })
                flow = Flow.Preparing(t, "Looking for your FM-1", null)
                val p = port.withLock { probeDevice(transport) }
                val id = when (p) { is Probe.Running -> p.identity; is Probe.InUpdateMode -> Identity(p.identity ?: "ota-unknown"); else -> null }
                val viaStock = p is Probe.Running && !p.identity.isStock && !Preflight.isStockProduct(pkg.product) && !p.identity.text.startsWith("FM-1_8")
                val jedec = when (newChip()) { true -> 0xB36014; false -> 0x856014; null -> null }
                val notes = ArrayList(when (p) {
                    Probe.Multiple -> listOf(Problem(Severity.BLOCK, "multiple", MULTIPLE))
                    Probe.Silent -> listOf(Problem(Severity.BLOCK, "no-answer", "A MIDI port was found but did not answer as an FM-1. Close other MIDI apps and check My FM-1."))
                    else -> Preflight.check(if (viaStock) Identity("FM-1_015") else id, pkg, t.chip, jedec, (p as? Probe.InUpdateMode)?.mboot)
                })
                if (Preflight.isStockProduct(pkg.product) && pkg.sha256 != STOCK_SHA)
                    notes.add(Problem(Severity.BLOCK, "unverified-stock", "This file claims a stock identity. Use Back to the official V15 for a verified copy."))
                if (viaStock) {
                    notes.add(0, Problem(Severity.WARN, "via-stock", "Two writes: 1. Official V15 → 2. ${t.title}. Switching directly between custom firmwares can leave the FM-1 stuck. Crate checks V15 before replacing it with ${t.title}."))
                    if (id?.text == pkg.product) notes.add(Problem(Severity.WARN, "same-version", "The FM-1 already reports ${pkg.product}. Continue only if you intend to reinstall or update it."))
                }
                if (p is Probe.Running && !p.identity.isStock) notes.add(Problem(Severity.WARN, "leaving", "Back up sounds and songs with the current firmware's editor first. Switching firmware can erase them."))
                if (!t.listed && pkg.sha256 != STOCK_SHA) notes.add(Problem(Severity.WARN, "unlisted", "This file is not on The Firmware Hub's list, so nobody has checked it. Install it only if you trust where it came from."))
                notes += host.power()
                val stock = if (viaStock && !Preflight.blocked(notes)) {
                    flow = Flow.Preparing(t, "Getting official V15 for the first of two writes", null)
                    stockPackage()
                } else null
                flow = Flow.Confirm(t, pkg, notes, stock, id)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { flow = Flow.Error(e.message ?: "Something went wrong", t) }
        }
    }
    private fun progress(t: Target, f: Float) { scope.launch { (flow as? Flow.Preparing)?.let { if (it.target == t && it.text == "Getting the firmware") flow = Flow.Preparing(t, it.text, f) } } }

    /** Whoever fetched it, only the one pinned file counts as official. */
    private suspend fun stockPackage() = FirmwarePackage.parse(host.stock()).also { if (it.sha256 != STOCK_SHA) throw VerifyException("That is not M-VAVE's official V15") }
    fun prepareStock() = prepare(Target("Official V15", Library.STOCK_ID, "15", "any", true)) { stockPackage().raw }

    fun confirm() { val f = flow as? Flow.Confirm ?: return; if (!Preflight.blocked(f.problems)) run(f.target, f.pkg, f.stock, f.current) }
    fun retry() { val f = flow as? Flow.Finished ?: return; run(f.target, f.pkg, f.stock) }

    /** An install the app did not see the end of: the same package finishes it. */
    fun interrupted(): JournalEntry? = journal.pending()
    fun resume() {
        val j = interrupted() ?: return
        val e = catalog()?.entries?.firstOrNull { it.sha256 == j.sha256 }
        prepare(Target(j.title, e?.id ?: if (j.sha256 == STOCK_SHA) Library.STOCK_ID else null, e?.version, e?.chip ?: "any", e != null || j.sha256 == STOCK_SHA)) {
            host.kept(j.sha256)?.takeIf { sha256Hex(it) == j.sha256 } ?: throw VerifyException("The package of that install is no longer here. Choose the same firmware again, or the official V15")
        }
    }
    fun forgetInterrupted() = journal.clear()

    private fun run(t: Target, pkg: FirmwarePackage, stock: FirmwarePackage?, expected: Identity? = null) {
        if (flow is Flow.Running) return
        val hops = if (stock != null) 2 else 1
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
                val result = if (stock == null) { journal.begin(pkg, t.title); host.expect(pkg); UpdateSession(transport, pkg, t.chip, timing = timing, expected = expected, onEvent = on).run() }
                else when (val r = Switcher(transport, stock, pkg, t.chip, timing, expected = expected, onHop = { h, p ->
                    if (h == 2 && hop == 1) record(Library.STOCK_ID, "Official V15", "15", stock)
                    hop = h; journal.begin(p, if (h == 1) "Official V15" else t.title); host.expect(p); phase = Phase.CHECKING; frac = null
                    text = if (h == 1) "First the official V15, to switch safely. ${t.title} comes next" else "Now ${t.title}"; push()
                }, onEvent = { _, e -> on(e) }).run()) {
                    is SwitchResult.Done -> UpdateResult.Success(r.identity, r.verified)
                    is SwitchResult.StockFailed -> r.result
                    is SwitchResult.StoppedOnStock -> { onStock = r.result is UpdateResult.Refused; r.result }
                }
                if (!(result is UpdateResult.Failed && result.resumable)) journal.clear()
                // Only what the unit itself confirmed goes into the history.
                if (result is UpdateResult.Success && result.verified) record(t.entryId, t.title, t.version, pkg)
                flow = Flow.Finished(t, result, pkg, if (hop == 1) stock else null, onStock, log)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { flow = Flow.Error("The install stopped: ${e.message}", t)
            } finally { host.end() }
        } }
    }
}
