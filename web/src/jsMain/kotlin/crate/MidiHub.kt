package crate

import androidx.compose.runtime.*
import fm1.core.*
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.selected
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text
import org.khronos.webgl.Uint8Array
import org.khronos.webgl.get
import kotlin.js.Promise

/**
 * Passes what one MIDI device plays on to others, such as a keyboard to the FM-1. Opens only the devices of a route that is on.
 * Of several pages with Crate one does this, or every note would sound twice; and all of them stay silent while one writes firmware.
 */
class MidiHub(private val midi: WebMidi, scope: CoroutineScope) {
    private class In(val port: Any, val hear: (dynamic) -> Unit)
    var sockets by mutableStateOf(WebMidi.Sockets()); private set
    var routes by mutableStateOf(MidiRoute.parse(Prefs["routes"])); private set
    var on by mutableStateOf(Prefs["routing"] != "0"); private set
    val heard = mutableStateMapOf<String, String>()
    var trouble by mutableStateOf<String?>(null); private set
    /** Another page with Crate passes the notes on. */
    var elsewhere by mutableStateOf(false); private set

    private val ins = HashMap<String, In>()
    private val outs = HashMap<String, Any>()
    private val router = MidiRouter(::now) { to, m -> outs[to]?.let { o -> runCatching { o.asDynamic().send(Uint8Array(m.js().unsafeCast<Array<Byte>>())) } } }
    private var pauses = 0
    private val changed = Channel<Unit>(Channel.CONFLATED)

    private val locks: dynamic = window.navigator.asDynamic().locks
    private val pages: dynamic = runCatching { js("new BroadcastChannel('crate')") }.getOrNull()
    private var turn: (() -> Unit)? = null
    private var asked = false
    private var installing: (() -> Unit)? = null

    init {
        scope.launch { midi.sockets.collect { sockets = it; heard.keys.retainAll(it.sources.map { s -> s.key }.toSet()); changed.trySend(Unit) } }
        scope.launch { for (x in changed) runCatching { settle() }.onFailure { trouble = it.message } }
        pauseForInstall()
        if (pages != null) pages.onmessage = { e: dynamic -> if (e.data == "install") pauseForInstall() }
    }

    fun targetsFor(s: WebMidi.Socket) = sockets.targets.filter { it.device != s.device }.sortedBy { it.device != ROUTE_FM1 }
    fun route(s: WebMidi.Socket) = routes[s.key] ?: MidiRoute(s.key)
    fun plays(s: WebMidi.Socket, t: WebMidi.Socket) = on && t.key in route(s).to
    /** After Stop, a tap on what was chosen starts it again. */
    fun toggle(s: WebMidi.Socket, t: WebMidi.Socket) { val r = route(s); if (!on && t.key in r.to) turn(true) else set(r.copy(to = if (t.key in r.to) r.to - t.key else r.to + t.key)) }
    fun set(r: MidiRoute) {
        routes = if (r.to.isEmpty() && r.hear == null && r.send == null) routes - r.from else routes + (r.from to r)
        Prefs["routes"] = MidiRoute.text(routes); trouble = null
        if (r.to.isNotEmpty() && !on) turn(true) else changed.trySend(Unit)
    }
    fun turn(v: Boolean) { on = v; Prefs["routing"] = if (v) null else "0"; trouble = null; if (!v) closeAll(); changed.trySend(Unit) }

    /** From here on no page of ours sends a note, until [installed]. If this page dies, the browser ends the lock. */
    fun install() {
        pauses++; closeAll()
        if (locks != null) locks.request("crate-install") { _: dynamic -> Promise<Unit> { done, _ -> installing = { done(Unit) }; if (pauses == 0) installed() } }
        pages?.postMessage("install")
    }
    fun installed() { installing?.invoke(); installing = null; if (pauses > 0) pauses--; changed.trySend(Unit) }
    private fun pauseForInstall() {
        if (locks == null) return
        pauses++; closeAll()
        locks.request("crate-install", js("({mode:'shared'})")) { _: dynamic -> pauses--; changed.trySend(Unit); null }
    }

    /** This page's turn to pass notes on. The next one gets it when this page closes. */
    private fun myTurn(): Boolean {
        if (turn != null || locks == null) return true
        if (!asked) {
            asked = true
            locks.request("crate-routes") { _: dynamic -> Promise<Unit> { done, _ -> turn = { done(Unit) }; changed.trySend(Unit) } }
            window.setTimeout({ elsewhere = asked && turn == null }, 400)
        }
        return false
    }

    private fun wanted(): Map<String, MidiRoute> {
        if (!on || pauses > 0) return emptyMap()
        return sockets.sources.mapNotNull { s ->
            val r = routes[s.key] ?: return@mapNotNull null
            val to = r.to.intersect(targetsFor(s).map { it.key }.toSet())
            if (to.isEmpty()) null else s.key to r.copy(to = to)
        }.toMap()
    }
    private fun closeAll() { router.set(emptyMap()); ins.values.forEach(::close); ins.clear(); outs.values.forEach(midi::leave); outs.clear() }
    private fun close(i: In) { i.port.asDynamic().removeEventListener("midimessage", i.hear); midi.leave(i.port) }

