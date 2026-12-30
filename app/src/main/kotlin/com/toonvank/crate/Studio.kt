package com.toonvank.crate

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import fm1.core.Cut
import fm1.core.Peaks
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

private const val RATE = Recorder.RATE

/** The samples of a take, read where they are asked for. */
class TapeFile(file: File) : AutoCloseable {
    private val f = RandomAccessFile(file, "r")
    val frames = (f.length() - 44).coerceAtLeast(0) / 4
    private val bytes = ByteBuffer.allocate(8192 * 4).order(ByteOrder.LITTLE_ENDIAN)
    /** Fills [out] with stereo from [at]; returns the number of samples. */
    fun read(out: ShortArray, at: Long): Int {
        val n = minOf(out.size / 2L, frames - at, 8192L).toInt(); if (n <= 0) return 0
        f.seek(44 + at * 4); f.readFully(bytes.array(), 0, n * 4)
        bytes.clear(); bytes.asShortBuffer().get(out, 0, n * 2); return n * 2
    }
    fun peaks(count: Int): FloatArray {
        val p = Peaks(count, frames); val b = ShortArray(16384); var at = 0L
        while (true) { val n = read(b, at); if (n == 0) return p.values; p.add(b, n); at += n / 2 }
    }
    override fun close() = f.close()
}

/** Plays a take with its cut and fades. The audio device sets the pace; the screen reads [position] and [levels]. */
class TapePlayer(file: File) {
    private val tape = TapeFile(file)
    val frames = tape.frames
    @Volatile var cut = Cut(0, frames)
    @Volatile var loop = false
    var playing by mutableStateOf(false); private set
    @Volatile private var want = 0L
    @Volatile private var jump = false
    @Volatile var position = 0L; private set
    @Volatile var left = 0f; private set
    @Volatile var right = 0f; private set
    @Volatile private var open = true
    private val lock = Object()
    private val thread = Thread({ run() }, "crate-tape").apply { start() }

    fun play() { if (frames == 0L) return; if (position >= cut.to - 1 || position < cut.from) seek(cut.from); playing = true; synchronized(lock) { lock.notifyAll() } }
    fun pause() { playing = false }
    fun seek(f: Long) { val v = f.coerceIn(0, maxOf(0, frames - 1)); want = v; position = v; jump = true }

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val fmt = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val track = AudioTrack.Builder().setAudioFormat(fmt).setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT), BLOCK * 4 * 3))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).build()
        val b = ShortArray(BLOCK * 2)
        var at = 0L
        try {
            while (open) {
                if (!playing) { track.pause(); track.flush(); left = 0f; right = 0f; synchronized(lock) { while (!playing && open) lock.wait(500) }; at = position; if (!open) break; track.play() }
                if (jump) { jump = false; at = want; track.pause(); track.flush(); track.play() }
                val c = cut
                if (at >= c.to || at < c.from) { if (loop || at < c.from) at = c.from else { playing = false; position = c.from; continue } }
                val n = minOf(tape.read(b, at), ((c.to - at) * 2).coerceAtMost(b.size.toLong()).toInt())
                if (n <= 0) { playing = false; continue }
                c.shape(b, n, at)
                var l = 0; var r = 0
                for (i in 0 until n step 2) { l = maxOf(l, abs(b[i].toInt())); r = maxOf(r, abs(b[i + 1].toInt())) }
                if (track.write(b, 0, n) < 0) { playing = false; continue }
                left = maxOf(l / 32768f, left * .82f); right = maxOf(r / 32768f, right * .82f)
                at += n / 2; if (!jump) position = at
            }
        } finally { runCatching { track.stop() }; track.release(); tape.close() }
    }
    fun close() { open = false; playing = false; synchronized(lock) { lock.notifyAll() }; thread.join(1500) }
    private companion object { const val BLOCK = 1024 }
}

/** Writes the cut of a take as a new WAV. */
fun exportWav(from: File, cut: Cut, to: File, progress: (Float) -> Unit) {
    val part = File(to.path + ".part")
    try {
        TapeFile(from).use { t -> part.outputStream().buffered().use { o ->
            o.write(Recorder.header(cut.length * 4)); each(t, cut) { b, n, at -> val x = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN); x.asShortBuffer().put(b, 0, n); o.write(x.array()); progress((at - cut.from).toFloat() / cut.length) }
        } }
        check(part.renameTo(to)) { "The file could not be written" }
    } finally { part.delete() }
}

/** Two of these are one picture at 30 a second, so the film runs evenly; small enough for the sound encoder. */
private const val FILM_BLOCK = RATE / 60

private inline fun each(t: TapeFile, cut: Cut, f: (ShortArray, Int, Long) -> Unit) {
    val b = ShortArray(FILM_BLOCK * 2); var at = cut.from
    while (at < cut.to) { val n = minOf(t.read(b, at).toLong(), (cut.to - at) * 2).toInt(); if (n <= 0) break; cut.shape(b, n, at); f(b, n, at); at += n / 2 }
}

/** The cut as a video of the turning deck, drawn by the same code as the screen. */
fun exportVideo(from: File, cut: Cut, peaks: FloatArray, title: String, text: TextMeasurer, to: File, progress: (Float) -> Unit) {
    val part = File(to.path + ".part"); var mp4: Mp4? = null
    try {
        TapeFile(from).use { t ->
            val v = Mp4(part); mp4 = v
            val img = ImageBitmap(Mp4.W, Mp4.H); val canvas = Canvas(img); val scope = CanvasDrawScope(); val px = IntArray(Mp4.W * Mp4.H)
            var next = 0L; var l = 0f; var r = 0f
            each(t, cut) { b, n, at ->
                val out = at - cut.from
                for (i in 0 until n step 2) { l = maxOf(l, abs(b[i].toInt()) / 32768f); r = maxOf(r, abs(b[i + 1].toInt()) / 32768f) }
                if (out >= next) {
                    next += RATE / 30
                    scope.draw(Density(2f), LayoutDirection.Ltr, canvas, Size(Mp4.W.toFloat(), Mp4.H.toFloat())) { film(text, title, out / RATE.toDouble(), cut.length / RATE.toDouble(), peaks, at.toFloat() / t.frames, cut.from.toFloat() / t.frames, cut.to.toFloat() / t.frames, l, r) }
                    img.asAndroidBitmap().getPixels(px, 0, Mp4.W, 0, 0, Mp4.W, Mp4.H); v.frame(px, out); l *= .7f; r *= .7f
                    progress(out.toFloat() / cut.length)
                }
                val x = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN); x.asShortBuffer().put(b, 0, n); v.sound(x.array(), n * 2, out)
            }
            v.finish(cut.length)
        }
        mp4?.release(); mp4 = null
        check(part.renameTo(to)) { "The video could not be written" }
    } finally { mp4?.release(); part.delete() }
}
