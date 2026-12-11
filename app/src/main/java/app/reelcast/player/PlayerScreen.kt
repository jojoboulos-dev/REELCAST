@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.reelcast.player

import android.content.Context
import android.graphics.Color as AColor
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import app.reelcast.ReelcastApp
import app.reelcast.cast.CastPhase
import app.reelcast.cast.CastSession
import app.reelcast.data.formatDuration
import app.reelcast.ui.CastSheet
import app.reelcast.ui.RC
import kotlinx.coroutines.delay
import kotlin.math.abs

private enum class DragMode { Seek, Brightness, Volume }
private enum class Fit(val label: String, val mode: Int) {
    Fit("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    Crop("Crop", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    Stretch("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL),
}

@Composable
fun PlayerScreen(activity: PlayerActivity) {
    val player = activity.player
    val prefs = ReelcastApp.instance.prefs
    val cast = ReelcastApp.instance.cast
    val session by cast.session.collectAsState()
    val item = activity.current
    val castingThis = session != null && item != null && session!!.media.uri == item.uri

    var isPlaying by remember { mutableStateOf(player.isPlaying) }
    var tracks by remember { mutableStateOf(player.currentTracks) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var controls by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var fit by remember { mutableStateOf(Fit.Fit) }
    var lastTouch by remember { mutableLongStateOf(System.currentTimeMillis()) }

    // Gesture feedback
    var indicator by remember { mutableStateOf<String?>(null) }
    var indicatorIcon by remember { mutableStateOf<ImageVector?>(null) }
    var indicatorLevel by remember { mutableFloatStateOf(-1f) }
    var tapFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var tapFeedbackId by remember { mutableIntStateOf(0) }

    // Dialogs
    var showCast by remember { mutableStateOf(false) }
    var showSubs by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var showAudio by remember { mutableStateOf(false) }
    var showSpeed by remember { mutableStateOf(false) }

    val pickSubtitle = rememberLauncherForActivityResult(OpenInDownloads()) { uri ->
        if (uri != null) activity.importSubtitle(uri)
    }

    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onIsPlayingChanged(p: Boolean) { isPlaying = p }
            override fun onTracksChanged(t: Tracks) { tracks = t }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.takeIf { it > 0 } ?: (item?.durationMs ?: 0L)
            delay(250)
        }
    }
    // Hide controls a few seconds after the last touch while playing.
    LaunchedEffect(controls, lastTouch, isPlaying) {
        if (controls && isPlaying) { delay(3500); controls = false }
    }
    LaunchedEffect(tapFeedbackId) { if (tapFeedback != null) { delay(650); tapFeedback = null } }

    val context = activity as Context
    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVol = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).toFloat() }
    val density = LocalDensity.current
    val edgePx = with(density) { 48.dp.toPx() }
    val step = prefs.seekStepSeconds * 1000L

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    this.player = player
                    setShutterBackgroundColor(AColor.BLACK)
                    subtitleView?.apply {
                        setStyle(CaptionStyleCompat(AColor.WHITE, AColor.TRANSPARENT, AColor.TRANSPARENT,
                            CaptionStyleCompat.EDGE_TYPE_OUTLINE, AColor.BLACK, null))
                        setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * prefs.subtitleTextScale)
                        setApplyEmbeddedStyles(false)
                    }
                }
            },
            update = { it.resizeMode = fit.mode },
            modifier = Modifier.fillMaxSize(),
        )

        // ---------------- gestures ----------------
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val widthPx = constraints.maxWidth.toFloat()
            val heightPx = constraints.maxHeight.toFloat()
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(locked, castingThis) {
                        detectTapGestures(
                            onTap = { lastTouch = System.currentTimeMillis(); controls = !controls },
                            onDoubleTap = { off ->
                                if (locked || castingThis) return@detectTapGestures
                                lastTouch = System.currentTimeMillis()
                                when {
                                    off.x < widthPx / 3 -> {
                                        player.seekTo((player.currentPosition - step).coerceAtLeast(0))
                                        tapFeedback = true to "−${step / 1000}s"; tapFeedbackId++
                                    }
                                    off.x > widthPx * 2 / 3 -> {
                                        player.seekTo(player.currentPosition + step)
                                        tapFeedback = false to "+${step / 1000}s"; tapFeedbackId++
                                    }
                                    else -> if (player.isPlaying) player.pause() else player.play()
                                }
                            },
                        )
                    }
                    .pointerInput(locked, castingThis) {
                        if (locked || castingThis) return@pointerInput
                        var start = Offset.Zero
                        var total = Offset.Zero
                        var mode: DragMode? = null
                        var seekBase = 0L
                        var seekTarget = 0L
                        var bright = 0.5f
                        var vol = 0f
                        detectDragGestures(
                            onDragStart = { o ->
                                start = o; total = Offset.Zero; mode = null
                                seekBase = player.currentPosition
                                bright = activity.currentBrightness()
                                vol = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                            },
                            onDragEnd = {
                                if (mode == DragMode.Seek) player.seekTo(seekTarget)
                                mode = null; indicator = null; indicatorLevel = -1f; indicatorIcon = null
                            },
                            onDragCancel = { mode = null; indicator = null; indicatorLevel = -1f; indicatorIcon = null },
                            onDrag = { change, delta ->
                                if (start.y < edgePx || start.y > heightPx - edgePx) return@detectDragGestures
                                change.consume()
                                total += delta
                                if (mode == null && (abs(total.x) > 24 || abs(total.y) > 24)) {
                                    mode = when {
                                        abs(total.x) > abs(total.y) -> DragMode.Seek
                                        start.x < widthPx / 2 -> DragMode.Brightness
                                        else -> DragMode.Volume
                                    }
                                }
                                when (mode) {
                                    DragMode.Seek -> {
                                        val dur = player.duration.coerceAtLeast(0)
                                        val deltaMs = (total.x / widthPx * 120_000).toLong()
                                        seekTarget = (seekBase + deltaMs).coerceIn(0, if (dur > 0) dur else Long.MAX_VALUE)
                                        val sign = if (deltaMs >= 0) "+" else "−"
                                        indicator = "${formatDuration(seekTarget)}\n$sign${formatDuration(abs(deltaMs))}"
                                        indicatorIcon = null; indicatorLevel = -1f
                                    }
                                    DragMode.Brightness -> {
                                        bright = (bright - delta.y / (heightPx * 0.7f)).coerceIn(0.01f, 1f)
                                        activity.setBrightness(bright)
                                        indicatorIcon = Icons.Filled.BrightnessMedium; indicatorLevel = bright
                                        indicator = "${(bright * 100).toInt()}%"
                                    }
                                    DragMode.Volume -> {
                                        vol = (vol - delta.y / (heightPx * 0.7f) * maxVol).coerceIn(0f, maxVol)
                                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, vol.toInt(), 0)
                                        indicatorIcon = Icons.AutoMirrored.Filled.VolumeUp; indicatorLevel = vol / maxVol
                                        indicator = "${vol.toInt()}"
                                    }
                                    null -> {}
                                }
                            },
                        )
                    }
            )
        }

        // ---------------- gesture feedback ----------------
        tapFeedback?.let { (left, text) ->
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(0.33f)
                    .align(if (left) Alignment.CenterStart else Alignment.CenterEnd)
                    .background(Color(0x22FFFFFF)),
                contentAlignment = Alignment.Center,
            ) { Text(text, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold) }
        }
        indicator?.let { text ->
            Column(
                Modifier.align(Alignment.Center).background(RC.Scrim, RoundedCornerShape(14.dp)).padding(horizontal = 22.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                indicatorIcon?.let { Icon(it, null, tint = Color.White, modifier = Modifier.size(28.dp)) }
                Text(text, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                if (indicatorLevel >= 0) {
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.width(120.dp).height(4.dp).background(Color(0x55FFFFFF), RoundedCornerShape(2.dp))) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(indicatorLevel).background(RC.Accent, RoundedCornerShape(2.dp)))
                    }
                }
            }
        }

        // ---------------- controls ----------------
        if (locked) {
            AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.CenterStart)) {
                IconButton(
                    onClick = { locked = false; lastTouch = System.currentTimeMillis() },
                    modifier = Modifier.padding(24.dp).background(RC.Scrim, CircleShape),
                ) { Icon(Icons.Filled.Lock, "Unlock", tint = Color.White) }
            }
        } else if (!castingThis) {
            AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    // top bar
                    Row(
                        Modifier.fillMaxWidth().align(Alignment.TopCenter)
                            .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                            .safeDrawingPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { activity.finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                        Text(item?.title ?: "", color = Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { showSubs = true }) { Icon(Icons.Filled.ClosedCaption, "Subtitles", tint = Color.White) }
                        IconButton(onClick = { showAudio = true }) { Icon(Icons.Filled.Audiotrack, "Audio track", tint = Color.White) }
                        IconButton(onClick = { showSpeed = true }) { Icon(Icons.Filled.Speed, "Speed", tint = Color.White) }
                        IconButton(onClick = { showCast = true }) {
                            Icon(if (session != null) Icons.Filled.CastConnected else Icons.Filled.Cast, "Play on TV", tint = if (session != null) RC.Accent else Color.White)
                        }
                    }
                    // centre transport
                    Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        RoundButton(Icons.Filled.SkipPrevious, "Previous", 48.dp, enabled = activity.index > 0) { activity.playIndex(activity.index - 1) }
                        RoundButton(if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play or pause", 68.dp, accent = true) {
                            lastTouch = System.currentTimeMillis()
                            if (player.isPlaying) player.pause() else { if (player.playbackState == Player.STATE_ENDED) player.seekTo(0); player.play() }
                        }
                        RoundButton(Icons.Filled.SkipNext, "Next", 48.dp, enabled = activity.index < activity.items.size - 1) { activity.playIndex(activity.index + 1) }
                    }
                    // bottom bar
                    Column(
                        Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                            .safeDrawingPadding().padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        SeekRow(position, duration, onSeek = { player.seekTo(it); lastTouch = System.currentTimeMillis() })
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { locked = true }) { Icon(Icons.Filled.LockOpen, "Lock", tint = Color.White) }
                            IconButton(onClick = { activity.toggleRotation() }) { Icon(Icons.Filled.ScreenRotation, "Rotate", tint = Color.White) }
                            Spacer(Modifier.weight(1f))
                            Row(Modifier.clickable { fit = Fit.entries[(fit.ordinal + 1) % Fit.entries.size]; lastTouch = System.currentTimeMillis() }.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.AspectRatio, "Aspect ratio", tint = Color.White)
                                Spacer(Modifier.width(6.dp))
                                Text(fit.label, color = Color.White, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        }

        // ---------------- TV remote ----------------
        if (castingThis) {
            CastRemote(
                session = session!!,
                title = item?.title ?: "",
                onBack = { activity.finish() },
                onStop = { activity.stopCastingHere() },
                onSubtitles = { showSubs = true },
                onRetry = { activity.castTo(session!!.renderer, session!!.positionMs) },
                onDismissError = { cast.dismiss() },
            )
        }
    }

    // ---------------- dialogs ----------------
    if (showCast) CastSheet(onDismiss = { showCast = false }, onPick = { r -> showCast = false; activity.castTo(r) })
    if (showSubs) SubtitleMenu(
        tracks = tracks,
        player = player,
        external = activity.subtitle,
        onDismiss = { showSubs = false },
        onWebSearch = { showSubs = false; item?.let { activity.findSubtitlesOnWeb(guessQuery(it.title)) } },
        onSearch = { showSubs = false; showSearch = true },
        onPickFile = { showSubs = false; pickSubtitle.launch(arrayOf("*/*")) },
        onRemoveExternal = { showSubs = false; activity.useSubtitle(null) },
    )
    if (showSearch && item != null) SubtitleSearchDialog(
        item = item,
        onDismiss = { showSearch = false },
        onDone = { f -> showSearch = false; activity.useSubtitle(f) },
    )
    if (activity.offerLoadAfterWeb) AlertDialog(
        onDismissRequest = { activity.offerLoadAfterWeb = false },
        title = { Text("Load the subtitle?") },
        text = { Text("If you downloaded a subtitle (.srt or .zip), pick it from your Downloads.") },
        confirmButton = {
            TextButton(onClick = { activity.offerLoadAfterWeb = false; pickSubtitle.launch(arrayOf("*/*")) }) { Text("Pick file") }
        },
        dismissButton = { TextButton(onClick = { activity.offerLoadAfterWeb = false }) { Text("Not now") } },
    )
    if (showAudio) TrackDialog("Audio track", tracks, C.TRACK_TYPE_AUDIO, player, allowOff = false) { showAudio = false }
    if (showSpeed) SpeedDialog(player) { showSpeed = false }
}

