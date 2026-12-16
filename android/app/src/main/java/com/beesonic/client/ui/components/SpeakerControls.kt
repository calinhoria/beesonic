package com.beesonic.client.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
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
        Icon(Icons.Filled.Tune, "Speaker controls for $name", tint = C.accentLight)
    }
    if (open) Dialog(onDismissRequest = { open = false }) {
        val api = app().api
        val scope = rememberCoroutineScope()
        var state by remember(id) { mutableStateOf<SpeakerState?>(null) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        // Ignore an older background status read if a button was pressed in the meantime.
        var revision by remember { mutableIntStateOf(0) }
        suspend fun request(action: String, value: Int = 0) {
            val poll = action == "status"
            if (busy) return
            val generation = ++revision
            if (!poll) { busy = true; error = null }
            try {
                val next = api.speakerControl(id, action, value)
                if (generation == revision) state = next.copy(names = next.names ?: state?.names)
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
        Surface(shape = RoundedCornerShape(24.dp), color = C.surface) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) {
                Text(name, style = MaterialTheme.typography.titleLarge, color = C.text)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
                    TextButton({ send("read") }, enabled = !busy) { Text("Retry") }
                }
                state?.let { s ->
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
                    Text("Starting a station replaces playback on this speaker.", color = C.muted,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
                    if (s.names.isNullOrEmpty()) Text("No preset information", color = C.muted)
                    s.names?.forEachIndexed { index, station ->
                        val number = index + 1
                        val active = s.preset == number
                        TextButton({ if (active) send("stop") else send("preset", number) },
                            enabled = !busy && station.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                            Text("$number", Modifier.width(28.dp))
                            Column(Modifier.weight(1f)) {
                                Text(station.ifBlank { "Empty" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (active && s.loading) Text("Loading…", style = MaterialTheme.typography.bodySmall, color = C.muted)
                            }
                            if (station.isNotBlank()) Text(if (active) "Stop" else "Play")
                        }
                    }
                }
                TextButton({ open = false }, Modifier.align(Alignment.End)) { Text("Done") }
            }
        }
    }
}
