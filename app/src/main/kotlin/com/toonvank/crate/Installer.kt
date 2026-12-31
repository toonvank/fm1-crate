package com.toonvank.crate

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import fm1.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The phone's side of an install: where packages are kept, staying awake, and the notification. The install itself is [Installer]. */
class PhoneHost(private val c: Context, private val store: PackageStore, private val catalog: () -> Catalog?, private val hub: MidiHub, private val onPackage: (FirmwarePackage) -> Unit, private val patches: (String) -> Set<PatchKind>, private val onInstalled: (InstallRecord) -> Unit) : InstallHost {
    override val lab get() = PhoneLab.takeIf { Emulator.available }
    override fun keepScreens(text: String) = c.prefs().edit().putString("made_screens", text).apply()
    init { useKeptScreens(c.prefs().getString("made_screens", null)) }
    var flow by mutableStateOf<Flow?>(null); private set
    private val wake = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "crate:install")
    override fun show(flow: Flow?) { this.flow = flow }
    override suspend fun kept(sha256: String) = withContext(Dispatchers.IO) { store.fileFor(sha256).takeIf { it.exists() }?.readBytes() }
    override suspend fun keep(pkg: FirmwarePackage) { withContext(Dispatchers.IO) { store.import(pkg.raw) } }
    override suspend fun stock(): ByteArray = withContext(Dispatchers.IO) {
        store.download(catalog()?.stockSource ?: error("The firmware list has not been loaded yet"), STOCK_SHA, null).readBytes()
    }
    override suspend fun power(): List<Problem> {
        val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return emptyList()
        return PhonePower.check(i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1), i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
    }
    override fun begin() { hub.pause(); wake.acquire(25 * 60_000L); InstallService.start(c) }
    override fun progress(text: String, frac: Float?) = InstallService.update(c, text, frac)
    override fun end() { InstallService.stop(c); if (wake.isHeld) wake.release(); hub.resume() }
    override fun expect(pkg: FirmwarePackage) = onPackage(pkg)
    override fun installed(r: InstallRecord) = onInstalled(r)
    override fun patchesOf(entryId: String) = patches(entryId)
}

fun phoneJournal(c: Context) = InstallJournal(File(c.filesDir, "install.json"))
