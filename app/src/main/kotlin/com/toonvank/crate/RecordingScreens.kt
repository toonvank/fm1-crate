@file:OptIn(ExperimentalMaterial3Api::class)

package com.toonvank.crate

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.delay
import java.io.File

private val RED = Color(0xFFE5484D)
fun clock(s: Int) = "%d:%02d".format(s / 60, s % 60)

private fun Context.hand(f: File, view: Boolean) {
    val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
    val type = if (f.extension == "mp4") "video/mp4" else "audio/wav"
    val i = if (view) Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
        else Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = ClipData.newRawUri(null, uri) }
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { startActivity(if (view) i else Intent.createChooser(i, null)) }
}

/** Under the preview's screen: record, the wave while it runs, and what was recorded before. */
@Composable
fun RecordBar(vm: CrateViewModel, x: EmuSession, title: String, maker: String) {
    val r = vm.recorder
    Row(Modifier.fillMaxWidth().height(44.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        if (r == null) {
            FilledTonalButton({ vm.record(x, title, maker) }, enabled = !vm.savingRecording) {
                Icon(Icons.Rounded.FiberManualRecord, null, Modifier.size(18.dp), RED); Spacer(Modifier.width(6.dp)); Text(if (vm.savingRecording) "Saving…" else "Record")
            }
            Spacer(Modifier.weight(1f))
            if (vm.recordings.isNotEmpty()) TextButton({ vm.showRecordings = true }) { Text("Recordings (${vm.recordings.size})") }
        } else {
            var wave by remember(r) { mutableStateOf(FloatArray(Recorder.PEAKS)) }
            var s by remember(r) { mutableIntStateOf(0) }
            LaunchedEffect(r) { while (true) { wave = r.wave(); s = r.seconds; if (r.full) vm.stopRecording(); delay(50) } }
            Button(vm::stopRecording, colors = ButtonDefaults.buttonColors(RED, Color.White)) {
                Icon(Icons.Rounded.Stop, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Stop ${clock(s)}")
            }
            Canvas(Modifier.weight(1f).fillMaxHeight()) {
                val step = size.width / wave.size
                wave.forEachIndexed { i, p ->
                    val h = (size.height * .9f * p).coerceAtLeast(3f) / 2
                    drawLine(RED, Offset((i + .5f) * step, center.y - h), Offset((i + .5f) * step, center.y + h), step * .55f, StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
fun RecordingsSheet(vm: CrateViewModel) {
    if (!vm.showRecordings) return
    val c = LocalContext.current
    var saving by remember { mutableStateOf<File?>(null) }
    var gone by remember { mutableStateOf<Recording?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { u -> val f = saving; if (u != null && f != null) vm.saveRecording(f, u) }
    ModalBottomSheet({ vm.showRecordings = false }) {
        Text("Recordings", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.headlineSmall)
        if (vm.recordings.isEmpty()) Text("Nothing here yet", Modifier.padding(24.dp))
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(vm.recordings, key = { it.name }) { r ->
                var menu by remember { mutableStateOf(false) }
                ListItem(
                    headlineContent = { Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("${clock(r.seconds)} · ${if (r.video != null) "video and sound" else "sound only"} · %.1f MB".format(r.bytes / 1e6f)) },
                    leadingContent = { FilledTonalIconButton({ c.hand(r.video ?: r.wav, true) }) { Icon(Icons.Rounded.PlayArrow, "Play") } },
                    trailingContent = {
                        Row {
                            IconButton({ c.hand(r.video ?: r.wav, false) }) { Icon(Icons.Rounded.Share, "Share") }
                            Box {
                                IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                                DropdownMenu(menu, { menu = false }) {
                                    @Composable fun item(t: String, f: () -> Unit) = DropdownMenuItem({ Text(t) }, { menu = false; f() })
                                    if (r.video != null) item("Share the sound (WAV)") { c.hand(r.wav, false) }
                                    if (r.video != null) item("Save the video") { saving = r.video; save.launch(r.video.name) }
                                    item("Save the sound (WAV)") { saving = r.wav; save.launch(r.wav.name) }
                                    item("Delete") { gone = r }
                                }
                            }
                        }
                    },
                    colors = ListItemDefaults.colors(Color.Transparent),
                )
            }
        }
    }
    gone?.let { r ->
        AlertDialog({ gone = null }, { TextButton({ vm.deleteRecording(r); gone = null }) { Text("Delete") } }, dismissButton = { TextButton({ gone = null }) { Text("Keep") } }, title = { Text("Delete this recording?") }, text = { Text(r.name) })
    }
}
