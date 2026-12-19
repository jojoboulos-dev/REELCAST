package app.reelcast.cast

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import app.reelcast.data.Prefs
import app.reelcast.data.SavedRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class CastMedia(
    val uri: Uri,
    val title: String,
    val fileName: String,
    val mime: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val subtitle: File?,
)

enum class CastPhase { Connecting, WaitingForTv, Playing, Paused, Buffering, Stopped, Finished, Error }

data class CastSession(
    val renderer: Renderer,
    val media: CastMedia,
    val phase: CastPhase,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val volume: Int? = null,
    val message: String? = null,
)

class CastManager(private val context: Context, private val prefs: Prefs) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val discovery = Discovery(context)
    private val server = MediaServer(context)
    private val found = LinkedHashMap<String, Renderer>()
    private val foundLock = Mutex()

    private val _devices = MutableStateFlow<List<Renderer>>(emptyList())
    val devices: StateFlow<List<Renderer>> = _devices.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _scanNote = MutableStateFlow<String?>(null)
    val scanNote: StateFlow<String?> = _scanNote.asStateFlow()

    private val _session = MutableStateFlow<CastSession?>(null)
    val session: StateFlow<CastSession?> = _session.asStateFlow()

    private var scanJob: Job? = null
    private var pollJob: Job? = null
    private var control: UpnpControl? = null

    // ------------------------------------------------------------------ discovery

    /** Looks for TVs. [deep] also sweeps every address on the local network. */
    fun scan(deep: Boolean = false) {
        if (scanJob?.isActive == true) return
        scanJob = scope.launch {
            _scanning.value = true
            _scanNote.value = if (deep) "Checking every address on your network…" else "Looking for TVs…"
            try {
                // 1. TVs we know, straight by address. Works even when multicast is blocked between access points.
                val saved = prefs.savedRenderers()
                for (r in saved) launch { addLocation(r.location) }
                // 2. Normal multicast discovery.
                discovery.multicastSearch { addLocation(it) }
                // 3. Saved TV hosts by unicast (their address may have changed port) and, if asked or nothing found, the whole subnet.
                val savedHosts = saved.mapNotNull { runCatching { java.net.URL(it.location).host }.getOrNull() }.distinct()
                if (deep || _devices.value.isEmpty()) {
                    _scanNote.value = "Checking every address on your network…"
                    discovery.probeHosts((savedHosts + discovery.subnetHosts()).distinct()) { addLocation(it) }
                } else if (savedHosts.isNotEmpty()) {
                    discovery.probeHosts(savedHosts) { addLocation(it) }
                }
                _scanNote.value = if (_devices.value.isEmpty())
                    "No TV found. Check that the TV is on and on the same network, or add it by its IP address."
                else null
            } catch (e: Exception) {
                Log.w(TAG, "scan failed", e)
                _scanNote.value = "Search failed: ${e.message}"
            } finally {
                _scanning.value = false
            }
        }
    }

    /** Adds a TV by IP address (for example 192.168.1.20). Returns the TV, or null if nothing answered. */
    suspend fun addByIp(ip: String): Renderer? = withContext(Dispatchers.IO) {
        val clean = ip.trim().removePrefix("http://").substringBefore('/').substringBefore(':')
        var result: Renderer? = null
        discovery.probeHosts(listOf(clean), timeoutMs = 3000) { loc ->
            val r = addLocation(loc)
            if (r != null && result == null) result = r
        }
        result?.let { prefs.rememberRenderer(SavedRenderer(it.udn, it.friendlyName, it.location)) }
        result
    }

    fun forget(r: Renderer) {
        prefs.forgetRenderer(r.udn)
        scope.launch {
            foundLock.withLock { found.remove(r.udn); _devices.value = found.values.toList() }
        }
    }

    private suspend fun addLocation(location: String): Renderer? {
        val xml = Discovery.fetchText(location) ?: return null
        val r = runCatching { DescriptionParser.parse(xml, location) }.getOrNull() ?: return null
        foundLock.withLock {
            found[r.udn] = r
            _devices.value = found.values.sortedBy { it.friendlyName.lowercase() }
        }
        // Keep the saved address fresh if the TV got a new IP.
        if (prefs.savedRenderers().any { it.udn == r.udn }) prefs.rememberRenderer(SavedRenderer(r.udn, r.friendlyName, r.location))
        return r
    }

    fun isSaved(r: Renderer) = prefs.savedRenderers().any { it.udn == r.udn }

    // ------------------------------------------------------------------ casting

    fun cast(media: CastMedia, renderer: Renderer, startMs: Long) {
        pollJob?.cancel()
        val ctl = UpnpControl(renderer)
        control = ctl
        _session.value = CastSession(renderer, media, CastPhase.Connecting, startMs, media.durationMs, message = "Connecting to ${renderer.friendlyName}…")
        prefs.rememberRenderer(SavedRenderer(renderer.udn, renderer.friendlyName, renderer.location))
        prefs.lastRendererUdn = renderer.udn
        startService()

        pollJob = scope.launch {
            try {
                server.start()
                val host = Discovery.localAddressFor(renderer.host)
                    ?: throw IllegalStateException("Your phone is not on Wi-Fi")
                val token = server.publish(MediaServer.Entry(media.uri, media.mime, media.sizeBytes, media.subtitle))
                val ext = media.fileName.substringAfterLast('.', "mp4").lowercase()
                val videoUrl = server.videoUrl(host, token, ext)
                val subUrl = media.subtitle?.let { server.subtitleUrl(host, token) }
                val meta = didl(media, videoUrl, subUrl)

                runCatching { ctl.stop() }
                update { it.copy(phase = CastPhase.WaitingForTv, message = "If your TV asks, choose Allow.") }
                try {
                    ctl.setUri(videoUrl, meta)
                } catch (e: Exception) {
                    // Some TVs reject the first request while the Allow prompt is showing. Try once more.
                    delay(1500)
                    runCatching { ctl.stop() }
                    ctl.setUri(videoUrl, meta)
                }
                // Some TVs answer "transition not available" until the file has opened; retry briefly.
                var played = false
                for (attempt in 1..4) {
                    try { ctl.play(); played = true; break } catch (e: UpnpException) {
                        if (attempt == 4) throw e
                        delay(800L * attempt)
                    }
                }
                if (!played) throw UpnpException("The TV didn't start playing.")
                update { it.copy(phase = CastPhase.Buffering, message = null) }
                poll(ctl, startMs)
            } catch (e: Exception) {
                Log.w(TAG, "cast failed", e)
                update { it.copy(phase = CastPhase.Error, message = friendlyError(e)) }
            }
        }
    }

    private suspend fun poll(ctl: UpnpControl, startMs: Long) {
        var seekedToStart = startMs < 5_000
        var failures = 0
        var tick = 0
        var everPlayed = false
        while (scope.isActive) {
            try {
                val state = ctl.transportState()
                val (pos, dur) = ctl.position()
                val vol = if (tick % 5 == 0) runCatching { ctl.volume() }.getOrNull() else _session.value?.volume
                failures = 0
                val phase = when (state) {
                    "PLAYING" -> CastPhase.Playing
                    "PAUSED_PLAYBACK" -> CastPhase.Paused
                    "TRANSITIONING" -> CastPhase.Buffering
                    "STOPPED", "NO_MEDIA_PRESENT" -> if (everPlayed) {
                        val d = _session.value?.durationMs ?: 0
                        val p = _session.value?.positionMs ?: 0
                        if (d > 0 && p > d - 15_000) CastPhase.Finished else CastPhase.Stopped
                    } else CastPhase.Buffering
                    else -> _session.value?.phase ?: CastPhase.Buffering
                }
                if (phase == CastPhase.Playing) everPlayed = true
                if (!seekedToStart && phase == CastPhase.Playing) {
                    seekedToStart = true
                    runCatching { ctl.seek(startMs) }
                }
                update {
                    it.copy(
                        phase = phase,
                        positionMs = if (phase == CastPhase.Stopped || phase == CastPhase.Finished) it.positionMs else pos,
                        durationMs = if (dur > 0) dur else it.durationMs,
                        volume = vol ?: it.volume,
                        message = if (phase == CastPhase.Finished) "Finished" else null,
                    )
                }
                if (phase == CastPhase.Finished || phase == CastPhase.Stopped) {
                    stopService(); return
                }
            } catch (e: Exception) {
                failures++
                if (failures >= 6) {
                    update { it.copy(phase = CastPhase.Error, message = "Lost contact with the TV. Check that it is still on.") }
                    stopService(); return
                }
            }
            tick++
            delay(1000)
        }
    }

    fun togglePause() {
        val s = _session.value ?: return
        setPlaying(s.phase != CastPhase.Playing)
    }

    /** Plays or pauses on the TV. The screen and the notification update at once; the TV follows. */
    fun setPlaying(play: Boolean) {
        if (_session.value == null) return
        update { x -> x.copy(phase = if (play) CastPhase.Playing else CastPhase.Paused) }
        command { if (play) it.play() else it.pause() }
    }

    fun seekTo(ms: Long) {
        update { x -> x.copy(positionMs = ms) }
        command { it.seek(ms) }
    }

    fun seekBy(deltaMs: Long) {
        val s = _session.value ?: return
        seekTo((s.positionMs + deltaMs).coerceIn(0, maxOf(0, s.durationMs - 1000)))
    }

    fun setVolume(level: Int) {
        val v = level.coerceIn(0, 100)
        update { x -> x.copy(volume = v) }
        command { it.setVolume(v) }
    }

    fun changeVolume(delta: Int) = command {
        val cur = _session.value?.volume ?: it.volume() ?: return@command
        val v = (cur + delta).coerceIn(0, 100)
        it.setVolume(v)
        update { x -> x.copy(volume = v) }
    }

    /** Stops the TV and returns the last known position so the phone can carry on from there. */
    fun stopCasting(): Long {
        val pos = _session.value?.positionMs ?: 0
        val ctl = control
        pollJob?.cancel()
        _session.value = null
        control = null
        scope.launch {
            runCatching { ctl?.stop() }
            server.stop()
        }
        stopService()
        return pos
    }

    /** Clears a finished, stopped or failed session from the screen. */
    fun dismiss() {
        val s = _session.value ?: return
        if (s.phase in setOf(CastPhase.Error, CastPhase.Finished, CastPhase.Stopped)) {
            _session.value = null
            server.stop()
        }
    }

    private fun command(block: suspend (UpnpControl) -> Unit) {
        val ctl = control ?: return
        scope.launch {
            try { block(ctl) } catch (e: Exception) {
                update { it.copy(message = friendlyError(e)) }
            }
        }
    }

    private fun update(f: (CastSession) -> CastSession) = _session.update { it?.let(f) }

    private fun startService() {
        val i = Intent(context, CastService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        } catch (e: Exception) {
            Log.w(TAG, "could not start cast service", e)
        }
    }

    private fun stopService() {
        context.stopService(Intent(context, CastService::class.java))
    }

    private fun friendlyError(e: Exception): String = when {
        e is UpnpException && e.errorCode == 714 -> "The TV can't play this file type."
        e is UpnpException && e.errorCode == 716 -> "The TV couldn't open the video."
        e is UpnpException && e.errorCode == 701 -> "The TV is busy. Try again."
        e is java.net.SocketTimeoutException -> "The TV didn't answer. If it showed an Allow prompt, choose Allow and try again."
        e is java.net.ConnectException -> "Couldn't reach the TV. It may be off or its address changed. Search again."
        else -> e.message ?: "Something went wrong."
    }

    private fun didl(m: CastMedia, videoUrl: String, subUrl: String?): String {
        fun esc(v: String) = UpnpControl.xmlEscape(v)
        val dur = UpnpControl.hms(m.durationMs) + ".000"
        val sb = StringBuilder()
        sb.append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" ")
        sb.append("xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
        sb.append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" ")
        sb.append("xmlns:dlna=\"urn:schemas-dlna-org:metadata-1-0/\" ")
        sb.append("xmlns:sec=\"http://www.sec.co.kr/\">")
        sb.append("<item id=\"reelcast-1\" parentID=\"0\" restricted=\"1\">")
        sb.append("<dc:title>").append(esc(m.title)).append("</dc:title>")
        sb.append("<upnp:class>object.item.videoItem</upnp:class>")
        sb.append("<res protocolInfo=\"http-get:*:").append(m.mime).append(":").append(MediaServer.DLNA_FEATURES).append("\"")
        if (m.sizeBytes > 0) sb.append(" size=\"").append(m.sizeBytes).append("\"")
        if (m.durationMs > 0) sb.append(" duration=\"").append(dur).append("\"")
        sb.append(">").append(esc(videoUrl)).append("</res>")
        if (subUrl != null) {
            sb.append("<res protocolInfo=\"http-get:*:text/srt:*\">").append(esc(subUrl)).append("</res>")
            sb.append("<sec:CaptionInfoEx sec:type=\"srt\">").append(esc(subUrl)).append("</sec:CaptionInfoEx>")
            sb.append("<sec:CaptionInfo sec:type=\"srt\">").append(esc(subUrl)).append("</sec:CaptionInfo>")
        }
        sb.append("</item></DIDL-Lite>")
        return sb.toString()
    }

    companion object { private const val TAG = "Reelcast" }
}
