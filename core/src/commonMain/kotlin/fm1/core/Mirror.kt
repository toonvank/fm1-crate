package fm1.core

import kotlinx.coroutines.*
import kotlin.time.TimeSource

/**
 * The FM-1's own display over USB MIDI. Firmwares send it in one of three ways, and only when asked about once a second:
 * fm1-base's mirror ([MirrorDisplay]) and Big Screen 1 and 2 ([BigScreen]). Only the picture is asked for, never the remote control.
 */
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

}

private fun rgb565(v: Int): Int {
    val r = v ushr 11; val g = (v ushr 5) and 63; val b = v and 31
    return 0xff000000.toInt() or ((r * 255 / 31) shl 16) or ((g * 255 / 63) shl 8) or (b * 255 / 31)
}

/**
 * Big Screen, SysEx F0 7D .. F7. Version 1 ("FS", Patrick F. Kellogg) sends rows as they are painted. Version 2 ("BS", David Konsumer)
 * sends the tiles that changed, and says when a picture is whole.
 */
internal class BigScreen {
    enum class Got { NOTHING, ROW, INFO, PAINTED, WHOLE }
    val argb = IntArray(LCD_SIDE * LCD_SIDE) { 0xff000000.toInt() }
    private val cache = IntArray(64)

    fun apply(m: ByteArray): Got {
        val end = m.size - 1
        if (end < 5 || m.u(0) != 0xF0 || m.u(1) != 0x7D || m.u(end) != 0xF7 || (1 until end).any { m[it] < 0 }) return Got.NOTHING
        fun n14(i: Int) = m.u(i) or (m.u(i + 1) shl 7)
        val kind = m.u(4)
        return when {
            m.u(2) == 'F'.code && m.u(3) == 'S'.code -> {
                if (kind != 1 || end < 9 || n14(5) >= LCD_SIDE) return Got.NOTHING
                row(n14(5), n14(7), m, end); Got.ROW
            }
            m.u(2) != 'B'.code || m.u(3) != 'S'.code -> Got.NOTHING
            kind == 1 && end >= 11 -> Got.INFO
            kind == 2 && end >= 13 -> { tile(n14(5), n14(7), n14(9), n14(11), m, end); Got.PAINTED }
            kind == 3 -> Got.WHOLE
            else -> Got.NOTHING
        }
    }

    private fun row(y: Int, from: Int, m: ByteArray, end: Int) {
        var x = from
        for (i in 9..end - 4 step 4) {
            val colour = rgb565((m.u(i + 1) or (m.u(i + 2) shl 7) or (m.u(i + 3) shl 14)) and 0xFFFF)
            repeat(m.u(i)) { if (x < LCD_SIDE) argb[y * LCD_SIDE + x] = colour; x++ }
        }
    }

    /** Colours are new, from the cache, or the last one repeated. Both start afresh in every message. What falls outside the display is left out. */
    private fun tile(x0: Int, y0: Int, w: Int, h: Int, m: ByteArray, end: Int) {
        val total = w * h
        cache.fill(rgb565(0))
        var colour = rgb565(0); var at = 0; var i = 13
        while (i < end && at < total) {
            val op = m.u(i++)
            val count = when {
                op < 0x40 -> { colour = cache[op]; 1 }
                op < 0x60 -> (op and 31) + 1
                op < 0x70 -> { if (i >= end) return; (((op and 15) shl 7) or m.u(i++)) + 33 }
                op < 0x74 -> {
                    if (i + 2 > end) return
                    val v = ((op and 3) shl 14) or (m.u(i) shl 7) or m.u(i + 1)
                    i += 2
                    colour = rgb565(v)
                    cache[((v ushr 11) * 3 + ((v ushr 5) and 63) * 5 + (v and 31) * 7) and 63] = colour
                    1
                }
                else -> return
            }
            for (p in at until minOf(at + count, total)) {
                val x = x0 + p % w; val y = y0 + p / w
                if (x < LCD_SIDE && y < LCD_SIDE) argb[y * LCD_SIDE + x] = colour
            }
            at += count
        }
    }

