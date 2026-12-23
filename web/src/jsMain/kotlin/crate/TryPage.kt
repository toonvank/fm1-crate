package crate

import androidx.compose.runtime.*
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.*
import org.jetbrains.compose.web.attributes.*
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import kotlin.math.abs
import kotlin.math.roundToInt

private val KNOBS = listOf("SELECT" to 0, "PRESET" to 6, "ALGO" to 1, "K1" to 2, "K2" to 3, "K3" to 4, "K4" to 5)
private val BUTTONS = listOf(
    listOf("OCT−" to 0, "FX" to 2, "SCL" to 3, "ENV" to 4, "LFO" to 5, "EDIT" to 6, "GLO" to 7),
    listOf("OCT+" to 1, "HOME" to 8, "SAVE" to 9, "ARP" to 10, "SEQ" to 11, "PLAY" to 12, "REC" to 13),
)
private val WHITES = (0..26).filter { (it + 5) % 12 !in setOf(1, 3, 6, 8, 10) }
/** Computer keys as on a tracker's piano: A is C4. */
private val TYPED = "awsedftgyhujkolp;'".withIndex().associate { (i, c) -> c.toString() to 21 + i }

/** The firmware itself, running in the page: its screen, its sound, its keys. */
@Composable
fun TryPage(arg: String) {
    val c = Crate
    val e = c.entry(arg)
    val local = arg.startsWith("sha:")
    var player by remember { mutableStateOf<Player?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableStateOf(0) }
    if (!local && e == null) { if (c.catalog == null) Div({ classes("center") }) { Spinner() } else Empty("info", "Not on the hub", "This firmware is not on the list.", "Discover others") { c.open(Route("discover")) }; return }
    val title = e?.name ?: arg.substringAfterLast(':')
    LaunchedEffect(arg, run, c.fullSpeed) {
        error = null
        var p: Player? = null
        try {
            val bytes = if (e != null) { check(e.installable) { "This one can only be run by its maker's page" }; c.fetch(e) } else c.packages.get(arg.split(':')[1]) ?: error("The file is no longer here. Open it again.")
            p = Player(bytes, c.newChip == true, if (c.fullSpeed) 240 else 120)
            player = p; p.start(); awaitCancellation()
        } catch (x: CancellationException) { throw x } catch (x: Throwable) { error = x.message ?: "This firmware does not run here" } finally { player = null; p?.close() }
    }
    val x = player
    DisposableEffect(x) {
        val f: (org.w3c.dom.events.Event) -> Unit = { if (x?.recording == null) { if (document.asDynamic().visibilityState == "hidden") x?.pause() else x?.resume() } }
        document.addEventListener("visibilitychange", f); onDispose { document.removeEventListener("visibilitychange", f) }
    }
    Keys(x) { k, down ->
        val id = TYPED[k.lowercase()] ?: when (k) { "z", "Z" -> 0; "x", "X" -> 1; " " -> 12; else -> null }
        when {
            x == null -> false
            id != null -> { x.key(id, down); true }
            down && k == "ArrowUp" || down && k == "ArrowRight" -> { x.turn(0, 1); true }
            down && k == "ArrowDown" || down && k == "ArrowLeft" -> { x.turn(0, -1); true }
            else -> k.startsWith("Arrow")
        }
    }
    Div({ classes("head") }) {
        Div({ classes("row") }) { IconBtn("Back", "back") { c.back() }; Div { H1 { Text(title) }; P({ if ((x?.load ?: 0f) > .95f) classes("error") }) { Text(when { x == null || !x.running -> e?.author?.let { "by $it" } ?: ""; x.load > .95f -> "Too heavy for this computer, sound may break up"; else -> "Preview · ${(x.load * 100).toInt()}% of one core" }) } } }
        Div({ classes("row") }) {
            var volume by remember { mutableStateOf(Player.volume) }
            Label(null, { classes("volume") }) { Icon("sound"); RangeInput((volume * 100).toInt(), 0, 100) { attr("aria-label", "Volume"); onInput { volume = (it.value?.toFloat() ?: 80f) / 100; x?.volume(volume) } } }
            IconBtn("Restart", "restart") { run++ }
            if (e != null) { IconBtn("Wishlist", "mark", c.lib.mark(e.id).wish) { c.toggleWish(e.id) }; Btn("Install", "usb", "main") { c.install(e) } }
        }
    }
    Div({ classes("unit") }) {
        Div({ classes("top") }) {
            Div({ classes("lcd") }) {
                if (x != null) key(x) { Div({ classes("screen"); label("The firmware's screen"); attr("role", "img"); ref { it.appendChild(x.picture); onDispose { x.picture.remove() } } }) }
                val why = error ?: x?.error
                if (why != null) Div({ classes("over") }) { B { Text("The preview stopped") }; P { Text(why) }; P { Text("It may still work on a real FM-1.") }; Btn("Restart", "restart") { run++ } }
                else if (x?.waiting == true) Button({ classes("over", "go"); type(ButtonType.Button); onClick { x.resume() } }) { Icon("play", true); Text("Start") }
                else if (x == null || !x.running) Div({ classes("over") }) { Spinner() }
            }
            Div({ classes("controls") }) {
                Div({ classes("knobs") }) { for ((n, id) in KNOBS) Knob(x, n, id) }
                for (row in BUTTONS) Div({ classes("pads") }) { for ((n, id) in row) Pad(x, n, id, x?.leds?.get(id) ?: 0f) }
                RecordRow(x, title, e?.author ?: "")
            }
        }
        Piano(x)
        P({ classes("hint", "mid", "keys-hint") }) { Text("Computer keys: A to ' play, Z and X change the octave, space is PLAY, arrows turn SELECT. Scroll or drag a knob to turn it.") }
    }
    if (Player.recordings.isNotEmpty()) {
        Section("Recordings", "They are gone when you close Crate: save the ones you want")
        Div({ classes("takes") }) { for (r in Player.recordings) Panel {
            if (r.video != null) Video(attrs = { attr("src", r.video); attr("controls", ""); attr("preload", "metadata") }) else Audio(attrs = { attr("src", r.wav); attr("controls", "") })
            P { B { Text(r.name) }; Text(" · ${clock(r.seconds)}") }
            Div({ classes("row") }) { if (r.video != null) Btn("Save video", "save", "main") { saveFile("${r.name}.${r.videoType}", r.video) }; Btn("Save sound (WAV)", "save") { saveFile("${r.name}.wav", r.wav) } }
        } }
    }
}

