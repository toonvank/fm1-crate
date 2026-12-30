package fm1.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The FM-1 in a route. Its USB name changes with its firmware, so it is not remembered by name. */
const val ROUTE_FM1 = "fm1"

/** What the device [from] plays goes to every device in [to]. Channels count from 1. [hear]: only this one. [send]: the one it goes out on. Null leaves it as it is. */
@Serializable
data class MidiRoute(val from: String, val to: Set<String> = emptySet(), val hear: Int? = null, val send: Int? = null) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String?): Map<String, MidiRoute> = runCatching { json.decodeFromString<List<MidiRoute>>(text ?: "[]") }.getOrDefault(emptyList())
            .filter { (it.hear ?: 1) in 1..16 && (it.send ?: 1) in 1..16 }.associateBy { it.from }
        fun text(routes: Map<String, MidiRoute>): String = json.encodeToString(routes.values.toList())
    }
}

/** Gives each port a name that is the same when it is plugged in again. Two of a kind get a number. */
fun <T> routeKeys(ports: List<T>, name: (T) -> String): Map<String, T> {
    val keys = LinkedHashMap<String, T>()
    for (p in ports) {
        val base = name(p)
        var key = base; var n = 2
        while (key in keys) key = "$base #${n++}"
        keys[key] = p
    }
    return keys
}

/** Cuts a stream of MIDI bytes into whole messages. Leaves out SysEx: firmware travels that way, so only an install may send it to an FM-1. */
class MidiCutter(private val out: (ByteArray) -> Unit) {
    private var status = 0                    // 0: what comes now belongs to nothing we pass on
    private var first = -1
    fun take(byte: Int) {
        val b = byte and 0xFF
        when {
            b >= 0xF8 -> if (b == 0xF8 || b in 0xFA..0xFC) out(byteArrayOf(b.toByte()))      // clock, start, continue, stop
            b >= 0xF0 -> { status = 0; first = -1 }
            b >= 0x80 -> { status = b; first = -1 }
            status == 0 -> {}
            status and 0xE0 == 0xC0 -> out(byteArrayOf(status.toByte(), b.toByte()))         // program and channel pressure have one value
            first < 0 -> first = b
            else -> { out(byteArrayOf(status.toByte(), first.toByte(), b.toByte())); first = -1 }
        }
    }
}

/**
 * Passes messages on. Remembers what is held down, so a note ends when its keyboard is unplugged or its route goes.
 * Not safe for several threads at once: the caller sees to that.
 */
class MidiRouter(private val now: () -> Long, private val send: (to: String, message: ByteArray) -> Unit) {
    private data class Held(val to: String, val status: Int, val key: Int)
    private var routes = emptyMap<String, MidiRoute>()
    private val held = HashMap<String, LinkedHashSet<Held>>()
    private val sent = HashMap<String, ArrayDeque<Pair<Long, ByteArray>>>()

    /** The routes whose devices are all there. */
    fun set(next: Map<String, MidiRoute>) {
        for ((from, r) in routes) if (next[from] != r) release(from)
        routes = next
        sent.keys.retainAll(next.keys)
    }

    fun heard(from: String, message: ByteArray) {
        val r = routes[from] ?: return
        if (echo(from, message)) return
        val s = message[0].toInt() and 0xFF
        var m = message
        if (s < 0xF0) {
            if (r.hear != null && r.hear != (s and 15) + 1) return
            if (r.send != null) m = message.copyOf().also { it[0] = (s and 0xF0 or (r.send - 1)).toByte() }
        }
        for (to in r.to) {
            remember(from, to, m)
            // Only a device that is a source too can send it back.
            if (to in routes) sent.getOrPut(to) { ArrayDeque() }.let { it.addLast(now() to m); if (it.size > 64) it.removeFirst() }
            send(to, m)
        }
    }

    /** Some synths repeat what they are sent. With a route in both directions that would go round for ever. */
    private fun echo(from: String, m: ByteArray): Boolean {
        val l = sent[from] ?: return false
        while (l.isNotEmpty() && now() - l.first().first > ECHO_MS) l.removeFirst()
        val i = l.indexOfFirst { it.second.contentEquals(m) }
        if (i >= 0) l.removeAt(i)
        return i >= 0
    }

    private fun remember(from: String, to: String, m: ByteArray) {
        if (m.size != 3) return
        val s = m[0].toInt() and 0xFF; val a = m[1].toInt(); val b = m[2].toInt()
        val (what, on) = when (s and 0xF0) {
            0x80 -> Held(to, 0x90 or (s and 15), a) to false
            0x90 -> Held(to, s, a) to (b > 0)
            0xB0 -> if (a == 64) Held(to, s, a) to (b >= 64) else return
            0xE0 -> Held(to, s, 0) to (a != 0 || b != 64)
            else -> return
        }
        val all = held.getOrPut(from) { LinkedHashSet() }
        if (on) all += what else all -= what
    }

    private fun release(from: String) {
        for (h in held.remove(from) ?: return) send(h.to, when (h.status and 0xF0) {
            0x90 -> byteArrayOf((h.status - 0x10).toByte(), h.key.toByte(), 0)
            0xB0 -> byteArrayOf(h.status.toByte(), 64, 0)
            else -> byteArrayOf(h.status.toByte(), 0, 64)
        })
    }
    private companion object { const val ECHO_MS = 30L }
}

private val NOTES = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

/** What was played, to show next to a device. Null when there is nothing to say: a key that comes up, the clock. */
fun midiText(m: ByteArray): String? {
    val s = m[0].toInt() and 0xFF
    if (s >= 0xF0) return null
    val a = m[1].toInt()
    val what = when (s and 0xF0) {
        0x90 -> if (m[2] > 0) NOTES[a % 12] + (a / 12 - 1) else return null
        0xA0, 0xD0 -> "Pressure"
        0xB0 -> "Control $a: ${m[2]}"
        0xC0 -> "Program ${a + 1}"
        0xE0 -> "Pitch bend"
        else -> return null
    }
    return "$what · channel ${(s and 15) + 1}"
}