    companion object {
        private fun message(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
        /** [all]: send the whole display again, not only what changes. */
        fun hello1(all: Boolean) = message(0xF0, 0x7D, 'F'.code, 'S'.code, if (all) 1 else 0, 0xF7)
        fun hello2(all: Boolean) = message(0xF0, 0x7D, 'B'.code, 'S'.code, 0, 2, if (all) 1 else 0, 0xF7)
    }
}

/** M-VAVE's own V10 to V16 never send their display. Of any other firmware only asking tells. */
val Identity.canTryMirror get() = fm1Running && !isStock

private enum class Speaks { BASE, BIG1, BIG2 }

/**
 * Asks for the display in each of the three ways until one is answered, and stays with that one. Runs until the viewer is closed or the
 * cable is lost. [draw] consumes the shared ARGB buffer synchronously.
 */
suspend fun mirrorScreen(transport: Transport, expected: Identity, draw: (IntArray) -> Unit) {
    check(expected.canTryMirror) { "M-VAVE's own firmware does not send its screen." }
    check(!severalFm1(transport.list())) { MULTIPLE }
    val link = transport.open(2000, ::looksFm1) ?: throw LinkLost("Cannot open the FM-1. Close other MIDI apps and check again.")
    var asked = false
    var speaks: Speaks? = null
    suspend fun request(op: Byte) = link.send(Frame(REQUEST, byteArrayOf(op)).encode())
    try {
        check(identify(link, 1000).identity == expected) { "The FM-1 changed or did not answer. Check again." }
        val base = MirrorDisplay()
        val big = BigScreen()
        val start = TimeSource.Monotonic.markNow()
        var asks = 0
        var sent = 0L
        var heard = 0L
        var drawn = -1L
        var changed = -1L          // since when there is something new to show
        var whole = false          // Big Screen 2: nothing of it is missing
        var again = false          // Big Screen 2: ask for the whole display once more
        suspend fun ask() = when (asks++ % 3) { 0 -> request(2); 1 -> link.send(BigScreen.hello2(true)); else -> link.send(BigScreen.hello1(true)) }
        asked = true
        ask()
        while (true) {
            val msg = link.receive(35)
            val now = start.elapsedNow().inWholeMilliseconds
            if (msg != null) {
                val got = big.apply(msg)
                if (got == BigScreen.Got.NOTHING) {
                    val f = if (speaks == null || speaks == Speaks.BASE) runCatching { Frame.decode(msg) }.getOrNull() else null
                    if (f != null) {
                        if (f.cmd in REQUEST..0x53) heard = now
                        if (base.apply(f)) { speaks = Speaks.BASE; if (changed < 0) changed = now }
                    }
                } else if (speaks != Speaks.BASE && (got != BigScreen.Got.ROW || speaks != Speaks.BIG2)) {
                    // A firmware that knows both versions may answer the first before the second: the second is the better one.
                    if (got == BigScreen.Got.ROW) speaks = Speaks.BIG1
                    else { if (speaks == Speaks.BIG1 || now - heard > 2500) again = true; speaks = Speaks.BIG2 }
                    heard = now
                    if (got == BigScreen.Got.WHOLE) whole = changed >= 0
                    else if (got != BigScreen.Got.INFO) { whole = false; if (changed < 0) changed = now }
                }
            }
            // A picture that changes faster than USB carries it may not be whole for a while: then show what there is.
            val due = changed >= 0 && if (speaks == Speaks.BIG2) (whole && now - drawn >= 16) || now - changed >= 60 else drawn < 0 || now - drawn >= 33
            if (due) {
                draw(if (speaks == Speaks.BASE) base.argb else big.argb)
                drawn = now
                changed = -1; whole = false
            }
            check(drawn >= 0 || now < 4500) { "No screen data. This firmware does not send its screen. Discover has a filter for the ones that do." }
            // Big Screen 1 says nothing while its display stands still. A cable that is pulled out ends the loop by itself.
            check(speaks == Speaks.BIG1 || now - heard < 5500) { "Screen updates stopped. Check the USB connection." }
            val wait = now - sent
            when (speaks) {
                null -> if (wait >= 350) { ask(); sent = now }
                Speaks.BASE -> if (wait >= 1500 || (base.gap && wait >= 500)) {
                    if (base.gap || now - heard > 3000) { base.refreshed(); request(2) } else request(1)
                    sent = now
                }
                Speaks.BIG1 -> if (wait >= 1000) { link.send(BigScreen.hello1(false)); sent = now }
                Speaks.BIG2 -> if (wait >= 1000 || again) { link.send(BigScreen.hello2(again)); again = false; sent = now }
            }
            // A continuous burst can keep receive() from suspending.
            if (msg != null) yield()
        }
    } finally {
        // Big Screen stops by itself 3 seconds after the last time it was asked.
        if (asked && (speaks == null || speaks == Speaks.BASE)) withContext(NonCancellable) { runCatching { withTimeout(500) { request(0) } } }
        runCatching { link.close() }
    }
}
