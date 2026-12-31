@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fm1.core.Fingers
import fm1.core.Hands
import fm1.core.Panel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The firmware itself, running on the phone: its screen, its sound, its keys. */
@Composable
fun PreviewScreen(vm: CrateViewModel, stage: Stage, s: Screen.Preview) {
    val emu = stage.now?.takeIf { it.screen == s }?.emu
    var error by remember { mutableStateOf<String?>(null) }
    var run by remember { mutableIntStateOf(0) }
    var starting by remember { mutableStateOf(true) }
    val hand = remember(emu) { emu?.let(::Hand) }
    var taught by remember { mutableStateOf(vm.touched) }
    val e = vm.entry(s.id)
    LaunchedEffect(run, vm.fullSpeed) {
        error = null; starting = true
        // Still playing from before: go on where it is.
        if (run > 0 || stage.now?.let { it.screen == s && it.full == vm.fullSpeed } != true) {
            stage.end()
            val bytes = withContext(Dispatchers.IO) { runCatching { vm.packages.fileFor(s.sha).readBytes() }.getOrNull() }
            if (bytes == null) { error = "The firmware is no longer on this phone"; return@LaunchedEffect }
            // Booting unpacks a megabyte of flash: not on the UI thread. Never cancelled halfway, so a session is always closed.
            val made = withContext(NonCancellable + Dispatchers.Default) { runCatching { EmuSession(vm.getApplication(), bytes, vm.newChip == true, vm.clock(s.sha)) { vm.clocked(s.sha, it) } } }
            val x = made.getOrElse { error = it.message ?: "This firmware does not run here"; return@LaunchedEffect }
            if (!isActive) { x.close(); return@LaunchedEffect }
            stage.start(Stage.Playing(s, vm.fullSpeed, x))
        } else if (stage.paused) stage.hold(false)
        starting = false
        while (true) { delay(500); stage.now?.emu?.failed?.let { error = it } }
    }
    DisposableEffect(Unit) { onDispose { stage.leave() } }
    LifecycleResumeEffect(emu) { emu?.watched = true; onPauseOrDispose { emu?.watched = false } }
    // Stopped from the notification: a fresh start when you are back.
    LifecycleResumeEffect(Unit) { if (!starting && error == null && stage.now == null) run++; onPauseOrDispose {} }
    val head = @Composable {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) { Text(s.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis); Load(emu) }
            IconButton({ run++ }) { Icon(Icons.Rounded.RestartAlt, "Restart") }
            if (e != null) IconButton({ vm.toggleWish(e.id) }) { Icon(if (vm.lib.mark(e.id).wish) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, "Wishlist") }
            if (e != null && e.installable) IconButton({ vm.install(e) }) { Icon(Icons.Rounded.Usb, "Install") }
        }
    }
    val screen = @Composable { size: Modifier ->
        Box(size.clip(RoundedCornerShape(16.dp)).background(Color.Black), Alignment.Center) {
            if (hand != null) Lcd(hand) { taught = true; vm.touched = true } else if (error == null) LoadingIndicator()
            error?.let {
                Column(Modifier.background(Color.Black.copy(alpha = .8f)).padding(20.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                    Text("The preview stopped", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Text("$it\nIt may still work on a real FM-1.", color = Color.White, style = MaterialTheme.typography.bodySmall)
                    FilledTonalButton({ run++ }) { Text("Restart") }
                }
            }
        }
    }
    val hands = @Composable { keys: Modifier ->
        hand?.let { x ->
            var leds by remember(x) { mutableStateOf(FloatArray(41)) }
            LaunchedEffect(x) { while (true) { val b = FloatArray(41); x.emu.leds(b); if (!b.contentEquals(leds)) leds = b; delay(50) } }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { for ((n, id) in Panel.KNOBS) Knob(x, n, id) }
            for (row in Panel.BUTTONS) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) { for ((n, id) in row) Pad(x, n, id, leds[id], Modifier.weight(1f)) }
            Keys(x, leds, keys)
        }
    }
    if (lying()) Row(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp).padding(bottom = 8.dp), Arrangement.spacedBy(16.dp)) {
        screen(Modifier.fillMaxHeight().aspectRatio(1f, true))
        Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(8.dp)) { head(); hands(Modifier.weight(1f)) }
    } else Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        head()
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { screen(Modifier.size(minOf(maxWidth, maxHeight))) }
        if (!taught && emu != null) Text("Touch the screen: drag a value, tap a step or a row", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        hands(Modifier.height(132.dp))
        Spacer(Modifier.height(4.dp))
    }
}

