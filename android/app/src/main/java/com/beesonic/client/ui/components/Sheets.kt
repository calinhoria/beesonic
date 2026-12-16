package com.beesonic.client.ui.components

import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beesonic.client.data.Track
import com.beesonic.client.ui.C
import com.beesonic.client.ui.LocalUi
import kotlinx.coroutines.launch

@Composable
private fun SheetRow(icon: ImageVector, label: String, tint: androidx.compose.ui.graphics.Color = C.text, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = C.muted, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, color = tint, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Long-press / ⋮ menu for a track. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackMenu() {
    val ui = LocalUi.current; val a = app(); val scope = rememberCoroutineScope()
    androidx.compose.runtime.LaunchedEffect(ui.menuTrack) { if (ui.menuTrack == null) ui.menuQueue = null }
    val t = ui.menuTrack ?: return
    var liked by remember(t.id) { mutableStateOf(t.starred) }
    val inQueue = ui.menuQueue?.takeIf { it.first == t.id }?.second
    val ctx = androidx.compose.ui.platform.LocalContext.current
    ModalBottomSheet(onDismissRequest = { ui.menuTrack = null }, containerColor = C.surface, sheetState = rememberModalBottomSheetState(true)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover("tr_${t.id}", 128, Modifier.size(52.dp))
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(t.title, color = C.text, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(t.artist, color = C.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                }
            }
            Spacer(Modifier.height(8.dp))
            if (t.artist == "Internet Radio") {
                // null = still asking the server; first = station, second = already saved
                val info by androidx.compose.runtime.produceState<Pair<com.beesonic.client.data.RadioStation, Boolean>?>(null, t.id) { value = a.api.radioInfo(t.id) }
                info?.let { (st, saved) ->
                    if (saved) SheetRow(Icons.Filled.Edit, "Edit radio") { ui.radioEdit = st.id; ui.menuTrack = null }
                    else SheetRow(Icons.Filled.Radio, "Add radio") {
                        scope.launch { runCatching { a.api.radioAdd(t.id) }.onSuccess { ui.message = "Radio saved" }.onFailure { ui.message = it.message ?: "Could not save the radio" } }
                        ui.menuTrack = null
                    }
                }
            }
            SheetRow(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (liked) "Remove from Liked" else "Like", if (liked) C.accentLight else C.text) {
                liked = !liked; scope.launch { runCatching { a.api.star(t.id, liked) } }; ui.menuTrack = null
            }
            if (inQueue != null) SheetRow(Icons.Filled.Delete, "Remove from queue") { a.connect.removeAt(inQueue); ui.message = "Removed from queue"; ui.menuTrack = null }
            SheetRow(Icons.Filled.SkipNext, "Play next") { a.connect.addToQueue(listOf(t.id), true); ui.message = "Playing next"; ui.menuTrack = null }
            SheetRow(Icons.Filled.QueueMusic, "Add to queue") { a.connect.addToQueue(listOf(t.id), false); ui.message = "Added to queue"; ui.menuTrack = null }
            SheetRow(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to playlist") { ui.pickerTrack = t; ui.menuTrack = null }
            SheetRow(Icons.Filled.Download, "Download") { runCatching { com.beesonic.client.data.Offline.download(ctx, a.api.downloadUrl(t.id), t) }.onSuccess { ui.message = "Downloading…" }.onFailure { ui.message = it.message ?: "Download failed" }; ui.menuTrack = null }
            val saved = a.offline.entries.collectAsState().value.containsKey(t.id)
            if (saved) SheetRow(Icons.Filled.SaveAlt, "Remove from offline") { a.offline.remove(t.id); ui.message = "Removed from offline"; ui.menuTrack = null }
            else SheetRow(Icons.Filled.SaveAlt, "Save for offline") { if (!a.offline.hasFolder()) ui.message = "Choose an offline folder in Settings first" else { a.offline.cache(listOf(t), "manual"); ui.message = "Saving for offline…" }; ui.menuTrack = null }
            if (t.albumId > 0) SheetRow(Icons.Filled.Album, "Go to album") { ui.navigate?.invoke("album/${t.albumId}"); ui.menuTrack = null; ui.nowPlaying = false }
            if (t.artistId > 0) SheetRow(Icons.Filled.Person, "Go to artist") { ui.navigate?.invoke("artist/${t.artistId}"); ui.menuTrack = null; ui.nowPlaying = false }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistPicker() {
    val ui = LocalUi.current; val a = app(); val scope = rememberCoroutineScope()
    val t = ui.pickerTrack ?: return
    val (lists, _) = rememberLoad(t.id) { a.api.playlists().filter { it.owner == a.prefs.user } }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = { ui.pickerTrack = null }, containerColor = C.surface) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text("Add to playlist", style = MaterialTheme.typography.titleLarge, color = C.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            SheetRow(Icons.Filled.Add, "New playlist") { creating = true }
            LazyColumn(Modifier.height(320.dp)) {
                items(lists ?: emptyList()) { p ->
                    Row(Modifier.fillMaxWidth().clickable {
                        scope.launch { runCatching { a.api.addToPlaylist(p.id, t.id) }.onSuccess { ui.message = "Added to ${p.name}" }.onFailure { ui.message = "Could not add" } }
                        ui.pickerTrack = null
                    }.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover("pl_${p.id}", 96, Modifier.size(48.dp))
                        Spacer(Modifier.width(14.dp))
                        Column { Text(p.name, color = C.text, maxLines = 1); Text("${p.songCount} songs", color = C.muted, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        }
    }
    if (creating) AlertDialog(
        onDismissRequest = { creating = false }, containerColor = C.surface2,
        title = { Text("New playlist") },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text("Playlist name") }) },
        confirmButton = { TextButton(onClick = {
            val n = name.trim(); if (n.isNotEmpty()) scope.launch { runCatching { a.api.createPlaylist(n, t.id) }.onSuccess { ui.message = "Created $n" } }
            creating = false; ui.pickerTrack = null
        }) { Text("Create") } },
        dismissButton = { TextButton(onClick = { creating = false }) { Text("Cancel") } },
    )
}

/** Spotify-Connect device picker: this phone, other signed-in devices, shared volume. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesSheet() {
    val ui = LocalUi.current; val a = app()
    if (!ui.devices) return
    val st by a.connect.state.collectAsStateWithLifecycle()
    val devices by a.connect.devices.collectAsStateWithLifecycle()
    val connected by a.connect.connected.collectAsStateWithLifecycle()
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    val localOnly = offline || !connected
    ModalBottomSheet(onDismissRequest = { ui.devices = false }, containerColor = C.surface) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(if (localOnly) "This device" else "Connect to a device", style = MaterialTheme.typography.titleLarge, color = C.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            val others = if (localOnly) emptyList() else devices.filter { it.id != a.prefs.deviceId }
            val rows = listOf(a.prefs.deviceId to (a.prefs.deviceName to "phone")) + others.map { it.id to (it.name to it.type) }
            rows.forEach { (id, nt) ->
                val active = offline || st?.active == id
                val playingHere = st?.active == id && st?.playing == true
                Row(Modifier.fillMaxWidth().clickable(enabled = !localOnly) {
                    a.connect.transfer(id, st?.playing == true)
                    ui.devices = false
                }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(when (nt.second) { "phone" -> Icons.Filled.PhoneAndroid; "speaker" -> Icons.Filled.Speaker; else -> Icons.Filled.Computer }, null, tint = if (active) C.accentLight else C.muted, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(nt.first, color = if (active) C.accentLight else C.text, style = MaterialTheme.typography.titleMedium)
                        Text(if (playingHere) "Playing" else if (active) "Active" else if (others.any { it.id == id && it.shared }) "Shared TV" else "Available", color = if (active) C.accentLight else C.muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (playingHere) EqBars()
                    if (id.startsWith("speaker-linkplay-")) SpeakerControls(id, nt.first)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.VolumeUp, null, tint = C.muted)
                Slider(
                    value = (st?.volume ?: 80) / 100f, onValueChange = { a.connect.setVolume((it * 100).toInt()) },
                    colors = SliderDefaults.colors(thumbColor = C.text, activeTrackColor = C.text, inactiveTrackColor = C.surface2), modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
            }
        }
    }
}

/** Edit a saved radio station: name, stream url, logo (url or uploaded image), website; or delete it. */
@Composable
fun RadioEditor() {
    val ui = LocalUi.current; val a = app(); val scope = rememberCoroutineScope()
    val id = ui.radioEdit ?: return
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var loaded by remember(id) { mutableStateOf(false) }
    var name by remember(id) { mutableStateOf("") }
    var url by remember(id) { mutableStateOf("") }
    var cover by remember(id) { mutableStateOf("") }   // a web address typed by the user (downloaded by the server on save)
    var stored by remember(id) { mutableStateOf("") }  // the logo kept on the server ("/radio-logo/<id>")
    var home by remember(id) { mutableStateOf("") }
    var err by remember(id) { mutableStateOf<String?>(null) }
    var busy by remember(id) { mutableStateOf(false) }
    var confirmDelete by remember(id) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(id) {
        runCatching { a.api.radioGet(id) }.onSuccess { name = it.name; url = it.url; home = it.homepage; loaded = true
            if (it.cover.startsWith("/")) stored = it.cover else cover = it.cover }
            .onFailure { ui.message = it.message ?: "Could not load the radio"; ui.radioEdit = null }
    }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            busy = true; err = null
            runCatching {
                val cr = ctx.contentResolver
                val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { cr.openInputStream(uri)!!.use { it.readBytes() } }
                if (bytes.size > 8 shl 20) error("The image is larger than 8 MB")
                a.api.radioLogo(id, bytes, cr.getType(uri) ?: "image/*")
            }.onSuccess { stored = it; cover = "" }.onFailure { err = it.message ?: "Upload failed" }
            busy = false
        }
    }
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false }, containerColor = C.surface2,
            title = { Text("Delete radio") }, text = { Text("Remove ${name.ifBlank { "this station" }} from your saved radios?") },
            confirmButton = { TextButton(onClick = {
                confirmDelete = false
                scope.launch { runCatching { a.api.radioDelete(id) }.onSuccess { ui.message = "Radio deleted"; ui.radioEdit = null }.onFailure { err = it.message ?: "Delete failed" } }
            }) { Text("Delete", color = C.accentLight) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } })
        return
    }
    AlertDialog(
        onDismissRequest = { if (!busy) ui.radioEdit = null }, containerColor = C.surface2,
        title = { Text("Edit radio") },
        text = {
            if (!loaded) Text("Loading…", color = C.muted)
            else Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(72.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).background(C.surface), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Radio, null, tint = C.muted)
                        val shown = cover.trim().ifEmpty { stored }
                        if (shown.isNotBlank()) coil.compose.AsyncImage(model = a.api.absUrl(shown), contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit, modifier = Modifier.size(72.dp).padding(6.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    TextButton(onClick = { pick.launch("image/*") }, enabled = !busy) { Text(if (busy) "Uploading…" else "Upload image") }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("Stream URL") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(cover, { cover = it }, singleLine = true, label = { Text("Logo URL") }, placeholder = { Text(if (stored.isNotEmpty()) "Saved logo (type a URL to replace)" else "https://…") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(home, { home = it }, singleLine = true, label = { Text("Website (optional)") }, modifier = Modifier.fillMaxWidth())
                err?.let { Text(it, color = C.accentLight, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
                TextButton(onClick = { confirmDelete = true }, enabled = !busy, modifier = Modifier.padding(top = 4.dp)) {
                    Icon(Icons.Filled.Delete, null, tint = C.accentLight, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Delete radio", color = C.accentLight)
                }
            }
        },
        confirmButton = { TextButton(enabled = loaded && !busy, onClick = {
            val u = url.trim()
            when {
                name.isBlank() -> err = "Enter a name"
                !u.startsWith("http://") && !u.startsWith("https://") -> err = "The stream URL must start with http:// or https://"
                else -> scope.launch {
                    busy = true; err = null
                    runCatching { a.api.radioSave(com.beesonic.client.data.RadioStation(id, name.trim(), u, cover.trim().ifEmpty { stored }, home.trim())) }
                        .onSuccess { ui.message = "Radio saved"; ui.radioEdit = null }.onFailure { err = it.message ?: "Save failed" }
                    busy = false
                }
            }
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { ui.radioEdit = null }, enabled = !busy) { Text("Cancel") } },
    )
}
