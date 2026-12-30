package crate

import androidx.compose.runtime.*
import fm1.core.*
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import org.jetbrains.compose.web.dom.*
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.CanvasRenderingContext2D
import org.w3c.dom.HTMLCanvasElement

@Composable
fun UsbScreen(id: Identity) = key(id) {
    var watching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var live by remember { mutableStateOf(false) }
    Panel("usb-screen") {
        Div({ classes("row") }) {
            H3 { Text("USB · ${id.text}") }
            if (id.canTryMirror) Btn(if (watching) "Stop mirroring" else "Show live screen", "usb") {
                error = null; live = false; watching = !watching
            }
        }
        P({ classes("hint"); attr("role", "status") }) {
            Text(error ?: when {
                !id.canTryMirror -> "Screen sharing needs a custom firmware with fm1-base mirroring enabled."
                !watching -> "See the display on your FM-1. Requires firmware with fm1-base mirroring enabled."
                live -> "Live from the FM-1"
                else -> "Waiting for screen data…"
            })
        }
        if (watching) {
            val canvas = remember { (document.createElement("canvas") as HTMLCanvasElement).apply { width = LCD_SIDE; height = LCD_SIDE } }
            Div({ classes("mirror"); attr("role", "img"); label("Live FM-1 display"); ref { it.appendChild(canvas); onDispose { canvas.remove() } } })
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
                catch (e: Throwable) { error = e.message ?: "Screen sharing stopped."; watching = false }
            }
        }
    }
}