/** What is being turned and pressed, on the panel or on the screen: both show it. */
private class Hand(val emu: EmuSession) {
    val turned = mutableStateMapOf<Int, Int>()
    val held = mutableStateMapOf<Int, Boolean>()
    fun turn(knob: Int, clicks: Int) { turned[knob] = (turned[knob] ?: 0) + clicks; emu.turn(knob, clicks) }
    fun key(id: Int, down: Boolean) { if (down) held[id] = true else held.remove(id); emu.key(id, down) }
}

@Composable
private fun Load(x: EmuSession?) {
    var l by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(x) { while (x != null) { l = x.load; delay(1000) } }
    val slow = l > .95f
    Text(
        if (slow) "Too heavy for this phone, sound may break up" else "Preview · ${(l * 100).toInt()}% of one core", style = MaterialTheme.typography.bodySmall,
        color = if (slow) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
    )
}

/** The picture, copied only when the firmware has drawn something. Fingers on it work the knobs and keys that belong to what they touch. */
@Composable
private fun Lcd(x: Hand, used: () -> Unit) {
    val bmp = remember(x) { Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888) }
    val img = remember(bmp) { bmp.asImageBitmap() }
    var frame by remember(x) { mutableIntStateOf(0) }
    LaunchedEffect(x) {
        val px = IntArray(240 * 240)
        while (true) {
            val f = withFrameNanos { x.emu.screen(px, frame) }
            if (f != frame) { bmp.setPixels(px, 0, 240, 0, 0, 240, 240); frame = f }
            delay(20)
        }
    }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var marks by remember(x) { mutableStateOf(emptyList<Fingers.Mark>()) }
    val fingers = remember(x) {
        object : Hands {
            val all = Fingers(this)
            override fun key(id: Int, down: Boolean) { x.key(id, down); if (down) { haptic.performHapticFeedback(HapticFeedbackType.VirtualKey); used() } }
            override fun turn(knob: Int, clicks: Int) { x.turn(knob, clicks); haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick); used() }
            override fun ask(finger: Long, x: Float, y: Float) { scope.launch { emu.spot(x, y) { all.known(finger, it); marks = all.marks } } }
            override fun seek(x: Float, y: Float) { emu.seek(x, y); used() }
            override fun tap(id: Int) { scope.launch { try { key(id, true); delay(70) } finally { key(id, false) } } }
            val emu = x.emu
        }.all
    }
    DisposableEffect(x) { onDispose { fingers.clear() } }
    val measure = rememberTextMeasurer()
    val c = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.labelLarge
    Canvas(Modifier.fillMaxSize().semantics { contentDescription = "The firmware's screen. Drag a value, tap a step or a row." }.pointerInput(x) {
        try {
            awaitPointerEventScope {
                while (true) {
                    for (p in awaitPointerEvent().changes) {
                        val id = p.id.value; val at = p.position * (240f / size.width)
                        if (p.changedToDown()) { fingers.down(id, at.x, at.y); scope.launch { delay(Fingers.HOLD); fingers.held(id); marks = fingers.marks } }
                        else if (p.changedToUp()) fingers.up(id)
                        else if (p.pressed) fingers.move(id, at.x, at.y)
                        p.consume()
                    }
                    marks = fingers.marks
                }
            }
        } finally { fingers.clear(); marks = emptyList() }
    }) {
        if (frame >= 0) drawImage(img, IntOffset.Zero, IntSize(240, 240), dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.None)
        val one = size.width / 240
        for (m in marks) {
            // above the finger, where it can be read
            val t = measure.measure(m.text, style)
            val w = t.size.width + 24.dp.toPx(); val h = t.size.height + 10.dp.toPx()
            val at = Offset((m.x * one - w / 2).coerceIn(4f, size.width - w - 4f), (m.y * one - h - 44.dp.toPx()).let { if (it < 4f) m.y * one + 44.dp.toPx() else it })
            drawRoundRect(c.primary, at, Size(w, h), CornerRadius(h / 2))
            drawText(t, c.onPrimary, at + Offset(12.dp.toPx(), 5.dp.toPx()))
        }
    }
}

