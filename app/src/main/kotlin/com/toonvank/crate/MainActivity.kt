@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.toonvank.crate

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import fm1.core.Flow

class MainActivity : ComponentActivity() {
    private val vm: CrateViewModel by viewModels()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { CrateTheme { Root(vm, (application as CrateApp).stage) } }
        if (savedInstanceState == null) shared(intent)
    }
    override fun onStart() { super.onStart(); (application as CrateApp).hub.away(false) }
    override fun onResume() { super.onResume(); (application as CrateApp).run { front = true; stage.away(false) } }
    // Here and not in onStop: Android lets a visible app start what plays on.
    override fun onPause() { (application as CrateApp).run { front = false; stage.away(true) }; super.onPause() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); shared(intent) }
    private fun shared(i: Intent?) { if (i?.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let { vm.receive(it.take(100_000)) } }
}

private val Tab.icon: ImageVector
    get() = when (this) {
        Tab.DISCOVER -> Icons.Rounded.Explore
        Tab.QUEUE -> Icons.AutoMirrored.Rounded.PlaylistPlay
        Tab.SHELF -> Icons.Rounded.Bookmarks
        Tab.UNIT -> Icons.Rounded.Piano
    }

private fun badge(vm: CrateViewModel, t: Tab): String? = when (t) {
    Tab.QUEUE -> vm.queue.size
    Tab.UNIT -> vm.updates.size
    else -> 0
}.takeIf { it > 0 }?.toString()

@Composable
private fun TabIcon(vm: CrateViewModel, t: Tab) = BadgedBox({ badge(vm, t)?.let { Badge { Text(it) } } }) { Icon(t.icon, null) }

@Composable
fun Root(vm: CrateViewModel, stage: Stage) {
    val snack = remember { SnackbarHostState() }
    val grid = rememberLazyGridState()
    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }
    // Asked for when there is something to show: the progress of an install.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val confirming = vm.flow is Flow.Prompt
    LaunchedEffect(confirming) { if (confirming && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
    BackHandler(vm.stack.isEmpty() && vm.tab != Tab.DISCOVER) { vm.tab = Tab.DISCOVER }
    BackHandler(vm.stack.isNotEmpty()) { vm.back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        AnimatedContent(vm.stack.lastOrNull(), transitionSpec = { (fadeIn() + scaleIn(initialScale = .94f)) togetherWith fadeOut() }, label = "screen") { s ->
            when (s) {
                null -> {
                    val lying = lying()
                    Row(if (lying) Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)) else Modifier.fillMaxSize()) {
                        if (lying) NavigationRail(windowInsets = WindowInsets.statusBars) {
                            Spacer(Modifier.weight(1f))
                            for (t in Tab.entries) NavigationRailItem(vm.tab == t, { vm.tab = t }, { TabIcon(vm, t) }, label = { Text(t.label) })
                            Spacer(Modifier.weight(1f))
                        }
                        Column(Modifier.weight(1f)) {
                            // One place in the tree both ways, so turning the phone does not end a recording.
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (vm.tab) {
                                    Tab.DISCOVER -> DiscoverScreen(vm, grid)
                                    Tab.QUEUE -> QueueScreen(vm)
                                    Tab.SHELF -> ShelfScreen(vm)
                                    Tab.UNIT -> UnitScreen(vm)
                                }
                            }
                            PlayingBar(stage, vm::open)
                            if (!lying) ShortNavigationBar {
                                for (t in Tab.entries) ShortNavigationBarItem(vm.tab == t, { vm.tab = t }, { TabIcon(vm, t) }, { Text(t.label) })
                            }
                        }
                    }
                }
                is Screen.Detail -> DetailScreen(vm, s.id)
                is Screen.Preview -> PreviewScreen(vm, stage, s)
                Screen.Dig -> DigScreen(vm)
                Screen.Settings -> SettingsScreen(vm)
            }
        }
        vm.studio?.let { StudioScreen(vm, it) }
        Box(Modifier.fillMaxSize().navigationBarsPadding(), Alignment.BottomCenter) { SnackbarHost(snack) }
        vm.flow?.let { InstallScreen(vm, it) }
    }
}
