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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beesonic.client.data.Track
import com.beesonic.client.ui.C
import com.beesonic.client.ui.LocalUi
import com.beesonic.client.ui.components.AlbumCard
import com.beesonic.client.ui.components.Cover
import com.beesonic.client.ui.components.SectionTitle
import com.beesonic.client.ui.components.TrackRow
import com.beesonic.client.ui.components.app
import com.beesonic.client.ui.components.rememberLoad
import com.beesonic.client.ui.fmtLong
import com.beesonic.client.ui.playTracks

@Composable
private fun TracksPage(coverId: String, kind: String, title: String, subtitle: String, tracks: List<Track>, round: Boolean = false, back: () -> Unit, headerExtra: @Composable () -> Unit = {}) {
    val a = app(); val ui = LocalUi.current
    val st by a.connect.state.collectAsStateWithLifecycle()
    val ref = if (kind == "playlist") "playlist:" + coverId.removePrefix("pl_") else ""
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xFF3B2A6B), C.bg)))) {
                Column(Modifier.statusBarsPadding().fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth()) { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = C.text) } }
                    Cover(coverId, 600, Modifier.size(220.dp), if (round) CircleShape else androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    Spacer(Modifier.height(18.dp))
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                        Text(title, style = MaterialTheme.typography.headlineMedium, color = C.text, maxLines = 2)
                        Text(subtitle, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                        headerExtra()
                        Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Box(Modifier.weight(1f))
                            IconButton(onClick = { a.playTracks(tracks, 0, shuffle = true, src = title, ref = ref) }, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Shuffle, "Shuffle play", tint = if (st?.shuffle == true) C.accentLight else C.muted, modifier = Modifier.size(28.dp)) }
                            // plays the list in order from its first song (pause / resume is on the mini player)
                            Box(Modifier.size(60.dp).background(C.accent, CircleShape), contentAlignment = Alignment.Center) {
                                IconButton(onClick = { if (st?.shuffle == true) a.connect.setShuffle(false); a.playTracks(tracks, 0, src = title, ref = ref) }, modifier = Modifier.fillMaxSize()) {
                                    Icon(Icons.Filled.PlayArrow, "Play from the beginning", tint = Color.White, modifier = Modifier.size(34.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        items(tracks.size) { i ->
            val t = tracks[i]
            TrackRow(t, st?.track?.id == t.id, st?.playing == true, { if (ref.startsWith("playlist:")) a.playTracks(tracks, i, src = title, ref = ref) else a.playTracks(listOf(t), 0, src = title) }, { ui.menuTrack = t })
        }
    }
}

@Composable
fun AlbumScreen(id: Long, nav: (String) -> Unit, back: () -> Unit) {
    val a = app()
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    val catalog by a.api.catalog.collectAsStateWithLifecycle()
    val (d, err) = rememberLoad(Triple(id, offline, catalog.takeIf { offline })) {
        if (offline) catalog?.album(id) ?: error("This album hasn’t synced for offline browsing") else a.api.albumDetail(id)
    }
    if (d == null) { Loading(err, back); return }
    TracksPage("al_$id", "album", d.album.name, listOfNotNull(d.album.artist.takeIf { it.isNotEmpty() }, d.album.year.takeIf { it > 0 }?.toString(), "${d.tracks.size} songs · ${fmtLong(d.album.durationSec)}").joinToString(" · "), d.tracks, back = back)
}

@Composable
fun PlaylistScreen(id: Long, back: () -> Unit) {
    val a = app()
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    val catalog by a.api.catalog.collectAsStateWithLifecycle()
    val pins by a.offline.playlists.collectAsStateWithLifecycle()
    val pin = pins[id].takeIf { offline }
    val (d, err) = rememberLoad(listOf(id, offline, catalog.takeIf { offline }, pin)) {
        if (offline) catalog?.playlist(id) ?: a.offline.pinnedPlaylist(id)
            ?: error("This playlist will be available after the library syncs")
        else a.api.playlistDetail(id)
    }
    if (d == null) { Loading(err, back); return }
    val saved = pins.containsKey(id)
    val subtitle = listOf(d.playlist.owner, "${d.tracks.size} songs", fmtLong(d.playlist.durationSec)).filter { it.isNotBlank() }.joinToString(" · ")
    TracksPage("pl_$id", "playlist", d.playlist.name, subtitle, d.tracks, back = back, headerExtra = {
        if (!offline) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
            androidx.compose.material3.Switch(saved, { if (it) a.offline.pinPlaylist(id, d.playlist.name, d.tracks) else a.offline.unpinPlaylist(id) })
            Text(if (saved) "Available offline" else "Make available offline", color = C.muted, modifier = Modifier.padding(start = 10.dp).weight(1f, fill = false))
            Spacer(Modifier.width(12.dp))
            // A favorite playlist is the first thing on Home.
            var fav by remember(id, d.playlist.starred) { mutableStateOf(d.playlist.starred) }
            val scope = rememberCoroutineScope(); val ui = LocalUi.current
            IconButton({
                fav = !fav; val on = fav
                scope.launch { runCatching { a.api.starPlaylist(id, on) }.onSuccess { ui.message = if (on) "Added to favorite playlists" else "Removed from favorite playlists" }.onFailure { fav = !on; ui.message = it.message } }
            }) { Icon(if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (fav) "Remove from favorites" else "Add to favorites", tint = if (fav) C.accentLight else C.muted) }
        }
    })
}

@Composable
fun ArtistScreen(id: Long, nav: (String) -> Unit, back: () -> Unit) {
    val a = app()
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    val catalog by a.api.catalog.collectAsStateWithLifecycle()
    val (d, err) = rememberLoad(Triple(id, offline, catalog.takeIf { offline })) {
        if (offline) catalog?.artist(id) ?: error("This artist hasn’t synced for offline browsing") else a.api.artistDetail(id)
    }
    if (d == null) { Loading(err, back); return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xFF3B2A6B), C.bg)))) {
                Column(Modifier.statusBarsPadding().fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth()) { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = C.text) } }
                    Cover("ar_$id", 600, Modifier.size(200.dp), CircleShape)
                    Text(d.artist.name, style = MaterialTheme.typography.headlineMedium, color = C.text, modifier = Modifier.padding(16.dp))
                }
            }
            SectionTitle("Albums")
        }
        item {
            val rows = d.albums.chunked(2)
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                rows.forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        pair.forEach { al -> AlbumCard(al, { nav("album/${al.id}") }, width = 160.dp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Loading(err: Throwable?, back: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = C.text) }
        Text(if (err != null) "Could not load (${err.message})" else "Loading…", color = C.muted, modifier = Modifier.padding(24.dp))
    }
}
