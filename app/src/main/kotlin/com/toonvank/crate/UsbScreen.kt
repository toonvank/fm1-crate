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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fm1.core.*
import kotlinx.coroutines.CancellationException

@Composable
fun UsbScreen(vm: CrateViewModel, id: Identity) = key(id) {
    var watching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(id) { onPauseOrDispose { watching = false } }
    Panel {
        Text("USB · ${id.text}", style = MaterialTheme.typography.titleMedium)
        if (!id.canTryMirror) {
            Text("Screen sharing needs a custom firmware with fm1-base mirroring enabled.")
            return@Panel
        }
        FilledTonalButton({ error = null; watching = !watching }) {
            Text(if (watching) "Stop mirroring" else "Show live screen")
        }
        if (watching) {
            val bitmap = remember { Bitmap.createBitmap(LCD_SIDE, LCD_SIDE, Bitmap.Config.ARGB_8888) }
            val image = remember { bitmap.asImageBitmap() }
            var frame by remember { mutableIntStateOf(0) }
            LaunchedEffect(id) {
                try {
                    vm.installer.inspect { transport ->
                        mirrorScreen(transport, id) { pixels ->
                            bitmap.setPixels(pixels, 0, LCD_SIDE, 0, 0, LCD_SIDE, LCD_SIDE)
                            frame++
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.message ?: "Screen sharing stopped."; watching = false }
            }
            if (frame == 0) Text("Waiting for screen data…")
            Canvas(Modifier.widthIn(max = 480.dp).then(if (lying()) Modifier.height(300.dp) else Modifier.fillMaxWidth()).aspectRatio(1f, lying()).semantics { contentDescription = "Live FM-1 display" }) {
                if (frame > 0) drawImage(image, IntOffset.Zero, IntSize(LCD_SIDE, LCD_SIDE),
                    dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.None)
            }
        } else Text(error ?: "See the display on your FM-1. Requires firmware with fm1-base mirroring enabled.", style = MaterialTheme.typography.bodyMedium)
    }
}
