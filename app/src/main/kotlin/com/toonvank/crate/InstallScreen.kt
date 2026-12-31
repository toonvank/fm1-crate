@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fm1.core.*

/** The whole install, over everything else: check, write, and what you thought of it. */
@Composable
fun InstallScreen(vm: CrateViewModel, f: Flow) {
    val ins = vm.installer
    val view = LocalView.current
    BackHandler { ins.dismiss() }
    if (f is Flow.Running) DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    val e = vm.entry(f.target?.entryId)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).wrapContentWidth().widthIn(max = 600.dp).fillMaxWidth().padding(24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            val compact = lying() || f is Flow.ScreenPrompt || f is Flow.Confirm && f.options.isNotEmpty()
            Cover(e, Modifier.size(if (compact) 88.dp else 180.dp).clip(RoundedCornerShape(if (compact) 24.dp else 44.dp)), f.target?.title ?: "FM-1")
            Text((f as? Flow.Prompt)?.heading ?: f.target?.title ?: "FM-1",
                style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
            when (f) {
                is Flow.Preparing -> {
                    Text(f.text)
                    val frac = f.frac
                    if (frac != null) LinearWavyProgressIndicator({ frac }, Modifier.fillMaxWidth()) else LoadingIndicator()
                    TextButton(ins::dismiss) { Text("Cancel") }
                }
                is Flow.Prompt -> Confirm(ins, f)
                is Flow.Running -> Running(f)
                is Flow.Finished -> when (val r = f.result) {
                    is UpdateResult.Success -> Success(vm, e, f, r)
                    is UpdateResult.Failed -> Failed(ins, f, r)
                    is UpdateResult.Refused -> { if (f.onStock) Text("Your FM-1 is on the official V15", style = MaterialTheme.typography.titleLarge); for (p in r.problems) Note(p); if (f.onStock) Button(ins::retry) { Text("Try again") }; Button(ins::dismiss) { Text("Close") } }
                    is UpdateResult.DryRunOk -> Button(ins::dismiss) { Text("Close") }
                }
                is Flow.Error -> { Panel(color = MaterialTheme.colorScheme.errorContainer) { Text(f.message) }; Button(ins::dismiss) { Text("Close") } }
            }
        }
    }
}

@Composable
private fun Note(p: Problem) {
    val c = MaterialTheme.colorScheme
    val (color, icon) = when (p.severity) {
        Severity.BLOCK -> c.errorContainer to Icons.Rounded.Block
        Severity.WARN -> c.tertiaryContainer to Icons.Rounded.Warning
        Severity.INFO -> c.surfaceContainer to Icons.Rounded.Info
    }
    Panel(color = color) { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(icon, null); Text(p.message, style = MaterialTheme.typography.bodyMedium) } }
}

@Composable
private fun Confirm(ins: Installer, f: Flow.Prompt) {
    if (Preflight.blocked(f.problems)) {
        for (p in f.problems) if (p.severity == Severity.BLOCK) Note(p)
        Button(ins::dismiss, Modifier.fillMaxWidth().height(56.dp)) { Text("Close") }
        return
    }
    if (f is Flow.Confirm && f.options.isNotEmpty()) Panel {
        Text("Add to ${f.target.title}", style = MaterialTheme.typography.titleMedium)
        for (o in f.options) Row(Modifier.fillMaxWidth().toggleable(o.on, enabled = o.free, role = Role.Switch) { ins.toggle(o.kind) }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(o.kind.title, style = MaterialTheme.typography.titleMedium)
                Text(if (o.free) o.kind.about else "Doesn't go together with what is switched on.", style = MaterialTheme.typography.bodySmall)
            }
            Switch(o.on, null, enabled = o.free)
        }
    }
    if (f is Flow.Confirm && f.canMake) Panel {
        Text("Live screen", style = MaterialTheme.typography.titleMedium)
        Text("Nobody has tried a live screen on this one yet. Crate can work out where it goes and try it in its own emulator, here on your phone. That takes about a minute. Nothing is sent to your FM-1 until you install.", style = MaterialTheme.typography.bodySmall)
        FilledTonalButton(ins::makeScreen) { Text("Try it") }
    }
    if (f is Flow.Confirm && f.noScreen != null) Note(Problem(Severity.INFO, "no-screen", "No live screen for this one: ${f.noScreen}. It installs as it is."))
    for (p in f.problems.sortedBy { it.severity }) Note(p)
    Button(ins::confirm, Modifier.fillMaxWidth().height(64.dp)) { Text(f.action, style = MaterialTheme.typography.titleMedium) }
    TextButton(ins::dismiss) { Text("Not now") }
}

@Composable
private fun Running(f: Flow.Running) {
    if (f.hops > 1) Text("Step ${f.hop} of ${f.hops}: ${if (f.hop == 1) "official V15 first, to switch safely" else f.target.title}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    val all = f.all
    Text("${(all * 100).toInt()}%", style = MaterialTheme.typography.displaySmall)
    LinearWavyProgressIndicator({ all }, Modifier.fillMaxWidth())
    Text(f.text, textAlign = TextAlign.Center)
    Text("Leave the FM-1 on and the cable in.", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
}

@Composable
private fun Success(vm: CrateViewModel, e: CatalogEntry?, f: Flow.Finished, r: UpdateResult.Success) {
    if (r.verified && f.target.live) {
        Text("Restarted. Opening the live screen…")
        LaunchedEffect(f) { vm.showPatched(f) }
        return
    }
    val c = LocalContext.current
    Text(if (r.verified) "It's on your FM-1. Have fun!" else "Could not verify the install. The FM-1 reports ${r.identity} instead of ${f.pkg.product}.", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    r.note?.let { Text(it, textAlign = TextAlign.Center) }
    if (e != null && r.verified) {
        Text("Rate it now or later:")
        Stars(vm.lib.mark(e.id).rating, 52.dp) { vm.rate(e.id, it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton({ vm.toggleFav(e.id) }) { Icon(if (vm.lib.mark(e.id).fav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, null); Spacer(Modifier.width(8.dp)); Text("Favourite") }
            if (e.cheat != null) FilledTonalButton({ c.web(e.cheat) }) { Text("Cheat sheet") }
        }
    }
    Button(vm.installer::dismiss, Modifier.fillMaxWidth().height(56.dp)) { Text("Done") }
    vm.queue.firstOrNull()?.let { Text("Next in your queue: ${it.name}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun Failed(ins: Installer, f: Flow.Finished, r: UpdateResult.Failed) {
    val c = LocalContext.current
    Panel(color = MaterialTheme.colorScheme.errorContainer) {
        Text(if (f.onStock) "Your FM-1 is on the official V15" else if (r.resumable) "Not finished yet" else "Not installed", style = MaterialTheme.typography.titleLarge)
        Text(r.message)
        for (l in Recovery.forFailure(r)) Text("• $l", style = MaterialTheme.typography.bodyMedium)
    }
    if (!f.target.fromViewer || r.resumable) Button(ins::retry, Modifier.fillMaxWidth().height(56.dp)) { Text(if (r.resumable) "Resume" else "Try again") }
    Row { TextButton(ins::dismiss) { Text("Close") }; TextButton({ c.web("$HUB_URL/tools/rescue/") }) { Text("Rescue guide") } }
    for (l in f.log.takeLast(12)) Text(l, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
