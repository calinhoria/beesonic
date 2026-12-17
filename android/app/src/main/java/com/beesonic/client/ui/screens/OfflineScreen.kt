package com.beesonic.client.ui.screens

import kotlinx.coroutines.flow.sample
import androidx.compose.runtime.remember
import kotlinx.coroutines.FlowPreview
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beesonic.client.data.Track
import com.beesonic.client.ui.C
import com.beesonic.client.ui.LocalUi
import com.beesonic.client.ui.components.TrackRow
import com.beesonic.client.ui.components.app
import com.beesonic.client.ui.playTracks

/** Everything saved on this phone: pinned playlists and all songs. Works with no server. */
@OptIn(FlowPreview::class)
@Composable
fun OfflineScreen(openSettings: () -> Unit) {
    val a = app(); val ui = LocalUi.current
    val entries by remember { a.offline.entries.sample(1500) }.collectAsStateWithLifecycle(a.offline.entries.value)
    val pls by a.offline.playlists.collectAsStateWithLifecycle()
    val st by a.connect.state.collectAsStateWithLifecycle()
    val off by a.connect.offline.collectAsStateWithLifecycle()
    val all = remember(entries) { entries.values.map { it.track }.sortedBy { it.title.lowercase() } }
    var tab by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Offline", style = MaterialTheme.typography.headlineMedium, color = C.text)
                Text("${all.size} songs on this phone", color = C.muted, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(openSettings) { Text("Settings") }
            if (off) Button({ a.connect.setOffline(false) }) { Text("Go online") }
            else Button({ a.connect.setOffline(true) }) { Text("Offline mode") }
        }
        TabRow(tab, containerColor = C.bg) {
            Tab(tab == 0, { tab = 0 }, text = { Text("Playlists") }); Tab(tab == 1, { tab = 1 }, text = { Text("Songs") })
        }
        if (all.isEmpty()) Text("Nothing saved yet. Turn on “Available offline” in a playlist, or play songs while online.", color = C.muted, modifier = Modifier.padding(20.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (tab == 0) items(pls.entries.toList()) { (id, p) ->
                val have = p.ids.mapNotNull { entries[it]?.track }
                Row(Modifier.fillMaxWidth().clickable { a.playTracks(have, 0, src = p.name, playlist = true) }.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = C.text, style = MaterialTheme.typography.titleMedium)
                        Text("${have.size} / ${p.ids.size} songs saved", color = C.muted, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton({ a.offline.unpinPlaylist(id) }) { Text("Remove", color = C.muted) }
                }
            } else items(all.size) { i ->
                val t: Track = all[i]
                TrackRow(t, st?.track?.id == t.id, st?.playing == true, { a.playTracks(listOf(t), 0, src = "Offline") }, { ui.menuTrack = t })
            }
        }
    }
}
