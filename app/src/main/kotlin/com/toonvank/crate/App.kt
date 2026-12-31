package com.toonvank.crate

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Installs run here, not in a ViewModel: leaving the screen must never cancel a write in progress. */
object AppScope { val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

class CrateApp : Application(), SingletonImageLoader.Factory {
    val midi by lazy { MidiTransport(this) }
    /** Outlives the screens: what you play goes on while Crate is in the background. */
    val hub by lazy { MidiHub(this, midi, AppScope.scope) }
    val stage by lazy { Stage(this) }
    /** Crate is what the phone shows now. */
    @Volatile var front = false
    override fun onCreate() { super.onCreate(); Notifications.channels(this); DailyWorker.schedule(this) }
    /** Pictures are kept on the phone, so the list looks the same without a network. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context).crossfade(true)
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("pictures")).maxSizeBytes(200L * 1024 * 1024).build() }.build()
}

fun Context.prefs() = getSharedPreferences("crate", Context.MODE_PRIVATE)!!
