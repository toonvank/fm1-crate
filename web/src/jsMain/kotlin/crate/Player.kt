package crate

import androidx.compose.runtime.*
import kotlinx.browser.document
import fm1.core.Spot
import kotlinx.browser.window
import kotlinx.coroutines.*
import org.khronos.webgl.*
import org.w3c.dom.*

private const val RATE = 44_100

/** fm1-emu (MIT, Joakim Eriksson) in the page's audio thread, which paces it. This side draws the picture and passes on the hands.
 *  [mhz] is the clock it starts at: it goes up when the firmware needs more, and down when the computer does not keep up. */
class Player(private val pkg: ByteArray, private val newChip: Boolean, private val mhz: Int, private val clocked: (Int) -> Unit = {}) {
    var error by mutableStateOf<String?>(null); private set
    var leds by mutableStateOf(FloatArray(41)); private set
    /** Share of real time the sound takes to make: under 1 it keeps up. */
    var load by mutableStateOf(0f); private set
    var running by mutableStateOf(false); private set
    /** The browser wants a click before it plays sound. */
    var waiting by mutableStateOf(false); private set
    val picture = (document.createElement("canvas") as HTMLCanvasElement).also { it.width = 240; it.height = 240 }
    private val pixels = picture.getContext("2d") as CanvasRenderingContext2D
    private val image = pixels.createImageData(240.0, 240.0)
    var onPicture: (() -> Unit)? = null
    /** The audio context it plays in, with the emulator, the volume and what listens whether it makes sound. */
    private class Room(val ctx: dynamic, val node: dynamic, val gain: dynamic, val ear: dynamic) { val booted = CompletableDeferred<Unit>(); var state = CompletableDeferred<Uint8Array?>(); var wentOn = CompletableDeferred<Unit>() }
    private var room: Room? = null
    private var closed = false
    private var clock = mhz
    /** When the computer ran out of sound lately, and how often it did in this room. */
    private val drops = ArrayDeque<Double>(); private var dropped = 0
    /** Since when it plays in this room. */
    private var since = 0.0
    private val wave = Float32Array(2048)
    private var heardAt = 0.0; private var listenedAt = 0.0
    /** It plays, or did a moment ago. */
    val sounding get() = window.performance.now() - heardAt < 5000
    private var finder: Finder? = null

    suspend fun start() {
        try {
            val r = open(false)
            if (closed) { shut(r); return }
            room = r; settle(r)
            // Without it there is no touch, and nothing else is missing.
            finder = runCatching { Finder(wasm!!, pkg.js().let { it.buffer.slice(it.byteOffset, it.byteOffset + it.length) }, mhz, chip, ::turn) { send("state") {} } }.getOrNull()
        } catch (e: Throwable) { error = "This browser cannot run the preview: ${e.message}" }
    }
    private val chip get() = if (newChip) "uc25hq80" else ""
    /** [wait]: until it goes on from another's state. */
    private suspend fun open(wait: Boolean): Room {
        // The emulator runs in the audio thread: a little more time per turn takes up its uneven work.
        val options = js("({})"); options.latencyHint = LATENCY[latency]; options.sampleRate = RATE
        val ctx: dynamic = js("new AudioContext(options)")
        try {
            dyn<Unit>(ctx.audioWorklet.addModule("emu/worklet.js"))
            val wasm = wasm ?: window.fetch("emu/fm1_web.wasm").await().arrayBuffer().await().also { wasm = it }
            val o = js("({numberOfInputs:0,outputChannelCount:[2]})")
            val node: dynamic = js("new AudioWorkletNode(ctx, 'fm1', o)")
            val gain = ctx.createGain(); gain.gain.value = volume * volume
            val ear = ctx.createAnalyser()
            node.connect(gain); gain.connect(ctx.destination); node.connect(ear)
            val r = Room(ctx, node, gain, ear)
            node.port.onmessage = { e: dynamic -> heard(r, e.data) }
            node.onprocessorerror = { if (room === r || room == null) error = "The emulator stopped" }
            val m = js("({type:'boot',seq:1})")
            m.wasm = wasm; m.mhz = clock; m.chip = chip; m.wait = wait
            val p = pkg.js(); m["package"] = p.buffer.slice(p.byteOffset, p.byteOffset + p.length)
            node.port.postMessage(m)
            return r
        } catch (e: Throwable) { ctx.close(); throw e }
    }
    private fun settle(r: Room) {
        r.ctx.onstatechange = { waiting = r.ctx.state == "suspended" }
        waiting = r.ctx.state == "suspended"
    }
    private fun shut(r: Room) { r.ctx.onstatechange = null; r.node.port.postMessage(js("({type:'cancel-boot'})")); r.node.disconnect(); r.ctx.close() }
    fun resume() { room?.ctx?.resume() }
    fun pause() { room?.ctx?.suspend() }

