package com.beesonic.client.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import android.net.Uri
import com.beesonic.client.data.YtPlaylistHit
import com.beesonic.client.data.YtTrack
import com.beesonic.client.ui.components.RemoteCover
import com.beesonic.client.ui.components.YtTrackRow
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beesonic.client.data.PlaylistItem
import com.beesonic.client.data.SearchResult
import com.beesonic.client.ui.C
import com.beesonic.client.ui.LocalUi
import com.beesonic.client.ui.components.AlbumCard
import com.beesonic.client.ui.components.ArtistCard
import com.beesonic.client.ui.components.PlaylistCard
import com.beesonic.client.ui.components.SectionTitle
import com.beesonic.client.ui.components.TrackRow
import com.beesonic.client.ui.components.app
import com.beesonic.client.ui.playTracks
import kotlinx.coroutines.delay

@Composable
fun SearchScreen(nav: (String) -> Unit) {
    val a = app(); val ui = LocalUi.current
    val rdState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("search", rdState)
    val ytState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("search", ytState)
    val libState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("search", libState)
    val st by a.connect.state.collectAsStateWithLifecycle()
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    val catalog by a.api.catalog.collectAsStateWithLifecycle()
    val saved by a.offline.entries.collectAsStateWithLifecycle()
    val pins by a.offline.playlists.collectAsStateWithLifecycle()
    val liveYt by a.connect.yt.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf("") }
    var res by remember { mutableStateOf<SearchResult?>(null) }
    var lists by remember { mutableStateOf<List<PlaylistItem>>(emptyList()) }
    var allLists by remember { mutableStateOf<List<PlaylistItem>>(emptyList()) }
    // YouTube is off by default; it can be switched on with the icon, or offered when the library has no match.
    var src by remember { mutableStateOf("lib") }
    val activeSource = if (offline) "lib" else src
    val yt = activeSource == "yt"
    var radios by remember { mutableStateOf<List<YtPlaylistHit>?>(null) }
    val added = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    var ytSongs by remember { mutableStateOf<List<YtTrack>?>(null) }
    var ytLists by remember { mutableStateOf<List<YtPlaylistHit>>(emptyList()) }
    var ytErr by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val ver by a.api.changes.collectAsStateWithLifecycle()
    LaunchedEffect(ver, offline) { if (!offline) runCatching { allLists = a.api.playlists() } }
    val offlineCatalog = catalog.takeIf { offline }
    val fallbackSaved = saved.takeIf { offline && offlineCatalog == null }
    val fallbackPins = pins.takeIf { offline && offlineCatalog == null }
    LaunchedEffect(q, activeSource, offline, offlineCatalog, fallbackSaved, fallbackPins, allLists) {
        val s = q.trim()
        if (s.length < 2) {
            res = null; lists = emptyList(); ytSongs = null; ytLists = emptyList(); radios = null
            // No query on the radio tab: the most popular Romanian stations.
            if (activeSource == "radio") runCatching { radios = a.api.radioPopular() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; ytErr = it.message ?: "Could not load radios"; radios = emptyList() }
            return@LaunchedEffect
        }
        delay(if (yt) 500 else 250)
        if (offlineCatalog != null) {
            val (matches, matchingPlaylists) = offlineCatalog.search(s)
            res = matches
            lists = matchingPlaylists
        } else if (offline) {
            res = SearchResult(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                fallbackSaved.orEmpty().values.asSequence().map { it.track }
                    .filter { "${it.title} ${it.artist} ${it.album}".contains(s, ignoreCase = true) }.take(20).toList()
            }, emptyList(), emptyList())
            lists = fallbackPins.orEmpty().filterValues { it.name.contains(s, ignoreCase = true) }.keys
                .take(12).mapNotNull { a.offline.pinnedPlaylist(it)?.playlist }
        } else if (activeSource == "radio") {
            radios = null; ytErr = null
            runCatching { radios = a.api.radioSearch(s) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; ytErr = it.message ?: "Radio search failed"; radios = emptyList() }
        } else if (yt) {
            ytSongs = null; ytErr = null
            runCatching { kotlinx.coroutines.coroutineScope {
                val l = async { runCatching { a.api.ytPlaylists(s) }.getOrDefault(emptyList()) }
                ytSongs = a.api.ytSongs(s); ytLists = l.await()
            } }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; ytErr = it.message ?: "YouTube search failed"; ytSongs = emptyList() }
        } else {
            runCatching { res = a.api.search(s) }
            lists = allLists.filter { it.name.contains(s, ignoreCase = true) }.take(12)
        }
    }
    // Opening Search puts the cursor in the search box and shows the keyboard.
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Search", style = MaterialTheme.typography.headlineMedium, color = C.text, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp))
        TextField(
            q, { q = it }, singleLine = true, placeholder = { Text("What do you want to listen to?", color = Color(0xFF52525B)) },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = if (q.isNotEmpty()) ({ IconButton({ q = "" }) { Icon(Icons.Filled.Close, "Clear") } }) else null,
            shape = CircleShape,
            colors = TextFieldDefaults.colors(focusedContainerColor = C.surface2, unfocusedContainerColor = C.surface2, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = C.accent),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focus),
        )
        if (!offline) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(Triple("lib", "Library", Icons.Filled.LibraryMusic), Triple("yt", "YouTube", Icons.Filled.SmartDisplay), Triple("radio", "Radios", Icons.Filled.Radio)).forEach { (k, label, icon) ->
                androidx.compose.material3.FilterChip(
                    selected = src == k, onClick = { src = k }, modifier = Modifier.weight(1f),
                    label = { Text(label, fontSize = 12.sp, maxLines = 1, softWrap = false) }, leadingIcon = { Icon(icon, null, Modifier.size(16.dp)) },
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = C.accent, selectedLabelColor = Color.White, selectedLeadingIconColor = Color.White, labelColor = C.muted, iconColor = C.muted),
                )
            }
        }
        val r = res
        if (activeSource == "radio") {
            val rs = radios
            if (ytErr != null && rs.isNullOrEmpty()) Text(ytErr!!, color = Color(0xFFFB7185), modifier = Modifier.padding(24.dp))
            else if (rs == null) Text("Searching radios…", color = C.muted, modifier = Modifier.padding(24.dp))
            else if (rs.isEmpty()) Text("No stations for “${q.trim()}”", color = C.muted, modifier = Modifier.padding(24.dp))
            else LazyColumn(state = rdState, contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
                if (q.trim().length < 2) item { Text("Popular in Romania", color = C.muted, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
                items(rs.size) { i ->
                    val h = rs[i]
                    Row(Modifier.fillMaxWidth().clickable { scope.launch { runCatching { a.api.radioPlay(h.id) }.onSuccess { a.connect.playQueue(it.ids, it.index, false, it.name) }.onFailure { ui.message = it.message } } }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(C.surface2), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Radio, null, tint = C.muted)
                            if (h.cover.isNotEmpty()) coil.compose.AsyncImage(model = a.api.absUrl(h.cover), contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Fit, modifier = Modifier.size(52.dp).padding(4.dp))
                        }
                        Column(Modifier.padding(start = 12.dp).weight(1f)) {
                            Text(h.title, color = C.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (h.subtitle.isNotEmpty()) Text(h.subtitle, color = C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        // + saves the station without leaving the search; it turns into a check once saved.
                        val state = added[h.id] ?: if (h.saved) 2 else 0 // 0 = not saved, 1 = saving, 2 = saved
                        if (state == 2) Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(Icons.Filled.Check, "Saved", tint = Color(0xFF34D399)) }
                        else IconButton(onClick = {
                            if (state == 0) { added[h.id] = 1; scope.launch {
                                runCatching { a.api.radioAddStation(h.id) }
                                    .onSuccess { added[h.id] = 2; ui.message = "Added ${h.title}" }
                                    .onFailure { added.remove(h.id); ui.message = it.message ?: "Could not add the radio" }
                            } }
                        }) { Icon(Icons.Filled.Add, "Add ${h.title} to my radios", tint = if (state == 1) C.muted else C.text) }
                    }
                }
            }
        } else if (yt) {
            val ys = ytSongs
            if (q.trim().length < 2) Text("Search YouTube songs and playlists", color = C.muted, modifier = Modifier.padding(24.dp))
            else if (ys == null) Text("Searching YouTube…", color = C.muted, modifier = Modifier.padding(24.dp))
            else if (ytErr != null) Text(ytErr!!, color = androidx.compose.ui.graphics.Color(0xFFFB7185), modifier = Modifier.padding(24.dp))
            else if (ys.isEmpty() && ytLists.isEmpty()) Text("YouTube has nothing for “${q.trim()}”", color = C.muted, modifier = Modifier.padding(24.dp))
            else LazyColumn(state = ytState, contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
                if (ys.isNotEmpty()) {
                    item { SectionTitle("Songs on YouTube") }
                    items(ys.size) { i ->
                        val t = ys[i]
                        YtTrackRow(t, onClick = { scope.launch { runCatching { a.api.ytPlayTrack(t) }.onSuccess { a.connect.playQueue(it.ids, it.index, false, it.name) }.onFailure { ui.message = it.message } } },
                            prog = liveYt[t.id],
                            onSwipeNext = { scope.launch { runCatching { a.api.ytDownload(t) }
                                .onSuccess { a.connect.addToQueue(listOf(it.song), true); ui.message = if (it.inLibrary) "Already in library · playing next" else "Downloading · playing next" }
                                .onFailure { ui.message = it.message } } },
                            onSwipeDownload = { scope.launch { runCatching { a.api.ytDownload(t) }
                                .onSuccess { ui.message = if (it.inLibrary) "Already in your library" else "Downloading…" }
                                .onFailure { ui.message = it.message } } })
                    }
                }
                if (ytLists.isNotEmpty()) item {
                    SectionTitle("Playlists on YouTube")
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(ytLists) { p ->
                            Column(Modifier.width(150.dp).clip(RoundedCornerShape(8.dp)).clickable { nav("ytpl/" + Uri.encode(p.id)) }.padding(bottom = 4.dp)) {
                                RemoteCover(p.cover, Modifier.size(150.dp), RoundedCornerShape(8.dp))
                                Text(p.title, color = C.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                                if (p.subtitle.isNotEmpty()) Text(p.subtitle, color = C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        } else if (r == null) {
            Text(if (q.trim().length < 2) "Search songs, albums, artists and playlists" else "Searching…", color = C.muted, modifier = Modifier.padding(24.dp))
        } else if (r.songs.isEmpty() && r.albums.isEmpty() && r.artists.isEmpty() && lists.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Nothing matches “${q.trim()}”", color = C.muted)
                Spacer(Modifier.height(12.dp))
                if (!offline) OutlinedButton({ src = "yt" }) { Icon(Icons.Filled.SmartDisplay, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Search YouTube") }
            }
        } else LazyColumn(state = libState, contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
            if (r.songs.isNotEmpty()) {
                item { SectionTitle("Songs") }
                items(r.songs.size) { i ->
                    val t = r.songs[i]
                    TrackRow(t, st?.track?.id == t.id, st?.playing == true, { a.playTracks(listOf(t), 0, src = "Search") }, { ui.menuTrack = t })
                }
            }
            if (lists.isNotEmpty()) item {
                SectionTitle("Playlists")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(lists) { PlaylistCard(it, { nav("playlist/${it.id}") }) } }
            }
            if (r.albums.isNotEmpty()) item {
                SectionTitle("Albums")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(r.albums) { AlbumCard(it, { nav("album/${it.id}") }) } }
            }
            if (r.artists.isNotEmpty()) item {
                SectionTitle("Artists")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(r.artists) { ArtistCard(it, { nav("artist/${it.id}") }) } }
            }
        }
    }
}
