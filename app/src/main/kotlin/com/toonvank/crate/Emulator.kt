package com.toonvank.crate

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean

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
    /** Keeps the calling thread off the phone's slow cores. */
    @JvmStatic external fun fast(): Int
}

/** A running preview. The audio device paces the emulation: a thread renders a block and waits until it is taken. */
class EmuSession(pkg: ByteArray, newChip: Boolean, mhz: Int) {
    private var h = Emulator.create(pkg, newChip, mhz)
    private val stop = AtomicBoolean(false)
    @Volatile var paused = false
    /** Share of real time one block takes: under 1 it keeps up. */
    @Volatile var load = 0f; private set
    @Volatile var failed: String? = null; private set
    private val thread = Thread({ loop() }, "fm1-emu")

    init { Emulator.volume(h, 850); thread.start() }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val fast = runCatching { Emulator.fast() }.getOrDefault(0)
        val fmt = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, MOST * 4)).setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).build()
        val buf = ShortArray(BLOCK * 2)
        // The less sound waits here, the sooner a key is heard. It becomes more each time the phone could not keep up.
        track.setBufferSizeInFrames(maxOf(LEAST, min / 4))
        var dry = 0; var blocks = 0
        try {
            track.play()
            while (!stop.get()) {
                if (paused) { track.pause(); while (paused && !stop.get()) Thread.sleep(40); track.play(); continue }
                val t = System.nanoTime()
                if (Emulator.render(h, buf, BLOCK) < 0) { failed = Emulator.error(h) ?: "The firmware stopped"; break }
                load += ((System.nanoTime() - t) / (BLOCK * 1e9f / RATE) - load) * 0.02f
                if (track.write(buf, 0, buf.size) < 0) { failed = "No sound output"; break }
                val n = track.underrunCount
                if (n > dry && track.bufferSizeInFrames < MOST) track.setBufferSizeInFrames(minOf(track.bufferSizeInFrames + LEAST / 2, MOST))
                dry = n
                if (BuildConfig.DEBUG && ++blocks % 860 == 0) android.util.Log.d("crate-emu", "load ${(load * 100).toInt()}% underruns $dry buffer ${track.bufferSizeInFrames} fast cores $fast")
            }
        } finally { runCatching { track.stop() }; track.release() }
    }

    fun screen(out: IntArray, seen: Int) = if (h == 0L) seen else Emulator.screen(h, out, seen)
    fun leds(out: FloatArray) { if (h != 0L) Emulator.leds(h, out) }
    fun key(id: Int, down: Boolean) { if (h != 0L) Emulator.key(h, id, down) }
    fun turn(enc: Int, clicks: Int) { if (h != 0L) Emulator.turn(h, enc, clicks) }

    /** From the UI thread, which is also the only one that uses the handle besides the audio thread. */
    fun close() { stop.set(true); thread.join(); val x = h; h = 0; Emulator.destroy(x) }

    private companion object { const val RATE = 44_100; const val BLOCK = 256; const val LEAST = 2048; const val MOST = 8192 }
}
