package fm1.core

import kotlinx.coroutines.*
import kotlin.time.TimeSource

/**
 * The FM-1's own display over USB MIDI. Firmwares send it in one of four ways, and only while they are asked:
 * fm1-base's mirror ([MirrorDisplay]), Big Screen 1 and 2 ([BigScreen]) and Crate's own add-on ([AddOn]). Only the picture is asked for, never the remote control.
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

/**
 * The live screen add-on, for firmwares that cannot send their screen: whatever goes to the display goes to the computer as well, transfer by
 * transfer, the display's own commands included. SysEx F0 7D "LW": where in the transfer, its length if this is its start, then bytes or runs of
 * colour. It keeps no picture, so what was painted before anyone looked only comes when the firmware paints it again.
 */
internal class AddOn {
    val argb = IntArray(LCD_SIDE * LCD_SIDE) { 0xff000000.toInt() }
    private val from = intArrayOf(0, 0); private val to = intArrayOf(LCD_SIDE - 1, LCD_SIDE - 1)      // the window being painted: x, y
    private val last = IntArray(8); private var newest = 0
    private var command = 0; private var total = 0; private var next = 0
    private var cur = 0; private var left = 0; private var half = -1; private var second = false
    /** There is something new to show. */
    var painted = false

    private fun open() {
        cur = 0; half = -1
        left = maxOf(0, to[0] - from[0] + 1) * maxOf(0, to[1] - from[1] + 1)
    }
    private fun byte(b: Int) {
        if (half < 0) { half = b; return }
        val colour = half shl 8 or b; half = -1
        if (left <= 0) return
        val w = to[0] - from[0] + 1; val x = from[0] + cur % w; val y = from[1] + cur / w
        if (x < LCD_SIDE && y < LCD_SIDE) { argb[y * LCD_SIDE + x] = rgb565(colour); painted = true }
        cur++; left--
    }

    /** True when it was one of these. */
    fun apply(m: ByteArray): Boolean {
        val end = m.size - 1
        if (end < 7 || m.u(0) != 0xF0 || m.u(1) != 0x7D || m.u(2) != 'L'.code || m.u(3) != 'W'.code || m.u(end) != 0xF7 || (1 until end).any { m[it] < 0 }) return false
        fun n21(i: Int) = m.u(i) or (m.u(i + 1) shl 7) or (m.u(i + 2) shl 14)
        val head = n21(4); val at = head and 0x7FFFF; var i = 7
        if (at == 0) { if (end < 10) return true; total = n21(7); next = 0; i = 10 }
        if (at < next) return true
        if (at > next) { val gone = (at - next) / 2; cur += gone; left = maxOf(0, left - gone); next = at }              // a message got lost
        if (head and (1 shl 20) != 0) {
            val bytes = IntArray((end - i) / 2) { m.u(i + 2 * it) or (m.u(i + 2 * it + 1) and 1 shl 7) }
            next += bytes.size
            fun pair(k: Int) = bytes[k] shl 8 or bytes[k + 1]
            when {
                bytes.isEmpty() -> {}
                head and (1 shl 19) != 0 -> { command = bytes.last(); second = false; if (command == 0x2C) open() }
                command == 0x2A || command == 0x2B -> if (total == 4 && bytes.size == 4) { from[command - 0x2A] = pair(0); to[command - 0x2A] = pair(2) }
                total == 4 && bytes.size == 4 && left == 0 -> {          // a driver whose commands go another way: columns, then rows
                    val k = if (second) 1 else 0
                    from[k] = pair(0); to[k] = pair(2); second = !second
                    if (!second) open()
                }
                else -> bytes.forEach(::byte)
            }
            return true
        }
        // Pixels: whatever comes after them starts with columns again, also when we came in halfway.
        if (at == 0) { last.fill(0); newest = 0; second = false }
        while (i < end) {
            val op = m.u(i++); val colour: Int; var n: Int; val more: Boolean
            if (op >= 64) { colour = last[op shr 3 and 7]; n = op and 7; more = n == 7 }
            else {
                if (i + 2 > end) return true
                colour = (op and 3 shl 14) or (m.u(i) shl 7) or m.u(i + 1); i += 2
                last[newest++ and 7] = colour; n = op shr 2; more = n == 15
            }
            if (more) { if (i + 2 > end) return true; n += m.u(i) or (m.u(i + 1) shl 7); i += 2 }
            next += (n + 1) * 2
            repeat(n + 1) { byte(colour and 255); byte(colour shr 8) }
        }
        return true
    }

    companion object { val hello = byteArrayOf(0xF0.toByte(), 0x7D, 'L'.code.toByte(), 'V'.code.toByte(), 1, 0xF7.toByte()) }
}

/** M-VAVE's own V10 to V16 never send their display. Of any other firmware only asking tells. */
val Identity.canTryMirror get() = fm1Running && !isStock