    /** The sound stops now and then though there is time enough: go on in a context where more of it waits. It misses a few hundredths of a second. */
    private suspend fun roomier() {
        val from = room ?: return
        latency++; drops.clear()
        var to: Room? = null
        try {
            to = open(true)
            // (a browser that makes no difference gets no second try)
            if (!((to.ctx.baseLatency as Double?) ?: 0.0 > ((from.ctx.baseLatency as Double?) ?: 0.0))) { latency = LATENCY.lastIndex; return }
            withTimeout(8000) {
                to.booted.await()
                // First unheard: all of the firmware's code is new to it, and slow once.
                to.gain.gain.value = 0.0
                suspend fun goOn(): Boolean {
                    from.state = CompletableDeferred(); to.wentOn = CompletableDeferred()
                    from.node.port.postMessage(js("({type:'state',to:'room'})"))
                    val s = from.state.await() ?: return false
                    val m = js("({type:'go-on'})"); m.state = s
                    to.node.port.postMessage(m, arrayOf(s.buffer))
                    to.wentOn.await(); return true
                }
                if (!goOn()) return@withTimeout
                delay(2500)
                late = ArrayList()
                if (!goOn()) return@withTimeout
                from.gain.gain.value = 0.0; to.gain.gain.value = volume * volume
                room = to; late?.forEach { to.node.port.postMessage(it) }; settle(to); shut(from); dropped = 0; since = window.performance.now()
                Prefs["latency"] = latency.toString()
            }
        } catch (_: TimeoutCancellationException) {} finally { late = null; if (to != null && room !== to) shut(to) }
    }

    private fun heard(r: Room, m: dynamic) {
        when (m.type as String) {
            "booted" -> { r.booted.complete(Unit); if (room == null || room === r) { running = true; since = window.performance.now(); r.node.port.postMessage(js("({type:'pot',value:850})")) } }
            "state" -> if (m.to == "room") r.state.complete(m.state as Uint8Array?) else finder?.from(m.state as Uint8Array?)
            "went-on" -> r.wentOn.complete(Unit)
            "error" -> error = (m.message as String).let { if ("WebAssembly is not defined" in it) "WebAssembly is switched off in this browser, and the preview needs it. Allow it for this page, or use another browser." else it.removePrefix("boot: ").removePrefix("Error: ") }
            "frame" -> if (room === r) {
                if ((m.halted as Int) != 0) { error = "The firmware stopped"; return }
                val z = m.mhz as Int; if (z != clock) { clock = z; clocked(z) }
                if (m.drops as Int > dropped) { dropped = m.drops as Int; if (window.performance.now() - since > 5000) drops += window.performance.now() }
                val b = m.busy as Double; val ms = (m.quanta as Int) * (m.frames as Double) / RATE * 1000
                if (ms > 0) load += ((b / ms).toFloat() - load) * .1f
                val l = (m.leds as Float32Array).unsafeCast<FloatArray>()
                if (!l.contentEquals(leds)) leds = l
                if (m.lcd != null) { val p = m.lcd as Uint16Array; draw(p); finder?.picture(p) }
                val t = window.performance.now()
                if (t - listenedAt > 200) { listenedAt = t; r.ear.getFloatTimeDomainData(wave); for (i in 0 until 2048) if (wave[i] > .002f || wave[i] < -.002f) { heardAt = t; break } }
            }
        }
    }
    private fun draw(fb: Uint16Array) {
        val out = Uint32Array(image.data.buffer)
        val o = out.asDynamic(); val f = fb.asDynamic()
        for (i in 0 until 57_600) {
            val p = f[i] as Int
            val r = p shr 11; val g = p shr 5 and 63; val b = p and 31
            o[i] = (0xFF shl 24) or ((b shl 3 or (b shr 2)) shl 16) or ((g shl 2 or (g shr 4)) shl 8) or (r shl 3 or (r shr 2))
        }
        pixels.putImageData(image, 0.0, 0.0); onPicture?.invoke()
    }

    private fun send(type: String, fill: (dynamic) -> Unit) { val n = room?.node ?: return; val m = js("({})"); m.type = type; fill(m); if (type != "state") late?.add(m); n.port.postMessage(m) }
    /** What came in after the copy was made that the next room goes on from. */
    private var late: ArrayList<Any?>? = null
    fun key(id: Int, down: Boolean) { resume(); finder?.touched(); send("key") { it.id = id; it.down = down } }
    fun turn(enc: Int, clicks: Int) { resume(); finder?.touched(); send("enc") { it.enc = enc; it.clicks = clicks.coerceIn(-24, 24) } }
    fun volume(v: Float) { volume = v; room?.let { it.gain.gain.value = v * v } }

    /** Keeps knowing what a finger on the screen means, and the sound going, until cancelled. */
    suspend fun watch() = coroutineScope {
        launch {
            while (true) {
                delay(250)
                val t = window.performance.now()
                while (drops.isNotEmpty() && t - drops.first() > 10_000) drops.removeFirst()
                // (not while it starts, and not when there is simply too much to do: the clock is for that)
                if (drops.size >= 3 && load < .7f && t - since > 8000 && latency < LATENCY.lastIndex) roomier()
                finder?.ease(load > .8f)
            }
        }
        finder?.watch { running && !waiting && error == null } ?: awaitCancellation()
    }
    suspend fun spot(x: Float, y: Float, answer: (Spot) -> Unit) { finder?.spot(x, y, answer) ?: answer(Spot(tried = 2)) }
    fun seek(x: Float, y: Float) { finder?.seek(x, y) }

    fun close() { closed = true; finder?.close(); room?.let(::shut) }

    companion object {
        private var wasm: ArrayBuffer? = null
        /** How much sound waits to be played, in seconds: the more, the later a key is heard. What was enough here before is where it starts. */
        private val LATENCY = arrayOf<Any>("balanced", .06, .12, .2)
        private var latency = Prefs["latency"]?.toIntOrNull()?.coerceIn(0, 3) ?: 0
        var volume = Prefs["volume"]?.toFloatOrNull() ?: .8f
            private set(v) { field = v; Prefs["volume"] = v.toString() }
    }
}
