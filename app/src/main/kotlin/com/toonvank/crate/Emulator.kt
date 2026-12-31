package com.toonvank.crate

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.os.SystemClock
import fm1.core.Spot
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** fm1-emu (MIT, Joakim Eriksson) compiled for the phone: firmware code is translated to native code as it runs. */
object Emulator {
    /** Only 64-bit phones have the library. */
    val available: Boolean by lazy { runCatching { System.loadLibrary("crate_emu") }.isSuccess }
    @JvmStatic external fun create(pkg: ByteArray, newChip: Boolean, mhz: Int): Long
    @JvmStatic external fun destroy(h: Long)
    @JvmStatic external fun render(h: Long, out: ShortArray, frames: Int): Int
    @JvmStatic external fun screen(h: Long, out: IntArray, seen: Int): Int
    @JvmStatic external fun leds(h: Long, out: FloatArray)
    @JvmStatic external fun key(h: Long, id: Int, down: Boolean)
    @JvmStatic external fun turn(h: Long, enc: Int, clicks: Int)
    @JvmStatic external fun volume(h: Long, v: Int)
    @JvmStatic external fun error(h: Long): String?
    /** How often the phone ran out of sound so far; returns the clock the firmware runs at now, in MHz. */
    @JvmStatic external fun drops(h: Long, n: Int): Int
    /** Keeps the calling thread off the phone's slow cores. */
    @JvmStatic external fun fast(): Int
    /** Finds out what a finger on the screen means: copies of the firmware try every knob and key. 0 when that is not possible. */
    @JvmStatic external fun finger(pkg: ByteArray, newChip: Boolean, mhz: Int): Long
    @JvmStatic external fun fingerEnd(f: Long)
    /** Takes a second or two; [fingerStop] ends it. */
    @JvmStatic external fun look(f: Long, h: Long, soon: Boolean)
    @JvmStatic external fun fingerStop(f: Long)
    @JvmStatic external fun spot(f: Long, h: Long, x: Float, y: Float, out: FloatArray)
    @JvmStatic external fun stale(f: Long, h: Long): Float
    @JvmStatic external fun seek(f: Long, x: Float, y: Float): Int
    /** Something to follow and stop [screenRecipe] and [screenCheck] with: thousandths done, and [workEnd] after they returned. */
    @JvmStatic external fun work(): Long
    @JvmStatic external fun workAt(w: Long): Int
    @JvmStatic external fun workStop(w: Long)
    @JvmStatic external fun workEnd(w: Long)
    /** "+" and the answer, or "-" and why not. They take minutes. */
    @JvmStatic external fun screenRecipe(pkg: ByteArray, newChip: Boolean, size: Int, w: Long): String?
    @JvmStatic external fun screenCheck(original: ByteArray, patched: ByteArray, newChip: Boolean, w: Long): String?
}

/** Makes a live screen for a firmware that nobody tried, with the emulator on this phone. */
object PhoneLab : fm1.core.ScreenLab {
    override suspend fun recipe(pkg: ByteArray, newChip: Boolean, senderSize: Int, at: (Float) -> Unit) = work(at) { Emulator.screenRecipe(pkg, newChip, senderSize, it) }
    override suspend fun check(original: ByteArray, patched: ByteArray, newChip: Boolean, at: (Float) -> Unit) = work(at) { Emulator.screenCheck(original, patched, newChip, it) }

    private suspend fun work(at: (Float) -> Unit, run: (Long) -> String?): String {
        val w = Emulator.work()
        try {
            val answer = kotlinx.coroutines.coroutineScope {
                val job = async(kotlinx.coroutines.Dispatchers.Default) { runCatching { run(w) }.getOrNull() }
                // Leaving does not end what the library is doing: it is told to stop, and waited for.
                try { while (job.isActive) { at(Emulator.workAt(w) / 1000f); delay(200) } } finally { Emulator.workStop(w) }
                job.await()
            }
            if (answer == null || !answer.startsWith("+")) throw fm1.core.NoScreen(answer?.drop(1)?.takeIf { it.isNotBlank() } ?: "the emulator could not run it")
            return answer.drop(1)
        } finally { Emulator.workEnd(w) }
    }
}

