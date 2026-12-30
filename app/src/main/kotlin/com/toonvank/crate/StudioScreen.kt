@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package com.toonvank.crate

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fm1.core.Cut
import fm1.core.Reels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.log10

private const val RATE = Recorder.RATE
private val PLATE = Color(0xFF24262A); private val PLATE_LOW = Color(0xFF17181B); private val STEEL = Color(0xFFB9BDC4); private val TAPE = Color(0xFF5B3A29); private val TAPE_EDGE = Color(0xFF7D5540)
private val PAPER = Color(0xFFF4E7C5); private val INK = Color(0xFF2B2418); private val LAMP = Color(0xFFE5484D); private val GLOW = Color(0xFFFFB454)

/** One reel: the wound tape, a steel flange with three windows, and its hub. */
private fun DrawScope.reel(c: Offset, r: Float, wound: Float, angle: Float) {
    drawCircle(Color.Black.copy(alpha = .35f), r * 1.03f, c + Offset(0f, r * .04f))
    drawCircle(Color(0xFF101113), r, c)
    drawCircle(Brush.radialGradient(listOf(TAPE_EDGE, TAPE), c, r * wound), r * wound, c)
    for (k in 1..5) drawCircle(Color.Black.copy(alpha = .13f), r * (.34f + (wound - .34f) * k / 6), c, style = Stroke(1f))
    rotate(angle, c) {
        val flange = Path().apply {
            fillType = PathFillType.EvenOdd; addOval(Rect(c, r))
            for (k in 0..2) addPath(Path().apply {
                arcTo(Rect(c, r * .86f), k * 120f + 14f, 92f, true); arcTo(Rect(c, r * .36f), k * 120f + 100f, -80f, false); close()
            })
        }
        drawPath(flange, Brush.linearGradient(listOf(Color(0xFFE4E7EB), Color(0xFF8D929A), Color(0xFFD5D8DD)), c - Offset(r, r), c + Offset(r, r)), alpha = .93f)
        drawPath(flange, Color.Black.copy(alpha = .35f), style = Stroke(r * .012f))
        drawCircle(Color(0xFF2B2D31), r * .2f, c); drawCircle(STEEL, r * .2f, c, style = Stroke(r * .025f))
        for (k in 0..2) rotate(k * 120f, c) { drawRoundRect(STEEL, Offset(c.x - r * .03f, c.y - r * .19f), Size(r * .06f, r * .12f), CornerRadius(r * .02f)) }
        drawCircle(STEEL, r * .055f, c)
    }
    drawCircle(Color.White.copy(alpha = .16f), r * .985f, c, style = Stroke(r * .02f))
}

/** A VU meter: the needle stands at the right for 0 dB, and red begins there. */
private fun DrawScope.vu(text: TextMeasurer, at: Offset, s: Size, level: Float, name: String) {
    drawRoundRect(PLATE_LOW, at - Offset(3f, 3f), Size(s.width + 6f, s.height + 6f), CornerRadius(s.height * .14f))
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFFFF3D2), PAPER), at.y, at.y + s.height), at, s, CornerRadius(s.height * .11f))
    val pivot = at + Offset(s.width / 2, s.height * 1.12f); val len = s.height * .93f
    fun tip(p: Float, f: Float): Offset { val a = Math.toRadians(-90.0 + (p - .5f) * 88); return pivot + Offset((Math.cos(a) * len * f).toFloat(), (Math.sin(a) * len * f).toFloat()) }
    val red = .74f
    drawArc(INK, -134f, 88f * red, false, pivot - Offset(len * .86f, len * .86f), Size(len * 1.72f, len * 1.72f), style = Stroke(s.height * .015f))
    drawArc(LAMP, -134f + 88f * red, 88f * (1 - red), false, pivot - Offset(len * .86f, len * .86f), Size(len * 1.72f, len * 1.72f), style = Stroke(s.height * .05f))
    for (k in 0..10) drawLine(if (k / 10f > red) LAMP else INK, tip(k / 10f, .86f), tip(k / 10f, if (k % 2 == 0) .95f else .91f), s.height * .014f)
    val db = if (level <= .001f) -60f else 20 * log10(level)
    clipRect(at.x, at.y, at.x + s.width, at.y + s.height) { drawLine(INK, pivot, tip(((db + 36) / 36 * .95f).coerceIn(.0f, 1f), .97f), s.height * .022f, StrokeCap.Round) }
    val t = text.measure(name, TextStyle(INK, (s.height * .15f / density / fontScale).sp, FontWeight.Bold)); drawText(t, topLeft = at + Offset((s.width - t.size.width) / 2f, s.height * .56f))
}