private enum class Speaks { BASE, BIG1, BIG2, ADDED }

/** What came in while there is no picture yet: messages in all, and those with a picture in them. */
class Heard { var asked = 0; var messages = 0; var live = 0 }

/**
 * Asks for the display in each of the four ways until one is answered, and stays with that one. Runs until the viewer is closed or the
 * cable is lost. [draw] consumes the shared ARGB buffer synchronously.
 */
suspend fun mirrorScreen(transport: Transport, expected: Identity, patched: Boolean = false, clock: TimeSource = TimeSource.Monotonic, heardSoFar: Heard = Heard(), draw: (IntArray) -> Unit) {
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
        val added = AddOn()
        val start = clock.markNow()
        val candidate = expected.mightHavePatch()
        var asks = if (patched || candidate) 3 else 0
        var answered = false
        var sent = 0L
        var heard = 0L
        var drawn = -1L
        var changed = -1L          // since when there is something new to show
        var whole = false          // Big Screen 2: nothing of it is missing
        var again = false          // Big Screen 2: ask for the whole display once more
        suspend fun ask() = when (asks++ % 4) { 0 -> request(2); 1 -> link.send(BigScreen.hello2(true)); 2 -> link.send(BigScreen.hello1(true)); else -> link.send(AddOn.hello) }
        asked = true
        ask()
        while (true) {
            val msg = link.receive(35)
            val now = start.elapsedNow().inWholeMilliseconds
            if (msg != null) {
                heardSoFar.messages++
                val got = big.apply(msg)
                if (got == BigScreen.Got.NOTHING && (speaks == null || speaks == Speaks.ADDED) && added.apply(msg)) {
                    speaks = Speaks.ADDED; heard = now; heardSoFar.live++
                    if (added.painted) { added.painted = false; if (changed < 0) changed = now }
                } else if (got == BigScreen.Got.NOTHING) {
                    val f = if (speaks == null || speaks == Speaks.BASE) runCatching { Frame.decode(msg) }.getOrNull() else null
                    if (f != null) {
                        if (f.cmd in REQUEST..0x53) { heard = now; answered = true }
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
                draw(when (speaks) { Speaks.BASE -> base.argb; Speaks.ADDED -> added.argb; else -> big.argb })
                drawn = now
                changed = -1; whole = false
            }
            // Ask all four ways twice before offering anything. A partial reply, or a previously
            // installed patch waiting for the next redraw, never calls for a reinstall.
            val silent = candidate && !patched && speaks == null && !answered
            // A firmware with the patch says nothing until it paints, which may take until somebody touches it.
            if (drawn < 0 && now >= (if (silent) 1400 else if (patched) 120_000 else 4500)) {
                val port = link.desc?.id
                val product = if (silent && port != null) screenProduct(link, expected) else null
                val source = if (product != null && port != null) ScreenSource(port, expected, product) else null
                throw NoScreenData(source)
            }
            // Big Screen 1 and the add-on say nothing while the display stands still. A cable that is pulled out ends the loop by itself.
            check(speaks == Speaks.BIG1 || speaks == Speaks.ADDED || (speaks == null && patched) || now - heard < 5500) { "Screen updates stopped. Check the USB connection." }
            val wait = now - sent
            when (speaks) {
                null -> when {
                    // Its request holds only until another message, so the other ways to ask would hide it.
                    patched -> if (wait >= (if (now < 1500) 100 else 300)) { link.send(AddOn.hello); heardSoFar.asked++; sent = now }
                    wait >= (if (silent) 140 else 350) -> { ask(); sent = now }
                }
                Speaks.BASE -> if (wait >= 1500 || (base.gap && wait >= 500)) {
                    if (base.gap || now - heard > 3000) { base.refreshed(); request(2) } else request(1)
                    sent = now
                }
                // Some firmwares read one message each time they have painted: asked more often, they would still be at it long after the viewer is closed.
                Speaks.ADDED -> if (wait >= 300) { link.send(AddOn.hello); sent = now }
                Speaks.BIG1 -> if (wait >= 1000) { link.send(BigScreen.hello1(false)); sent = now }
                Speaks.BIG2 -> if (wait >= 1000 || again) { link.send(BigScreen.hello2(again)); again = false; sent = now }
            }
            // A continuous burst can keep receive() from suspending.
            if (msg != null) yield()
        }
    } finally {
        // Big Screen stops by itself 3 seconds after the last time it was asked. The add-on does after 0.8, and at once when it hears anything else.
        if (asked) withContext(NonCancellable) { runCatching { withTimeout(500) { when (speaks) {
            null, Speaks.BASE -> request(0)
            Speaks.ADDED -> link.send(Identity.request())
            else -> {}
        } } } }
        runCatching { link.close() }
    }
}
