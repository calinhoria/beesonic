package com.beesonic.client.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.input.key.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beesonic.client.remoteVolume
import com.beesonic.client.data.PlaylistItem
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.beesonic.client.data.ApiException
import com.beesonic.client.data.SpeakerState
import com.beesonic.client.data.speakerControl
import com.beesonic.client.ui.C
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun SpeakerControls(id: String, name: String) {
    var open by remember(id) { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(Icons.Filled.Settings, "Speaker controls for $name", tint = C.accentLight)
    }
    if (open) Dialog(onDismissRequest = { open = false }) {
        val application = app()
        val api = application.api
        val keys = remember { FocusRequester() }
        LaunchedEffect(keys) { keys.requestFocus() }
        val playback by application.connect.state.collectAsStateWithLifecycle()
        var editing by remember { mutableIntStateOf(0) }
        var previous by remember { mutableStateOf("") }
        var playlists by remember { mutableStateOf<List<PlaylistItem>?>(null) }
        var choice by remember { mutableStateOf<PresetChoice?>(null) }
        var slider by remember { mutableStateOf<Float?>(null) }
        LaunchedEffect(editing) {
            if (editing > 0) playlists = runCatching { api.playlists().filter { it.songCount > 0 } }.getOrDefault(emptyList())
        }
        val scope = rememberCoroutineScope()
        var state by remember(id) { mutableStateOf<SpeakerState?>(null) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        // Ignore an older background status read if a button was pressed in the meantime.
        var revision by remember { mutableIntStateOf(0) }
        suspend fun request(action: String, value: Int = 0, save: PresetChoice? = null) {
            val poll = action == "status"
            if (busy) return
            val generation = ++revision
            if (!poll) { busy = true; error = null }
            try {
                val next = api.speakerControl(id, action, value, save?.source.orEmpty(), save?.id ?: 0, previous)
                if (generation == revision) {
                    state = next.copy(names = next.names ?: state?.names)
                    if (action == "preset") application.connect.preferRemote = true
                    if (save != null) {
                        editing = 0
                        android.widget.Toast.makeText(application, "Saved to button $value", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == revision) error = (e as? ApiException)?.message ?: "Speaker unavailable"
            } finally {
                if (!poll) busy = false
            }
        }
        fun send(action: String, value: Int = 0) { scope.launch { request(action, value) } }
        LaunchedEffect(id) {
            request("read")
            while (true) {
                delay(4000)
                if (error == null) request("status")
            }
        }
        Surface(shape = RoundedCornerShape(24.dp), color = C.surface, modifier = Modifier.onPreviewKeyEvent {
            val up = it.key == Key.VolumeUp
            if ((!up && it.key != Key.VolumeDown) || playback?.active != id) false
            else it.type != KeyEventType.KeyDown || application.remoteVolume(null, if (up) 5 else -5)
        }.focusRequester(keys).focusable()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
                Text(name, style = MaterialTheme.typography.titleLarge, color = C.text)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
                    TextButton({ send("read") }, enabled = !busy) { Text("Retry") }
                }
                if (editing > 0) {
                    Text("Save to button $editing", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 12.dp))
                    val selected = choice
                    if (selected == null) {
                        val track = playback?.track
                        if (track != null && playback?.speakerPreset.isNullOrEmpty()) {
                            Text("Current song or station", color = C.muted)
                            TextButton({ choice = PresetChoice("track", track.id, track.title) }) { Text(track.title) }
                        }
                        Text("Playlists", color = C.muted)
                        if (playlists == null) LinearProgressIndicator()
                        if (playlists?.isEmpty() == true) Text("No available playlists")
                        playlists?.forEach { p ->
                            TextButton({ choice = PresetChoice("playlist", p.id, p.name) }) { Text(p.name) }
                        }
                    } else {
                        Text(if (previous.isBlank()) "Save “${selected.name}” on this speaker?"
                            else "Replace “$previous” with “${selected.name}” on button $editing?")
                        Text("BeeSonic Server must be online to play this preset.", color = C.muted, style = MaterialTheme.typography.bodySmall)
                        Button({ scope.launch { request("save", editing, selected) } }, enabled = !busy) {
                            Text(if (previous.isBlank()) "Save preset" else "Replace preset")
                        }
                    }
                    TextButton({ choice = null; editing = 0 }, enabled = !busy) { Text("Cancel") }
                } else state?.let { s ->
                    val level = if (playback?.active == id) playback?.volume ?: s.volume else s.volume
                    Text("Volume  ${slider?.toInt() ?: level}%", Modifier.padding(top = 12.dp))
                    Slider(value = slider ?: level.toFloat(), onValueChange = { slider = it }, valueRange = 0f..100f,
                        onValueChangeFinished = {
                            slider?.let { v ->
                                if (playback?.active == id) application.remoteVolume(v.toInt()) else send("volume", v.toInt())
                            }
                            slider = null
                        }, enabled = !busy)

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Mute", Modifier.weight(1f))
                        Switch(s.mute, { send("mute", if (it) 1 else 0) }, enabled = !busy)
                    }
                    HorizontalDivider()
                    Text("Equalizer mode", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleMedium)
                    if (s.eq in 0..6) {
                        listOf(0..3, 4..6).forEach { modes ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                modes.forEach { mode ->
                                    FilterChip(s.eq == mode, { send("eq", mode) },
                                        label = { Text(mode.toString()) }, enabled = !busy, modifier = Modifier.weight(1f))
                                }
                                if (modes.first == 4) Spacer(Modifier.weight(1f))
                            }
                        }
                    } else Text("Unavailable", color = C.muted)
                    Text("Speaker presets", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleMedium)
                    Text("Use the pencil to save a song, station or playlist.", color = C.muted,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
                    if (s.names.isNullOrEmpty()) Text("No preset information", color = C.muted)
                    s.names?.forEachIndexed { index, station ->
                        val number = index + 1
                        val active = s.preset == number
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ if (active) send("stop") else send("preset", number) },
                                enabled = !busy && station.isNotBlank(), modifier = Modifier.weight(1f)) {
                                Text("$number", Modifier.width(28.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(station.ifBlank { "Empty" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (active && s.loading) Text("Loading…", style = MaterialTheme.typography.bodySmall, color = C.muted)
                                }
                                if (station.isNotBlank()) Text(if (active) "Stop" else "Play")
                            }
                            IconButton({ previous = station; choice = null; editing = number }, enabled = !busy) {
                                Icon(Icons.Filled.Edit, "Set preset $number", tint = C.accentLight)
                            }
                        }
                    }
                }
                TextButton({ open = false }, Modifier.align(Alignment.End)) { Text("Done") }
            }
        }
    }
}

private data class PresetChoice(val source: String, val id: Long, val name: String)