/** The whole machine: two reels, the tape along its heads, meters, counter and lamp. [t] of [tape] seconds have run. */
fun DrawScope.deck(text: TextMeasurer, t: Double, tape: Double, l: Float, r: Float, recording: Boolean, running: Boolean, meters: Boolean = true) {
    val w = size.width; val h = size.height
    drawRoundRect(Brush.verticalGradient(listOf(Color(0xFF34373C), PLATE)), size = size, cornerRadius = CornerRadius(w * .05f))
    drawRoundRect(Color.White.copy(alpha = .07f), Offset(1f, 1f), Size(w - 2, h - 2), CornerRadius(w * .05f), Stroke(2f))
    for (x in listOf(.035f, .965f)) for (y in listOf(.05f, .95f)) { drawCircle(STEEL, w * .009f, Offset(w * x, h * y)); drawLine(PLATE_LOW, Offset(w * (x - .006f), h * y), Offset(w * (x + .006f), h * y), 2f) }
    val reels = Reels(maxOf(tape, 8.0)); val rad = w * .218f; val a = Offset(w * .265f, w * .255f); val b = Offset(w * .735f, w * .255f)
    val y = w * .505f                                           // where the tape passes the heads
    val outL = a + Offset(-(rad * reels.left(t)).toFloat(), 0f); val outR = b + Offset((rad * reels.right(t)).toFloat(), 0f)
    val g1 = Offset(w * .07f, y); val g2 = Offset(w * .93f, y); val roll = w * .017f
    for ((p, q) in listOf(outL to g1 + Offset(-roll, 0f), g1 + Offset(0f, roll) to g2 + Offset(0f, roll), g2 + Offset(roll, 0f) to outR)) drawLine(TAPE_EDGE, p, q, w * .007f, StrokeCap.Round)
    reel(a, rad, reels.left(t).toFloat(), -reels.leftAngle(t).toFloat() % 360); reel(b, rad, reels.right(t).toFloat(), -reels.rightAngle(t).toFloat() % 360)
    for (g in listOf(g1, g2)) { drawCircle(Color.Black.copy(alpha = .4f), roll * 1.25f, g + Offset(0f, 2f)); drawCircle(STEEL, roll, g); drawCircle(PLATE_LOW, roll * .4f, g) }
    drawRoundRect(PLATE_LOW, Offset(w * .36f, y - w * .03f), Size(w * .28f, w * .044f), CornerRadius(w * .012f))
    for (k in 0..2) drawRoundRect(Brush.verticalGradient(listOf(Color(0xFFE9ECEF), Color(0xFF7F848C)), y - w * .022f, y + w * .018f), Offset(w * (.395f + k * .08f), y - w * .022f), Size(w * .05f, w * .04f), CornerRadius(w * .006f))
    if (!meters) return
    val top = w * .56f; val mh = h - top - w * .035f; val mw = w * .29f
    vu(text, Offset(w * .05f, top), Size(mw, mh), l, "L"); vu(text, Offset(w * .66f, top), Size(mw, mh), r, "R")
    val s = t.toInt(); val count = text.measure("%02d:%02d.%d".format(s / 60, s % 60, (t * 10).toInt() % 10), TextStyle(GLOW, (w * .05f / density / fontScale).sp, FontWeight.Bold, fontFamily = FontFamily.Monospace))
    val cx = Offset((w - count.size.width) / 2f, top + mh * .12f)
    drawRoundRect(Color.Black, cx - Offset(w * .016f, w * .006f), Size(count.size.width + w * .032f, count.size.height + w * .012f), CornerRadius(w * .012f)); drawText(count, topLeft = cx)
    val lamp = Offset(w * .455f, top + mh * .8f); val on = if (recording) LAMP else if (running) Color(0xFFC6F05A) else Color(0xFF4A4D52)
    if (recording || running) drawCircle(on.copy(alpha = .3f), w * .024f, lamp); drawCircle(on, w * .012f, lamp)
    drawText(text.measure(if (recording) "REC" else if (running) "PLAY" else "STOP", TextStyle(STEEL, (w * .026f / density / fontScale).sp, FontWeight.Bold)), topLeft = lamp + Offset(w * .025f, -w * .018f))
}

