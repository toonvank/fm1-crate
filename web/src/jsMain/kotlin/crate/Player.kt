package crate

import androidx.compose.runtime.*
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.*
import org.khronos.webgl.*
import org.w3c.dom.*
import org.w3c.dom.url.URL
import org.w3c.files.Blob
import org.w3c.files.BlobPropertyBag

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
            val options = js("({latencyHint:'interactive'})"); options.sampleRate = RATE
            ctx = js("new AudioContext(options)")
            dyn<Unit>(ctx.audioWorklet.addModule("emu/worklet.js")); dyn<Unit>(ctx.audioWorklet.addModule("emu/tap.js"))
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

    fun close() { recording?.let { stopRecording() }; if (node != null) { node.port.postMessage(js("({type:'cancel-boot'})")); node.disconnect() }; if (ctx != null) ctx.close() }

    // ---- recording: the emulator's own sound and picture, no microphone ----
    var recording by mutableStateOf<Recording?>(null); private set
    fun record(title: String, maker: String) { if (recording == null && running) recording = Recording(ctx, node, picture, title, maker) { recording = null; recordings = listOf(it) + recordings } }
    fun stopRecording() { recording?.stop() }

    companion object {
        private var wasm: ArrayBuffer? = null
        var volume = Prefs["volume"]?.toFloatOrNull() ?: .8f
            private set(v) { field = v; Prefs["volume"] = v.toString() }
        /** Made since the page was opened. They are gone when it closes. */
        var recordings by mutableStateOf<List<Take>>(emptyList())
    }
}

/** A finished recording: links to its files. */
class Take(val name: String, val seconds: Int, val video: String?, val videoType: String, val wav: String)

/** One recording under way: a video of the screen with the names under it, and the bare sound. */
class Recording(private val ctx: dynamic, private val node: dynamic, private val picture: HTMLCanvasElement, private val title: String, private val maker: String, private val done: (Take) -> Unit) {
    var seconds by mutableStateOf(0); private set
    private val sound = ArrayList<Int16Array>()
    private val film = ArrayList<Blob>()
    private var tap: dynamic
    private var recorder: dynamic = null
    private var frame: HTMLCanvasElement = (document.createElement("canvas") as HTMLCanvasElement).also { it.width = 720; it.height = 800 }
    private val timer: Int
    private val clock: Int
    private var stopped = false
    private var filmed = CompletableDeferred<Unit>()
    private var heard = CompletableDeferred<Unit>()

    init {
        val g = frame.getContext("2d").asDynamic()
        val draw = {
            g.imageSmoothingEnabled = false; g.drawImage(picture, 0, 0, 720, 720)
            g.fillStyle = "#1D2417"; g.fillRect(0, 720, 720, 80)
            g.fillStyle = "#C6F05A"; g.font = "700 32px 'Space Grotesk', sans-serif"; g.textBaseline = "middle"; g.fillText(title, 24, 761, 440)
            g.fillStyle = "#C5C8BA"; g.font = "500 22px 'Space Grotesk', sans-serif"; g.textAlign = "right"; g.fillText(if (maker.isEmpty()) "FM-1" else "by $maker", 696, 761, 220); g.textAlign = "left"
        }
        draw()
        timer = window.setInterval(draw, 33)
        val c = ctx
        tap = js("new AudioWorkletNode(c, 'tap', {numberOfOutputs:0,channelCount:2,channelCountMode:'explicit'})")
        tap.port.onmessage = { e: dynamic -> sound.add(e.data.part as Int16Array); if (e.data.last == true) heard.complete(Unit) }
        node.connect(tap)
        val m = window.asDynamic().MediaRecorder
        val type = if (m == null) null else TYPES.firstOrNull { m.isTypeSupported(it) as Boolean }
        if (type != null) runCatching {
            val out = ctx.createMediaStreamDestination(); node.connect(out)
            val stream = frame.asDynamic().captureStream(30); stream.addTrack(out.stream.getAudioTracks()[0])
            val o = js("({videoBitsPerSecond:4000000,audioBitsPerSecond:192000})"); o.mimeType = type
            recorder = js("new MediaRecorder(stream, o)")
            recorder.ondataavailable = { e: dynamic -> film.add(e.data as Blob) }
            recorder.onstop = { filmed.complete(Unit) }
            recorder.onerror = { filmed.complete(Unit) }
            recorder.start(1000)
        }.onFailure { recorder = null }
        clock = window.setInterval({ if (++seconds >= MAX) stop() }, 1000)
    }

    fun stop() {
        if (stopped) return
        stopped = true; window.clearInterval(clock)
        tap.port.postMessage(0); if (recorder != null && recorder.state != "inactive") recorder.stop() else filmed.complete(Unit)
        Crate.scope.launch {
            withTimeoutOrNull(4000) { filmed.await(); heard.await() }
            window.clearInterval(timer); runCatching { node.disconnect(tap) }
            val kind = (recorder?.mimeType as String?).orEmpty().substringBefore(';')
            val name = title.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "FM-1" } + " " + kotlin.js.Date().toISOString().take(19).replace('T', ' ').replace(':', '.')
            done(Take(name, sound.sumOf { it.length } / 2 / RATE,
                if (recorder != null && film.any { it.size.toInt() > 0 }) URL.createObjectURL(Blob(film.toTypedArray(), BlobPropertyBag(kind))) else null, if ("mp4" in kind) "mp4" else "webm",
                URL.createObjectURL(Blob(arrayOf<Any>(wavHeader(sound.sumOf { it.length } * 2)).plus(sound).unsafeCast<Array<dynamic>>(), BlobPropertyBag("audio/wav")))))
        }
    }

    companion object {
        const val MAX = 600
        private val TYPES = listOf("video/mp4;codecs=avc1.42E01F,mp4a.40.2", "video/webm;codecs=vp9,opus", "video/webm")
        fun wavHeader(bytes: Int): ArrayBuffer {
            val b = ArrayBuffer(44); val d = DataView(b)
            fun text(at: Int, s: String) = s.forEachIndexed { i, c -> d.setUint8(at + i, c.code.toByte()) }
            text(0, "RIFF"); d.setUint32(4, 36 + bytes, true); text(8, "WAVEfmt "); d.setUint32(16, 16, true); d.setUint16(20, 1, true); d.setUint16(22, 2, true)
            d.setUint32(24, RATE, true); d.setUint32(28, RATE * 4, true); d.setUint16(32, 4, true); d.setUint16(34, 16, true); text(36, "data"); d.setUint32(40, bytes, true)
            return b
        }
    }
}
