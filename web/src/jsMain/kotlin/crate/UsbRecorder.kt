package crate

import androidx.compose.runtime.*
import fm1.core.Probe
import kotlinx.browser.window
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.DataView
import org.khronos.webgl.Int16Array
import org.w3c.dom.url.URL
import org.w3c.files.Blob
import org.w3c.files.BlobPropertyBag

/** A finished recording, kept until the page closes: [wav] links to its file. */
class Take(val name: String, val seconds: Int, val wav: String)

/** Takes a stereo WAV from [node]. */
class Recording(ctx: dynamic, private val node: dynamic, private val title: String, private val done: (Take) -> Unit) {
    var seconds by mutableStateOf(0); private set
    var level by mutableStateOf(0f); private set
    private val sound = ArrayList<Int16Array>()
    private val rate = (ctx.sampleRate as Number).toInt()
    private val tap: dynamic
    private val clock: Int
    private var stopped = false
    private val heard = CompletableDeferred<Unit>()

    init {
        val c = ctx          // js() only sees local names
        tap = js("new AudioWorkletNode(c, 'tap', {numberOfOutputs:0,channelCount:2,channelCountMode:'explicit'})")
        tap.port.onmessage = { e: dynamic ->
            if (e.data.part != null) sound.add(e.data.part as Int16Array)
            if (e.data.peak != null) level = (e.data.peak as Number).toFloat().coerceIn(0f, 1f)
            if (e.data.last == true) heard.complete(Unit)
        }
        node.connect(tap)
        clock = window.setInterval({ if (++seconds >= MAX) stop() }, 1000)
    }

    fun stop() {
        if (stopped) return
        stopped = true; window.clearInterval(clock); tap.port.postMessage(0)
        Crate.scope.launch {
            withTimeoutOrNull(4000) { heard.await() }
            runCatching { node.disconnect(tap) }
            val name = title.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifEmpty { "FM-1" } + " " + kotlin.js.Date().toISOString().take(19).replace('T', ' ').replace(':', '.')
            val samples = sound.sumOf { it.length }
            val file = Blob(arrayOf<Any>(wavHeader(samples * 2, rate)).plus(sound).unsafeCast<Array<dynamic>>(), BlobPropertyBag("audio/wav"))
            done(Take(name, samples / 2 / rate, URL.createObjectURL(file)))
        }
    }

    companion object {
        const val MAX = 600
        /** Made since the page was opened. They are gone when it closes. */
        var takes by mutableStateOf<List<Take>>(emptyList())
        private fun wavHeader(bytes: Int, rate: Int): ArrayBuffer {
            val b = ArrayBuffer(44); val d = DataView(b)
            fun text(at: Int, s: String) = s.forEachIndexed { i, c -> d.setUint8(at + i, c.code.toByte()) }
            text(0, "RIFF"); d.setUint32(4, 36 + bytes, true); text(8, "WAVEfmt "); d.setUint32(16, 16, true); d.setUint16(20, 1, true); d.setUint16(22, 2, true)
            d.setUint32(24, rate, true); d.setUint32(28, rate * 4, true); d.setUint16(32, 4, true); d.setUint16(34, 16, true); text(36, "data"); d.setUint32(40, bytes, true)
            return b
        }
    }
}

private data class InputDevice(val id: String, val label: String)

/** Audio and MIDI can have different names, and a firmware may offer just one. Never record the default route. */
private class UsbRecorderState {
    private val media = window.navigator.asDynamic().mediaDevices
    private var stream: dynamic = null
    private var context: dynamic = null
    private var disposed = false
    var inputs by mutableStateOf(emptyList<InputDevice>())
    var chosen by mutableStateOf<InputDevice?>(null)
    var busy by mutableStateOf(false)
    var recording by mutableStateOf<Recording?>(null)
    var note by mutableStateOf<String?>(null)

    private suspend fun devices(): List<InputDevice> {
        val devices: Array<dynamic> = dyn(media.enumerateDevices())
        return devices.filter { it.kind == "audioinput" && it.deviceId != "default" && it.deviceId != "communications" &&
            it.deviceId != "" && it.label != "" }.map { InputDevice(it.deviceId as String, it.label as String) }
    }

