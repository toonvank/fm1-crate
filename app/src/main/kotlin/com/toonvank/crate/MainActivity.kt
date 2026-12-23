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
        setContent { CrateTheme { Root(vm) } }
        if (savedInstanceState == null) shared(intent)
    }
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
fun Root(vm: CrateViewModel) {
    val snack = remember { SnackbarHostState() }
    val grid = rememberLazyGridState()
    LaunchedEffect(vm.message) { vm.message?.let { snack.showSnackbar(it); vm.message = null } }
    // Asked for when there is something to show: the progress of an install.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val confirming = vm.flow is Flow.Confirm
    LaunchedEffect(confirming) { if (confirming && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) }
    BackHandler(vm.stack.isEmpty() && vm.tab != Tab.DISCOVER) { vm.tab = Tab.DISCOVER }
    BackHandler(vm.stack.isNotEmpty()) { vm.back() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        AnimatedContent(vm.stack.lastOrNull(), transitionSpec = { (fadeIn() + scaleIn(initialScale = .94f)) togetherWith fadeOut() }, label = "screen") { s ->
            when (s) {
                null -> Scaffold(bottomBar = {
                    ShortNavigationBar {
                        for (t in Tab.entries) ShortNavigationBarItem(
                            selected = vm.tab == t, onClick = { vm.tab = t },
                            icon = { BadgedBox({ badge(vm, t)?.let { Badge { Text(it) } } }) { Icon(t.icon, null) } },
                            label = { Text(t.label) },
                        )
                    }
                }) { pad ->
                    Box(Modifier.padding(bottom = pad.calculateBottomPadding())) {
                        when (vm.tab) {
                            Tab.DISCOVER -> DiscoverScreen(vm, grid)
                            Tab.QUEUE -> QueueScreen(vm)
                            Tab.SHELF -> ShelfScreen(vm)
                            Tab.UNIT -> UnitScreen(vm)
                        }
                    }
                }
                is Screen.Detail -> DetailScreen(vm, s.id)
                is Screen.Preview -> PreviewScreen(vm, s)
                Screen.Dig -> DigScreen(vm)
                Screen.Settings -> SettingsScreen(vm)
            }
        }
        Box(Modifier.fillMaxSize().navigationBarsPadding(), Alignment.BottomCenter) { SnackbarHost(snack) }
        vm.flow?.let { InstallScreen(vm, it) }
    }
}
