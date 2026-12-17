package com.beesonic.client.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.beesonic.client.ui.C
import com.beesonic.client.ui.LocalUi
import com.beesonic.client.ui.components.RemoteCover
import com.beesonic.client.ui.components.YtTrackRow
import com.beesonic.client.ui.components.app
import com.beesonic.client.ui.components.rememberLoad
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** A YouTube playlist (search hit or Home card): play streams the first track while the rest download on demand. */
@Composable
fun YtPlaylistScreen(id: String, back: () -> Unit) {
    val a = app(); val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val (pl, err) = rememberLoad(id) { a.api.ytPlaylist(id) }
    var adding by remember { mutableStateOf(false) }
    val liveYt by a.connect.yt.collectAsStateWithLifecycle()
    val liveAdd by a.connect.ytAdd.collectAsStateWithLifecycle()
    val job = liveAdd[id] ?: pl?.adding
    val running = adding || job?.state == "running"
    fun play(index: Int, shuffle: Boolean) = scope.launch {
        runCatching { a.api.ytPlayPlaylist(id, index) }
            .onSuccess { a.connect.playQueue(it.ids, if (shuffle) it.ids.indices.random() else it.index, shuffle, it.name, playlist = true) }
            .onFailure { ui.message = it.message ?: "Could not start playback" }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xFF6B2A3B), C.bg)))) {
                Column(Modifier.statusBarsPadding().fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth()) { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = C.text) } }
                    RemoteCover(pl?.cover ?: "", Modifier.size(200.dp), RoundedCornerShape(10.dp))
                    Spacer(Modifier.height(14.dp))
                    Text(pl?.title ?: if (err != null) "YouTube unavailable" else "Loading…", color = C.text, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
                    Text(if (err != null) (err.message ?: "") else "YouTube playlist · ${pl?.tracks?.size ?: 0} songs", color = C.muted, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button({ play(0, false) }, enabled = pl != null, colors = ButtonDefaults.buttonColors(containerColor = C.accent)) { Icon(Icons.Filled.PlayArrow, null); Text("Play") }
                        OutlinedButton({ play(0, true) }, enabled = pl != null) { Icon(Icons.Filled.Shuffle, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Shuffle") }
                    }
                    if (pl != null) {
                        Spacer(Modifier.height(8.dp))
                        if (job?.state == "running" || (adding && job == null)) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Adding to library… ${job?.done ?: 0} / ${job?.total ?: pl.tracks.size}", color = C.muted, style = MaterialTheme.typography.bodySmall)
                            androidx.compose.material3.LinearProgressIndicator(progress = { if ((job?.total ?: 0) > 0) job!!.done.toFloat() / job.total else 0f }, modifier = Modifier.padding(top = 6.dp).width(180.dp).height(3.dp), color = C.accentLight, trackColor = Color.White.copy(.12f))
                        }
                        else if (job?.state == "error") Text("Failed: ${job.err}", color = Color(0xFFFB7185), style = MaterialTheme.typography.bodySmall)
                        else if (pl.added || job?.state == "done") Text("In your library", color = C.muted, style = MaterialTheme.typography.bodySmall)
                        else OutlinedButton({ scope.launch { runCatching { a.api.ytAddPlaylist(id) }.onSuccess { adding = true }.onFailure { ui.message = it.message ?: "Could not add" } } }) { Text("Add playlist to library") }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
        val tracks = pl?.tracks ?: emptyList()
        items(tracks.size) { i -> YtTrackRow(tracks[i], onClick = { play(i, false) }, prog = liveYt[tracks[i].id], pending = running) }
    }
}
