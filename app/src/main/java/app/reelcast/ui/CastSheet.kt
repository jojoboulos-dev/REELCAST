package app.reelcast.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.reelcast.ReelcastApp
import app.reelcast.cast.Renderer
import kotlinx.coroutines.launch

/** Lets the user pick a TV. Searches on open; offers a deep search and adding a TV by IP. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastSheet(onDismiss: () -> Unit, onPick: (Renderer) -> Unit) {
    val cast = ReelcastApp.instance.cast
    val devices by cast.devices.collectAsState()
    val scanning by cast.scanning.collectAsState()
    val note by cast.scanNote.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    LaunchedEffect(Unit) { cast.scan(deep = false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = RC.Surface) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Play on TV", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (scanning) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            Spacer(Modifier.height(12.dp))
            if (devices.isEmpty() && !scanning && note == null) {
                Text("No TVs yet.", color = RC.TextDim)
            }
            for (d in devices) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { onPick(d) }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Tv, null, tint = RC.Accent)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.friendlyName, fontWeight = FontWeight.Medium)
                        Text(listOf(d.modelName, d.host).filter { it.isNotBlank() }.joinToString(" · "), color = RC.TextDim, fontSize = 13.sp)
                    }
                    if (cast.isSaved(d)) {
                        IconButton(onClick = { cast.forget(d) }) { Icon(Icons.Filled.Delete, "Forget", tint = RC.TextDim) }
                    }
                }
            }
            note?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = RC.TextDim, fontSize = 14.sp)
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { cast.scan(deep = true) }, enabled = !scanning) { Text("Search whole network") }
                OutlinedButton(onClick = { showAdd = true }) { Text("Add by IP") }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Tip: if your phone and TV are on different access points, \"Search whole network\" or \"Add by IP\" finds the TV. Once found, it's remembered.",
                color = RC.TextDim, fontSize = 12.sp,
            )
        }
    }

    if (showAdd) AddByIpDialog(onDismiss = { showAdd = false }, onAdded = { showAdd = false; onPick(it) })
}

@Composable
private fun AddByIpDialog(onDismiss: () -> Unit, onAdded: (Renderer) -> Unit) {
    var ip by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add TV by IP address") },
        text = {
            Column {
                Text("On the TV, the address is usually under Settings › General › Network › Network Status › IP Settings.", color = RC.TextDim, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = ip, onValueChange = { ip = it; error = null }, singleLine = true,
                    label = { Text("e.g. 192.168.1.20") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = RC.Accent, fontSize = 13.sp) }
            }
        },
        confirmButton = {
            TextButton(enabled = ip.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch {
                    val r = ReelcastApp.instance.cast.addByIp(ip)
                    busy = false
                    if (r != null) onAdded(r) else error = "No TV answered at that address. Check the TV is on."
                }
            }) { Text(if (busy) "Checking…" else "Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
