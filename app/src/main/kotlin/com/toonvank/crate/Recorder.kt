package com.toonvank.crate

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import kotlin.math.abs

/** One finished recording: the sound as WAV, and a video with the firmware's screen unless the phone could not make one. */
class Recording(val name: String, val wav: File, val video: File?, val at: Long) {
    val seconds get() = ((wav.length() - 44).coerceAtLeast(0) / (4 * Recorder.RATE)).toInt()
    val bytes get() = wav.length() + (video?.length() ?: 0)

    companion object {
        fun all(dir: File): List<Recording> = dir.listFiles { f -> f.extension == "wav" }.orEmpty().map { w ->
            Recording(w.nameWithoutExtension, w, File(dir, "${w.nameWithoutExtension}.mp4").takeIf { it.exists() }, w.lastModified())
        }.sortedByDescending { it.at }
    }
}

/**
 * Records a preview from inside: the samples and the picture the firmware makes, no microphone and no screen capture.
 * The emulator's thread hands over blocks and never waits; everything else happens on a thread of its own.
 * Times come from the number of samples, so sound and picture stay together even when the phone stutters.
 */
class Recorder(private val dir: File, private val name: String, private val title: String, private val maker: String, private val done: (error: String?) -> Unit) {
    private class Item(val sound: ShortArray?, val picture: IntArray?, val at: Long)
    private val queue = LinkedBlockingQueue<Item>()
    private val spare = ConcurrentLinkedQueue<IntArray>().apply { repeat(6) { add(IntArray(SIDE * SIDE)) } }
    private var pos = 0L
    private var nextPicture = 0L
    private var seen = -1
    @Volatile private var closed = false
    /** Loudest sample of each twentieth of a second, for the moving wave. */
    private val peaks = FloatArray(PEAKS)
    @Volatile private var peakCount = 0
    private var peak = 0
    @Volatile var seconds = 0; private set
    val full get() = seconds >= MAX_SECONDS

    init { Thread({ write() }, "crate-recorder").start() }

    /** On the emulator's thread, after each block. [screen] fills the array when the picture is not the one with the given number. */
    fun block(sound: ShortArray, screen: (IntArray, Int) -> Int) {
        if (closed || full) return
        if (pos >= nextPicture) {
            nextPicture += RATE / 30
            // No spare: the video encoder is behind. The picture then comes a moment later, the sound is never skipped.
            spare.poll()?.let { px -> val f = screen(px, seen); if (f != seen) { seen = f; queue.add(Item(null, px, pos)) } else spare.add(px) }
        }
        queue.add(Item(sound.copyOf(), null, pos))
        for (s in sound) peak = maxOf(peak, abs(s.toInt()))
        val before = pos / PEAK_FRAMES
        pos += sound.size / 2
        if (pos / PEAK_FRAMES != before) { peaks[peakCount % PEAKS] = peak / 32768f; peakCount++; peak = 0 }
        seconds = (pos / RATE).toInt()
    }

    fun wave(): FloatArray { val n = peakCount; return FloatArray(PEAKS) { i -> val k = n - PEAKS + i; if (k < 0) 0f else peaks[k % PEAKS] } }

    /** Returns at once; [done] is called when the files are complete. */
    fun finish() { if (!closed) { closed = true; queue.add(Item(null, null, -1)) } }

    private fun write() {
        val wavPart = File(dir, "$name.wav.part"); val mp4Part = File(dir, "$name.mp4.part")
        var error: String? = null
        var video: Mp4? = null
        try {
            dir.mkdirs()
            RandomAccessFile(wavPart, "rw").use { wav ->
                wav.setLength(0); wav.write(ByteArray(44))
                video = runCatching { Mp4(mp4Part, title, maker) }.getOrNull()
                fun film(work: Mp4.() -> Unit) { video?.let { v -> runCatching { v.work() }.onFailure { video = null; v.release() } } }
                val bytes = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
                var size = 0L
                var end = 0L
                while (true) {
                    val i = queue.take()
                    if (i.picture != null) { film { picture(i.picture, i.at) }; spare.add(i.picture) }
                    else if (i.sound != null) {
                        bytes.clear(); bytes.asShortBuffer().put(i.sound)
                        val n = i.sound.size * 2
                        wav.write(bytes.array(), 0, n); size += n; end = i.at + i.sound.size / 2
                        film { sound(bytes.array(), n, i.at) }
                    } else break
                }
                film { finish(end) }
                wav.seek(0); wav.write(header(size))
                if (size == 0L) error = "Nothing was recorded"
            }
        } catch (e: Exception) { error = "The recording could not be saved: ${e.message}" }
        closed = true
        val filmed = video != null
        video?.release()
        if (error == null) {
            if (filmed) mp4Part.renameTo(File(dir, "$name.mp4"))
            if (!wavPart.renameTo(File(dir, "$name.wav"))) error = "The recording could not be saved"
        }
        wavPart.delete(); mp4Part.delete()
        done(error)
    }

