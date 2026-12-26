package crate

import fm1.core.*
import kotlinx.browser.window
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.selects.select
import org.khronos.webgl.Uint8Array
import org.khronos.webgl.get
import kotlin.js.Promise

/** [Transport] over the browser's Web MIDI. The unit leaves and comes back during an update, as another device or the same one. */
class WebMidi : Transport {
    val supported = window.navigator.asDynamic().requestMIDIAccess != null
    private var access: dynamic = null
    val allowed get() = access != null
    val devices = MutableStateFlow<List<DeviceDesc>>(emptyList())
    private class Port(val desc: DeviceDesc, val input: dynamic, val output: dynamic)
    private var ports: Map<String, Port> = emptyMap()
    private val links = HashMap<Int, WebLink>()
    private var nextId = 0
    /** A port closes in its own time. Opening it again before that is done would leave the new link deaf. */
    private var closing: Promise<Any?>? = null

    /** USB names that proved to be an FM-1, by an install or because the user pointed at it. */
    private var names: Set<String> = Prefs["fm1names"]?.split('\n')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
    override fun learned(d: DeviceDesc) {
        val n = ports.values.firstOrNull { it.desc.id == d.id }?.let { it.output.name as String? } ?: d.name
        if (n.isEmpty() || n in names) return
        names = names + n; Prefs["fm1names"] = names.joinToString("\n")
        if (access != null) scan()
    }

    /** Whether the user allowed it before, so nothing has to be asked. */
    suspend fun remembered(): Boolean = supported && (onDesktop || runCatching {
        val q: Any = dyn(window.navigator.asDynamic().permissions.query(js("({name:'midi',sysex:true})")))
        q.asDynamic().state == "granted"
    }.getOrDefault(false))

    /** Asks the user the first time. Call it from a click. */
    suspend fun connect() {
        if (access != null) return
        check(supported) { "This browser cannot reach USB MIDI. Use Chrome, Edge or Firefox on a computer, or the desktop app." }
        access = try { dyn<Any>(window.navigator.asDynamic().requestMIDIAccess(js("({sysex:true})"))) } catch (e: Throwable) {
            throw Exception("The browser did not give access to MIDI. Allow \"MIDI devices\" for this page, next to its address, and try again.")
        }
        access.onstatechange = { scan() }
        scan()
    }

    private fun list(m: dynamic): List<dynamic> { val l = ArrayList<dynamic>(); m.forEach { p: dynamic -> l.add(p) }; return l }

    /** Pairs each output with the input of the same name. A device that comes back gets a new id: it may run something else now. */
    private fun scan() {
        val ins = list(access.inputs).filter { it.state == "connected" }.toMutableList()
        val next = LinkedHashMap<String, Port>()
        for (o in list(access.outputs)) {
            if (o.state != "connected") continue
            val i = ins.firstOrNull { it.name == o.name } ?: ins.firstOrNull { base(it.name) == base(o.name) } ?: continue
            ins.remove(i)
            val key = "${o.id}|${i.id}|${o.name}"
            val name = ((o.name as String?) ?: "?").let { if (it in names) "FM-1 ($it)" else it }
            val had = ports[key]
            next[key] = if (had == null) Port(DeviceDesc(name, id = ++nextId), i, o) else if (had.desc.name == name) had else Port(had.desc.copy(name = name), had.input, had.output)
        }
        for ((k, p) in ports) if (k !in next) links.remove(p.desc.id)?.markLost()
        ports = next
        devices.value = next.values.map { it.desc }
    }
    /** Windows adds "MIDIIN2 (…)" and "MIDIOUT2 (…)" around names. */
    private fun base(n: dynamic) = (n as String?).orEmpty().replace(Regex("^MIDI(IN|OUT)\\d* \\((.*)\\)$"), "$2").trim()

    override suspend fun list() = devices.value
    override suspend fun present(match: (DeviceDesc) -> Boolean) = devices.value.firstOrNull(match)
    override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? {
        if (access == null) return null
        return withTimeoutOrNull(timeoutMs) {
            var link: SysexLink? = null
            while (link == null) {
                closing?.let { c -> runCatching { c.await() } }; closing = null
                val p = ports.values.firstOrNull { match(it.desc) }
                if (p != null) link = try {
                    dyn<Any?>(Promise.all(arrayOf(p.input.open().unsafeCast<Promise<Any?>>(), p.output.open().unsafeCast<Promise<Any?>>())))
                    WebLink(p.input, p.output, p.desc) { closing = it }.also { links[p.desc.id] = it }
                } catch (e: CancellationException) { throw e } catch (e: Throwable) { null }       // gone again, or another program has it: try again
                if (link == null) delay(250)
            }
            link
        }
    }
}

private class WebLink(private val input: dynamic, private val output: dynamic, override val desc: DeviceDesc, private val onClose: (Promise<Any?>) -> Unit) : SysexLink {
    private val rx = Channel<ByteArray>(Channel.UNLIMITED)
    private val gone = CompletableDeferred<Unit>()
    private val buf = ArrayList<Byte>()
    private var inside = false

    init {
        input.onmidimessage = { ev: dynamic ->
            val d = ev.data.unsafeCast<Uint8Array>()
            for (n in 0 until d.length) {
                val b = d[n].toInt() and 0xFF
                when {
                    b == 0xF0 -> { buf.clear(); buf.add(b.toByte()); inside = true }
                    inside && b == 0xF7 -> { buf.add(b.toByte()); rx.trySend(buf.toByteArray()); inside = false }
                    b >= 0xF8 -> {}                       // real-time bytes may come in between
                    inside && b < 0x80 -> buf.add(b.toByte())
                    else -> inside = false
                }
            }
        }
    }
    fun markLost() { gone.complete(Unit) }

    override suspend fun send(message: ByteArray) {
        if (gone.isCompleted) throw LinkLost()
        try { output.send(Uint8Array(message.js().unsafeCast<Array<Byte>>())) } catch (e: Throwable) { markLost(); throw LinkLost("USB write failed: ${e.message}") }
    }
    override suspend fun receive(timeoutMs: Long): ByteArray? {
        rx.tryReceive().getOrNull()?.let { return it }
        if (gone.isCompleted) throw LinkLost()
        val got = withTimeoutOrNull(timeoutMs) { select<ByteArray?> { rx.onReceive { it }; gone.onAwait { null } } }
        if (got == null && gone.isCompleted) throw LinkLost()
        return got
    }
    override fun close() { input.onmidimessage = null; runCatching { onClose(Promise.all(arrayOf(input.close().unsafeCast<Promise<Any?>>(), output.close().unsafeCast<Promise<Any?>>()))) } }
}
