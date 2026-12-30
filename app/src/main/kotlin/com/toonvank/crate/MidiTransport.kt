package com.toonvank.crate

import android.content.Context
import android.hardware.usb.UsbDevice
import android.media.midi.*
import android.os.Handler
import android.os.Looper
import fm1.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/** A MIDI device that is open. Android gives each of its inputs to one writer only, so all of Crate shares this one. The last to close it closes the device. */
class OpenMidi(private val device: MidiDevice, private val last: () -> Unit) {
    private val inputs = HashMap<Int, MidiInputPort>()
    private var users = 1
    fun input(n: Int): MidiInputPort? = synchronized(this) { inputs[n] ?: device.openInputPort(n)?.also { inputs[n] = it } }
    fun output(n: Int): MidiOutputPort? = device.openOutputPort(n)
    fun share(): Boolean = synchronized(this) { (users > 0).also { if (it) users++ } }
    fun close() {
        synchronized(this) { if (--users != 0) return; inputs.values.forEach { runCatching { it.close() } } }
        runCatching { device.close() }; last()
    }
}

/** [Transport] over android.media.midi (USB-MIDI host). The unit re-enumerates during an update; we re-scan. */
class MidiTransport(context: Context) : Transport {
    private val mm = context.getSystemService(Context.MIDI_SERVICE) as MidiManager
    private val prefs = context.getSharedPreferences("midi", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    val devices = MutableStateFlow<List<Pair<MidiDeviceInfo, DeviceDesc>>>(emptyList())
    /** Every MIDI device, also keyboards, apps, and what is connected over Bluetooth. For [MidiHub]. */
    val all = MutableStateFlow<List<MidiDeviceInfo>>(emptyList())
    private val links = ConcurrentHashMap<Int, MidiLink>()
    private val held = ConcurrentHashMap<Int, OpenMidi>()
    private val opening = Mutex()

    init {
        refresh()
        mm.registerDeviceCallback(object : MidiManager.DeviceCallback() {
            override fun onDeviceAdded(info: MidiDeviceInfo) = refresh()
            override fun onDeviceRemoved(info: MidiDeviceInfo) { links.remove(info.id)?.markLost(); refresh() }
        }, main)
    }

    @Suppress("DEPRECATION")
    fun describe(info: MidiDeviceInfo): DeviceDesc {
        val p = info.properties
        val name = p.getString(MidiDeviceInfo.PROPERTY_NAME) ?: p.getString(MidiDeviceInfo.PROPERTY_PRODUCT) ?: "?"
        val usb = runCatching { p.getParcelable<UsbDevice>(MidiDeviceInfo.PROPERTY_USB_DEVICE) }.getOrNull()
        return DeviceDesc(name, usb?.vendorId, usb?.productId, info.id, prefs.getBoolean("fm1:$name", false))
    }

    override fun learned(d: DeviceDesc) {
        if (d.name.isBlank() || d.name == "?") return
        prefs.edit().putBoolean("fm1:${d.name}", true).apply()
        refresh()
    }

    @Suppress("DEPRECATION")
    fun refresh() { val now = mm.devices.toList(); all.value = now; devices.value = now.filter { it.type == MidiDeviceInfo.TYPE_USB && it.inputPortCount > 0 && it.outputPortCount > 0 }.map { it to describe(it) } }

    override suspend fun list(): List<DeviceDesc> = devices.value.map { it.second }

    override suspend fun present(match: (DeviceDesc) -> Boolean): DeviceDesc? = devices.value.firstOrNull { match(it.second) }?.second

    override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? = withTimeoutOrNull(timeoutMs) {
        var link: SysexLink? = null
        while (link == null) {
            refresh()
            val cand = devices.value.firstOrNull { match(it.second) }
            if (cand != null) link = openInfo(cand.first)
            if (link == null) delay(250)
        }
        link
    }

    /** Opens a device, or shares the one that is open. Null if that does not work. Everyone closes what they got here. */
    suspend fun hold(info: MidiDeviceInfo): OpenMidi? = opening.withLock {
        held[info.id]?.takeIf { it.share() } ?: run {
            // If we were cancelled while the system was opening it, close the late device instead of leaking it.
            val dev: MidiDevice? = withTimeoutOrNull(5000) { suspendCancellableCoroutine { c -> mm.openDevice(info, { d -> c.resume(d) { _ -> d?.close() } }, main) } }
            var mine: OpenMidi? = null
            dev?.let { d -> OpenMidi(d) { held.remove(info.id, mine) } }?.also { mine = it; held[info.id] = it }
        }
    }

    /** Null if the device cannot be opened (already gone after a re-enumeration, busy, ...): the caller retries. */
    private suspend fun openInfo(info: MidiDeviceInfo): SysexLink? = try {
        val dev = hold(info)
        if (dev == null) null else {
            val inPort = dev.input(0)
            val outPort = dev.output(0)
            if (inPort == null || outPort == null) { runCatching { outPort?.close() }; dev.close(); null }
            else MidiLink(dev, inPort, outPort, describe(info)) { links.remove(info.id) }.also { links[info.id] = it }
        }
    } catch (e: CancellationException) { throw e
    } catch (e: Exception) { refresh(); null }

    /** Descriptions of everything attached, for the UI/log. */
    fun describeAll(): List<DeviceDesc> = devices.value.map { it.second }
}

class MidiLink(private val device: OpenMidi, private val inPort: MidiInputPort, private val outPort: MidiOutputPort, override val desc: DeviceDesc, private val onClose: () -> Unit) : SysexLink {
    private val rx = Channel<ByteArray>(Channel.UNLIMITED)
    private val lostSig = CompletableDeferred<Unit>()
    @Volatile private var lost = false
    private val buf = ByteArrayOutputStream()
    private var inSysex = false

    init {
        outPort.connect(object : MidiReceiver() {
            override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                for (i in offset until offset + count) {
                    val b = msg[i].toInt() and 0xFF
                    when {
                        b == 0xF0 -> { buf.reset(); buf.write(b); inSysex = true }
                        inSysex && b == 0xF7 -> { buf.write(b); rx.trySend(buf.toByteArray()); inSysex = false }
                        b >= 0xF8 -> {}                       // real-time bytes may interleave; drop them
                        inSysex && b < 0x80 -> buf.write(b)
                        else -> inSysex = false               // any other status byte aborts the SysEx
                    }
                }
            }
        })
    }

    fun markLost() { lost = true; lostSig.complete(Unit) }

    override suspend fun send(message: ByteArray) {
        if (lost) throw LinkLost()
        val chunk = minOf(inPort.maxMessageSize, 960).coerceAtLeast(16)
        try {
            withContext(Dispatchers.IO) {
                var o = 0
                while (o < message.size) { val n = minOf(chunk, message.size - o); inPort.send(message, o, n); o += n }
            }
        } catch (e: java.io.IOException) { markLost(); throw LinkLost("USB write failed: ${e.message}") }
    }

    override suspend fun receive(timeoutMs: Long): ByteArray? {
        rx.tryReceive().getOrNull()?.let { return it }
        if (lost) throw LinkLost()
        val got = withTimeoutOrNull(timeoutMs) { select<ByteArray?> { rx.onReceive { it }; lostSig.onAwait { null } } }
        if (got != null) return got
        if (lost) throw LinkLost()
        return null
    }

    private var closed = false
    override fun close() { if (closed) return; closed = true; onClose(); runCatching { outPort.close() }; device.close() }
}
