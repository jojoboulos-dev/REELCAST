@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.reelcast.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SubtitlesOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import app.reelcast.ReelcastApp
import app.reelcast.subs.MovieHash
import app.reelcast.subs.OpenSubtitles
import app.reelcast.subs.OpenSubtitlesOrg
import app.reelcast.subs.SubDL
import app.reelcast.subs.SubtitleFiles
import app.reelcast.subs.SubtitleResult
import app.reelcast.ui.RC
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private data class TrackChoice(val label: String, val group: Tracks.Group, val index: Int, val selected: Boolean)

private fun choices(tracks: Tracks, type: Int): List<TrackChoice> {
    val out = ArrayList<TrackChoice>()
    var n = 1
    for (g in tracks.groups) {
        if (g.type != type) continue
        for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            val f = g.getTrackFormat(i)
            val lang = f.language?.takeIf { it != "und" }?.let { Locale(it).displayLanguage }
            val parts = listOfNotNull(f.label, lang, if (type == C.TRACK_TYPE_AUDIO && f.channelCount > 0) "${f.channelCount}ch" else null)
            out += TrackChoice(parts.distinct().joinToString(" · ").ifBlank { "Track ${n}" }, g, i, g.isTrackSelected(i))
            n++
        }
    }
    return out
}

private fun select(player: ExoPlayer, type: Int, choice: TrackChoice?) {
    val b = player.trackSelectionParameters.buildUpon()
    if (choice == null) {
        b.setTrackTypeDisabled(type, true)
    } else {
        b.setTrackTypeDisabled(type, false)
        b.setOverrideForType(TrackSelectionOverride(choice.group.mediaTrackGroup, choice.index))
    }
    player.trackSelectionParameters = b.build()
}

