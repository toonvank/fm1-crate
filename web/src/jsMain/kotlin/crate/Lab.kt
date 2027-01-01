package crate

import fm1.core.NoScreen
import fm1.core.ScreenLab
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import org.w3c.dom.Worker
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Makes a live screen for a firmware that nobody tried, with the emulator in this page: what a phone does in emu/src/screen.rs, here as WebAssembly in
 * workers (emu/lab.js). A worker for each piece of work, so that stopping is ending it, and nothing is left of one that failed.
 */
object WebLab : ScreenLab {
    val available: Boolean get() = js("typeof Worker !== 'undefined' && typeof WebAssembly !== 'undefined'").unsafeCast<Boolean>()
    private val cores: Int get() = js("navigator.hardwareConcurrency || 1").unsafeCast<Int>()

    override suspend fun recipe(pkg: ByteArray, newChip: Boolean, senderSize: Int, at: (Float) -> Unit): String =
        text(at) { it.type = "recipe"; it.pkg = pkg.js(); it.size = senderSize; it.newChip = newChip }

    /**
     * The firmware is played five times, in three pieces. With cores to spare that is three workers at the same time, as a phone's three threads; else
     * one after the other, each in a worker of its own all the same: an emulator that has played before can be several times slower (measured: 20 minutes
     * against 2 for some firmwares).
     */
    override suspend fun check(original: ByteArray, patched: ByteArray, newChip: Boolean, at: (Float) -> Unit): String = coroutineScope {
        val far = FloatArray(3); val together = cores >= 4
        suspend fun piece(k: Int): Any {
            val m = work({ far[k] = it; at(.4f + .58f * (if (together) far.min() else far.sum() / 3)) }) { it.type = "piece"; it.original = original.js(); it.patched = patched.js(); it.newChip = newChip; it.which = k }
            return m.asDynamic().bytes.unsafeCast<Any>()
        }
        // What is wrong with the patched one (1) is what gets said, whatever the others say: the order of emu/src/screen.rs.
        val found = if (together) {
            val parts = (0..2).map { k -> async { runCatching { piece(k) } } }
            listOf(1, 0, 2).associateWith { parts[it].await().getOrThrow() }
        } else listOf(1, 0, 2).associateWith { piece(it) }
        text({}) { it.type = "judge"; it.original = original.js(); it.newChip = newChip; it.parts = arrayOf(found[0], found[1], found[2]) }.also { at(1f) }
    }

    /** (never a field straight from a suspend call that returns `dynamic`: that does not wait) */
    private suspend fun text(at: (Float) -> Unit, fill: (dynamic) -> Unit): String {
        val m = work(at, fill)
        return m.asDynamic().text.unsafeCast<String>()
    }

    /** The worker's last message, when it says yes. */
    private suspend fun work(at: (Float) -> Unit, fill: (dynamic) -> Unit): Any = suspendCancellableCoroutine { c ->
        val worker = run { val o = js("({type:'module'})"); js("new Worker('emu/lab.js', o)") }.unsafeCast<Worker>()
        fun end(answer: () -> Unit) { worker.terminate(); if (c.isActive) answer() }
        c.invokeOnCancellation { worker.terminate() }
        worker.onmessage = { e ->
            val m = e.data.asDynamic()
            when {
                m.done != true -> at((m.at as Number).toFloat())
                m.failed != null -> { console.warn("live screen: ${m.failed}"); end { c.resumeWithException(NoScreen("the emulator could not run it")) } }
                m.ok == true -> end { c.resume(m.unsafeCast<Any>()) }
                else -> end { c.resumeWithException(NoScreen(m.text as String)) }
            }
            Unit
        }
        worker.onerror = { end { c.resumeWithException(NoScreen("the emulator could not run it")) }; Unit }
        val m = js("({})"); fill(m); worker.postMessage(m)
    }
}