@Composable
private fun RoundButton(icon: ImageVector, desc: String, dim: androidx.compose.ui.unit.Dp, enabled: Boolean = true, accent: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(dim).background(if (accent) RC.Accent else RC.Scrim, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, desc, tint = when { accent -> RC.OnAccent; enabled -> Color.White; else -> Color(0x66FFFFFF) }, modifier = Modifier.size(dim * 0.55f))
    }
}

@Composable
private fun SeekRow(position: Long, duration: Long, onSeek: (Long) -> Unit) {
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val shown = if (dragging) dragValue.toLong() else position
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(formatDuration(shown), color = Color.White, fontSize = 13.sp, modifier = Modifier.width(64.dp), textAlign = TextAlign.Center)
        Slider(
            value = shown.toFloat().coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
            onValueChange = { dragging = true; dragValue = it },
            onValueChangeFinished = { onSeek(dragValue.toLong()); dragging = false },
            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            colors = SliderDefaults.colors(thumbColor = RC.Accent, activeTrackColor = RC.Accent, inactiveTrackColor = Color(0x55FFFFFF)),
            modifier = Modifier.weight(1f),
        )
        Text(formatDuration(duration), color = Color.White, fontSize = 13.sp, modifier = Modifier.width(64.dp), textAlign = TextAlign.Center)
    }
}

