@file:OptIn(ExperimentalLayoutApi::class)

package com.toonvank.crate

import android.Manifest
import android.content.Context
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fm1.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Passes what one MIDI device plays on to others, such as a keyboard to the FM-1. Opens only the devices of a route that is on. */
class MidiHub(private val c: Context, private val midi: MidiTransport, private val scope: CoroutineScope) {
    class Socket(val key: String, val label: String, val info: MidiDeviceInfo, val port: Int)
    private class In(val socket: Socket, val device: OpenMidi, val port: MidiOutputPort)
    private class Out(val socket: Socket, val device: OpenMidi, val port: MidiInputPort)

    var sources by mutableStateOf(emptyList<Socket>()); private set
    var targets by mutableStateOf(emptyList<Socket>()); private set
    var routes by mutableStateOf(MidiRoute.parse(c.prefs().getString("routes", null))); private set
    var on by mutableStateOf(c.prefs().getBoolean("routing", true)); private set
    /** What each source played last. */
    val heard = mutableStateMapOf<String, String>()
    var trouble by mutableStateOf<String?>(null); private set

    private val lock = Any()                  // the notes arrive on threads of their own
    private val ins = HashMap<String, In>()
    private val outs = HashMap<String, Out>()
    private val router = MidiRouter(SystemClock::elapsedRealtime) { to, m -> outs[to]?.let { o -> runCatching { o.port.send(m, 0, m.size) } } }
    private var pauses = 0
    private var gone = false
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private var ending: Job? = null
    private var told: String? = null

    init {
        scope.launch { midi.all.collect { look(it); changed.trySend(Unit) } }
        scope.launch { for (x in changed) settle() }
    }

    private fun look(all: List<MidiDeviceInfo>) {
        fun sockets(type: Int): List<Socket> {
            val ports = all.flatMap { d -> d.ports.filter { it.type == type }.map { d to it } }
            fun label(p: Pair<MidiDeviceInfo, MidiDeviceInfo.PortInfo>): String {
                val (d, port) = p
                val name = d.properties.getString(MidiDeviceInfo.PROPERTY_PRODUCT)?.takeIf { it.isNotBlank() } ?: midi.describe(d).name
                return if (d.ports.count { it.type == type } == 1) name else "$name: ${port.name?.takeIf { it.isNotBlank() } ?: (port.portNumber + 1)}"
            }
            // An FM-1 that waits for firmware gets no notes.
            return routeKeys(ports.filterNot { midi.describe(it.first).isLoader }) { if (midi.describe(it.first).looksLikeFm1()) ROUTE_FM1 else label(it) }
                .map { (key, p) -> Socket(key, if (key == ROUTE_FM1) "FM-1" else if (key.startsWith("$ROUTE_FM1 #")) "FM-1 " + key.substringAfter(' ') else key, p.first, p.second.portNumber) }
        }
        sources = sockets(MidiDeviceInfo.PortInfo.TYPE_OUTPUT); targets = sockets(MidiDeviceInfo.PortInfo.TYPE_INPUT)
        heard.keys.retainAll(sources.map { it.key }.toSet())
    }
    /** Where [s] can play. Never back into itself. */
    fun targetsFor(s: Socket) = targets.filter { it.info.id != s.info.id }.sortedBy { !it.key.startsWith(ROUTE_FM1) }
    fun route(s: Socket) = routes[s.key] ?: MidiRoute(s.key)
    fun plays(s: Socket, t: Socket) = on && t.key in route(s).to
    /** After Stop, a tap on what was chosen starts it again. */
    fun toggle(s: Socket, t: Socket) { val r = route(s); if (!on && t.key in r.to) turn(true) else set(r.copy(to = if (t.key in r.to) r.to - t.key else r.to + t.key)) }
    fun set(r: MidiRoute) {
        routes = if (r.to.isEmpty() && r.hear == null && r.send == null) routes - r.from else routes + (r.from to r)
        c.prefs().edit().putString("routes", MidiRoute.text(routes)).apply(); trouble = null
        if (r.to.isNotEmpty() && !on) turn(true) else changed.trySend(Unit)
    }
    fun turn(v: Boolean) { on = v; c.prefs().edit().putBoolean("routing", v).apply(); trouble = null; if (!v) closeAll(); changed.trySend(Unit) }
    fun away(v: Boolean) { gone = v; if (v) closeAll(); changed.trySend(Unit) }

    /** From here on nothing of ours reaches a device, until [resume]. An install starts with this. */
    fun pause() { pauses++; closeAll() }
    fun resume() { pauses--; changed.trySend(Unit) }

    private fun wanted(): Map<String, MidiRoute> {
        if (!on || gone || pauses > 0) return emptyMap()
        return sources.mapNotNull { s ->
            val r = routes[s.key] ?: return@mapNotNull null
            val to = r.to.intersect(targetsFor(s).map { it.key }.toSet())
            if (to.isEmpty()) null else s.key to r.copy(to = to)
        }.toMap()
    }
    private fun closeAll() = synchronized(lock) {
        router.set(emptyMap())                // ends the notes that sound, so before the ports close
        ins.values.forEach(::close); ins.clear(); outs.values.forEach { it.device.close() }; outs.clear()
    }
    private fun close(i: In) { runCatching { i.port.close() }; i.device.close() }

