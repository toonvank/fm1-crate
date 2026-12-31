package crate

import androidx.compose.runtime.*
import fm1.core.Fingers
import fm1.core.Hands
import fm1.core.Panel
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.*
import org.jetbrains.compose.web.attributes.*
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import kotlin.math.abs
import kotlin.math.roundToInt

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
            val key = "clock:" + (e?.sha256 ?: arg.split(':')[1])
            // (what this firmware came to on this computer last time)
            p = Player(bytes, c.newChip == true, if (c.fullSpeed) 240 else Prefs[key]?.toIntOrNull() ?: 120) { if (!c.fullSpeed) Prefs[key] = if (it != 120) it.toString() else null }
            player = p; p.start(); p.watch()
        } catch (x: CancellationException) { throw x } catch (x: Throwable) { error = x.message ?: "This firmware does not run here" } finally { player = null; p?.close() }
    }
    val x = player
    // What makes sound goes on with another tab in front.
    DisposableEffect(x) {
        val f: (org.w3c.dom.events.Event) -> Unit = { if (document.asDynamic().visibilityState == "hidden") { if (x?.sounding == false) x.pause() } else x?.resume() }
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
                if (x != null) key(x) { Glass(x) }
                val why = error ?: x?.error
                if (why != null) Div({ classes("over") }) { B { Text("The preview stopped") }; P { Text(why) }; P { Text("It may still work on a real FM-1.") }; Btn("Restart", "restart") { run++ } }
                else if (x?.waiting == true) Button({ classes("over", "go"); type(ButtonType.Button); onClick { x.resume() } }) { Icon("play", true); Text("Start") }
                else if (x == null || !x.running) Div({ classes("over") }) { Spinner() }
            }
            Div({ classes("controls") }) {
                Div({ classes("knobs") }) { for ((n, id) in Panel.KNOBS) Knob(x, n, id) }
                for (row in Panel.BUTTONS) Div({ classes("pads") }) { for ((n, id) in row) Pad(x, n, id, x?.leds?.get(id) ?: 0f) }
            }
        }
        Piano(x)
        P({ classes("hint", "mid", "keys-hint") }) { Text("Touch the screen: drag a value, tap a step or a row. Computer keys: A to ' play, Z and X change the octave, space is PLAY, arrows turn SELECT. Scroll or drag a knob to turn it.") }
    }
}

/** The firmware's screen. Fingers on it work the knobs and keys that belong to what they touch. */
@Composable
private fun Glass(x: Player) {
    val scope = rememberCoroutineScope()
    var marks by remember { mutableStateOf(emptyList<Fingers.Mark>()) }
    val fingers = remember {
        object : Hands {
            val all = Fingers(this)
            override fun key(id: Int, down: Boolean) = x.key(id, down)
            override fun turn(knob: Int, clicks: Int) = x.turn(knob, clicks)
            override fun ask(finger: Long, x: Float, y: Float) { scope.launch { player.spot(x, y) { all.known(finger, it); marks = all.marks } } }
            override fun seek(x: Float, y: Float) = player.seek(x, y)
            override fun tap(id: Int) { scope.launch { try { key(id, true); delay(70) } finally { key(id, false) } } }
            val player = x
        }.all
    }
    Div({
        classes("screen"); label("The firmware's screen. Drag a value, tap a step or a row."); attr("role", "img")
        ref { el ->
            el.insertBefore(x.picture, el.firstChild)
            fun at(p: dynamic): Pair<Float, Float> { val r = el.getBoundingClientRect(); return ((p.clientX as Double - r.left) * 240 / r.width).toFloat() to ((p.clientY as Double - r.top) * 240 / r.height).toFloat() }
            fun id(p: dynamic) = (p.pointerId as Number).toLong()
            val off = hold(el, { p -> val (a, b) = at(p); val i = id(p); fingers.down(i, a, b); scope.launch { delay(Fingers.HOLD); fingers.held(i); marks = fingers.marks } },
                { p -> val (a, b) = at(p); fingers.move(id(p), a, b); marks = fingers.marks },
                { p -> if (p.type == "pointercancel") fingers.drop(id(p)) else fingers.up(id(p)); marks = fingers.marks })
            onDispose { off(); fingers.clear(); x.picture.remove() }
        }
    }) { for (m in marks) Span({ classes("mark"); style { property("left", "${m.x / 2.4}%"); property("top", "${m.y / 2.4}%") } }) { Text(m.text) } }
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
            val white = k in Panel.WHITES
            Div({ classes(if (white) "white" else "black"); if (k in held) classes("down"); attr("data-key", "$k"); style { property("--led", "${(x?.leds?.get(14 + k) ?: 0f).coerceIn(0f, 1f)}"); if (!white) property("left", "${Panel.WHITES.count { it < k } * 100.0 / Panel.WHITES.size}%") } })
        }
    }
}
