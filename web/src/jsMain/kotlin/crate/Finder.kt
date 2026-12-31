package crate

import fm1.core.Spot
import kotlinx.browser.window
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.khronos.webgl.*
import org.w3c.dom.Worker

/** Finds out what a finger on the firmware's screen means: a second copy of the firmware, in a worker, tries every knob and key (emu/finger.js). */
class Finder(wasm: ArrayBuffer, pkg: ArrayBuffer, mhz: Int, chip: String, private val turn: (Int, Int) -> Unit, private val state: () -> Unit) {
    private val worker = run { val o = js("({type:'module'})"); js("new Worker('emu/finger.js', o)") }.unsafeCast<Worker>()
    private var ready = false
    private var picture: Uint16Array? = null
    private var inputs = 0; private var inputAt = 0.0
    /** The inputs before the last look, when it was, and how many there were. */
    private var seen = -1; private var lookedAt = 0.0; private var looks = 0
    private var looking = false; private var soon = false; private var quick = false
    private var asks = 0
    private val asked = HashMap<Int, CompletableDeferred<Spot>>()
    private var staleness: CompletableDeferred<Float>? = null

    init {
        worker.onmessage = { e ->
            val m = e.data.asDynamic()
            when (m.type as String) {
                "ready" -> ready = true
                "spot" -> { val s = m.spot as Float32Array; asked.remove(m.id as Int)?.complete(Spot { s[it] }) }
                "stale" -> staleness?.complete((m.stale as Number).toFloat())
                "looked" -> { looking = false; looks++; lookedAt = now(); if (m.ms != null) console.log("touch: knobs in ${(m.knobs as Double).toInt()} ms, all in ${(m.ms as Double).toInt()} ms") }
                "found" -> { turn(m.knob as Int, m.clicks as Int) }
                "error" -> { ready = false; console.warn("touch: ${m.message}"); asked.values.forEach { it.complete(Spot()) }; asked.clear(); staleness?.complete(0f) }
            }
            Unit
        }
        post("boot") { it.wasm = wasm; it["package"] = pkg; it.mhz = mhz; it.chip = chip }
    }
    private fun now() = window.performance.now()
    private fun post(type: String, fill: (dynamic) -> Unit) { val m = js("({})"); m.type = type; fill(m); worker.postMessage(m) }
    fun picture(p: Uint16Array) { picture = p }
    /** The sound hardly keeps up: take it slower. */
    fun ease(on: Boolean) { if (on != eased) { eased = on; post("ease") { it.on = on } } }
    private var eased = false
    private val born = now()
    fun touched() { inputs++; inputAt = now() }

    /** The machine's state, asked for with [state]. */
    fun from(s: Uint8Array?) {
        if (s == null) { looking = false; return }
        val m = js("({type:'look'})"); m.state = s.buffer; m.soon = quick
        worker.asDynamic().postMessage(m, arrayOf(s.buffer))
    }

    /** Looks again after every use. [runs] is false while the firmware stands still. */
    suspend fun watch(runs: () -> Boolean) {
        // One that has just started, or shows something for a moment, looks different a little later. One that always moves is looked at less and less.
        var again = 1000.0; var checked = 0.0
        while (true) {
            delay(50)
            val p = picture
            if (!ready || p == null || looking && !soon || !runs()) continue
            val used = inputs != seen
            if (!soon) {
                // (the start is the hardest part for the computer)
                if (now() - born < 3000) continue
                if (used) { if (now() - inputAt < 250) continue }
                else {
                    if (now() - lookedAt < again || now() - checked < 500) continue
                    checked = now()
                    val s = CompletableDeferred<Float>().also { staleness = it }
                    post("stale") { it.lcd = p }
                    if (s.await() < .12f) continue
                }
            }
            again = if (used) 1000.0 else minOf(again * 2, 60_000.0)
            seen = inputs; quick = soon; soon = false; looking = true
            state()
        }
    }

    /** What is at this spot of the screen, 0 to 240. Answers at once when it is known; otherwise with the knobs first and then with everything. */
    suspend fun spot(x: Float, y: Float, answer: (Spot) -> Unit) {
        suspend fun now(): Spot {
            val p = picture; if (!ready || p == null) return Spot()
            val id = asks++; val d = CompletableDeferred<Spot>(); asked[id] = d
            post("spot") { it.id = id; it.x = x; it.y = y; it.lcd = p }
            return withTimeoutOrNull(2000) { d.await() } ?: Spot().also { asked.remove(id) }
        }
        fun Spot.old() = tried == 0 || stale > .35f
        var s = now()
        if (ready && s.old() && (inputs != seen || s.tried == 0 || now().stale > .35f && window.performance.now() - lookedAt > 8000)) {
            val before = looks
            soon = true
            withTimeoutOrNull(4000) { while (s.old() && looks < before + 2) { delay(25); s = now() } }
        }
        if (s.tried == 1) { answer(s); withTimeoutOrNull(4000) { while (s.tried < 2) { delay(25); s = now() } } }
        answer(s.copy(tried = 2))
    }

    fun seek(x: Float, y: Float) = post("seek") { it.x = x; it.y = y }
    fun close() = worker.terminate()
}
