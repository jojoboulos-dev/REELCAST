@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.reelcast.cast

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import app.reelcast.R
import app.reelcast.ReelcastApp
import app.reelcast.player.PlayerActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Keeps casting alive when Reelcast is in the background: the phone keeps serving the video to the TV,
 * holds Wi-Fi and wake locks, and shows a media notification (also on the lock screen) with
 * play/pause, skip back/forward, a seek bar and Stop. The phone's volume keys change the TV volume.
 */
class CastService : Service() {
    private val cast get() = ReelcastApp.instance.cast
    private val prefs get() = ReelcastApp.instance.prefs

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private lateinit var player: CastSessionPlayer
    private lateinit var mediaSession: MediaSession

    private var art: Bitmap? = null
    private var artFor: Uri? = null
    private var artJob: Job? = null
    private var shownKey: String? = null
    private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        player = CastSessionPlayer(cast) { prefs.seekStepSeconds * 1000L }
        mediaSession = MediaSession.Builder(this, player)
            .setId("reelcast-cast")
            .setCallback(SessionCallback())
            .build()
        mediaSession.setCustomLayout(
            listOf(
                button(CMD_BACK, "Back ${prefs.seekStepSeconds} seconds", R.drawable.ic_n_replay10),
                button(CMD_FORWARD, "Forward ${prefs.seekStepSeconds} seconds", R.drawable.ic_n_forward10),
                button(CMD_STOP, "Stop casting", R.drawable.ic_n_close),
            )
        )
        scope.launch {
            cast.session.collect { s ->
                player.refresh()
                // Until onStartCommand has put us in the foreground, leave stopping to it.
                if (!inForeground) return@collect
                if (s == null || s.phase in ENDED) {
                    stopSelfCleanly()
                    return@collect
                }
                if (artFor != s.media.uri) loadArtwork(s.media.uri)
                mediaSession.setSessionActivity(openPlayer(s.media.uri))
                val key = "${s.media.uri}|${s.renderer.udn}|${s.phase}|${art != null}"
                if (key != shownKey) {
                    shownKey = key
                    notifyNow()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForeground() must follow startForegroundService() promptly, whatever the action.
        goForeground()
        when (intent?.action) {
            ACTION_STOP -> cast.stopCasting()
            ACTION_TOGGLE -> cast.togglePause()
            ACTION_BACK -> cast.seekBy(-prefs.seekStepSeconds * 1000L)
            ACTION_FORWARD -> cast.seekBy(prefs.seekStepSeconds * 1000L)
        }
        val s = cast.session.value
        if (s == null || s.phase in ENDED) {
            stopSelfCleanly()
        } else {
            if (artFor != s.media.uri) loadArtwork(s.media.uri)
            mediaSession.setSessionActivity(openPlayer(s.media.uri))
        }
        return START_NOT_STICKY
    }

    /** Swiping Reelcast away from recent apps keeps the TV playing, like a music app. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (cast.session.value == null) stopSelfCleanly()
    }

    private fun goForeground() {
        val n = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
            inForeground = true
        } catch (e: Exception) {
            Log.w(TAG, "could not go to the foreground", e)
        }
        acquireLocks()
    }

    private fun notifyNow() {
        if (!inForeground || cast.session.value == null) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val s = cast.session.value
        val playing = s?.phase == CastPhase.Playing
        val status = when (s?.phase) {
            null -> "Casting"
            CastPhase.Connecting -> "Connecting to ${s.renderer.friendlyName}…"
            CastPhase.WaitingForTv -> "Choose Allow on ${s.renderer.friendlyName} if it asks"
            CastPhase.Buffering -> "Loading on ${s.renderer.friendlyName}…"
            CastPhase.Paused -> "Paused on ${s.renderer.friendlyName}"
            else -> "Playing on ${s.renderer.friendlyName}"
        }
        val b = NotificationCompat.Builder(this, ReelcastApp.CAST_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(s?.media?.title ?: "Reelcast")
            .setContentText(status)
            .setLargeIcon(art)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_n_replay10, "Back", serviceIntent(ACTION_BACK, 2))
            .addAction(
                if (playing) R.drawable.ic_n_pause else R.drawable.ic_n_play,
                if (playing) "Pause" else "Play",
                serviceIntent(ACTION_TOGGLE, 3),
            )
            .addAction(R.drawable.ic_n_forward10, "Forward", serviceIntent(ACTION_FORWARD, 4))
            .addAction(R.drawable.ic_n_close, "Stop casting", serviceIntent(ACTION_STOP, 1))
            .setStyle(MediaStyleNotificationHelper.MediaStyle(mediaSession).setShowActionsInCompactView(0, 1, 2))
        if (s != null) b.setContentIntent(openPlayer(s.media.uri))
        return b.build()
    }

    private fun serviceIntent(action: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, CastService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Tapping the notification goes back to the player for the video on the TV. */
    private fun openPlayer(uri: Uri): PendingIntent = PendingIntent.getActivity(
        this, 10,
        Intent(this, PlayerActivity::class.java)
            .setData(uri)
            .putExtra(PlayerActivity.EXTRA_FROM_CAST, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    @Suppress("DEPRECATION")
    private fun button(command: String, name: String, icon: Int): CommandButton =
        CommandButton.Builder()
            .setSessionCommand(SessionCommand(command, Bundle.EMPTY))
            .setDisplayName(name)
            .setIconResId(icon)
            .build()

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val base = super.onConnect(session, controller)
            val commands = base.availableSessionCommands.buildUpon()
                .add(SessionCommand(CMD_BACK, Bundle.EMPTY))
                .add(SessionCommand(CMD_FORWARD, Bundle.EMPTY))
                .add(SessionCommand(CMD_STOP, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.accept(commands, base.availablePlayerCommands)
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                CMD_BACK -> cast.seekBy(-prefs.seekStepSeconds * 1000L)
                CMD_FORWARD -> cast.seekBy(prefs.seekStepSeconds * 1000L)
                CMD_STOP -> cast.stopCasting()
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    /** Grabs a frame of the video for the notification and the lock screen. */
    private fun loadArtwork(uri: Uri) {
        artFor = uri
        art = null
        player.artwork = null
        artJob?.cancel()
        artJob = scope.launch {
            val bmp = withContext(Dispatchers.IO) { frameOf(uri) }
            if (artFor != uri || bmp == null) return@launch
            art = bmp
            val bytes = withContext(Dispatchers.IO) {
                ByteArrayOutputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 85, out); out.toByteArray() }
            }
            player.artwork = bytes
            shownKey = null
            notifyNow()
        }
    }

    private fun frameOf(uri: Uri): Bitmap? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(this, uri)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val atUs = if (dur > 0) (dur / 10).coerceAtMost(120_000L) * 1000 else 5_000_000L
            val frame = r.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@runCatching null
            val scale = 320f / maxOf(frame.width, frame.height)
            if (scale < 1f) Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true)
            else frame
        } finally {
            runCatching { r.release() }
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = wm.createWifiLock(mode, "reelcast:cast").apply { setReferenceCounted(false); acquire() }
        }
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "reelcast:cast").apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        }
    }

    private fun stopSelfCleanly() {
        if (inForeground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { mediaSession.release() }
        runCatching { player.release() }
        runCatching { wifiLock?.release() }
        runCatching { wakeLock?.release() }
        wifiLock = null
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "app.reelcast.STOP_CAST"
        const val ACTION_TOGGLE = "app.reelcast.TOGGLE_CAST"
        const val ACTION_BACK = "app.reelcast.BACK_CAST"
        const val ACTION_FORWARD = "app.reelcast.FORWARD_CAST"
        private const val CMD_BACK = "reelcast.BACK"
        private const val CMD_FORWARD = "reelcast.FORWARD"
        private const val CMD_STOP = "reelcast.STOP"
        private const val NOTIFICATION_ID = 7
        private const val TAG = "Reelcast"
        private val ENDED = setOf(CastPhase.Stopped, CastPhase.Finished, CastPhase.Error)
    }
}
