package com.toonvank.crate

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import fm1.core.CatalogRepository
import fm1.core.LibraryStore
import fm1.core.updates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

object Notifications {
    const val INSTALL = "install"; const val UPDATES = "updates"; const val MIDI = "midi"; const val PLAY = "play"
    fun channels(c: Context) = c.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
        NotificationChannel(INSTALL, "Installing firmware", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(MIDI, "Passing MIDI on", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(PLAY, "Playing a firmware", NotificationManager.IMPORTANCE_LOW),
        NotificationChannel(UPDATES, "New versions", NotificationManager.IMPORTANCE_DEFAULT)))
    private fun open(c: Context) = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
    fun build(c: Context, channel: String, title: String, text: String) = Notification.Builder(c, channel).setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open(c)).setAutoCancel(true)!!
    fun show(c: Context, id: Int, n: Notification) { runCatching { c.getSystemService(NotificationManager::class.java).notify(id, n) } }
}

/** Keeps the process alive while a firmware is written, also with the screen off or another app in front. */
class InstallService : Service() {
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = progress(this, "Keep the FM-1 connected", null)
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        return START_NOT_STICKY
    }
    companion object {
        private const val ID = 7
        private fun progress(c: Context, text: String, frac: Float?) = Notifications.build(c, Notifications.INSTALL, "Installing firmware", text).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(1000, ((frac ?: 0f) * 1000).toInt(), frac == null).build()
        fun start(c: Context) { runCatching { c.startForegroundService(Intent(c, InstallService::class.java)) } }
        fun stop(c: Context) { runCatching { c.stopService(Intent(c, InstallService::class.java)) } }
        fun update(c: Context, text: String, frac: Float?) = Notifications.show(c, ID, progress(c, text, frac))
    }
}

/** Keeps what you play going with the screen off or another app in front. */
class MidiService : Service() {
    private val wake by lazy { (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "crate:midi") }
    override fun onBind(intent: Intent?) = null
    @android.annotation.SuppressLint("WakelockTimeout") // As long as you play; the notification has a Stop button.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val hub = (application as CrateApp).hub
        if (intent?.action == STOP) { hub.turn(false); stopSelf(); return START_NOT_STICKY }
        val stop = PendingIntent.getService(this, 1, Intent(this, MidiService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = Notifications.build(this, Notifications.MIDI, "Passing MIDI on", intent?.getStringExtra("text") ?: "").setOngoing(true).setOnlyAlertOnce(true).setAutoCancel(false)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(8, n)
        if (!wake.isHeld) wake.acquire()
        return START_NOT_STICKY
    }
    /** Swiped away: the routes end, and come back when Crate is opened again. */
    override fun onTaskRemoved(rootIntent: Intent?) { (application as CrateApp).hub.away(true); stopSelf() }
    override fun onDestroy() { if (wake.isHeld) wake.release(); super.onDestroy() }
    companion object {
        private const val STOP = "stop"
        fun start(c: Context, text: String) { runCatching { c.startForegroundService(Intent(c, MidiService::class.java).putExtra("text", text)) } }
        fun stop(c: Context) { runCatching { c.stopService(Intent(c, MidiService::class.java)) } }
    }
}

/** Once a day (the hub's limit for apps): read the list and say when something you use has a newer version. */
class DailyWorker(private val c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!c.prefs().getBoolean("alerts", true)) return@withContext Result.success()
        val catalog = runCatching { CatalogRepository(File(c.filesDir, "catalog.json")).load() }.getOrElse { return@withContext Result.retry() }
        val told = c.prefs().getStringSet("told", emptySet())!!
        val news = LibraryStore(File(c.filesDir, "library.json")).load().updates(catalog).filter { it.entry.sha256 !in told }
        if (news.isNotEmpty()) {
            Notifications.show(c, 20, Notifications.build(c, Notifications.UPDATES, if (news.size == 1) "${news[0].entry.name} ${news[0].entry.version ?: ""} is out" else "${news.size} of your firmwares have a new version",
                news.joinToString(", ") { "${it.entry.name} ${it.entry.version ?: ""}".trim() }).build())
            c.prefs().edit().putStringSet("told", told + news.mapNotNull { it.entry.sha256 }).apply()
        }
        Result.success()
    }
    companion object {
        fun schedule(c: Context) = WorkManager.getInstance(c).enqueueUniquePeriodicWork("daily", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DailyWorker>(1, TimeUnit.DAYS).setInitialDelay(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }
}
