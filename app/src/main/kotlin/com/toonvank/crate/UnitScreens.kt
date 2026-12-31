@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fm1.core.HUB_URL
import fm1.core.Probe
import fm1.core.Recovery

@Composable
private fun Action(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) =
    Surface(onClick, Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(20.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Column { Text(title, style = MaterialTheme.typography.titleMedium); Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

@Composable
fun UnitScreen(vm: CrateViewModel) {
    val c = LocalContext.current
    val p = vm.probe
    val r = vm.onUnit
    val e = vm.entry(r?.entryId)
    val left = vm.installer.interrupted()
    var preview by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) vm.openFile(u, preview) }
    val status = when {
        vm.probing -> "Looking…"
        p is Probe.Running -> "Connected"
        p is Probe.InUpdateMode -> "Waiting for firmware"
        p is Probe.Multiple -> "Several MIDI ports found"
        p is Probe.Silent -> "Connected, but not answering yet"
        p is Probe.Locked -> "In use by another app"
        else -> "Not connected"
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(14.dp)) {
        Title("My FM-1", status) {
            FilledTonalIconButton({ vm.check() }, enabled = !vm.probing) { if (vm.probing) LoadingIndicator(Modifier.size(24.dp)) else Icon(Icons.Rounded.Refresh, "Check again") }
        }
        if (left != null && p !is Probe.Running) Panel(color = MaterialTheme.colorScheme.errorContainer) {
            Text("${left.title} was not finished", style = MaterialTheme.typography.titleLarge)
            Text("Leave the FM-1 switched on and connected, then finish the install.")
            Button(vm.installer::resume) { Text("Finish the install") }
        }
        if (p is Probe.Running && !vm.probing && vm.flow == null) UsbScreen(vm, p.identity)
        if (p is Probe.NotFound && !vm.probing && vm.others.isNotEmpty()) Panel {
            Text("Is your FM-1 one of these?", style = MaterialTheme.typography.titleLarge)
            Text("Choose its USB name. Crate remembers it only if it answers as an FM-1.")
            for (device in vm.others) FilledTonalButton({ vm.check(device) }) { Text("${device.name} is my FM-1") }
        }
        if (p !is Probe.Running && !vm.probing) Panel(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            for (l in Recovery.forProbe(p, false, left != null)) Text(l, style = MaterialTheme.typography.bodyMedium)
            TextButton({ c.web("$HUB_URL/tools/rescue/") }) { Text("Rescue guide") }
        }
        MidiPanel(vm.midiHub)
        if (vm.flow == null && vm.studio == null && vm.stack.isEmpty()) UsbRecorder(vm)
        if (r != null) Panel {
            if (e != null) Cover(e, (if (lying()) Modifier.height(150.dp) else Modifier.fillMaxWidth()).aspectRatio(1.5f).clip(RoundedCornerShape(24.dp)))
            Text(if (p is Probe.Running) "On it now" else "Last known", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(r.name, style = MaterialTheme.typography.headlineMedium)
            Text(listOfNotNull(version(r.version), "since ${date(r.at)}", r.product).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (e != null) {
                Stars(vm.lib.mark(e.id).rating) { vm.rate(e.id, it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ vm.open(Screen.Detail(e.id)) }) { Text("Details") }
                    if (e.editor != null) FilledTonalButton({ c.web(e.editor) }) { Text("Editor") }
                }
            }
        }
        if (vm.updates.isNotEmpty()) {
            Section("New versions")
            for (u in vm.updates) Line(vm, u.entry, "${u.from ?: "?"} → ${u.entry.version}") { Button({ vm.install(u.entry) }) { Text("Update") } }
        }
        Section("More")
        Action(Icons.Rounded.Restore, "Back to the official V15", "M-VAVE's own file, checked byte for byte") { vm.installer.prepareStock() }
        Action(Icons.Rounded.UploadFile, "Install a .fwsc file", "Your own build, or one that is not on the hub") { preview = false; pick.launch(arrayOf("*/*")) }
        if (Emulator.available) Action(Icons.Rounded.PlayArrow, "Try a .fwsc file", "Runs on this phone, without an FM-1") { preview = true; pick.launch(arrayOf("*/*")) }
    }
}

@Composable
private fun Toggle(title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(sub, style = MaterialTheme.typography.bodySmall) }
        Switch(on, set)
    }

@Composable
fun SettingsScreen(vm: CrateViewModel) {
    val c = LocalContext.current
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { if (it != null) vm.connectSync(it) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) vm.connectSync(it) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).systemBarsPadding().padding(horizontal = 16.dp).padding(bottom = 24.dp), Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(vm::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Settings", style = MaterialTheme.typography.headlineMedium)
        }
        HubPanel(vm)
        Panel {
            Text("Sync between devices", style = MaterialTheme.typography.titleLarge)
            Text("Wishlist, queue, ratings, notes and history are kept in one file you own. Put it in Drive, Nextcloud or a Syncthing folder, then open the same file on your other devices.", style = MaterialTheme.typography.bodyMedium)
            if (vm.syncOn) {
                Text(vm.syncState ?: "Syncing…", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(vm::syncNow, enabled = !vm.syncing) { Text("Sync now") }; OutlinedButton(vm::disconnectSync) { Text("Stop syncing") } }
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button({ create.launch("fm1-crate.json") }) { Text("Create the file") }; OutlinedButton({ open.launch(arrayOf("*/*")) }) { Text("Open it") } }
        }
        Panel {
            Text("Which FM-1 do you have?", style = MaterialTheme.typography.titleLarge)
            Text("FM-1s sold since autumn 2026 have another flash chip. Older firmwares do not save on it, and Crate then refuses to install them. M-Flasher on a computer shows the chip: 0xB36014 is the newer one.", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for ((v, n) in listOf(null to "Not sure", false to "First", true to "Newer")) FilterChip(vm.newChip == v, { vm.chip(v) }, { Text(n) }) }
        }
        Panel {
            Toggle("New versions", "A daily check for your favourites and what is on your FM-1", vm.alerts, vm::alerts)
            if (Emulator.available) Toggle("Previews at full clock speed", "Starts at the real chip's 240 MHz. Off starts at half that, easier on the battery. Either way it adjusts itself when the sound would break up", vm.fullSpeed, vm::speed)
        }
        Panel {
            val mb = remember(vm.stored) { vm.storedBytes / 1_000_000f }
            Text("On this phone", style = MaterialTheme.typography.titleMedium)
            Text("${vm.stored.size} firmwares, %.1f MB".format(mb))
            OutlinedButton(vm::clearPackages) { Text("Remove all but the queue") }
        }
        Panel {
            Text("About", style = MaterialTheme.typography.titleMedium)
            Text("FM-1 Crate ${BuildConfig.VERSION_NAME} · GPL-3.0. Not affiliated with M-VAVE. You install firmware at your own risk. Texts and pictures belong to each firmware's maker.", style = MaterialTheme.typography.bodySmall)
            val credits = listOf(
                "Firmware list: The Firmware Hub – thefirmwarehub.com" to HUB_URL,
                "List licence: CC BY 4.0, filtered and sorted by this app" to "https://creativecommons.org/licenses/by/4.0/",
                "Install protocol: FM-1 Conduit (GPL-3.0)" to "https://github.com/shatteredeagle/fm1-conduit",
                "Previews: fm1-emu by Joakim Eriksson (MIT)" to "https://github.com/joakimeriksson/fm1-emu",
            )
            for ((n, u) in credits) TextButton({ c.web(u) }, contentPadding = PaddingValues(0.dp)) { Text(n) }
        }
    }
}