@Composable
private fun Knob(x: Hand, name: String, id: Int) {
    val turned = x.turned[id] ?: 0
    val haptic = LocalHapticFeedback.current
    val c = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(44.dp).semantics { contentDescription = "Knob $name, drag to turn" }.pointerInput(x) {
            var rest = 0f
            val step = 9.dp.toPx()
            detectDragGestures { change, d ->
                change.consume()
                rest += if (abs(d.x) > abs(d.y)) d.x else -d.y
                val n = (rest / step).toInt()
                if (n != 0) { rest -= n * step; x.turn(id, n); haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick) }
            }
        }) {
            drawCircle(c.surfaceContainerHighest)
            drawCircle(c.outlineVariant, style = Stroke(2.dp.toPx()))
            val a = Math.toRadians(turned * 15.0 - 90)
            val r = size.minDimension / 2
            fun at(f: Float) = center + Offset((cos(a) * r * f).toFloat(), (sin(a) * r * f).toFloat())
            drawLine(c.primary, at(.35f), at(.8f), 4.dp.toPx(), StrokeCap.Round)
        }
        Text(name, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun Pad(x: Hand, name: String, id: Int, led: Float, modifier: Modifier) {
    val down = x.held[id] == true
    val c = MaterialTheme.colorScheme
    val color = if (down) c.primary else lerp(c.surfaceContainerHigh, c.primaryContainer, led.coerceIn(0f, 1f))
    Box(
        modifier.height(40.dp).clip(RoundedCornerShape(if (down) 8.dp else 14.dp)).background(color).semantics { contentDescription = name }.pointerInput(x) {
            awaitEachGesture {
                awaitFirstDown().consume()
                x.key(id, true)
                try { waitForUpOrCancellation() } finally { x.key(id, false) }
            }
        },
        Alignment.Center,
    ) { Text(name, style = MaterialTheme.typography.labelSmall, color = if (down) c.onPrimary else c.onSurface, maxLines = 1) }
}

private fun keyAt(p: Offset, w: Float, h: Float): Int? {
    if (p.y < 0 || p.y > h || p.x < 0) return null
    val kw = w / Panel.WHITES.size
    if (p.y < h * .6f) for (k in 0..26) if (k !in Panel.WHITES && abs(p.x - Panel.WHITES.count { it < k } * kw) < kw * .36f) return k
    return Panel.WHITES.getOrNull((p.x / kw).toInt())
}

/** 27 keys, F3 to G5. Several fingers at once, and a finger can slide along them. */
@Composable
private fun Keys(x: Hand, leds: FloatArray, modifier: Modifier) {
    var held by remember { mutableStateOf(emptySet<Int>()) }
    val c = MaterialTheme.colorScheme
    fun hold(now: Set<Int>) {
        (held - now).forEach { x.key(14 + it, false) }
        (now - held).forEach { x.key(14 + it, true) }
        held = now
    }
    Canvas(modifier.fillMaxWidth().semantics { contentDescription = "Keyboard, F3 to G5" }.pointerInput(x) {
        try {
            awaitPointerEventScope {
                while (true) {
                    val ev = awaitPointerEvent()
                    hold(ev.changes.filter { it.pressed }.mapNotNull { keyAt(it.position, size.width.toFloat(), size.height.toFloat()) }.toSet())
                    ev.changes.forEach { it.consume() }
                }
            }
        } finally { hold(emptySet()) }
    }) {
        val kw = size.width / Panel.WHITES.size
        val r = CornerRadius(6.dp.toPx())
        fun color(k: Int, base: Color) = if (x.held[14 + k] == true) c.primary else lerp(base, c.primary, leds[14 + k].coerceIn(0f, 1f) * .7f)
        Panel.WHITES.forEachIndexed { i, k -> drawRoundRect(color(k, Color(0xFFECE9E2)), Offset(i * kw + 1.5f, 0f), Size(kw - 3f, size.height), r) }
        for (k in 0..26) if (k !in Panel.WHITES) drawRoundRect(color(k, Color(0xFF26272B)), Offset(Panel.WHITES.count { it < k } * kw - kw * .33f, 0f), Size(kw * .66f, size.height * .6f), r)
    }
}