    private suspend fun settle() {
        var want = wanted()
        if (want.isEmpty()) { if (pauses == 0) { turn?.invoke(); if (turn != null) { turn = null; asked = false }; elsewhere = false } }
        else if (!myTurn()) want = emptyMap() else elsewhere = false
        val from = sockets.sources.filter { it.key in want }; val to = sockets.targets.filter { t -> want.values.any { t.key in it.to } }
        val oldIn = ins.filter { (k, i) -> from.none { it.key == k && it.port === i.port } }; val oldOut = outs.filter { (k, o) -> to.none { it.key == k && it.port === o } }
        router.set(want.filterKeys { it in ins && it !in oldIn }.mapValues { (_, r) -> r.copy(to = r.to.filter { it in outs && it !in oldOut }.toSet()) })
        for ((k, i) in oldIn) { ins.remove(k); close(i) }
        for ((k, o) in oldOut) { outs.remove(k); midi.leave(o) }
        val busy = ArrayList<String>()
        for (t in to) if (t.key !in outs) if (open(t.port)) outs[t.key] = t.port.unsafeCast<Any>() else busy += t.label
        for (s in from) if (s.key !in ins) {
            if (!open(s.port)) { busy += s.label; continue }
            val cut = MidiCutter { m -> router.heard(s.key, m); midiText(m)?.let { heard[s.key] = it } }
            val hear = { e: dynamic -> val d = e.data.unsafeCast<Uint8Array>(); for (n in 0 until d.length) cut.take(d[n].toInt()) }
            s.port.addEventListener("midimessage", hear)
            ins[s.key] = In(s.port.unsafeCast<Any>(), hear)
        }
        // Opening takes a moment, in which an install may have started or a device may have left. Then this runs once more.
        router.set(wanted().filterKeys { it in ins }.mapValues { (_, r) -> r.copy(to = r.to.intersect(outs.keys)) }.filterValues { it.to.isNotEmpty() })
        trouble = if (busy.isEmpty()) null else "${busy.joinToString(" and ")} did not open. Close other MIDI programs, then turn this off and on."
    }
    private suspend fun open(port: dynamic): Boolean {
        midi.routed.add(port.unsafeCast<Any>())
        return runCatching { dyn<Any?>(port.open()) }.isSuccess.also { if (!it) midi.routed.remove(port.unsafeCast<Any>()) }
    }
}

@Composable
fun MidiPanel(hub: MidiHub) {
    val shown = hub.sockets.sources.sortedBy { it.device == ROUTE_FM1 }.filter { hub.targetsFor(it).isNotEmpty() }
    Panel("routes") {
        Div({ classes("top-row") }) {
            H3 { Text("MIDI routing") }
            if (hub.routes.any { it.value.to.isNotEmpty() }) Chip(if (hub.on) "On" else "Off", hub.on) { hub.turn(!hub.on) }
        }
        P({ classes("hint") }) { Text(when {
            shown.isEmpty() -> "Play your FM-1 from another keyboard, pads or a sequencer. Connect it to this computer too, and it shows up here."
            onDesktop -> "Choose what each device plays. It keeps going while Crate is open."
            else -> "Choose what each device plays. It keeps going while this page is open."
        }) }
        for (s in shown) key(s.key) {
            val r = hub.route(s)
            Div({ classes("route") }) {
                B { Text(s.label) }
                Div({ classes("row") }) { for (t in hub.targetsFor(s)) Chip("Plays ${t.label}", hub.plays(s, t)) { hub.toggle(s, t) } }
                if (hub.on && r.to.isNotEmpty()) Div({ classes("row") }) {
                    Channel("From", "all channels", r.hear) { hub.set(hub.route(s).copy(hear = it)) }
                    Channel("To", "same channel", r.send) { hub.set(hub.route(s).copy(send = it)) }
                }
                if (hub.on && r.to.isNotEmpty() && !hub.elsewhere) Span({ classes("heard") }) { Text(hub.heard[s.key] ?: "Play something to test it") }
            }
        }
        if (hub.elsewhere) P({ attr("role", "status") }) { Text("Crate already does this in another tab.") }
        hub.trouble?.let { P({ attr("role", "status") }) { Text(it) } }
    }
}

@Composable
private fun Channel(name: String, none: String, value: Int?, set: (Int?) -> Unit) = Label {
    Text(name)
    Select({ onChange { set(it.value?.toIntOrNull()) } }) {
        for (n in listOf(null) + (1..16)) Option(n?.toString() ?: "", { if (n == value) selected() }) { Text(n?.let { "channel $it" } ?: none) }
    }
}
