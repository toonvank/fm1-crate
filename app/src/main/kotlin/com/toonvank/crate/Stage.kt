package com.toonvank.crate

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The firmware that plays. It outlives its screen: what makes sound goes on in the background, what is silent does not. */
class Stage(private val c: Context) {
    class Playing(val screen: Screen.Preview, val full: Boolean, val emu: EmuSession)
    var now by mutableStateOf<Playing?>(null); private set
    var paused by mutableStateOf(false); private set
    private var away = false
    private var watch: Job? = null
    /** Another app took the sound for a moment, and gives it back. */
    private var lent = false
    private val audio = c.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setOnAudioFocusChangeListener {
            when (it) {
                AudioManager.AUDIOFOCUS_LOSS -> hold(true)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (!paused) { hold(true); lent = true }
                AudioManager.AUDIOFOCUS_GAIN -> if (lent) hold(false)
            }
        }.build()

    fun start(p: Playing) { end(); now = p; paused = false }
    fun end() {
        now?.emu?.close(); now = null; paused = false
        watch?.cancel(); audio.abandonAudioFocusRequest(focus); PlayService.stop()
    }
    /** Pause, or go on. */
    fun hold(on: Boolean) {
        val p = now ?: return
        lent = false; paused = on; p.emu.paused = on
        if (!on && away) audio.requestAudioFocus(focus)
        if (away) PlayService.start(c)
    }
    /** Its screen closed, and Crate is still open. */
    fun leave() { val p = now ?: return; p.emu.watched = false; if (!p.emu.sounding && !paused) end() }
    /** Crate went to the background, or came back. */
    fun away(on: Boolean) {
        if (on == away) return
        away = on
        val p = now ?: return
        watch?.cancel()
        if (!on) {
            if (!paused) p.emu.paused = false
            audio.abandonAudioFocusRequest(focus); PlayService.stop()
        } else if (p.emu.sounding) {
            audio.requestAudioFocus(focus); PlayService.start(c)
            // Ten minutes without a sound: nobody is listening.
            watch = AppScope.scope.launch { while (true) { delay(30_000); if (paused || p.emu.failed != null || p.emu.quiet > 600_000) { if (!paused || p.emu.failed != null) end(); break } } }
        } else p.emu.paused = true
    }
}

/** Plays on with another app in front or the screen off, with buttons in the notification and on the lock screen. */
class PlayService : Service() {
    private val stage get() = (application as CrateApp).stage
    private val wake by lazy { (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "crate:play") }
    private lateinit var session: MediaSession
    /** The headphones came off. */
    private val noisy = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = stage.hold(true) }
    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate(); live = this
        session = MediaSession(this, "crate").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = stage.hold(false)
                override fun onPause() = stage.hold(true)
                override fun onStop() = stage.end()
            })
            isActive = true
        }
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    @android.annotation.SuppressLint("WakelockTimeout") // As long as it plays; it ends by itself after ten minutes of silence.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) { PAUSE -> stage.hold(true); PLAY -> stage.hold(false); STOP -> stage.end() }
        val on = !stage.paused
        val title = stage.now?.screen?.title ?: "FM-1 Crate"
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, "FM-1 Crate").build())
        session.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP)
            .setState(if (on) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build())
        fun action(icon: Int, name: String, what: String) = Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), name,
            PendingIntent.getService(this, what.hashCode(), Intent(this, PlayService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)).build()
        val n = Notifications.build(this, Notifications.PLAY, title, if (on) "Playing" else "Paused").setOngoing(on).setOnlyAlertOnce(true).setAutoCancel(false)
            .addAction(if (on) action(android.R.drawable.ic_media_pause, "Pause", PAUSE) else action(android.R.drawable.ic_media_play, "Play", PLAY))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Stop", STOP))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1)).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(9, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(9, n)
        if (!wanted) { stopSelf(); return START_NOT_STICKY }
        if (on && !wake.isHeld) wake.acquire() else if (!on && wake.isHeld) wake.release()
        return START_NOT_STICKY
    }
    /** Swiped away: it plays on, unless it was paused. */
    override fun onTaskRemoved(rootIntent: Intent?) { if (stage.paused) stage.end() }
    override fun onDestroy() { live = null; if (wake.isHeld) wake.release(); unregisterReceiver(noisy); session.release(); super.onDestroy() }

    companion object {
        private const val PAUSE = "pause"; private const val PLAY = "play"; private const val STOP = "stop"
        private var live: PlayService? = null
        /** Android wants every start answered with a notification, also when the reason is already gone. */
        private var wanted = false
        fun start(c: Context) { wanted = true; runCatching { c.startForegroundService(Intent(c, PlayService::class.java)) } }
        fun stop() { wanted = false; live?.stopSelf() }
    }
}

/** What still plays while you look around. */
@Composable
fun PlayingBar(stage: Stage, open: (Screen) -> Unit) {
    val p = stage.now ?: return
    LaunchedEffect(p) { while (true) { delay(1000); if (p.emu.failed != null) stage.end() } }
    Surface({ open(p.screen) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.screen.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (stage.paused) "Paused" else "Playing", style = MaterialTheme.typography.bodySmall)
            }
            IconButton({ stage.hold(!stage.paused) }) { if (stage.paused) Icon(Icons.Rounded.PlayArrow, "Play") else Icon(Icons.Rounded.Pause, "Pause") }
            IconButton({ stage.end() }) { Icon(Icons.Rounded.Close, "Stop playing") }
        }
    }
}