    fun choose() = Crate.act {
        if (busy || recording != null || disposed) return@act
        busy = true; note = null; chosen = null; inputs = emptyList()
        try {
            check(media?.getUserMedia != null) { "Audio input requires HTTPS or the desktop app." }
            inputs = devices()
            if (inputs.isEmpty()) {
                // Browsers hide names until permission is granted. Discard the temporary stream immediately.
                val permission: Any = dyn(media.getUserMedia(js("({audio:true})")))
                try { if (!disposed) inputs = devices() }
                finally { permission.asDynamic().getTracks().forEach { track: dynamic -> track.stop() } }
            }
            if (inputs.isEmpty()) note = "No named audio inputs found. Check that the firmware sends USB audio."
        } catch (e: Throwable) { note = "Cannot list audio inputs. Allow microphone access and try again. ${e.message.orEmpty()}" }
        finally { busy = false }
    }

    fun start(input: InputDevice) = Crate.act {
        if (busy || recording != null || disposed) return@act
        busy = true; note = null
        try {
            val options = js("({audio:{deviceId:{},channelCount:{ideal:2},echoCancellation:false,noiseSuppression:false,autoGainControl:false}})")
            options.audio.deviceId.exact = input.id
            stream = dyn<Any>(media.getUserMedia(options))
            if (disposed) return@act
            val track = stream.getAudioTracks()[0]
            check(track != null && track.readyState == "live" && track.getSettings().deviceId == input.id) { "The selected input is unavailable." }
            // Firefox wants the context at the input's own rate; Chrome converts to 44.1 kHz.
            context = js("new AudioContext({sampleRate:44100})")
            val source: dynamic = try { context.createMediaStreamSource(stream) } catch (e: Throwable) {
                context.close(); context = js("new AudioContext()")
                context.createMediaStreamSource(stream)
            }
            dyn<Unit>(context.resume())
            dyn<Unit>(context.audioWorklet.addModule("emu/tap.js"))
            if (disposed) return@act
            val what = if (Crate.probe is Probe.Running) Crate.onUnit?.name?.takeIf { !it.startsWith("Unknown firmware") } else null
            recording = Recording(context, source, what ?: "FM-1") { take ->
                Recording.takes = listOf(take) + Recording.takes
                recording = null; closeAudio()
            }
            track.onended = { note = "The audio input disconnected."; stop() }
        } catch (e: Throwable) { note = "Could not record this input. ${e.message.orEmpty()}" }
        finally { if (recording == null) closeAudio(); busy = false }
    }

    fun stop() {
        recording?.stop()
        stream?.getTracks()?.forEach { track: dynamic -> track.stop() }
        stream = null
    }

    private fun closeAudio() {
        stop()
        context?.close(); context = null
    }

    fun dispose() { disposed = true; stop() }
}

@Composable
fun UsbRecorder() {
    val usb = remember { UsbRecorderState() }
    DisposableEffect(usb) { onDispose { usb.dispose() } }
    Panel {
        H3 { Text("Record your FM-1") }
        val rec = usb.recording
        if (rec == null) {
            P({ classes("hint") }) { Text("In stereo, straight over USB. The FM-1's firmware must send its sound over USB; not every firmware does. Browsers call this microphone access.") }
            Btn(if (usb.inputs.isEmpty()) "Choose audio input" else "Refresh audio inputs", "usb", off = usb.busy) { usb.choose() }
            if (usb.inputs.isNotEmpty()) Div({ classes("row") }) {
                for (input in usb.inputs) Chip(input.label, usb.chosen == input) { if (!usb.busy) usb.chosen = input }
            }
            usb.chosen?.let { input ->
                Btn("Record ${input.label}", "rec", "rec", off = usb.busy, fill = true) { usb.start(input) }
            }
        } else {
            P { Text("${usb.chosen?.label} · WAV · 10 min max") }
            Bar(rec.level)
            Btn("Stop ${clock(rec.seconds)}", "stop", "rec live", fill = true) { usb.stop() }
        }
        usb.note?.let { P({ attr("role", "status") }) { Text(it) } }
    }
}

@Composable
fun Takes() {
    if (Recording.takes.isEmpty()) return
    Section("Recordings", "They are gone when you close Crate: save the ones you want")
    Div({ classes("takes") }) { for (r in Recording.takes) Panel {
        Audio(attrs = { attr("src", r.wav); attr("controls", "") })
        P { B { Text(r.name) }; Text(" · ${clock(r.seconds)}") }
        Btn("Save sound (WAV)", "save", "main") { saveFile("${r.name}.wav", r.wav) }
    } }
}
