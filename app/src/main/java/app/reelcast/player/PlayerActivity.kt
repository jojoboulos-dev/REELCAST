@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.reelcast.player

import android.content.Context
import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.reelcast.ReelcastApp
import app.reelcast.cast.CastMedia
import app.reelcast.cast.CastPhase
import app.reelcast.cast.MediaServer
import app.reelcast.cast.Renderer
import app.reelcast.data.Playlist
import app.reelcast.data.Video
import app.reelcast.subs.SubtitleFiles
import app.reelcast.ui.ReelcastTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One playable video, whether it came from the library or from another app. */
data class PlayItem(
    val uri: Uri,
    val title: String,
    val fileName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val path: String?,
    val mime: String?,
)

private fun Video.toItem() = PlayItem(uri, title, displayName, durationMs, sizeBytes, path, mimeType)

class PlayerActivity : ComponentActivity() {

    lateinit var player: ExoPlayer
        private set

    private val prefs get() = ReelcastApp.instance.prefs
    private val cast get() = ReelcastApp.instance.cast

    var items: List<PlayItem> = emptyList()
        private set
    var index by mutableIntStateOf(0)
        private set
    var subtitle by mutableStateOf<File?>(null)
        private set
    var landscape by mutableStateOf(true)
        private set

    val current: PlayItem? get() = items.getOrNull(index)

    /** Android 13+ hides the casting notification (and its controls) until notifications are allowed. */
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private var askedForNotifications = false

