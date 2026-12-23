@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            Cover(e, Modifier.size(180.dp).clip(RoundedCornerShape(44.dp)), f.target?.title ?: "FM-1")
            Text(f.target?.title ?: "FM-1", style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
            when (f) {
                is Flow.Preparing -> {
                    Text(f.text)
                    val frac = f.frac
                    if (frac != null) LinearWavyProgressIndicator({ frac }, Modifier.fillMaxWidth()) else LoadingIndicator()
                    TextButton(ins::dismiss) { Text("Cancel") }
                }
                is Flow.Confirm -> Confirm(ins, f)
                is Flow.Running -> Running(f)
                is Flow.Finished -> when (val r = f.result) {
                    is UpdateResult.Success -> Success(vm, e, f, r)
                    is UpdateResult.Failed -> Failed(ins, f, r)
                    is UpdateResult.Refused -> { for (p in r.problems) Note(p); Button(ins::dismiss) { Text("Close") } }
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
private fun Confirm(ins: Installer, f: Flow.Confirm) {
    if (Preflight.blocked(f.problems)) {
        for (p in f.problems) if (p.severity == Severity.BLOCK) Note(p)
        Button(ins::dismiss, Modifier.fillMaxWidth().height(56.dp)) { Text("Close") }
        return
    }
    for (p in f.problems.sortedBy { it.severity }) Note(p)
    Button(ins::confirm, Modifier.fillMaxWidth().height(64.dp)) { Text("Install on my FM-1", style = MaterialTheme.typography.titleMedium) }
    TextButton(ins::dismiss) { Text("Not now") }
}

@Composable
private fun Running(f: Flow.Running) {
    if (f.hops > 1) Text("Step ${f.hop} of ${f.hops}: ${if (f.hop == 1) "official V15" else f.target.title}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    // One bar for the whole install: sending counts for a third of each write.
    val part = when (f.phase) {
        Phase.CHECKING -> 0f
        Phase.STAGING -> (f.frac ?: 0f) * .33f
        Phase.WAIT_LOADER -> .33f
        Phase.WRITING -> .36f + (f.frac ?: 0f) * .58f
        Phase.WAIT_RETURN -> .95f
        else -> 1f
    }
    val all = (f.hop - 1 + part) / f.hops
    Text("${(all * 100).toInt()}%", style = MaterialTheme.typography.displaySmall)
    LinearWavyProgressIndicator({ all }, Modifier.fillMaxWidth())
    Text(f.text, textAlign = TextAlign.Center)
    Text("Leave the FM-1 on and the cable in.", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
}

@Composable
private fun Success(vm: CrateViewModel, e: CatalogEntry?, f: Flow.Finished, r: UpdateResult.Success) {
    val c = LocalContext.current
    Text(if (r.verified) "It's on your FM-1. Have fun!" else "Installed, but the FM-1 reports ${r.identity} instead of ${f.pkg.product}.", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    if (e != null) {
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
    Button(ins::retry, Modifier.fillMaxWidth().height(56.dp)) { Text(if (r.resumable) "Resume" else "Try again") }
    Row { TextButton(ins::dismiss) { Text("Close") }; TextButton({ c.web("$HUB_URL/tools/rescue/") }) { Text("Rescue guide") } }
    for (l in f.log.takeLast(12)) Text(l, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