    private suspend fun settle() {
        val want = wanted()
        val from = sources.filter { it.key in want }; val to = targets.filter { t -> want.values.any { t.key in it.to } }
        synchronized(lock) {
            fun same(a: Socket, l: List<Socket>) = l.any { it.key == a.key && it.info.id == a.info.id && it.port == a.port }
            val oldIn = ins.values.filterNot { same(it.socket, from) }; val oldOut = outs.values.filterNot { same(it.socket, to) }
            val lost = oldIn.map { it.socket.key } + oldOut.map { it.socket.key }
            router.set(want.filterKeys { it in ins && it !in lost }.mapValues { (_, r) -> r.copy(to = r.to.filter { it in outs && it !in lost }.toSet()) })
            for (i in oldIn) { ins.remove(i.socket.key); close(i) }
            for (o in oldOut) { outs.remove(o.socket.key); o.device.close() }
        }
        val busy = ArrayList<String>()
        for (t in to) if (t.key !in outs) {
            val d = midi.hold(t.info); val p = d?.input(t.port)
            if (p == null) { d?.close(); busy += t.label } else synchronized(lock) { outs[t.key] = Out(t, d, p) }
        }
        for (s in from) if (s.key !in ins) {
            val d = midi.hold(s.info); val p = d?.output(s.port)
            if (p == null) { d?.close(); busy += s.label; continue }
            val cut = MidiCutter { m -> synchronized(lock) { router.heard(s.key, m) }; midiText(m)?.let { heard[s.key] = it } }
            p.connect(object : MidiReceiver() {
                override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) { for (i in offset until offset + count) cut.take(msg[i].toInt()) }
            })
            synchronized(lock) { ins[s.key] = In(s, d, p) }
        }
        // Opening takes a moment, in which an install may have started or a device may have left.
        val ready = wanted().filterKeys { it in ins }.mapValues { (_, r) -> r.copy(to = r.to.intersect(outs.keys)) }.filterValues { it.to.isNotEmpty() }
        synchronized(lock) { router.set(ready) }
        if (ready.keys != want.keys || ready.values.map { it.to } != want.values.map { it.to }) {
            if (busy.isNotEmpty()) trouble = "${busy.joinToString(" and ")} did not open. Close other MIDI apps, then turn this off and on."
        } else trouble = null
        val text = ready.values.joinToString("\n") { r -> "${name(r.from)} plays ${r.to.joinToString(", ", transform = ::name)}" }
        if (text.isNotEmpty()) { ending?.cancel(); ending = null; if (text != told) { told = text; MidiService.start(c, text) } }
        // The FM-1 leaves for a while when it gets other firmware. That does not end it.
        else if (told != null && ending == null) ending = scope.launch { if (on && !gone) delay(120_000); told = null; MidiService.stop(c); ending = null }
    }
    private fun name(key: String) = (sources + targets).firstOrNull { it.key == key }?.label ?: key
}

@Composable
fun MidiPanel(hub: MidiHub) {
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val shown = hub.sources.sortedBy { it.key.startsWith(ROUTE_FM1) }.filter { hub.targetsFor(it).isNotEmpty() }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("MIDI routing", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            if (hub.routes.any { it.value.to.isNotEmpty() }) Switch(hub.on, hub::turn)
        }
        if (shown.isEmpty()) Text("Play your FM-1 from another keyboard, pads or a sequencer. Connect both to this phone, with a USB hub for example.", style = MaterialTheme.typography.bodyMedium)
        else Text("Choose what each device plays. It keeps going with the screen off.", style = MaterialTheme.typography.bodyMedium)
        for (s in shown) key(s.key) {
            val r = hub.route(s)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(s.label, style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (t in hub.targetsFor(s)) FilterChip(hub.plays(s, t), {
                        if (!hub.plays(s, t) && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                        hub.toggle(s, t)
                    }, { Text("Plays ${t.label}") })
                }
                if (hub.on && r.to.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Channel("From: ", "all channels", r.hear) { hub.set(hub.route(s).copy(hear = it)) }
                    Channel("To: ", "same channel", r.send) { hub.set(hub.route(s).copy(send = it)) }
                }
                if (hub.on && r.to.isNotEmpty()) Text(hub.heard[s.key] ?: "Play something to test it", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        hub.trouble?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun Channel(before: String, none: String, value: Int?, set: (Int?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }, contentPadding = PaddingValues(horizontal = 4.dp)) { Text(before + (value?.let { "channel $it" } ?: none)); Icon(Icons.Rounded.ArrowDropDown, null) }
        DropdownMenu(open, { open = false }) {
            for (n in listOf(null) + (1..16)) DropdownMenuItem({ Text(n?.let { "Channel $it" } ?: none.replaceFirstChar(Char::uppercase)) }, { open = false; set(n) })
        }
    }
}
