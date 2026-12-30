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
        val n = d.name
        if (n.isBlank() || n == "?" || '\n' in n || n in names) return
        names = names + n
        runCatching { Prefs["fm1names"] = names.joinToString("\n") }
        if (access != null) scan()
    }

    /** Whether the user allowed it before, so nothing has to be asked. */
    suspend fun remembered(): Boolean = supported && (onDesktop || runCatching {
        val q: Any = dyn(window.navigator.asDynamic().permissions.query(js("({name:'midi',sysex:true})")))
        q.asDynamic().state == "granted"
    }.getOrDefault(false))

    /** Asks the user the first time. Call it from a click. */
    suspend fun connect() {
        if (access != null) { scan(); return }
        check(supported) { "This browser cannot reach USB MIDI. Use Chrome, Edge or Firefox on a computer, or the desktop app." }
        access = try { dyn<Any>(window.navigator.asDynamic().requestMIDIAccess(js("({sysex:true})"))) } catch (e: Throwable) {
            throw Exception("The browser did not give access to MIDI. Allow \"MIDI devices\" for this page, next to its address, and try again.")
        }
        access.onstatechange = { scan() }
        scan()
    }

    private fun list(m: dynamic): List<dynamic> {
        val l = ArrayList<dynamic>()
        m.forEach { p: dynamic ->
            if (p.state == "connected" && !(p.name as String?).orEmpty().contains("Bluetooth", ignoreCase = true)) l.add(p)
        }
        return l
    }

    /** Pairs each output with the input of the same name. A device that comes back gets a new id: it may run something else now. */
    private fun scan() {
        val ins = list(access.inputs).toMutableList()
        val outs = list(access.outputs).toMutableList()
        val next = LinkedHashMap<String, Port>()
        // Reserve exact pairs before trying Windows' direction prefixes and unequal port numbers.
        // Never guess between two possible matches or send to an unrelated output.
        for (level in 0..2) for (o in outs.toList()) {
            val base = base(o.name, level)
            if (level != 0 && (base.isBlank() || outs.count { base(it.name, level) == base } != 1)) continue
            val matches = ins.filter { base(it.name, level) == base }
            val i = (if (level == 0) matches.firstOrNull() else matches.singleOrNull()) ?: continue
            ins.remove(i); outs.remove(o)
            val key = "${o.id}|${i.id}|${o.name}|${i.name}"
            val name = (o.name as String?) ?: "?"
            val had = ports[key]?.takeIf { it.input === i && it.output === o }
            val desc = DeviceDesc(name, id = had?.desc?.id ?: ++nextId, learned = name in names)
            next[key] = Port(desc, i, o)
        }
        for ((k, p) in ports) if (next[k]?.desc?.id != p.desc.id) links.remove(p.desc.id)?.markLost()
        ports = next
        devices.value = next.values.map { it.desc }
    }
    /** Windows adds "MIDIIN2 (…)" and "MIDIOUT2 (…)" around names. */
    private fun base(n: dynamic, level: Int): String {
        val name = (n as String?).orEmpty().trim().lowercase()
        if (level == 0) return name
        val plain = name.replace(Regex("^midi(in|out)\\d* \\((.*)\\)$"), "$2")
        return if (level == 1) plain else plain.replace(Regex("\\s+\\d+$"), "")
    }

    override suspend fun list() = devices.value
    override suspend fun present(match: (DeviceDesc) -> Boolean) = devices.value.firstOrNull(match)
    override suspend fun open(timeoutMs: Long, match: (DeviceDesc) -> Boolean): SysexLink? {
        if (access == null) return null
        return withTimeoutOrNull(timeoutMs) {
            var link: SysexLink? = null
            while (link == null) {
                closing?.let { c -> runCatching { c.await() } }; closing = null
                ensureActive()
                scan()
                val p = ports.values.firstOrNull { match(it.desc) }
                if (p != null) link = try {
                    dyn<Any?>(Promise.all(arrayOf(p.input.open().unsafeCast<Promise<Any?>>(), p.output.open().unsafeCast<Promise<Any?>>())))
                    if (ports.values.none { it.desc.id == p.desc.id }) throw LinkLost()
                    WebLink(p.input, p.output, p.desc) { links.remove(p.desc.id); closePair(p) }.also { links[p.desc.id] = it }
                } catch (e: Throwable) {
                    closePair(p)
                    if (e is CancellationException) throw e
                    null
                }
                if (link == null) delay(250)
            }
            link
        }
    }

    private fun closePair(p: Port) {
        val closes = listOf(p.input, p.output).mapNotNull { port ->
            runCatching { port.close().unsafeCast<Promise<Any?>>().catch { null } }.getOrNull()
        }
        closing = Promise.all(closes.toTypedArray())
    }
}

private class WebLink(private val input: dynamic, private val output: dynamic, override val desc: DeviceDesc, private val onClose: () -> Unit) : SysexLink {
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
    override fun close() { input.onmidimessage = null; onClose() }
}
