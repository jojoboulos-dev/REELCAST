package app.reelcast

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.reelcast.cast.CastPhase
import app.reelcast.data.Playlist
import app.reelcast.data.Video
import app.reelcast.data.VideoFolder
import app.reelcast.data.VideoRepository
import app.reelcast.data.formatDuration
import app.reelcast.data.formatSize
import app.reelcast.player.PlayerActivity
import app.reelcast.ui.RC
import app.reelcast.ui.ReelcastTheme
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ReelcastTheme { AppRoot() } }
    }
}

private val videoPermission =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE

@Composable
private fun AppRoot() {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, videoPermission) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        granted = res[videoPermission] == true
    }
    LaunchedEffect(Unit) {
        if (!granted) {
            val perms = buildList {
                add(videoPermission)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }
            launcher.launch(perms.toTypedArray())
        }
    }

    var folders by remember { mutableStateOf<List<VideoFolder>?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    LaunchedEffect(granted, reloadKey) {
        if (granted) folders = VideoRepository.loadFolders(context)
    }

    val nav = rememberNavController()
    NavHost(nav, startDestination = "library") {
        composable("library") {
            LibraryScreen(
                granted = granted,
                folders = folders,
                onAskPermission = { launcher.launch(arrayOf(videoPermission)) },
                onRefresh = { reloadKey++ },
                onOpenFolder = { nav.navigate("folder/${Uri.encode(it.id)}") },
                onSettings = { nav.navigate("settings") },
            )
        }
        composable("folder/{id}") { entry ->
            val id = entry.arguments?.getString("id")
            val folder = folders?.firstOrNull { it.id == id }
            if (folder != null) FolderScreen(folder, onBack = { nav.popBackStack() })
        }
        composable("settings") { SettingsScreen(onBack = { nav.popBackStack() }) }
    }
}

