package crate

import androidx.compose.runtime.*
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.*
import org.khronos.webgl.*
import org.w3c.dom.*

private const val RATE = 44_100

/** fm1-emu (MIT, Joakim Eriksson) in the page's audio thread, which paces it. This side draws the picture and passes on the hands. */
class Player(private val pkg: ByteArray, private val newChip: Boolean, private val mhz: Int) {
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
    private var ctx: dynamic = null
    private var node: dynamic = null
    private var gain: dynamic = null

    suspend fun start() {
        try {
            // The emulator runs in the audio thread: a little more time per turn takes up its uneven work.
            val options = js("({latencyHint:'balanced'})"); options.sampleRate = RATE
            ctx = js("new AudioContext(options)")
            dyn<Unit>(ctx.audioWorklet.addModule("emu/worklet.js"))
            val wasm = wasm ?: window.fetch("emu/fm1_web.wasm").await().arrayBuffer().await().also { wasm = it }
            node = worklet("fm1", js("({numberOfInputs:0,outputChannelCount:[2]})"))
            gain = ctx.createGain(); volume(volume)
            node.connect(gain); gain.connect(ctx.destination)
            node.port.onmessage = { e: dynamic -> heard(e.data) }
            node.onprocessorerror = { error = "The emulator stopped" }
            val m = js("({type:'boot',seq:1})")
            m.wasm = wasm; m.mhz = mhz; m.chip = if (newChip) "uc25hq80" else ""
            val p = pkg.js(); m["package"] = p.buffer.slice(p.byteOffset, p.byteOffset + p.length)
            node.port.postMessage(m)
            ctx.onstatechange = { waiting = ctx.state == "suspended" }
            waiting = ctx.state == "suspended"
        } catch (e: Throwable) { error = "This browser cannot run the preview: ${e.message}" }
    }
    private fun worklet(name: String, o: dynamic): dynamic { val c = ctx; return js("new AudioWorkletNode(c, name, o)") }
    fun resume() { if (ctx != null) ctx.resume() }
    fun pause() { if (ctx != null) ctx.suspend() }

    private fun heard(m: dynamic) {
        when (m.type as String) {
            "booted" -> { running = true; send("pot") { it.value = 850 } }
            "error" -> error = (m.message as String).removePrefix("boot: ").removePrefix("Error: ")
            "frame" -> {
                if ((m.halted as Int) != 0) { error = "The firmware stopped"; return }
                val b = m.busy as Double; val ms = (m.quanta as Int) * (m.frames as Double) / RATE * 1000
                if (ms > 0) load += ((b / ms).toFloat() - load) * .1f
                val l = (m.leds as Float32Array).unsafeCast<FloatArray>()
                if (!l.contentEquals(leds)) leds = l
                if (m.lcd != null) draw(m.lcd as Uint16Array)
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

    private fun send(type: String, fill: (dynamic) -> Unit) { val n = node ?: return; val m = js("({})"); m.type = type; fill(m); n.port.postMessage(m) }
    fun key(id: Int, down: Boolean) { resume(); send("key") { it.id = id; it.down = down } }
    fun turn(enc: Int, clicks: Int) { resume(); send("enc") { it.enc = enc; it.clicks = clicks.coerceIn(-24, 24) } }
    fun volume(v: Float) { volume = v; if (gain != null) gain.gain.value = v * v }

    fun close() { if (node != null) { node.port.postMessage(js("({type:'cancel-boot'})")); node.disconnect() }; if (ctx != null) ctx.close() }

    companion object {
        private var wasm: ArrayBuffer? = null
        var volume = Prefs["volume"]?.toFloatOrNull() ?: .8f
            private set(v) { field = v; Prefs["volume"] = v.toString() }
    }
}