/** A running preview. The audio device paces the emulation: a thread renders a block and waits until it is taken.
 *  [mhz] is the clock it starts at: it goes up when the firmware needs more, and down when the phone does not keep up. */
class EmuSession(private val app: Context, pkg: ByteArray, newChip: Boolean, mhz: Int, private val clocked: (Int) -> Unit = {}) {
    private val live = Emulator.create(pkg, newChip, mhz)
    private var h = live
    private val stop = AtomicBoolean(false)
    @Volatile var paused = false
    /** When it last made a sound. */
    @Volatile private var heard = 0L
    /** It plays, or did a moment ago. */
    val sounding get() = !paused && failed == null && quiet < 5000
    val quiet get() = SystemClock.elapsedRealtime() - heard
    /** Share of real time one block takes: under 1 it keeps up. */
    @Volatile var load = 0f; private set
    @Volatile var failed: String? = null; private set
    @Volatile var clock = mhz; private set
    private val thread = Thread({ loop() }, "fm1-emu")
    private val finder = Thread({ find(pkg, newChip, mhz) }, "fm1-touch")

    init { Emulator.volume(h, 850); thread.start(); finder.start() }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val fast = runCatching { Emulator.fast() }.getOrDefault(0)
        val fmt = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, MOST * 4)).setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).build()
        val buf = ShortArray(BLOCK * 2)
        // The less sound waits here, the sooner a key is heard. It becomes more each time the phone could not keep up,
        // and what it took is where the next preview starts.
        track.setBufferSizeInFrames(maxOf(wait, min / 4))
        // Without this a phone slows its cores down between two blocks, and the next one is late.
        val hint = if (Build.VERSION.SDK_INT < 31) null else runCatching {
            app.getSystemService(PerformanceHintManager::class.java)?.createHintSession(intArrayOf(Process.myTid()), BLOCK * 1_000_000_000L / RATE * 6 / 10)
        }.getOrNull()
        var worked = 0L
        var dry = 0; var blocks = 0
        try {
            track.play()
            while (!stop.get()) {
                if (paused) { track.pause(); while (paused && !stop.get()) Thread.sleep(40); track.play(); continue }
                val t = System.nanoTime()
                if (Emulator.render(live, buf, BLOCK) < 0) { failed = Emulator.error(live) ?: "The firmware stopped"; break }
                if (buf.any { it > 60 || it < -60 }) heard = SystemClock.elapsedRealtime()
                val took = System.nanoTime() - t
                load += (took / (BLOCK * 1e9f / RATE) - load) * 0.02f
                worked += took
                if (++blocks % 4 == 0) { if (Build.VERSION.SDK_INT >= 31) runCatching { hint?.reportActualWorkDuration(maxOf(1, worked / 4)) }; worked = 0 }
                if (track.write(buf, 0, buf.size) < 0) { failed = "No sound output"; break }
                val n = track.underrunCount
                if (n > dry && track.bufferSizeInFrames < MOST) wait = track.setBufferSizeInFrames(minOf(track.bufferSizeInFrames + LEAST, MOST)).coerceIn(LEAST, MOST)
                dry = n
                Emulator.drops(live, dry).let { if (it != clock) { clock = it; clocked(it) } }
                if (BuildConfig.DEBUG && blocks % 860 == 0) android.util.Log.d("crate-emu", "load ${(load * 100).toInt()}% at $clock MHz underruns $dry buffer ${track.bufferSizeInFrames} fast cores $fast")
            }
        } finally { runCatching { track.stop() }; track.release(); if (Build.VERSION.SDK_INT >= 31) runCatching { hint?.close() } }
    }

    fun screen(out: IntArray, seen: Int) = if (h == 0L) seen else Emulator.screen(h, out, seen)
    fun leds(out: FloatArray) { if (h != 0L) Emulator.leds(h, out) }
    fun key(id: Int, down: Boolean) { if (h != 0L) { Emulator.key(h, id, down); touched() } }
    fun turn(enc: Int, clicks: Int) { if (h != 0L) { Emulator.turn(h, enc, clicks); touched() } }

    // ---- what a finger on the screen means ----
    /** Its screen is in view: only then is it worth finding out. */
    @Volatile var watched = false
    @Volatile private var finger = 0L
    @Volatile private var inputs = 0
    @Volatile private var inputAt = 0L
    /** The inputs before the last look, when it was, and how many there were. */
    @Volatile private var seen = -1
    @Volatile private var lookedAt = 0L
    @Volatile private var looks = 0
    @Volatile private var soon = false
    private val row = AtomicReference<Pair<Float, Float>?>()
    private val wake = Object()
    private fun nudge() = synchronized(wake) { wake.notifyAll() }
    private fun touched() { inputs++; inputAt = SystemClock.elapsedRealtime() }

    private fun find(pkg: ByteArray, newChip: Boolean, mhz: Int) {
        val f = runCatching { Emulator.finger(pkg, newChip, mhz) }.getOrDefault(0L)
        if (f == 0L) return
        finger = f
        // The sound goes first. (The threads that try things take this over from this one.)
        Process.setThreadPriority(8)
        // A firmware that has just started, or shows something for a moment, looks different a little later. One that
        // always moves is looked at less and less.
        var again = 1000L
        // The start is the hardest part for the phone.
        val born = SystemClock.elapsedRealtime()
        while (!stop.get()) {
            row.getAndSet(null)?.let { (x, y) ->
                val r = Emulator.seek(f, x, y)
                if (r != 0 && !stop.get()) { Emulator.turn(live, r / 256, r % 256 - 128); touched() }
            }
            val now = SystemClock.elapsedRealtime()
            val used = inputs != seen
            val due = soon || now - born > 3000 && (if (used) now - inputAt > QUIET else now - lookedAt > again && Emulator.stale(f, live) > .12f)
            if (!watched || paused || !due) { synchronized(wake) { if (!stop.get() && row.get() == null) wake.wait(60) }; continue }
            again = if (used) 1000L else minOf(again * 2, 60_000L)
            seen = inputs
            val quick = soon; soon = false
            Emulator.look(f, live, quick)
            lookedAt = SystemClock.elapsedRealtime(); looks++
            if (BuildConfig.DEBUG) android.util.Log.d("crate-emu", "looked in ${lookedAt - now} ms")
        }
        Emulator.fingerEnd(f)
    }

    /** What is at this spot of the screen, 0 to 240. Answers at once when it is known; otherwise with the knobs first and then with everything. */
    suspend fun spot(x: Float, y: Float, answer: (Spot) -> Unit) {
        val out = FloatArray(10)
        fun now(): Spot { val f = finger; if (f == 0L || h == 0L) return Spot(); Emulator.spot(f, h, x, y, out); return Spot { out[it] } }
        fun Spot.old() = tried == 0 || stale > .35f
        var s = now()
        if (s.old() && (inputs != seen || s.tried == 0 || SystemClock.elapsedRealtime() - lookedAt > 8000)) {
            val before = looks
            soon = true; finger.let { if (it != 0L) Emulator.fingerStop(it) }; nudge()
            withTimeoutOrNull(4000) { while (s.old() && looks < before + 2) { delay(15); s = now() } }
        }
        if (s.tried == 1) { answer(s); withTimeoutOrNull(4000) { while (s.tried < 2) { delay(15); s = now() } } }
        answer(s.copy(tried = 2))
    }

    /** Turn the knob that brings the cursor here, if there is one. */
    fun seek(x: Float, y: Float) { row.set(x to y); nudge() }

    /** From the UI thread, which is also the only one that uses the handle besides its own threads. */
    fun close() {
        stop.set(true); h = 0
        finger.let { if (it != 0L) Emulator.fingerStop(it) }
        finger = 0; nudge()
        Thread { thread.join(); finder.join(); Emulator.destroy(live) }.start()
    }

    private companion object {
        /** The sound waiting to be played, in frames, that was enough for this phone so far. */
        @Volatile var wait = 2048
        const val RATE = 44_100; const val BLOCK = 256; const val LEAST = 2048; const val MOST = 8192; const val QUIET = 250L
    }
}