@Composable
private fun RecordRow(x: Player?, title: String, maker: String) = Div({ classes("row", "record") }) {
    val r = x?.recording
    if (r == null) Btn("Record", "rec", "rec", off = x?.running != true || x.error != null, fill = true) { x?.record(title, maker) }
    else Btn("Stop ${clock(r.seconds)}", "stop", "rec live", fill = true) { x.stopRecording() }
    Span({ classes("hint") }) { Text("Video and clean sound, without a microphone") }
}

/** Follows a pointer that went down on [el] until it is released, wherever it goes. */
private fun hold(el: HTMLElement, down: (dynamic) -> Unit, move: (dynamic) -> Unit, up: (dynamic) -> Unit): () -> Unit {
    val d: (org.w3c.dom.events.Event) -> Unit = { it.preventDefault(); val p = it.asDynamic(); runCatching { el.asDynamic().setPointerCapture(p.pointerId) }; down(p) }
    val m: (org.w3c.dom.events.Event) -> Unit = { move(it.asDynamic()) }; val u: (org.w3c.dom.events.Event) -> Unit = { up(it.asDynamic()) }
    el.addEventListener("pointerdown", d); el.addEventListener("pointermove", m); el.addEventListener("pointerup", u); el.addEventListener("pointercancel", u)
    return { el.removeEventListener("pointerdown", d); el.removeEventListener("pointermove", m); el.removeEventListener("pointerup", u); el.removeEventListener("pointercancel", u) }
}