@Composable
private fun CastRemote(
    session: CastSession,
    title: String,
    onBack: () -> Unit,
    onStop: () -> Unit,
    onSubtitles: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
) {
    val cast = ReelcastApp.instance.cast
    Box(Modifier.fillMaxSize().background(RC.Bg).safeDrawingPadding()) {
        IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).padding(4.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
        }
        IconButton(onClick = onSubtitles, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
            Icon(Icons.Filled.ClosedCaption, "Subtitles", tint = Color.White)
        }
        Column(
            Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Tv, null, tint = RC.Accent)
                Spacer(Modifier.width(8.dp))
                Text(session.renderer.friendlyName, color = RC.Accent, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(6.dp))
            Text(title, color = Color.White, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            val status = when (session.phase) {
                CastPhase.Connecting -> "Connecting…"
                CastPhase.WaitingForTv -> "Waiting for the TV…"
                CastPhase.Buffering -> "Loading on the TV…"
                CastPhase.Playing -> "Playing on TV"
                CastPhase.Paused -> "Paused"
                CastPhase.Stopped -> "Stopped on the TV"
                CastPhase.Finished -> "Finished"
                CastPhase.Error -> "Couldn't play on the TV"
            }
            Text(status, color = RC.TextDim, fontSize = 14.sp)
            session.message?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, color = if (session.phase == CastPhase.Error) RC.Accent else RC.TextDim, fontSize = 14.sp, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(14.dp))
            if (session.phase in setOf(CastPhase.Connecting, CastPhase.WaitingForTv, CastPhase.Buffering)) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                Spacer(Modifier.height(14.dp))
            }
            if (session.phase == CastPhase.Error || session.phase == CastPhase.Stopped || session.phase == CastPhase.Finished) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onRetry, colors = ButtonDefaults.buttonColors(containerColor = RC.Accent)) { Text("Try again") }
                    OutlinedButton(onClick = { onDismissError() }) { Text("Play on phone") }
                }
            } else {
                SeekRow(session.positionMs, session.durationMs, onSeek = { cast.seekTo(it) })
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    RoundButton(Icons.Filled.Replay10, "Back 10 seconds", 48.dp) { cast.seekBy(-10_000) }
                    RoundButton(if (session.phase == CastPhase.Playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play or pause", 68.dp, accent = true) { cast.togglePause() }
                    RoundButton(Icons.Filled.Forward10, "Forward 10 seconds", 48.dp) { cast.seekBy(10_000) }
                }
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    IconButton(onClick = { cast.changeVolume(-2) }) { Icon(Icons.AutoMirrored.Filled.VolumeDown, "TV volume down", tint = Color.White) }
                    Text(session.volume?.let { "TV volume $it" } ?: "TV volume", color = RC.TextDim, fontSize = 13.sp)
                    IconButton(onClick = { cast.changeVolume(2) }) { Icon(Icons.AutoMirrored.Filled.VolumeUp, "TV volume up", tint = Color.White) }
                    Spacer(Modifier.width(16.dp))
                    OutlinedButton(onClick = onStop) {
                        Icon(Icons.Filled.Stop, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Stop casting")
                    }
                }
            }
        }
    }
}


/** The system file picker, opened in Downloads, where a browser saves subtitles. */
private class OpenInDownloads : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent {
        val intent = super.createIntent(context, input)
        val downloads: Uri = DocumentsContract.buildDocumentUri("com.android.providers.downloads.documents", "downloads")
        intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, downloads)
        return intent
    }
}
