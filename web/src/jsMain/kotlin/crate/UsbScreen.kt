package crate

import androidx.compose.runtime.*
import fm1.core.*
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLCanvasElement

@Composable
fun UsbScreen(id: Identity, recording: () -> Boolean) = key(id) {
    var watching by remember { mutableStateOf(Crate.startWatching(id)) }
    var error by remember { mutableStateOf<String?>(null) }
    var live by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf<(() -> Unit)?>(null) }
    val current = Crate.onUnit
    val entry = Crate.entry(current?.entryId)
    val expect = screenHint(entry, current)
    val build = entry?.takeIf { it.bigScreen != null && current?.hasScreenPatch != true }
    Panel("usb-screen") {
        Div({ classes("row") }) {
            H3 { Text("USB · ${id.text}") }
            if (id.canTryMirror) Btn(if (watching) "Stop mirroring" else "Show live screen", "usb") {
                error = null; live = false; watching = !watching
            }
            if (watching && live) full?.let { Btn("Fill the monitor", "tv") { it() } }
        }
        P({ classes("hint"); attr("role", "status") }) {
            Text(error ?: when {
                !id.canTryMirror -> "M-VAVE's own firmware does not send its screen. Discover has a filter for the ones that do: Live screen built in."
                !watching -> expect ?: "See your FM-1's display here, as large as you like. Many custom firmwares send it, but not all."
                live -> "Live from the FM-1"
                current?.hasScreenPatch == true -> "Waiting for a redraw. Turn a knob or change pages on the FM-1."
                else -> "Asking the FM-1 for its screen…"
            })
        }
        val add = addsScreenTo(entry, current)
        if (!watching && add != null) Btn("Add live screen", "tv") { if (recording()) error = "Finish your recording first." else Crate.install(add, setOf(PatchKind.LIVE_SCREEN)) }
        if (!watching && build != null) Link(build.bigScreenPage, "Big Screen version of ${build.name}", "btn")
        if (watching) {
            val canvas = remember { (document.createElement("canvas") as HTMLCanvasElement).apply { width = LCD_SIDE; height = LCD_SIDE } }
            Div({ classes("mirror"); attr("role", "img"); label("Live FM-1 display"); ref { box ->
                box.appendChild(canvas); full = { box.requestFullscreen() }
                onDispose { full = null; canvas.remove() }
            } })
            // Playing the synth is no use of the computer: its monitor would go dark.
            LaunchedEffect(Unit) {
                val awake = runCatching { dyn<Any>(window.navigator.asDynamic().wakeLock.request("screen")) }.getOrNull()
                try { awaitCancellation() } finally { awake?.asDynamic()?.release() }
            }
            LaunchedEffect(id) {
                val ctx = canvas.getContext("2d") as CanvasRenderingContext2D
                val image = ctx.createImageData(LCD_SIDE.toDouble(), LCD_SIDE.toDouble())
                val data = image.data.asDynamic()
                try {
                    Crate.mirror(id) { argb ->
                        for (i in argb.indices) {
                            val v = argb[i]
                            data[4 * i] = v ushr 16 and 255; data[4 * i + 1] = v ushr 8 and 255
                            data[4 * i + 2] = v and 255; data[4 * i + 3] = 255
                        }
                        ctx.putImageData(image, 0.0, 0.0)
                        live = true
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: NoScreenData) {
                    watching = false
                    error = e.hint(Crate.onUnit)
                    e.offer(Crate.catalog, Crate.probe, Crate.onUnit)?.let {
                        if (recording()) error = "Finish your recording, then try again to add the live screen patch."
                        else Crate.offerScreen(it)
                    }
                } catch (e: Throwable) { error = e.message ?: "Screen sharing stopped."; watching = false }
            }
        }
    }
}