@Composable
private fun Knob(x: Player?, name: String, id: Int) = key(x) {
    var turned by remember { mutableStateOf(0) }
    fun turn(n: Int) { if (n != 0) { turned += n; x?.turn(id, n) } }
    Div({ classes("knob") }) {
        Div({
            classes("dial"); attr("role", "slider"); label("$name: scroll or drag to turn"); tabIndex(0); attr("aria-valuenow", "$turned"); style { property("--turn", "${turned * 15}deg") }
            onKeyDown { if (it.key == "+" || it.key == "=") turn(1); if (it.key == "-") turn(-1) }
            ref { el ->
                var held = false; var rest = 0.0; var px = 0.0; var py = 0.0; var spin = 0.0
                val off = hold(el, { p -> held = true; rest = 0.0; px = p.clientX as Double; py = p.clientY as Double }, { p ->
                    if (held) { val dx = p.clientX as Double - px; val dy = p.clientY as Double - py; px += dx; py += dy; rest += if (abs(dx) > abs(dy)) dx else -dy; val n = (rest / 8).toInt(); rest -= n * 8; turn(n) }
                }, { held = false })
                val wheel: (org.w3c.dom.events.Event) -> Unit = { it.preventDefault(); spin -= (it.asDynamic().deltaY as Double) * (if (it.asDynamic().deltaMode == 1) 33 else 1); val n = (spin / 60).roundToInt(); if (n != 0) { spin = 0.0; turn(n) } }
                el.addEventListener("wheel", wheel, js("({passive:false})"))
                onDispose { off(); el.removeEventListener("wheel", wheel) }
            }
        })
        Span { Text(name) }
    }
}

@Composable
private fun Pad(x: Player?, name: String, id: Int, led: Float) = key(x) {
    Button({
        classes("pad"); type(ButtonType.Button); style { property("--led", "${led.coerceIn(0f, 1f)}") }
        ref { el -> val off = hold(el, { el.classList.add("down"); x?.key(id, true) }, {}, { el.classList.remove("down"); x?.key(id, false) }); onDispose { off() } }
    }) { Text(name) }
}

/** 27 keys, F3 to G5. Several fingers at once, and a pointer can slide along them. */
@Composable
private fun Piano(x: Player?) = key(x) {
    var held by remember { mutableStateOf(emptySet<Int>()) }
    Div({
        classes("piano"); label("Keyboard, F3 to G5"); attr("role", "group")
        ref { el ->
            val fingers = HashMap<Int, Int?>()
            fun update() { val now = fingers.values.filterNotNull().toSet(); (held - now).forEach { x?.key(14 + it, false) }; (now - held).forEach { x?.key(14 + it, true) }; held = now }
            fun at(p: dynamic): Int? = document.elementFromPoint(p.clientX as Double, p.clientY as Double)?.getAttribute("data-key")?.toIntOrNull()
            val off = hold(el, { p -> fingers[p.pointerId as Int] = at(p); update() }, { p -> if (fingers.containsKey(p.pointerId as Int)) { fingers[p.pointerId as Int] = at(p); update() } }, { p -> fingers.remove(p.pointerId as Int); update() })
            onDispose { off(); fingers.clear(); update() }
        }
    }) {
        for (k in 0..26) {
            val white = k in WHITES
            Div({ classes(if (white) "white" else "black"); if (k in held) classes("down"); attr("data-key", "$k"); style { property("--led", "${(x?.leds?.get(14 + k) ?: 0f).coerceIn(0f, 1f)}"); if (!white) property("left", "${WHITES.count { it < k } * 100.0 / WHITES.size}%") } })
        }
    }
}