fun openVideo(context: android.content.Context, list: List<Video>, index: Int) {
    Playlist.items = list
    val v = list[index]
    context.startActivity(
        Intent(context, PlayerActivity::class.java)
            .setData(v.uri)
            .putExtra(PlayerActivity.EXTRA_INDEX, index)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryScreen(
    granted: Boolean,
    folders: List<VideoFolder>?,
    onAskPermission: () -> Unit,
    onRefresh: () -> Unit,
    onOpenFolder: (VideoFolder) -> Unit,
    onSettings: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = ReelcastApp.instance.prefs
    val session by ReelcastApp.instance.cast.session.collectAsState()
    val hidden by prefs.hiddenFolders.collectAsState()
    val visible = folders?.filterNot { it.id in hidden }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun hide(f: VideoFolder) {
        prefs.hideFolder(f.id, f.name)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val r = snackbar.showSnackbar("${f.name} is hidden", actionLabel = "Undo", duration = SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) prefs.unhideFolder(f.id)
        }
    }

    Scaffold(
        containerColor = RC.Bg,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it }, singleLine = true,
                            placeholder = { Text("Search videos") }, modifier = Modifier.fillMaxWidth(),
                        )
                    } else Text("Reelcast", fontWeight = FontWeight.Bold)
                },
                actions = {
                    IconButton(onClick = { searching = !searching; if (!searching) query = "" }) { Icon(Icons.Filled.Search, "Search") }
                    IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, "Refresh") }
                    IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = RC.Bg),
            )
        },
    ) { pad ->
        when {
            !granted -> Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                    Text("Reelcast needs permission to see the videos on your phone.", color = RC.TextDim)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onAskPermission) { Text("Allow access") }
                }
            }
            visible == null -> Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            query.isNotBlank() -> {
                val all = visible.flatMap { it.videos }
                val hits = all.filter { it.displayName.contains(query, ignoreCase = true) }
                LazyColumn(contentPadding = pad) {
                    items(hits, key = { it.uri.toString() }) { v -> VideoRow(v) { openVideo(context, hits, hits.indexOf(v)) } }
                }
            }
            else -> LazyColumn(contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = 24.dp)) {
                session?.let { s ->
                    if (s.phase != CastPhase.Error) item {
                        NowCastingCard(s.media.title, s.renderer.friendlyName) {
                            val idx = Playlist.items.indexOfFirst { it.uri == s.media.uri }
                            context.startActivity(Intent(context, PlayerActivity::class.java).setData(s.media.uri)
                                .putExtra(PlayerActivity.EXTRA_INDEX, idx)
                                .putExtra(PlayerActivity.EXTRA_FROM_CAST, true))
                        }
                    }
                }
                val lastUri = prefs.lastPlayedUri
                val last = visible.flatMap { it.videos }.firstOrNull { it.uri.toString() == lastUri }
                if (last != null && session == null) item {
                    ContinueCard(last) {
                        val f = visible.first { it.id == last.folderId }
                        openVideo(context, f.videos, f.videos.indexOf(last))
                    }
                }
                if (folders.isNullOrEmpty()) item {
                    Text("No videos found on this phone.", color = RC.TextDim, modifier = Modifier.padding(24.dp))
                }
                items(visible, key = { it.id }) { f -> FolderRow(f, onHide = { hide(f) }) { onOpenFolder(f) } }
                val hiddenHere = folders.orEmpty().count { it.id in hidden }
                if (hiddenHere > 0) item {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClick = onSettings).padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.VisibilityOff, null, tint = RC.TextDim, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "$hiddenHere hidden folder${if (hiddenHere == 1) "" else "s"}. Show them again in Settings.",
                            color = RC.TextDim, fontSize = 13.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NowCastingCard(title: String, tv: String, onClick: () -> Unit) {
    Row(
        Modifier.padding(16.dp, 8.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(RC.Accent).clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Cast, null, tint = RC.OnAccent)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("Playing on $tv", color = RC.OnAccent, fontWeight = FontWeight.SemiBold)
            Text(title, color = RC.OnAccent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ContinueCard(v: Video, onClick: () -> Unit) {
    val pos = ReelcastApp.instance.prefs.resumePosition(v.uri.toString())
    Column(
        Modifier.padding(16.dp, 8.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(RC.SurfaceHigh).clickable(onClick = onClick).padding(12.dp)
    ) {
        Text("Continue watching", color = RC.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Thumb(v, Modifier.width(120.dp).height(68.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(v.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                Text("${formatDuration(pos)} of ${formatDuration(v.durationMs)}", color = RC.TextDim, fontSize = 13.sp)
            }
            Icon(Icons.Filled.PlayArrow, null, tint = RC.Accent, modifier = Modifier.size(32.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderRow(f: VideoFolder, onHide: () -> Unit, onClick: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = { menu = true })
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(RC.SurfaceHigh),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Folder, null, tint = RC.Accent, modifier = Modifier.size(28.dp)) }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(f.name, fontWeight = FontWeight.Medium, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${f.videos.size} video${if (f.videos.size == 1) "" else "s"}", color = RC.TextDim, fontSize = 13.sp)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Folder options", tint = RC.TextDim) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("Hide folder") },
                    leadingIcon = { Icon(Icons.Filled.VisibilityOff, null) },
                    onClick = { menu = false; onHide() },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderScreen(folder: VideoFolder, onBack: () -> Unit) {
    val context = LocalContext.current
    Scaffold(
        containerColor = RC.Bg,
        topBar = {
            TopAppBar(
                title = { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = RC.Bg),
            )
        },
    ) { pad ->
        LazyColumn(contentPadding = pad) {
            items(folder.videos, key = { it.uri.toString() }) { v ->
                VideoRow(v) { openVideo(context, folder.videos, folder.videos.indexOf(v)) }
            }
        }
    }
}

@Composable
private fun VideoRow(v: Video, onClick: () -> Unit) {
    val pos = remember(v.uri) { ReelcastApp.instance.prefs.resumePosition(v.uri.toString()) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Thumb(v, Modifier.width(128.dp).height(72.dp))
            Text(
                formatDuration(v.durationMs), fontSize = 11.sp, color = RC.Text,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                    .background(RC.Scrim, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 1.dp),
            )
            if (pos > 0 && v.durationMs > 0) {
                LinearProgressIndicator(
                    progress = { (pos.toFloat() / v.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomStart).width(128.dp).height(3.dp),
                    color = RC.Accent, trackColor = RC.Scrim,
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(v.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            Spacer(Modifier.height(2.dp))
            Text(formatSize(v.sizeBytes), color = RC.TextDim, fontSize = 12.sp)
        }
    }
}

@Composable
private fun Thumb(v: Video, modifier: Modifier) {
    AsyncImage(
        model = v.uri, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(RC.SurfaceHigh),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val p = ReelcastApp.instance.prefs
    var subdlKey by remember { mutableStateOf(p.subdlApiKey) }
    var apiKey by remember { mutableStateOf(p.openSubtitlesApiKey) }
    var user by remember { mutableStateOf(p.openSubtitlesUser) }
    var pass by remember { mutableStateOf(p.openSubtitlesPassword) }
    var langs by remember { mutableStateOf(p.subtitleLanguages) }
    var charset by remember { mutableStateOf(p.subtitleFallbackCharset) }
    var scale by remember { mutableFloatStateOf(p.subtitleTextScale) }
    var step by remember { mutableIntStateOf(p.seekStepSeconds) }
    var resume by remember { mutableStateOf(p.resumePlayback) }
    val hidden by p.hiddenFolders.collectAsState()

    fun save() {
        if (p.openSubtitlesUser != user || p.openSubtitlesPassword != pass) p.openSubtitlesToken = ""
        p.subdlApiKey = subdlKey
        p.openSubtitlesApiKey = apiKey; p.openSubtitlesUser = user; p.openSubtitlesPassword = pass
        p.subtitleLanguages = langs; p.subtitleFallbackCharset = charset
        p.subtitleTextScale = scale; p.seekStepSeconds = step; p.resumePlayback = resume
    }

    Scaffold(
        containerColor = RC.Bg,
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = { save(); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = RC.Bg),
            )
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionTitle("Playback")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Resume where I left off", modifier = Modifier.weight(1f))
                Switch(checked = resume, onCheckedChange = { resume = it; save() })
            }
            Text("Double-tap skip: $step seconds", color = RC.TextDim)
            Slider(value = step.toFloat(), onValueChange = { step = it.toInt() }, valueRange = 5f..30f, steps = 4, onValueChangeFinished = { save() })

            HorizontalDivider(color = RC.SurfaceHigh)
            SectionTitle("Hidden folders")
            if (hidden.isEmpty()) {
                Text("None. To hide a folder, tap ⋮ next to it in the library, or press and hold it.", color = RC.TextDim, fontSize = 13.sp)
            } else {
                hidden.entries.sortedBy { it.value.lowercase() }.forEach { (id, name) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, null, tint = RC.TextDim, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = { p.unhideFolder(id) }) { Text("Show") }
                    }
                }
            }

            HorizontalDivider(color = RC.SurfaceHigh)
            SectionTitle("Subtitles")
            Text("Text size: ${"%.1f".format(scale)}×", color = RC.TextDim)
            Slider(value = scale, onValueChange = { scale = it }, valueRange = 0.6f..2.0f, onValueChangeFinished = { save() })
            OutlinedTextField(langs, { langs = it }, label = { Text("Languages to search (e.g. en,ar)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(charset, { charset = it }, label = { Text("Encoding for non-UTF-8 files") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("windows-1256 suits most Arabic subtitles; windows-1252 suits Western ones.") })

            HorizontalDivider(color = RC.SurfaceHigh)
            SectionTitle("Subtitle search")
            Text("Subtitle search works without any key (it reads opensubtitles.org). The keys below are optional extra sources: SubDL is strong on Arabic (free key at subdl.com, API page).", color = RC.TextDim, fontSize = 13.sp)
            OutlinedTextField(subdlKey, { subdlKey = it }, label = { Text("SubDL key (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Optional: an OpenSubtitles API key adds a second source and exact matches for your file.", color = RC.TextDim, fontSize = 13.sp)
            OutlinedTextField(apiKey, { apiKey = it }, label = { Text("OpenSubtitles API key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(user, { user = it }, label = { Text("OpenSubtitles username (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(pass, { pass = it }, label = { Text("OpenSubtitles password (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Button(onClick = { save(); onBack() }, modifier = Modifier.fillMaxWidth()) { Text("Save") }
            Spacer(Modifier.height(12.dp))
            Text("Reelcast ${BuildConfig.VERSION_NAME}", color = RC.TextDim, fontSize = 12.sp)
        }
    }
}

@Composable
private fun SectionTitle(t: String) = Text(t, color = RC.Accent, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