/** The take from end to end, the part outside the cut dimmed, the fades as they sound. */
fun DrawScope.wave(peaks: FloatArray, at: Float, from: Float, to: Float, fadeIn: Float, fadeOut: Float, played: Color, rest: Color) {
    val w = size.width; val h = size.height; val mid = h / 2; val step = 3.2f * density; val n = (w / step).toInt()
    for (i in 0 until n) {
        val x0 = i.toFloat() / n; val x1 = (i + 1f) / n; var p = 0f
        for (k in (x0 * peaks.size).toInt()..((x1 * peaks.size).toInt() - 1).coerceAtLeast((x0 * peaks.size).toInt()).coerceAtMost(peaks.lastIndex)) p = maxOf(p, peaks[k])
        val x = (x0 + x1) / 2; val inside = x in from..to
        val g = if (!inside) 1f else minOf(if (fadeIn > 0) (x - from) / fadeIn else 1f, if (fadeOut > 0) (to - x) / fadeOut else 1f, 1f)
        val half = maxOf(p * g * h * .46f, density)
        drawLine(if (!inside) rest.copy(alpha = .22f) else if (x <= at) played else rest, Offset(x * w, mid - half), Offset(x * w, mid + half), step * .62f, StrokeCap.Round)
    }
}

/** A frame of the shared video. */
fun DrawScope.film(text: TextMeasurer, title: String, t: Double, length: Double, peaks: FloatArray, at: Float, from: Float, to: Float, l: Float, r: Float) {
    drawRect(Color(0xFF121410)); val w = size.width
    inset(24f, 24f, 24f, size.height - 24f - (w - 48f) * .8f) { deck(text, t, length * 1.04, l, r, false, true) }
    val top = 24f + (w - 48f) * .8f + 22f
    inset(28f, top, 28f, size.height - top - 118f) { val span = maxOf(to - from, .0001f); val cut = peaks.copyOfRange((from * peaks.size).toInt().coerceIn(0, peaks.size - 1), (to * peaks.size).toInt().coerceIn((from * peaks.size).toInt() + 1, peaks.size)); wave(cut, (at - from) / span, 0f, 1f, 0f, 0f, Color(0xFFC6F05A), Color(0xFF6B7060)) }
    val name = text.measure(title, TextStyle(Color(0xFFEEF1E4), 15.sp, FontWeight.Bold), overflow = TextOverflow.Ellipsis, maxLines = 1, constraints = androidx.compose.ui.unit.Constraints(maxWidth = (w * .66f).toInt()))
    drawText(name, topLeft = Offset(28f, size.height - 62f)); val app = text.measure("FM-1 Crate", TextStyle(Color(0xFFC6F05A), 12.sp, FontWeight.Bold)); drawText(app, topLeft = Offset(w - 28f - app.size.width, size.height - 56f))
}

/** Redraws with the screen while [active]. */
@Composable
private fun frames(active: Boolean): State<Long> = produceState(0L, active) { do withFrameNanos { value = it } while (active) }