@Composable
fun TrackDialog(title: String, tracks: Tracks, type: Int, player: ExoPlayer, allowOff: Boolean, onDismiss: () -> Unit) {
    val list = choices(tracks, type)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (list.isEmpty()) Text("No other tracks in this video.", color = RC.TextDim)
                if (allowOff) ChoiceRow("Off", list.none { it.selected }) { select(player, type, null); onDismiss() }
                for (c in list) ChoiceRow(c.label, c.selected) { select(player, type, c); onDismiss() }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
fun SpeedDialog(player: ExoPlayer, onDismiss: () -> Unit) {
    val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    val cur = player.playbackParameters.speed
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Playback speed") },
        text = {
            Column {
                for (s in speeds) ChoiceRow(if (s == 1f) "Normal" else "${s}×", abs(cur - s) < 0.01f) { player.setPlaybackSpeed(s); onDismiss() }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

private fun abs(f: Float) = if (f < 0) -f else f

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ActionRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = RC.Accent)
        Spacer(Modifier.width(16.dp))
        Text(label)
    }
}

@Composable
fun SubtitleMenu(
    tracks: Tracks,
    player: ExoPlayer,
    external: File?,
    onDismiss: () -> Unit,
    onSearch: () -> Unit,
    onPickFile: () -> Unit,
    onRemoveExternal: () -> Unit,
) {
    val list = choices(tracks, C.TRACK_TYPE_TEXT)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Subtitles") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ChoiceRow("Off", list.none { it.selected }) { select(player, C.TRACK_TYPE_TEXT, null); onDismiss() }
                for (c in list) ChoiceRow(c.label, c.selected) { select(player, C.TRACK_TYPE_TEXT, c); onDismiss() }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(color = RC.SurfaceHigh)
                ActionRow(Icons.Filled.Search, "Search subtitles", onSearch)
                ActionRow(Icons.Filled.FolderOpen, "Load from a file", onPickFile)
                if (external != null) ActionRow(Icons.Filled.SubtitlesOff, "Remove downloaded subtitle", onRemoveExternal)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** Cleans a file name into a search phrase: drops quality tags and dots. */
internal fun guessQuery(title: String): String {
    var t = title.replace(Regex("[._]"), " ")
    val cut = Regex("(?i)\\b(19|20)\\d{2}\\b|\\b(480p|720p|1080p|2160p|4k|web[- ]?dl|webrip|bluray|brrip|hdrip|x264|x265|hevc|aac|dvdrip|hdtv)\\b").find(t)
    if (cut != null && cut.range.first > 3) {
        // keep a year if it is the cut point: it helps the search
        val year = Regex("\\b(19|20)\\d{2}\\b").find(cut.value)?.value
        t = t.substring(0, cut.range.first) + (year ?: "")
    }
    return t.replace(Regex("\\s+"), " ").trim()
}

@Composable
fun SubtitleSearchDialog(item: PlayItem, onDismiss: () -> Unit, onDone: (File) -> Unit) {
    val context = LocalContext.current
    val prefs = ReelcastApp.instance.prefs
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(guessQuery(item.title)) }
    var langs by remember { mutableStateOf(prefs.subtitleLanguages) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<SubtitleResult>?>(null) }
    var hash by remember { mutableStateOf<String?>(null) }

    val subdl = remember { prefs.subdlApiKey.takeIf { it.isNotBlank() }?.let { SubDL(it) } }
    val openSubs = remember {
        prefs.openSubtitlesApiKey.takeIf { it.isNotBlank() }?.let {
            OpenSubtitles(
                it, prefs.openSubtitlesUser, prefs.openSubtitlesPassword,
                tokenStore = { prefs.openSubtitlesToken }, saveToken = { prefs.openSubtitlesToken = it },
            )
        }
    }
    val orgSubs = remember { OpenSubtitlesOrg() } // needs no key

    fun runSearch() {
        busy = true; error = null
        scope.launch {
            try {
                // Ask every service that has a key, at the same time; one failing doesn't hide the other's results.
                val errors = mutableListOf<String>()
                if (hash == null) hash = withContext(Dispatchers.IO) { MovieHash.compute(context, item.uri) }
                val size = if (item.sizeBytes > 0) item.sizeBytes else withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.openFileDescriptor(item.uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
                }
                val o = async { runCatching { orgSubs.search(query, langs, hash, size) }.onFailure { errors += it.message ?: "OpenSubtitles failed" }.getOrNull().orEmpty() }
                val a = subdl?.let { c -> async { runCatching { c.search(query, langs) }.onFailure { errors += "SubDL: ${it.message}" }.getOrNull().orEmpty() } }
                val b = openSubs?.let { c ->
                    async {
                        runCatching { c.search(query, langs, hash) }.onFailure { errors += "OpenSubtitles: ${it.message}" }.getOrNull().orEmpty()
                    }
                }
                val all = o.await() + (a?.await().orEmpty()) + (b?.await().orEmpty())
                results = all.sortedWith(
                    compareByDescending<SubtitleResult> { it.hashMatch }
                        .thenByDescending { SubtitleFiles.closeness(it.release.ifBlank { it.fileName }, item.fileName) }
                        .thenByDescending { it.downloads },
                )
                error = when {
                    all.isNotEmpty() -> null
                    errors.isNotEmpty() -> errors.joinToString("\n")
                    else -> "Nothing found. Try a shorter title."
                }
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) { runSearch() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Find subtitles") },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(langs, { langs = it }, label = { Text("Languages") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Button(onClick = { runSearch() }, enabled = !busy && query.isNotBlank()) { Text("Search") }
                Spacer(Modifier.height(8.dp))
                if (busy) CircularProgressIndicator(Modifier.size(24.dp))
                error?.let { Text(it, color = RC.Accent, fontSize = 14.sp) }
                results?.let { list ->
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(list, key = { "${it.source}:${it.fileId}:${it.ref}" }) { r ->
                            Row(
                                Modifier.fillMaxWidth().clickable(enabled = !busy) {
                                    busy = true; error = null
                                    scope.launch {
                                        try {
                                            val (name, bytes) = when (r.source) {
                                                "SubDL" -> subdl!!.download(r)
                                                "OpenSubtitles.org" -> orgSubs.download(r)
                                                else -> openSubs!!.download(r.fileId)
                                            }
                                            val f = withContext(Dispatchers.IO) {
                                                SubtitleFiles.saveAny(context, item.uri.toString(), item.fileName, name, bytes, prefs.subtitleFallbackCharset)
                                            }
                                            if (f == null) error = "That download had no subtitle in it. Try another." else onDone(f)
                                        } catch (e: Exception) {
                                            error = e.message ?: "Download failed"
                                        } finally {
                                            busy = false
                                        }
                                    }
                                }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(r.release.ifBlank { r.fileName }, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                                    val details = buildList {
                                        if (r.language.isNotBlank()) add(r.language.uppercase())
                                        add(r.source)
                                        if (r.downloads > 0) add("${r.downloads} downloads")
                                        if (r.hashMatch) add("exact match")
                                    }
                                    Text(details.joinToString(" · "), color = RC.TextDim, fontSize = 12.sp)
                                }
                                Icon(if (r.hashMatch) Icons.Filled.CheckCircle else Icons.Filled.Download, null, tint = RC.Accent)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