    private fun askForNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33 || askedForNotifications) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        askedForNotifications = true
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        player = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(prefs.seekStepSeconds * 1000L)
            .setSeekForwardIncrementMs(prefs.seekStepSeconds * 1000L)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) {
                    current?.let { prefs.saveResumePosition(it.uri.toString(), player.duration, player.duration) }
                    if (index < items.size - 1) playIndex(index + 1)
                }
            }
        })

        handleIntent(intent)
        setContent { ReelcastTheme { PlayerScreen(this) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        savePosition()
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_FROM_CAST, false)) {
            // Back from the casting notification or the "Playing on" card: show the video that is on the TV.
            val uri = intent.data
            if (uri != null && current?.uri == uri) return
            val pos = Playlist.items.indexOfFirst { it.uri == uri }
            if (pos >= 0) {
                items = Playlist.items.map { it.toItem() }
                playIndex(pos)
                return
            }
        }
        val idx = intent.getIntExtra(EXTRA_INDEX, -1)
        val data: Uri? = intent.data ?: if (intent.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
        } else null
        val list = Playlist.items
        items = if (idx >= 0 && idx < list.size && (data == null || list[idx].uri == data)) {
            list.map { it.toItem() }
        } else if (data != null) {
            listOf(itemFromUri(data))
        } else {
            finish(); return
        }
        playIndex(if (idx >= 0 && idx < items.size && items.size > 1) idx else 0)
    }

    private fun itemFromUri(uri: Uri): PlayItem {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "Video"
        var size = -1L
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(0)?.let { name = it }
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        val path = if (uri.scheme == "file") uri.path else null
        return PlayItem(uri, name.substringBeforeLast('.'), name, 0, size, path, contentResolver.getType(uri))
    }

    fun playIndex(i: Int) {
        if (i !in items.indices) return
        savePosition()
        index = i
        val item = items[i]
        prefs.lastPlayedUri = item.uri.toString()
        prefs.lastPlayedTitle = item.title

        subtitle = prefs.subtitleFor(item.uri.toString())?.let { File(it) }?.takeIf { it.exists() }
        if (subtitle == null) {
            lifecycleScope.launch {
                val side = withContext(Dispatchers.IO) {
                    SubtitleFiles.findSidecar(this@PlayerActivity, item.uri.toString(), item.path, prefs.subtitleFallbackCharset)
                }
                if (side != null && current?.uri == item.uri) {
                    prefs.setSubtitleFor(item.uri.toString(), side.absolutePath)
                    subtitle = side
                    reloadKeepingPosition()
                }
            }
        }

        val start = if (prefs.resumePlayback) prefs.resumePosition(item.uri.toString()) else 0L
        val session = cast.session.value
        val liveSession = session != null && session.phase !in setOf(CastPhase.Error, CastPhase.Finished, CastPhase.Stopped)
        player.setMediaItem(buildMediaItem(item, subtitle), start)
        player.prepare()
        when {
            liveSession && session!!.media.uri == item.uri -> player.playWhenReady = false // already on the TV
            liveSession -> { player.playWhenReady = false; castTo(session!!.renderer) } // keep playing on the TV
            else -> player.playWhenReady = true
        }
        if (start > 0 && !liveSession) Toast.makeText(this, "Resuming from ${app.reelcast.data.formatDuration(start)}", Toast.LENGTH_SHORT).show()
    }

    private fun buildMediaItem(item: PlayItem, sub: File?): MediaItem {
        val b = MediaItem.Builder().setUri(item.uri).setMediaId(item.uri.toString())
        if (sub != null) {
            b.setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(sub))
                        .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                        .setLabel("External: ${sub.nameWithoutExtension.substringAfter('_')}")
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build()
                )
            )
        }
        return b.build()
    }

    private fun reloadKeepingPosition() {
        val item = current ?: return
        val pos = player.currentPosition
        val playing = player.playWhenReady
        player.setMediaItem(buildMediaItem(item, subtitle), pos)
        player.prepare()
        player.playWhenReady = playing
    }

    /** Uses a downloaded or picked subtitle for the current video, on the phone and, if casting, on the TV. */
    fun useSubtitle(file: File?) {
        val item = current ?: return
        prefs.setSubtitleFor(item.uri.toString(), file?.absolutePath)
        subtitle = file
        reloadKeepingPosition()
        val s = cast.session.value
        if (s != null && s.media.uri == item.uri && s.phase !in setOf(CastPhase.Error, CastPhase.Finished)) {
            // Re-send to the TV so it picks up the new subtitle, from where it is now.
            castTo(s.renderer, s.positionMs)
        }
    }

    fun importSubtitle(uri: Uri) {
        val item = current ?: return
        lifecycleScope.launch {
            val f = withContext(Dispatchers.IO) {
                runCatching { SubtitleFiles.importFromUri(this@PlayerActivity, item.uri.toString(), item.fileName, uri, prefs.subtitleFallbackCharset) }.getOrNull()
            }
            if (f == null) Toast.makeText(this@PlayerActivity, "Couldn't read that subtitle file", Toast.LENGTH_SHORT).show()
            else useSubtitle(f)
        }
    }

    fun castTo(renderer: Renderer, fromMs: Long? = null) {
        val item = current ?: return
        askForNotificationsOnce()
        val pos = fromMs ?: player.currentPosition
        player.pause()
        lifecycleScope.launch {
            val size = if (item.sizeBytes > 0) item.sizeBytes else withContext(Dispatchers.IO) {
                runCatching { contentResolver.openFileDescriptor(item.uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
            }
            val duration = if (item.durationMs > 0) item.durationMs else player.duration.takeIf { it > 0 } ?: 0L
            cast.cast(
                CastMedia(
                    uri = item.uri,
                    title = item.title,
                    fileName = item.fileName,
                    mime = MediaServer.mimeFor(item.fileName, item.mime),
                    sizeBytes = size,
                    durationMs = duration,
                    subtitle = subtitle,
                ),
                renderer,
                pos,
            )
        }
    }

    /** Stops the TV and carries on from the same point on the phone (paused). */
    fun stopCastingHere() {
        val pos = cast.stopCasting()
        if (pos > 0) player.seekTo(pos)
        player.pause()
    }

    fun toggleRotation() {
        landscape = !landscape
        requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }

    fun setBrightness(level: Float) {
        window.attributes = window.attributes.apply { screenBrightness = level.coerceIn(0.01f, 1f) }
    }

    fun currentBrightness(): Float {
        val b = window.attributes.screenBrightness
        if (b >= 0) return b
        return runCatching {
            android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.5f)
    }

    private fun hideSystemBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    fun savePosition() {
        val item = current ?: return
        val s = cast.session.value
        if (s != null && s.media.uri == item.uri) {
            prefs.saveResumePosition(item.uri.toString(), s.positionMs, s.durationMs)
        } else if (player.currentPosition > 0) {
            prefs.saveResumePosition(item.uri.toString(), player.currentPosition, player.duration)
        }
    }

    override fun onStop() {
        super.onStop()
        savePosition()
        player.pause()
    }

    override fun onDestroy() {
        savePosition()
        player.release()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_INDEX = "index"
        const val EXTRA_FROM_CAST = "from_cast"

        fun start(context: Context, uri: Uri) =
            context.startActivity(Intent(context, PlayerActivity::class.java).setData(uri))
    }
}