/** Where takes are heard, cut and shared. Over everything else, so a preview under it keeps its state. */
@Composable
fun StudioScreen(vm: CrateViewModel, start: String) {
    BackHandler { vm.closeStudio() }
    val c = LocalContext.current
    var name by remember(start) { mutableStateOf(start) }
    val take = vm.recordings.firstOrNull { it.name == name } ?: vm.recordings.firstOrNull()
    LaunchedEffect(vm.recordings.isEmpty()) { if (vm.recordings.isEmpty()) vm.closeStudio() }
    if (take == null) return
    val text = rememberTextMeasurer(); val filmText = rememberTextMeasurer()          // the film is drawn on another thread
    var menu by remember { mutableStateOf(false) }; var gone by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf<File?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { u -> val f = saving; if (u != null && f != null) vm.saveRecording(f, u) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        key(take.name) {
            val p = remember { TapePlayer(take.wav) }
            DisposableEffect(p) { onDispose { p.close() } }
            LifecycleResumeEffect(p) { onPauseOrDispose { p.pause() } }
            var cut by remember { mutableStateOf(Cut(0, p.frames)) }
            var loop by remember { mutableStateOf(false) }
            fun set(n: Cut) { cut = n; p.cut = n }
            val peaks by produceState<FloatArray?>(null) { value = withContext(Dispatchers.IO) { TapeFile(take.wav).use { it.peaks(1200) } } }
            val seconds = p.frames / RATE.toDouble()
            val now = frames(p.playing)
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(vm::closeStudio) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Column(Modifier.weight(1f)) { Text("Studio", style = MaterialTheme.typography.titleLarge); Text(take.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                        DropdownMenu(menu, { menu = false }) {
                            @Composable fun item(t: String, f: () -> Unit) = DropdownMenuItem({ Text(t) }, { menu = false; f() })
                            take.video?.let { v -> item("Share the video of the screen") { c.hand(v) }; item("Save the video of the screen") { saving = v; save.launch(v.name) } }
                            item("Save the whole sound (WAV)") { saving = take.wav; save.launch(take.wav.name) }
                            item("Delete this take") { gone = true }
                        }
                    }
                }
                val ps = peaks
                val machine = @Composable { size: Modifier ->
                    Canvas(size.aspectRatio(1.25f).semantics { contentDescription = "Tape deck" }) { now.value; deck(text, p.position / RATE.toDouble(), seconds * 1.04, p.left, p.right, false, p.playing) }
                }
                val tape = @Composable {
                    Box(Modifier.fillMaxWidth().height(132.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer), Alignment.Center) {
                        if (ps == null) LoadingIndicator() else {
                            val lime = MaterialTheme.colorScheme.primary; val soft = MaterialTheme.colorScheme.onSurfaceVariant
                            val current by rememberUpdatedState(cut)
                            Canvas(Modifier.fillMaxSize().semantics { contentDescription = "The take. Drag its ends to cut, drag anywhere else to move the tape" }.pointerInput(p) {
                                awaitEachGesture {
                                    val d = awaitFirstDown(); d.consume(); val side = 14.dp.toPx(); val wide = size.width - 2 * side
                                    fun frame(x: Float) = ((x - side) / wide * p.frames).toLong().coerceIn(0, p.frames)
                                    fun x(f: Long) = side + f.toFloat() / p.frames * wide
                                    val nearFrom = abs(d.position.x - x(current.from)); val nearTo = abs(d.position.x - x(current.to)); val reach = 26.dp.toPx()
                                    val grip = if (minOf(nearFrom, nearTo) > reach) 0 else if (nearFrom < nearTo || (nearFrom == nearTo && d.position.x < size.width / 2)) 1 else 2
                                    fun move(x: Float) { when (grip) { 1 -> set(current.moveFrom(frame(x), RATE / 4L)); 2 -> set(current.moveTo(frame(x), RATE / 4L, p.frames)); else -> p.seek(frame(x)) } }
                                    if (grip == 0) move(d.position.x)
                                    while (true) { val e = awaitPointerEvent().changes.firstOrNull { it.id == d.id } ?: break; if (!e.pressed) break; e.consume(); move(e.position.x) }
                                }
                            }.padding(horizontal = 14.dp)) {
                                now.value; val n = maxOf(p.frames, 1).toFloat(); val at = p.position / n
                                wave(ps, at, cut.from / n, cut.to / n, cut.fadeIn / n, cut.fadeOut / n, lime, soft)
                                for ((f, dir) in listOf(cut.from to 1, cut.to to -1)) { val x = f / n * size.width; drawLine(lime, Offset(x, 6.dp.toPx()), Offset(x, size.height - 6.dp.toPx()), 3.dp.toPx(), StrokeCap.Round); drawRoundRect(lime, Offset(if (dir > 0) x - 9.dp.toPx() else x - 3.dp.toPx(), size.height / 2 - 16.dp.toPx()), Size(12.dp.toPx(), 32.dp.toPx()), CornerRadius(6.dp.toPx())) }
                                drawLine(LAMP, Offset(at * size.width, 0f), Offset(at * size.width, size.height), 2.dp.toPx())
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Text(stamp(cut.from), style = MaterialTheme.typography.labelLarge); Text("Keeps ${stamp(cut.length)}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary); Text(stamp(cut.to), style = MaterialTheme.typography.labelLarge) }
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                        FilledTonalIconButton({ p.seek(cut.from) }, Modifier.size(56.dp)) { Icon(Icons.Rounded.FastRewind, "Rewind") }
                        FilledIconButton({ if (p.playing) p.pause() else p.play() }, Modifier.size(80.dp)) { Icon(if (p.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (p.playing) "Pause" else "Play", Modifier.size(40.dp)) }
                        FilledTonalIconToggleButton(loop, { loop = it; p.loop = it }, Modifier.size(56.dp)) { Icon(Icons.Rounded.Repeat, "Loop") }
                    }
                }
                if (lying()) Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    machine(Modifier.weight(.8f)); Column(Modifier.weight(1f), Arrangement.spacedBy(10.dp)) { tape() }
                } else { machine(Modifier.fillMaxWidth()); tape() }
                for ((label, value, put) in listOf(Triple("Fade in", cut.fadeIn) { v: Long -> set(cut.copy(fadeIn = v)) }, Triple("Fade out", cut.fadeOut) { v: Long -> set(cut.copy(fadeOut = v)) }))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.width(72.dp), style = MaterialTheme.typography.titleSmall); for (s in listOf(0, 1, 3, 8)) FilterChip(value == s * RATE.toLong(), { put(s * RATE.toLong()) }, { Text(if (s == 0) "Off" else "$s s") }) }
                val job = vm.exporting
                if (job != null) Panel { Text(job.first); LinearWavyProgressIndicator({ job.second }, Modifier.fillMaxWidth()) }
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ p.pause(); vm.export(take, cut, true, ps ?: return@Button, filmText) { c.hand(it) } }, enabled = ps != null && cut.length > 0) { Icon(Icons.Rounded.Movie, null); Spacer(Modifier.width(8.dp)); Text("Share as tape video") }
                    FilledTonalButton({ p.pause(); vm.export(take, cut, false, ps ?: return@FilledTonalButton, filmText) { c.hand(it) } }, enabled = ps != null && cut.length > 0) { Icon(Icons.Rounded.GraphicEq, null); Spacer(Modifier.width(8.dp)); Text("Share sound") }
                    OutlinedButton({ p.pause(); vm.keepCut(take, cut) { name = it } }, enabled = cut != Cut(0, p.frames)) { Text("Keep as a new take") }
                }
                if (vm.recordings.size > 1) {
                    Section("Takes")
                    for (r in vm.recordings) if (r.name != take.name) Surface({ name = r.name }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                        Row(Modifier.padding(14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Icon(Icons.Rounded.GraphicEq, null, tint = MaterialTheme.colorScheme.primary); Column(Modifier.weight(1f)) { Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall); Text("${clock(r.seconds)} · ${if (r.video != null) "with the screen's video" else "sound"}", style = MaterialTheme.typography.bodySmall) } }
                    }
                }
            }
        }
    }
    if (gone) AlertDialog({ gone = false }, { TextButton({ gone = false; vm.deleteRecording(take) }) { Text("Delete") } }, dismissButton = { TextButton({ gone = false }) { Text("Keep") } }, title = { Text("Delete this take?") }, text = { Text(take.name) })
}
private fun stamp(f: Long): String { val t = f * 10 / RATE; return "%d:%02d.%d".format(t / 600, t / 10 % 60, t % 10) }