    private fun header(size: Long) = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt((size + 36).toInt()); put("WAVEfmt ".toByteArray()); putInt(16)
        putShort(1); putShort(2); putInt(RATE); putInt(RATE * 4); putShort(4); putShort(16); put("data".toByteArray()); putInt(size.toInt())
    }.array()

    companion object {
        const val RATE = 44_100
        const val SIDE = 240
        const val MAX_SECONDS = 600
        const val PEAKS = 48
        private const val PEAK_FRAMES = RATE / 20
    }
}

/** H.264 and AAC in an MP4: the 240 × 240 screen three times as large, with the firmware's name under it. */
private class Mp4(file: File, title: String, maker: String) {
    private class Track(val codec: MediaCodec) { var id = -1; var format: MediaFormat? = null; val waiting = ArrayList<Pair<ByteBuffer, MediaCodec.BufferInfo>>() }
    private var muxer: MediaMuxer? = null
    private val made = ArrayList<MediaCodec>()
    private val video: Track
    private val audio: Track
    private var started = false
    private val info = MediaCodec.BufferInfo()
    private val y = ByteArray(W * H)
    private val u = ByteArray(W * H / 4)
    private val v = ByteArray(W * H / 4)
    private var last = -1L

    init {
        try {
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            video = open(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, W, H).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 3_000_000); setInteger(MediaFormat.KEY_FRAME_RATE, 30); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709); setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            })
            audio = open(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, Recorder.RATE, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            })
        } catch (e: Exception) { release(); throw e }
        // The strip under the screen never changes: drawn once.
        val strip = Bitmap.createBitmap(W, H - W, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 32f; typeface = Typeface.DEFAULT_BOLD }
        Canvas(strip).apply {
            drawColor(Color.rgb(20, 22, 28))
            val app = "FM-1 Crate"
            val small = Paint(p).apply { textSize = 24f; typeface = Typeface.DEFAULT; color = Color.rgb(184, 196, 236) }
            val right = W - 24f - small.measureText(app)
            drawText(app, right, 50f, small)
            val line = if (maker.isBlank()) title else "$title · $maker"
            drawText(line.take(p.breakText(line, true, right - 48f, null)), 24f, 51f, p)
        }
        val px = IntArray(W * (H - W)); strip.getPixels(px, 0, W, 0, 0, W, H - W); strip.recycle()
        convert(W, H - W, W) { px[it.second * W + it.first] }
    }

    private fun open(f: MediaFormat): Track {
        val c = MediaCodec.createEncoderByType(f.getString(MediaFormat.KEY_MIME)!!); made += c
        c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start()
        return Track(c)
    }

    /** RGB to BT.709 for the rows from [top]. */
    private inline fun convert(w: Int, h: Int, top: Int, at: (Pair<Int, Int>) -> Int) {
        for (r in 0 until h) for (x in 0 until w) {
            val c = at(x to r)
            y[(top + r) * W + x] = luma(c)
            if (r and 1 == 0 && x and 1 == 0) chroma((top + r) / 2 * (W / 2) + x / 2, c)
        }
    }
    private fun luma(c: Int) = (16 + (47 * (c shr 16 and 255) + 157 * (c shr 8 and 255) + 16 * (c and 255) + 128 shr 8)).toByte()
    private fun chroma(i: Int, c: Int) {
        val r = c shr 16 and 255; val g = c shr 8 and 255; val b = c and 255
        u[i] = (128 + (-26 * r - 86 * g + 112 * b + 128 shr 8)).toByte(); v[i] = (128 + (112 * r - 102 * g - 10 * b + 128 shr 8)).toByte()
    }

    fun picture(px: IntArray, at: Long) {
        for (r in 0 until Recorder.SIDE) {
            val o = r * 3 * W
            for (x in 0 until Recorder.SIDE) { val l = luma(px[r * Recorder.SIDE + x]); y[o + x * 3] = l; y[o + x * 3 + 1] = l; y[o + x * 3 + 2] = l }
            y.copyInto(y, o + W, o, o + W); y.copyInto(y, o + 2 * W, o, o + W)
        }
        for (r in 0 until W / 2) for (x in 0 until W / 2) chroma(r * (W / 2) + x, px[r * 2 / 3 * Recorder.SIDE + x * 2 / 3])
        send(at)
    }

    private fun send(at: Long) {
        val i = input(video)
        val room = video.codec.getInputBuffer(i)!!.capacity()
        val img = video.codec.getInputImage(i) ?: error("No picture buffer")
        val (py, pu, pv) = img.planes
        for (r in 0 until H) { py.buffer.position(r * py.rowStride); py.buffer.put(y, r * W, W) }
        for ((plane, data) in listOf(pu to u, pv to v)) {
            val b = plane.buffer; val step = plane.pixelStride
            for (r in 0 until H / 2) { var o = r * plane.rowStride; val s = r * (W / 2); for (x in 0 until W / 2) { b.put(o, data[s + x]); o += step } }
        }
        video.codec.queueInputBuffer(i, 0, minOf(room, py.rowStride * H * 3 / 2), us(at), 0)
        last = at
        drain(video)
    }

    fun sound(b: ByteArray, n: Int, at: Long) {
        // Now and then the same picture again, so players can seek in a still screen.
        if (last >= 0 && at - last > Recorder.RATE) send(at)
        val i = input(audio)
        audio.codec.getInputBuffer(i)!!.apply { clear(); put(b, 0, n) }
        audio.codec.queueInputBuffer(i, 0, n, us(at), 0)
        drain(audio)
    }

    fun finish(end: Long) {
        if (last in 0 until end) send(end)
        for (t in listOf(video, audio)) t.codec.queueInputBuffer(input(t), 0, 0, us(end), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        val stopAt = System.nanoTime() + 10_000_000_000
        val open = mutableListOf(video, audio)
        while (open.isNotEmpty()) { open.removeAll { drain(it) }; check(System.nanoTime() < stopAt) { "The encoder did not finish" }; Thread.sleep(2) }
        check(started); muxer!!.stop()
    }

    private fun us(frames: Long) = frames * 1_000_000 / Recorder.RATE

    private fun input(t: Track): Int {
        repeat(500) { val i = t.codec.dequeueInputBuffer(10_000); if (i >= 0) return i; drain(video); drain(audio) }
        error("The encoder does not take more")
    }

    /** Moves what is encoded into the file. True at the end of the stream. The file can start only when both formats are known. */
    private fun drain(t: Track): Boolean {
        while (true) {
            val i = t.codec.dequeueOutputBuffer(info, 0)
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return false
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                t.format = t.codec.outputFormat
                val vf = video.format; val af = audio.format
                if (vf != null && af != null && !started) {
                    video.id = muxer!!.addTrack(vf); audio.id = muxer!!.addTrack(af); muxer!!.start(); started = true
                    for (k in listOf(video, audio)) { for ((b, n) in k.waiting) muxer!!.writeSampleData(k.id, b, n); k.waiting.clear() }
                }
            }
            if (i < 0) continue
            val b = t.codec.getOutputBuffer(i)!!
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                b.position(info.offset); b.limit(info.offset + info.size)
                if (started) muxer!!.writeSampleData(t.id, b, info)
                else t.waiting += ByteBuffer.allocateDirect(info.size).apply { put(b); flip() } to MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
            }
            val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            t.codec.releaseOutputBuffer(i, false)
            if (end) return true
        }
    }

    fun release() {
        for (c in made) { runCatching { c.stop() }; runCatching { c.release() } }
        made.clear(); runCatching { muxer?.release() }; muxer = null
    }

    private companion object { const val W = 720; const val H = 800 }
}
