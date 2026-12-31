package fm1.core

import kotlin.math.abs
import kotlin.math.hypot

/** The FM-1's front, by the numbers the emulator knows it by. Keys go on where the buttons end. */
object Panel {
    val KNOBS = listOf("SELECT" to 0, "PRESET" to 6, "ALGO" to 1, "K1" to 2, "K2" to 3, "K3" to 4, "K4" to 5)
    val BUTTONS = listOf(
        listOf("OCT−" to 0, "FX" to 2, "SCL" to 3, "ENV" to 4, "LFO" to 5, "EDIT" to 6, "GLO" to 7),
        listOf("OCT+" to 1, "HOME" to 8, "SAVE" to 9, "ARP" to 10, "SEQ" to 11, "PLAY" to 12, "REC" to 13),
    )
    const val KEYS = 14
    val WHITES = (0..26).filter { (it + 5) % 12 !in setOf(1, 3, 6, 8, 10) }
    private val notes = listOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
    fun knob(id: Int) = KNOBS.first { it.second == id }.first
    /** A button by its label, a key by its note: F3 is the first. */
    fun key(id: Int) = BUTTONS.flatten().firstOrNull { it.second == id }?.first ?: (id - KEYS + 5).let { notes[it % 12] + (3 + it / 12) }
}

/**
 * What a spot on the firmware's screen does, as the emulator found out. [across] is the knob for a finger that moves
 * sideways, [along] the one for up and down, often the same; -1 is none. Their clicks are for each pixel right and down.
 * [key] is pressed as long as the finger stays; [sure] ones at once. [tried]: 0 nothing known yet, 1 the knobs, 2 everything.
 */
data class Spot(val across: Int = -1, val ax: Float = 0f, val ay: Float = 0f, val along: Int = -1, val bx: Float = 0f, val by: Float = 0f,
    val key: Int = -1, val sure: Boolean = false, val stale: Float = 0f, val tried: Int = 0) {
    constructor(f: (Int) -> Float) : this(f(0).toInt(), f(1), f(2), f(3).toInt(), f(4), f(5), f(6).toInt(), f(7) > 0, f(8), f(9).toInt())
}

/** What the fingers do to the instrument. [ask] answers later with [Fingers.known], [seek] turns a knob until a row is reached. */
interface Hands {
    fun key(id: Int, down: Boolean)
    fun turn(knob: Int, clicks: Int)
    fun ask(finger: Long, x: Float, y: Float)
    fun seek(x: Float, y: Float)
    /** A tap on a key: down, and up a moment later. */
    fun tap(id: Int)
}

/**
 * Fingers on the firmware's screen, in its own 240 x 240 pixels. A drag turns the knob that belongs there, a tap presses
 * the key or brings the cursor. A swipe where nothing belongs turns SELECT (up and down) or PRESET (sideways).
 */
class Fingers(private val hands: Hands) {
    /** A label for each finger, where it is. */
    data class Mark(val x: Float, val y: Float, val text: String)
    private enum class Mode { WAIT, KEY, DRAG }
    private class Finger(var x: Float, var y: Float) {
        val x0 = x; val y0 = y
        var spot: Spot? = null
        var mode = Mode.WAIT
        var up = false; var held = false
        var key = -1
        var askedX = x; var askedY = y
        val rest = HashMap<Int, Float>()
        var text = ""
        val moved get() = hypot(x - x0, y - y0) > SLOP
    }
    private val fingers = LinkedHashMap<Long, Finger>()
    val marks get() = fingers.values.filter { !it.up && it.text.isNotEmpty() }.map { Mark(it.x, it.y, it.text) }

    fun down(id: Long, x: Float, y: Float) { fingers[id] = Finger(x, y); hands.ask(id, x, y) }

    /** The answer to [Hands.ask]; it may come twice, first with only the knobs. */
    fun known(id: Long, s: Spot) {
        val f = fingers[id] ?: return
        if (f.mode == Mode.KEY) {
            // sliding on from pad to pad
            if (s.key >= 0 && s.sure && s.key != f.key) { release(f); press(f, s.key) }
            return
        }
        if (f.mode == Mode.DRAG || s.tried == 0) return
        f.spot = s
        when {
            f.moved && !(s.sure && s.across < 0 && s.along < 0) -> { drag(f); if (f.up) fingers.remove(id) }
            f.up -> if (s.tried == 2) { fingers.remove(id); tap(f, s) }
            s.key >= 0 && (s.sure || f.held) -> press(f, s.key)
        }
    }

    /** The finger has stayed for a moment. */
    fun held(id: Long) {
        val f = fingers[id] ?: return
        f.held = true
        val s = f.spot ?: return
        if (f.mode == Mode.WAIT && !f.up && !f.moved && s.key >= 0) press(f, s.key)
    }

    fun move(id: Long, x: Float, y: Float) {
        val f = fingers[id] ?: return
        val dx = x - f.x; val dy = y - f.y
        f.x = x; f.y = y
        when (f.mode) {
            Mode.WAIT -> if (f.moved && f.spot != null) drag(f)
            Mode.DRAG -> turn(f, dx, dy)
            Mode.KEY -> if (hypot(x - f.askedX, y - f.askedY) > SLOP) { f.askedX = x; f.askedY = y; hands.ask(id, x, y) }
        }
    }

    fun up(id: Long) {
        val f = fingers[id] ?: return
        val s = f.spot
        when {
            f.mode != Mode.WAIT -> { release(f); fingers.remove(id) }
            s != null && s.tried == 2 -> { fingers.remove(id); tap(f, s) }
            else -> f.up = true                 // the answer still comes
        }
    }

    /** No answer came, or the finger was taken away. */
    fun drop(id: Long) { fingers.remove(id)?.let(::release) }
    fun clear() { fingers.keys.toList().forEach(::drop) }

    private fun tap(f: Finger, s: Spot) { if (!f.moved) if (s.key >= 0) hands.tap(s.key) else hands.seek(f.x0, f.y0) }
    private fun press(f: Finger, key: Int) { f.mode = Mode.KEY; f.key = key; f.text = Panel.key(key); hands.key(key, true) }
    private fun release(f: Finger) { if (f.key >= 0) hands.key(f.key, false); f.key = -1 }
    private fun drag(f: Finger) { f.mode = Mode.DRAG; turn(f, f.x - f.x0, f.y - f.y0) }

    private fun turn(f: Finger, dx: Float, dy: Float) {
        val s = f.spot ?: return
        val clicks = LinkedHashMap<Int, Float>()
        when {
            s.across < 0 && s.along < 0 -> if (abs(f.x - f.x0) > abs(f.y - f.y0)) clicks[6] = -dx / SWIPE else clicks[0] = -dy / SWIPE
            // two knobs, one for each way: a pad for two values
            s.across >= 0 && s.along >= 0 && s.across != s.along -> { clicks[s.across] = dx * s.ax; clicks[s.along] = dy * s.by }
            s.along < 0 || s.across >= 0 && abs(dx) > abs(dy) -> clicks[s.across] = dx * s.ax
            else -> clicks[s.along] = dy * s.by
        }
        for ((knob, c) in clicks) {
            val sum = (f.rest[knob] ?: 0f) + c
            val n = sum.toInt()
            f.rest[knob] = sum - n
            if (n != 0) { hands.turn(knob, n); f.text = Panel.knob(knob) }
        }
    }

    companion object {
        /** Pixels a finger may move and still be a tap. */
        const val SLOP = 7f
        /** Pixels for a click of a swipe where nothing belongs. */
        const val SWIPE = 24f
        /** How long a finger stays to hold what is under it, in ms. */
        const val HOLD = 260L
    }
}
