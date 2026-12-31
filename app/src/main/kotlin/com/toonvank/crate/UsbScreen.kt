package com.toonvank.crate

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fm1.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
fun UsbScreen(vm: CrateViewModel, id: Identity) = key(id) {
    var watching by remember { mutableStateOf(vm.startWatching(id)) }
    var error by remember { mutableStateOf<String?>(null) }
    val current = vm.onUnit
    val entry = vm.entry(current?.entryId)
    val expect = screenHint(entry, current, Emulator.available)
    val build = entry?.takeIf { it.bigScreen != null && current?.hasScreenPatch != true }
    val c = LocalContext.current; val view = LocalView.current
    LifecycleResumeEffect(id) { onPauseOrDispose { watching = false } }
    Panel {
        Text("USB · ${id.text}", style = MaterialTheme.typography.titleMedium)
        if (!id.canTryMirror) {
            Text("M-VAVE's own firmware does not send its screen. Discover has a filter for the ones that do: Live screen built in.")
            return@Panel
        }
        FilledTonalButton({ error = null; watching = !watching }) {
            Text(if (watching) "Stop mirroring" else "Show live screen")
        }
        if (watching) {
            DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
            val bitmap = remember { Bitmap.createBitmap(LCD_SIDE, LCD_SIDE, Bitmap.Config.ARGB_8888) }
            val image = remember { bitmap.asImageBitmap() }
            var frame by remember { mutableIntStateOf(0) }
            val heard = remember { Heard() }
            var told by remember { mutableStateOf("") }
            LaunchedEffect(id) { while (frame == 0) { delay(500); told = "Asked ${heard.asked}×, received ${heard.messages} messages, ${heard.live} with a picture." } }
            LaunchedEffect(id) {
                try {
                    vm.installer.inspect { transport ->
                        mirrorScreen(transport, id, current?.hasScreenPatch == true, heardSoFar = heard) { pixels ->
                            bitmap.setPixels(pixels, 0, LCD_SIDE, 0, 0, LCD_SIDE, LCD_SIDE)
                            frame++
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: NoScreenData) {
                    watching = false
                    error = e.hint(vm.onUnit)
                    e.offer(vm.catalog, vm.probe, vm.onUnit)?.let {
                        if (vm.recorder != null || vm.savingRecording) error = "Finish your recording, then try again to add the live screen patch."
                        else vm.offerScreen(it)
                    }
                } catch (e: Exception) { error = e.message ?: "Screen sharing stopped."; watching = false }
            }
            if (frame == 0) Text(if (current?.hasScreenPatch == true) "Waiting for a redraw. Turn a knob or change pages on the FM-1.\n$told" else "Asking the FM-1 for its screen…")
            Canvas(Modifier.widthIn(max = 480.dp).then(if (lying()) Modifier.height(300.dp) else Modifier.fillMaxWidth()).aspectRatio(1f, lying()).semantics { contentDescription = "Live FM-1 display" }) {
                if (frame > 0) drawImage(image, IntOffset.Zero, IntSize(LCD_SIDE, LCD_SIDE),
                    dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.None)
            }
        } else {
            Text(error ?: expect ?: "See your FM-1's display here. Many custom firmwares send it, but not all.", style = MaterialTheme.typography.bodyMedium)
            val add = addsScreenTo(entry, current)
            if (add != null) Button({ if (vm.recorder != null || vm.savingRecording) error = "Finish your recording first." else vm.install(add, setOf(PatchKind.LIVE_SCREEN)) }) { Text("Add live screen") }
            if (build != null) TextButton({ c.web(build.bigScreenPage) }) { Text("Big Screen version of ${build.name}") }
        }
    }
}
