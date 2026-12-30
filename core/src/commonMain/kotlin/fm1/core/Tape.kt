package fm1.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/** The part of a take that is kept, in frames, with its fades. The same numbers are heard, drawn and exported. */
data class Cut(val from: Long, val to: Long, val fadeIn: Long = 0, val fadeOut: Long = 0) {
    val length get() = to - from
    /** Fades never overlap: in a short cut each gets at most half. */
    private val inn get() = minOf(fadeIn, length / 2)
    private val out get() = minOf(fadeOut, length / 2)
    fun gain(frame: Long): Float = when {
        frame < from || frame >= to -> 0f
        frame - from < inn -> (frame - from).toFloat() / inn
        to - frame <= out -> (to - frame - 1).toFloat() / out
        else -> 1f
    }
    fun moveFrom(v: Long, min: Long) = copy(from = v.coerceIn(0, maxOf(0, to - min)))
    fun moveTo(v: Long, min: Long, total: Long) = copy(to = v.coerceIn(minOf(total, from + min), total))
    /** Applies the gain to interleaved stereo that starts at [at]. */
    fun shape(b: ShortArray, n: Int, at: Long) { for (i in 0 until n / 2) { val g = gain(at + i); if (g != 1f) { b[i * 2] = (b[i * 2] * g).toInt().toShort(); b[i * 2 + 1] = (b[i * 2 + 1] * g).toInt().toShort() } } }
}

/**
 * Two reels as they really behave: the tape runs at one speed, so a full reel turns slowly and an empty one fast.
 * Radii are 0..1 of the flange, angles in degrees. [seconds] is how much tape is on the reel.
 */
class Reels(private val seconds: Double) {
    private val c = (FULL * FULL - HUB * HUB) / seconds
    private fun wound(t: Double) = sqrt(HUB * HUB + c * t.coerceIn(0.0, seconds))
    fun left(t: Double) = wound(seconds - t)
    fun right(t: Double) = wound(t)
    // dθ = speed·dt / r with r² growing evenly, so the angle follows from the radius alone.
    fun leftAngle(t: Double) = 2 * SPEED / c * (FULL - left(t)) * 180 / PI
    fun rightAngle(t: Double) = 2 * SPEED / c * (right(t) - HUB) * 180 / PI
    companion object { const val HUB = .34; const val FULL = .92; private const val SPEED = 1.5 }
}

/** Gathers the loudest sample of each of [count] equal parts of a take, block by block. */
class Peaks(private val count: Int, private val frames: Long) {
    val values = FloatArray(count)
    private var at = 0L
    fun add(b: ShortArray, n: Int) {
        for (i in 0 until n / 2) {
            val k = ((at + i) * count / maxOf(frames, 1)).toInt().coerceAtMost(count - 1)
            val p = maxOf(abs(b[i * 2].toInt()), abs(b[i * 2 + 1].toInt())) / 32768f
            if (p > values[k]) values[k] = p
        }
        at += n / 2
    }
}
