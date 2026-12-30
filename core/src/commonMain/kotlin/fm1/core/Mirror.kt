package fm1.core

import kotlinx.coroutines.*
import kotlin.time.TimeSource

/** fm1-base USB screen mirror. Only the display subscription is used, never the remote-control commands. */
private const val REQUEST = 0x50
private const val RECT = 0x51
private const val FILL = 0x52
const val LCD_SIDE = 240

private fun ByteArray.u(i: Int) = this[i].toInt() and 255

/** Each rectangle has its own colour cache. Validate it in scratch space before changing the displayed pixels. */
internal class MirrorDisplay {
    val argb = IntArray(LCD_SIDE * LCD_SIDE) { 0xff000000.toInt() }
    private val scratch = IntArray(argb.size)
    private val cache = IntArray(64)
    private var next = -1
    var gap = false
        private set

    fun refreshed() { gap = false; next = -1 }

    fun apply(frame: Frame): Boolean {
        if (frame.cmd != RECT && frame.cmd != FILL) return false
        val b = frame.body
        fun invalid(): Boolean { gap = true; return false }
        if (b.size < 6) return invalid()
        val x = b.u(0); val y = b.u(1); val w = b.u(2); val h = b.u(3)
        if (w == 0 || h == 0 || x + w > LCD_SIDE || y + h > LCD_SIDE) return invalid()
        if (next >= 0 && b.u(4) != next) gap = true
        next = (b.u(4) + 1) and 255
        if (frame.cmd == FILL) {
            if (b.size != 7) return invalid()
            val colour = rgb565(b.u(5) * 256 + b.u(6))
            for (row in y until y + h) {
                val start = row * LCD_SIDE + x
                argb.fill(colour, start, start + w)
            }
        } else {
            cache.fill(rgb565(0))
            var colour = rgb565(0)
            var i = 5
            var written = 0
            while (i < b.size) {
                val op = b.u(i++)
                val count = when {
                    op < 128 -> op + 1
                    op < 192 -> { colour = cache[op and 63]; 1 }
                    else -> {
                        if (i + 2 > b.size) return invalid()
                        val v = b.u(i) * 256 + b.u(i + 1)
                        i += 2
                        colour = rgb565(v)
                        cache[((v * 40503) ushr 10) and 63] = colour
                        (op and 63) + 1
                    }
                }
                if (written + count > w * h) return invalid()
                scratch.fill(colour, written, written + count)
                written += count
            }
            if (written != w * h) return invalid()
            for (row in 0 until h) scratch.copyInto(argb, (y + row) * LCD_SIDE + x, row * w, (row + 1) * w)
        }
        return true
    }

    private fun rgb565(v: Int): Int {
        val r = v ushr 11; val g = (v ushr 5) and 63; val b = v and 31
        return 0xff000000.toInt() or ((r * 255 / 31) shl 16) or ((g * 255 / 63) shl 8) or (b * 255 / 31)
    }
}

val Identity.canTryMirror get() = fm1Running && !isStock && !text.startsWith("FM-1_8")

/** Runs until the viewer is closed or the cable is lost. [draw] consumes the shared ARGB buffer synchronously. */
suspend fun mirrorScreen(transport: Transport, expected: Identity, draw: (IntArray) -> Unit) {
    check(expected.canTryMirror) { "This firmware does not support the fm1-base screen mirror." }
    check(!severalFm1(transport.list())) { MULTIPLE }
    val link = transport.open(2000, ::looksFm1) ?: throw LinkLost("Cannot open the FM-1. Close other MIDI apps and check again.")
    var requested = false
    suspend fun request(op: Byte) = link.send(Frame(REQUEST, byteArrayOf(op)).encode())
    try {
        check(identify(link, 1000).identity == expected) { "The FM-1 changed or did not answer. Check again." }
        val screen = MirrorDisplay()
        val start = TimeSource.Monotonic.markNow()
        var sent = 0L
        var heard = 0L
        var drawn = -1L
        var changed = false
        request(2)
        requested = true
        while (true) {
            val msg = link.receive(35)
            val now = start.elapsedNow().inWholeMilliseconds
            val f = msg?.let { runCatching { Frame.decode(it) }.getOrNull() }
            if (f != null) {
                if (f.cmd in REQUEST..0x53) heard = now
                if (screen.apply(f)) changed = true
            }
            if (changed && (drawn < 0 || now - drawn >= 33)) {
                draw(screen.argb)
                drawn = now
                changed = false
            }
            check(drawn >= 0 || now < 4500) { "No screen data. This requires firmware with fm1-base USB mirroring enabled." }
            check(now - heard < 5500) { "Screen updates stopped. Check the USB connection." }
            if (now - sent >= 1500 || (screen.gap && now - sent >= 500)) {
                if (screen.gap || drawn < 0 || now - heard > 3000) { screen.refreshed(); request(2) }
                else request(1)
                sent = now
            }
            // A continuous burst can keep receive() from suspending.
            if (msg != null) yield()
        }
    } finally {
        if (requested) withContext(NonCancellable) { runCatching { withTimeout(500) { request(0) } } }
        runCatching { link.close() }
    }
}
