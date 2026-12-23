package com.toonvank.crate

import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import fm1.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Official V15's SHA-256. "Back to official" accepts only this file, whatever the list says. */
const val STOCK_SHA = "db1642b2b6fa5c2cccb11ffd13878068bb28601678d3644049f99dc40e7edb8a"

/** What to install. [entry] is null for a file from the phone and for the official firmware. */
data class Target(val title: String, val entryId: String?, val version: String?, val chip: String, val listed: Boolean)

sealed interface Flow {
    val target: Target?
    data class Preparing(override val target: Target, val text: String, val frac: Float?) : Flow
    /** [stock]: the unit runs another custom firmware, so V15 goes on first. */
    data class Confirm(override val target: Target, val pkg: FirmwarePackage, val problems: List<Problem>, val stock: FirmwarePackage?) : Flow
    data class Running(override val target: Target, val phase: Phase, val text: String, val frac: Float?, val hop: Int, val hops: Int) : Flow
    data class Finished(override val target: Target, val result: UpdateResult, val pkg: FirmwarePackage, val stock: FirmwarePackage?, val onStock: Boolean, val log: List<String>) : Flow
    data class Error(val message: String, override val target: Target? = null) : Flow
}

/** Puts firmware on the FM-1. The protocol and its safety rules are FM-1 Conduit's (GPL-3.0). */
class Installer(private val c: Context, val transport: Transport, private val store: PackageStore, private val catalog: () -> Catalog?, private val newChip: () -> Boolean?,
    private val onPackage: (FirmwarePackage) -> Unit, private val onInstalled: (InstallRecord) -> Unit) {
    private val journal = InstallJournal(File(c.filesDir, "install.json"))
    var flow by mutableStateOf<Flow?>(null); private set
    private var job: Job? = null
    val busy get() = flow is Flow.Running || flow is Flow.Preparing
    fun dismiss() { if (flow !is Flow.Running) { job?.cancel(); flow = null } }
    fun fail(message: String) { flow = Flow.Error(message) }

    /** Check everything and ask. Nothing is written before [confirm]. */
    fun prepare(t: Target, get: ((Long, Long?) -> Unit) -> File) {
        if (flow is Flow.Running) return
        job?.cancel()
        flow = Flow.Preparing(t, "Getting the firmware", null)
        job = AppScope.scope.launch {
            try {
                val pkg = withContext(Dispatchers.IO) { FirmwarePackage.parse(get { n, all -> if (all != null) progress(t, n.toFloat() / all) }.readBytes()) }
                flow = Flow.Preparing(t, "Looking for your FM-1", null)
                val p = probeDevice(transport)
                val id = when (p) { is Probe.Running -> p.identity; is Probe.InUpdateMode -> Identity(p.identity ?: "ota-unknown"); else -> null }
                val viaStock = p is Probe.Running && !p.identity.isStock && !Preflight.isStockProduct(pkg.product) && !p.identity.text.startsWith("FM-1_8")
                val stock = if (viaStock) { flow = Flow.Preparing(t, "Getting the official V15", null); withContext(Dispatchers.IO) { FirmwarePackage.parse(stockFile { _, _ -> }.readBytes()) } } else null
                val jedec = when (newChip()) { true -> 0xB36014; false -> 0x856014; null -> null }
                val notes = ArrayList(Preflight.check(if (viaStock) Identity("FM-1_015") else id, pkg, t.chip, jedec, (p as? Probe.InUpdateMode)?.mboot))
                if (viaStock) {
                    notes.add(0, Problem(Severity.WARN, "leaving", "Sounds and songs you saved in the firmware that is on it now may be lost. Back them up with its own editor first."))
                    notes.add(Problem(Severity.INFO, "via-stock", "Your FM-1 gets the official V15 first, then ${t.title}: two writes. Installing one custom firmware straight over another has left units stuck."))
                }
                if (!t.listed && pkg.sha256 != STOCK_SHA) notes.add(Problem(Severity.WARN, "unlisted", "This file is not on The Firmware Hub's list, so nobody has checked it. Install it only if you trust where it came from."))
                flow = Flow.Confirm(t, pkg, notes + battery(), stock)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { flow = Flow.Error(e.message ?: "Something went wrong", t) }
        }
    }
    private fun progress(t: Target, f: Float) { AppScope.scope.launch { if ((flow as? Flow.Preparing)?.target == t) flow = Flow.Preparing(t, "Getting the firmware", f) } }

    fun stockFile(progress: (Long, Long?) -> Unit): File {
        val s = catalog()?.stockSource ?: error("The firmware list has not been loaded yet")
        return store.download(s, STOCK_SHA, null, progress)
    }
    fun prepareStock() = prepare(Target("Official V15", Library.STOCK_ID, "15", "any", true), ::stockFile)

    fun confirm() { val f = flow as? Flow.Confirm ?: return; if (!Preflight.blocked(f.problems)) run(f.target, f.pkg, f.stock) }
    fun retry() { val f = flow as? Flow.Finished ?: return; run(f.target, f.pkg, f.stock) }

    /** An install the app did not see the end of: the same package finishes it. */
    fun interrupted(): JournalEntry? = journal.pending()?.takeIf { store.has(it.sha256) }
    fun resume() {
        val j = interrupted() ?: return
        val e = catalog()?.entries?.firstOrNull { it.sha256 == j.sha256 }
        prepare(Target(j.title, e?.id ?: if (j.sha256 == STOCK_SHA) Library.STOCK_ID else null, e?.version, e?.chip ?: "any", e != null || j.sha256 == STOCK_SHA)) { store.fileFor(j.sha256) }
    }
    fun forgetInterrupted() = journal.clear()

    private fun battery(): List<Problem> {
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return emptyList()
        return PhonePower.check(i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1), i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
    }

    private fun run(t: Target, pkg: FirmwarePackage, stock: FirmwarePackage?) {
        if (flow is Flow.Running) return
        val hops = if (stock != null) 2 else 1
        var hop = 1; var phase = Phase.CHECKING; var text = "Starting"; var frac: Float? = null
        val log = ArrayList<String>()
        fun push() { flow = Flow.Running(t, phase, text, frac, hop, hops); InstallService.update(c, text, frac) }
        flow = Flow.Running(t, phase, text, null, hop, hops)
        val wake = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "crate:install")
        job = AppScope.scope.launch {
            try {
                wake.acquire(25 * 60_000L); InstallService.start(c)
                withContext(Dispatchers.IO) { store.import(pkg.raw); stock?.let { store.import(it.raw) } }
                val on: (UpdateEvent) -> Unit = { ev ->
                    when (ev) {
                        is UpdateEvent.PhaseChanged -> { phase = ev.phase; text = ev.text; frac = null; log += ev.text; journal.update(ev.phase, log, ev.text) }
                        is UpdateEvent.Progress -> frac = ev.done.toFloat() / ev.total
                        is UpdateEvent.Log -> log += ev.line
                    }
                    push()
                }
                fun record(id: String?, name: String, version: String?, p: FirmwarePackage) = onInstalled(InstallRecord(id, name, version, p.product, p.sha256, System.currentTimeMillis()))
                var onStock = false
                val result = if (stock == null) { journal.begin(pkg, t.title); onPackage(pkg); UpdateSession(transport, pkg, t.chip, onEvent = on).run() }
                else when (val r = Switcher(transport, stock, pkg, t.chip, onHop = { h, p ->
                    if (h == 2 && hop == 1) record(Library.STOCK_ID, "Official V15", "15", stock)
                    hop = h; journal.begin(p, if (h == 1) "Official V15" else t.title); onPackage(p); phase = Phase.CHECKING; frac = null
                    text = if (h == 1) "First the official V15" else "Now ${t.title}"; push()
                }, onEvent = { _, e -> on(e) }).run()) {
                    is SwitchResult.Done -> UpdateResult.Success(r.identity, r.verified)
                    is SwitchResult.StockFailed -> r.result
                    is SwitchResult.StoppedOnStock -> { onStock = true; r.result }
                }
                if (!(result is UpdateResult.Failed && result.resumable)) journal.clear()
                // Only what the unit itself confirmed goes into the history.
                if (result is UpdateResult.Success && result.verified) record(t.entryId, t.title, t.version, pkg)
                flow = Flow.Finished(t, result, pkg, if (hop == 1) stock else null, onStock, log)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { flow = Flow.Error("The install stopped: ${e.message}", t)
            } finally { InstallService.stop(c); if (wake.isHeld) wake.release() }
        }
    }
}
