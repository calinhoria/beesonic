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
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.History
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
import com.beesonic.client.ui.components.Cover
import com.beesonic.client.ui.components.ArtistCard
import com.beesonic.client.ui.components.PlaylistCard
import com.beesonic.client.ui.components.SectionTitle
import com.beesonic.client.ui.components.TrackRow
import com.beesonic.client.ui.components.app
import com.beesonic.client.ui.playTracks
import kotlinx.coroutines.delay

/** What the Search tab shows, kept while the app runs: back from a playlist, album or artist opened from the
 *  results lands on the same list (and scroll position) instead of an empty box. Picking the Search tab from
 *  another tab clears the query, so the recent searches show. */
object SearchMemory {
    var q by mutableStateOf("")
    var src by mutableStateOf("lib")
    /** all | songs | playlists | albums | artists (YouTube offers all, songs and playlists). */
    var filter by mutableStateOf("all")
    var res by mutableStateOf<SearchResult?>(null)
    var offLists by mutableStateOf<List<PlaylistItem>>(emptyList())
    var allLists by mutableStateOf<List<PlaylistItem>>(emptyList())
    var radios by mutableStateOf<List<YtPlaylistHit>?>(null)
    var ytSongs by mutableStateOf<List<YtTrack>?>(null)
    var ytLists by mutableStateOf<List<YtPlaylistHit>>(emptyList())
    var ytErr by mutableStateOf<String?>(null)
    /** The search the held results belong to: the same one is not fetched again. */
    var done = ""
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(nav: (String) -> Unit) {
    val a = app(); val ui = LocalUi.current; val m = SearchMemory
    val rdState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("search", rdState)
    val ytState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("search", ytState)
    val libState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("search", libState)
    val st by a.connect.state.collectAsStateWithLifecycle()
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    val catalog by a.api.catalog.collectAsStateWithLifecycle()
    val saved by a.offline.entries.collectAsStateWithLifecycle()
    val pins by a.offline.playlists.collectAsStateWithLifecycle()
    val liveYt by a.connect.yt.collectAsStateWithLifecycle()
    val recents by a.connect.searches.collectAsStateWithLifecycle()
    val q = m.q
    val res = m.res; val ytSongs = m.ytSongs; val ytLists = m.ytLists; val radios = m.radios; val ytErr = m.ytErr
    // YouTube is off by default; it can be switched on with the icon, or offered when the library has no match.
    val src = m.src
    val youtubeOff = a.connect.state.collectAsStateWithLifecycle().value?.noYoutube == true
    val activeSource = if (offline || (youtubeOff && src == "yt")) "lib" else src
    val yt = activeSource == "yt"
    val filter = when {
        activeSource == "radio" -> "all"
        yt && m.filter != "songs" && m.filter != "playlists" -> "all"
        else -> m.filter
    }
    val added = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    val scope = rememberCoroutineScope()
    // Using a result (playing it, opening it) keeps the query in the recent searches.
    val keep = { a.connect.addSearch(m.q) }
    val go: (String) -> Unit = { keep(); nav(it) }
    // The ⋮ / long-press sheet of a playlist, album, artist or YouTube result.
    var pick by remember { mutableStateOf<Pick?>(null) }
    pick?.let { p -> ResultActions(p, scope, close = { pick = null }, used = keep, open = go) }
    val ver by a.api.changes.collectAsStateWithLifecycle()
    LaunchedEffect(ver, offline) { if (!offline) runCatching { m.allLists = a.api.playlists() } }
    val offlineCatalog = catalog.takeIf { offline }
    val fallbackSaved = saved.takeIf { offline && offlineCatalog == null }
    val fallbackPins = pins.takeIf { offline && offlineCatalog == null }
    val lists = remember(offline, m.offLists, m.allLists, q, filter) {
        val s = q.trim()
        if (offline) m.offLists
        else if (s.length < 2) emptyList()
        else m.allLists.filter { it.name.contains(s, ignoreCase = true) }.take(if (filter == "playlists") 200 else 12)
    }
    LaunchedEffect(q, activeSource, filter, offline, offlineCatalog, fallbackSaved, fallbackPins) {
        val s = q.trim()
        val key = listOf(s, activeSource, filter, offline, System.identityHashCode(offlineCatalog), System.identityHashCode(fallbackSaved), System.identityHashCode(fallbackPins)).joinToString("|")
        if (key == m.done) return@LaunchedEffect
        if (s.length < 2) {
            m.res = null; m.offLists = emptyList(); m.ytSongs = null; m.ytLists = emptyList(); m.radios = null; m.ytErr = null
            // No query on the radio tab: the most popular Romanian stations.
            if (activeSource == "radio") runCatching { m.radios = a.api.radioPopular() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; m.ytErr = it.message ?: "Could not load radios"; m.radios = emptyList(); return@LaunchedEffect }
            m.done = key
            return@LaunchedEffect
        }
        delay(if (yt) 500 else 250)
        if (offlineCatalog != null) {
            val (matches, matchingPlaylists) = offlineCatalog.search(s)
            m.res = matches
            m.offLists = matchingPlaylists
        } else if (offline) {
            m.res = SearchResult(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                fallbackSaved.orEmpty().values.asSequence().map { it.track }
                    .filter { "${it.title} ${it.artist} ${it.album}".contains(s, ignoreCase = true) }.take(20).toList()
            }, emptyList(), emptyList())
            m.offLists = fallbackPins.orEmpty().filterValues { it.name.contains(s, ignoreCase = true) }.keys
                .take(12).mapNotNull { a.offline.pinnedPlaylist(it)?.playlist }
        } else if (activeSource == "radio") {
            m.radios = null; m.ytErr = null
            runCatching { m.radios = a.api.radioSearch(s) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; m.ytErr = it.message ?: "Radio search failed"; m.radios = emptyList(); return@LaunchedEffect }
        } else if (yt) {
            m.ytSongs = null; m.ytErr = null
            runCatching { kotlinx.coroutines.coroutineScope {
                val l = async { if (filter == "songs") emptyList() else runCatching { a.api.ytPlaylists(s) }.getOrDefault(emptyList()) }
                val songs = if (filter == "playlists") emptyList() else a.api.ytSongs(s)
                m.ytLists = l.await(); m.ytSongs = songs
            } }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; m.ytErr = it.message ?: "YouTube search failed"; m.ytSongs = emptyList(); return@LaunchedEffect }
        } else {
            // A filter asks the server for more of one kind and none of the others; playlists are matched here.
            val r = runCatching {
                when (filter) {
                    "songs" -> a.api.search(s, songs = 100, albums = 0, artists = 0)
                    "albums" -> a.api.search(s, songs = 0, albums = 60, artists = 0)
                    "artists" -> a.api.search(s, songs = 0, albums = 0, artists = 60)
                    "playlists" -> SearchResult(emptyList(), emptyList(), emptyList())
                    else -> a.api.search(s)
                }
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() ?: return@LaunchedEffect
            m.res = r
        }
        m.done = key
    }
    // Opening Search puts the cursor in the search box and shows the keyboard; not when coming back to results.
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val kb = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { if (m.q.isEmpty()) runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Search", style = MaterialTheme.typography.headlineMedium, color = C.text, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp))
        TextField(
            q, { m.q = it }, singleLine = true, placeholder = { Text("What do you want to listen to?", color = Color(0xFF52525B)) },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = if (q.isNotEmpty()) ({ IconButton({ m.q = ""; runCatching { focus.requestFocus() } }) { Icon(Icons.Filled.Close, "Clear") } }) else null,
            shape = CircleShape,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { keep(); kb?.hide() }),
            colors = TextFieldDefaults.colors(focusedContainerColor = C.surface2, unfocusedContainerColor = C.surface2, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = C.accent),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focus),
        )
        if (!offline) Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(Triple("lib", "Library", Icons.Filled.LibraryMusic), Triple("yt", "YouTube", Icons.Filled.SmartDisplay), Triple("radio", "Radios", Icons.Filled.Radio)).filter { !youtubeOff || it.first != "yt" }.forEach { (k, label, icon) ->
                androidx.compose.material3.FilterChip(
                    selected = src == k, onClick = { m.src = k }, modifier = Modifier.weight(1f),
                    label = { Text(label, fontSize = 12.sp, maxLines = 1, softWrap = false) }, leadingIcon = { Icon(icon, null, Modifier.size(16.dp)) },
                    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = C.accent, selectedLabelColor = Color.White, selectedLeadingIconColor = Color.White, labelColor = C.muted, iconColor = C.muted),
                )
            }
        }
        // What kind of result to show: everything, or only songs, playlists, albums or artists.
        if (activeSource != "radio") {
            val kinds = if (yt) listOf("all" to "All", "songs" to "Songs", "playlists" to "Playlists")
                else listOf("all" to "All", "songs" to "Songs", "playlists" to "Playlists", "albums" to "Albums", "artists" to "Artists")
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = if (offline) 10.dp else 2.dp)) {
                items(kinds) { (k, label) ->
                    androidx.compose.material3.FilterChip(
                        selected = filter == k, onClick = { m.filter = k },
                        label = { Text(label, fontSize = 12.sp, maxLines = 1, softWrap = false) },
                        shape = CircleShape,
                        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = C.accent.copy(alpha = 0.25f), selectedLabelColor = C.text, labelColor = C.muted),
                    )
                }
            }
        }
        val r = res
        if (q.trim().length < 2 && activeSource != "radio" && recents.isNotEmpty()) {
            RecentSearches(recents, onPick = { m.q = it; a.connect.addSearch(it); kb?.hide() }, onRemove = { a.connect.removeSearch(it) }, onClear = { a.connect.clearSearches() })
        } else if (activeSource == "radio") {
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
            val ytLabel = when (filter) { "songs" -> "songs"; "playlists" -> "playlists"; else -> "songs and playlists" }
            if (q.trim().length < 2) Text("Search YouTube $ytLabel", color = C.muted, modifier = Modifier.padding(24.dp))
            else if (ys == null) Text("Searching YouTube…", color = C.muted, modifier = Modifier.padding(24.dp))
            else if (ytErr != null) Text(ytErr!!, color = androidx.compose.ui.graphics.Color(0xFFFB7185), modifier = Modifier.padding(24.dp))
            else if (ys.isEmpty() && ytLists.isEmpty()) Text("YouTube has no $ytLabel for “${q.trim()}”", color = C.muted, modifier = Modifier.padding(24.dp))
            else LazyColumn(state = ytState, contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
                if (ys.isNotEmpty()) {
                    if (filter == "all") item { SectionTitle("Songs on YouTube") }
                    items(ys.size) { i ->
                        val t = ys[i]
                        YtTrackRow(t, onClick = { keep(); scope.launch { runCatching { a.api.ytPlayTrack(t) }.onSuccess { a.connect.playQueue(it.ids, it.index, false, it.name) }.onFailure { ui.message = it.message } } },
                            prog = liveYt[t.id], onMore = { pick = Pick.YtSong(t) },
                            onSwipeNext = { keep(); scope.launch { runCatching { a.api.ytDownload(t) }
                                .onSuccess { a.connect.addToQueue(listOf(it.song), true); ui.message = if (it.inLibrary) "Already in library · playing next" else "Downloading · playing next" }
                                .onFailure { ui.message = it.message } } },
                            onSwipeDownload = { keep(); scope.launch { runCatching { a.api.ytDownload(t) }
                                .onSuccess { ui.message = if (it.inLibrary) "Already in your library" else "Downloading…" }
                                .onFailure { ui.message = it.message } } })
                    }
                }
                if (ytLists.isNotEmpty()) {
                    if (filter == "playlists") items(ytLists) { p ->
                        ResultRow(p.title, p.subtitle, { go("ytpl/" + Uri.encode(p.id)) }, { pick = Pick.YtList(p) }) { RemoteCover(p.cover, Modifier.size(56.dp), RoundedCornerShape(6.dp)) }
                    } else item {
                        SectionTitle("Playlists on YouTube")
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(ytLists) { p ->
                                Column(Modifier.width(150.dp).clip(RoundedCornerShape(8.dp)).combinedClickable(onClick = { go("ytpl/" + Uri.encode(p.id)) }, onLongClick = { pick = Pick.YtList(p) }).padding(bottom = 4.dp)) {
                                    RemoteCover(p.cover, Modifier.size(150.dp), RoundedCornerShape(8.dp))
                                    Text(p.title, color = C.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                                    if (p.subtitle.isNotEmpty()) Text(p.subtitle, color = C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        } else if (r == null) {
            val what = when (filter) { "songs" -> "songs"; "playlists" -> "playlists"; "albums" -> "albums"; "artists" -> "artists"; else -> "songs, albums, artists and playlists" }
            Text(if (q.trim().length < 2) "Search $what" else "Searching…", color = C.muted, modifier = Modifier.padding(24.dp))
        } else if (when (filter) {
                "songs" -> r.songs.isEmpty()
                "playlists" -> lists.isEmpty()
                "albums" -> r.albums.isEmpty()
                "artists" -> r.artists.isEmpty()
                else -> r.songs.isEmpty() && r.albums.isEmpty() && r.artists.isEmpty() && lists.isEmpty()
            }) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (filter == "all") "Nothing matches “${q.trim()}”" else "No $filter match “${q.trim()}”", color = C.muted)
                Spacer(Modifier.height(12.dp))
                if (!offline && !youtubeOff) OutlinedButton({ m.src = "yt" }) { Icon(Icons.Filled.SmartDisplay, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Search YouTube") }
            }
        } else LazyColumn(state = libState, contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
            when (filter) {
                // One kind only: a full list instead of a row of cards.
                "songs" -> items(r.songs.size) { i ->
                    val t = r.songs[i]
                    TrackRow(t, st?.track?.id == t.id, st?.playing == true, { keep(); a.playTracks(listOf(t), 0, src = "Search") }, { ui.menuTrack = t })
                }
                "playlists" -> items(lists) { p ->
                    ResultRow(p.name, "${p.songCount} songs · ${p.owner}", { go("playlist/${p.id}") }, { pick = Pick.Lib("playlist", p.id, p.name, "${p.songCount} songs") }) { Cover("pl_${p.id}", 200, Modifier.size(56.dp)) }
                }
                "albums" -> items(r.albums) { al ->
                    ResultRow(al.name, listOfNotNull(al.year.takeIf { it > 0 }?.toString(), al.artist).joinToString(" · "), { go("album/${al.id}") }, { pick = Pick.Lib("album", al.id, al.name, al.artist) }) { Cover("al_${al.id}", 200, Modifier.size(56.dp)) }
                }
                "artists" -> items(r.artists) { ar ->
                    ResultRow(ar.name, "Artist", { go("artist/${ar.id}") }, { pick = Pick.Lib("artist", ar.id, ar.name, "Artist") }) { Cover("ar_${ar.id}", 200, Modifier.size(56.dp), CircleShape) }
                }
                else -> {
                    if (r.songs.isNotEmpty()) {
                        item { SectionTitle("Songs") }
                        items(r.songs.size) { i ->
                            val t = r.songs[i]
                            TrackRow(t, st?.track?.id == t.id, st?.playing == true, { keep(); a.playTracks(listOf(t), 0, src = "Search") }, { ui.menuTrack = t })
                        }
                    }
                    if (lists.isNotEmpty()) item {
                        SectionTitle("Playlists")
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(lists) { p -> PlaylistCard(p, { go("playlist/${p.id}") }, onLongClick = { pick = Pick.Lib("playlist", p.id, p.name, "${p.songCount} songs") }) } }
                    }
                    if (r.albums.isNotEmpty()) item {
                        SectionTitle("Albums")
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(r.albums) { al -> AlbumCard(al, { go("album/${al.id}") }, onLongClick = { pick = Pick.Lib("album", al.id, al.name, al.artist) }) } }
                    }
                    if (r.artists.isNotEmpty()) item {
                        SectionTitle("Artists")
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) { items(r.artists) { ar -> ArtistCard(ar, { go("artist/${ar.id}") }, onLongClick = { pick = Pick.Lib("artist", ar.id, ar.name, "Artist") }) } }
                    }
                }
            }
        }
    }
}

/** One result in a filtered list: cover, title, subtitle, and ⋮ (or a long press) for its actions. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ResultRow(title: String, subtitle: String, onClick: () -> Unit, onMore: () -> Unit, cover: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onMore).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        cover()
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(title, color = C.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, color = C.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onMore) { Icon(Icons.Filled.MoreVert, "More", tint = C.muted) }
    }
}

/** A search result the actions sheet works on. */
private sealed interface Pick {
    /** A library playlist, album or artist. */
    data class Lib(val kind: String, val id: Long, val title: String, val subtitle: String) : Pick
    data class YtSong(val t: YtTrack) : Pick
    data class YtList(val h: YtPlaylistHit) : Pick
}

/** The songs of a library playlist, album or artist (every album of the artist), and the name to show for them. */
private suspend fun tracksOf(a: com.beesonic.client.BeeSonicApp, p: Pick.Lib): Pair<String, List<com.beesonic.client.data.Track>> = when (p.kind) {
    "playlist" -> a.api.playlistDetail(p.id).let { it.playlist.name to it.tracks }
    "album" -> a.api.albumDetail(p.id).let { it.album.name to it.tracks }
    else -> a.api.artistDetail(p.id).let { d -> d.artist.name to d.albums.flatMap { a.api.albumDetail(it.id).tracks } }
}

/** Play now, shuffle, play next, add to queue, download, open: what can be done with a result without opening it. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ResultActions(p: Pick, scope: kotlinx.coroutines.CoroutineScope, close: () -> Unit, used: () -> Unit, open: (String) -> Unit) {
    val a = app(); val ui = LocalUi.current
    fun act(f: () -> Unit) { used(); close(); f() }
    fun fail(e: Throwable, what: String) { if (e is kotlinx.coroutines.CancellationException) throw e; ui.message = e.message ?: what }
    val (title, subtitle) = when (p) {
        is Pick.Lib -> p.title to p.subtitle
        is Pick.YtSong -> p.t.title to p.t.artist + if (p.t.inLibrary) " · In library" else ""
        is Pick.YtList -> p.h.title to p.h.subtitle
    }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = close, containerColor = C.surface, sheetState = androidx.compose.material3.rememberModalBottomSheetState(true)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                when (p) {
                    is Pick.Lib -> Cover(when (p.kind) { "playlist" -> "pl_"; "album" -> "al_"; else -> "ar_" } + p.id, 128, Modifier.size(52.dp), if (p.kind == "artist") CircleShape else RoundedCornerShape(6.dp))
                    is Pick.YtSong -> RemoteCover(p.t.cover, Modifier.size(52.dp))
                    is Pick.YtList -> RemoteCover(p.h.cover, Modifier.size(52.dp))
                }
                Column(Modifier.padding(start = 14.dp)) {
                    Text(title, color = C.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (subtitle.isNotEmpty()) Text(subtitle, color = C.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(8.dp))
            when (p) {
                is Pick.Lib -> {
                    fun withTracks(then: (String, List<Long>, List<com.beesonic.client.data.Track>) -> Unit) = act {
                        scope.launch { runCatching { tracksOf(a, p) }.onSuccess { (name, l) -> if (l.isEmpty()) ui.message = "No songs in $name" else then(name, l.map { it.id }, l) }.onFailure { fail(it, "Could not load $title") } }
                    }
                    val ref = if (p.kind == "playlist") "playlist:${p.id}" else ""
                    ActionRow(Icons.Filled.PlayArrow, "Play") { withTracks { name, _, l -> a.playTracks(l, 0, src = name, ref = ref) } }
                    ActionRow(Icons.Filled.Shuffle, "Shuffle") { withTracks { name, _, l -> a.playTracks(l, 0, shuffle = true, src = name, ref = ref) } }
                    ActionRow(Icons.Filled.SkipNext, "Play next") { withTracks { _, ids, _ -> a.connect.addToQueue(ids, true); ui.message = "Playing next: ${ids.size} songs" } }
                    ActionRow(Icons.AutoMirrored.Filled.QueueMusic, "Add to queue") { withTracks { _, ids, _ -> a.connect.addToQueue(ids, false); ui.message = "Added ${ids.size} songs to the queue" } }
                    ActionRow(if (p.kind == "artist") Icons.Filled.Person else if (p.kind == "album") Icons.Filled.Album else Icons.AutoMirrored.Filled.QueueMusic, "Open ${p.kind}") { act { open("${p.kind}/${p.id}") } }
                }
                is Pick.YtSong -> {
                    val t = p.t
                    ActionRow(Icons.Filled.PlayArrow, "Play now") { act { scope.launch { runCatching { a.api.ytPlayTrack(t) }.onSuccess { a.connect.playQueue(it.ids, it.index, false, it.name) }.onFailure { fail(it, "Could not play") } } } }
                    ActionRow(Icons.Filled.SkipNext, if (t.inLibrary) "Play next" else "Download and play next") { act { scope.launch {
                        runCatching { a.api.ytDownload(t) }.onSuccess { a.connect.addToQueue(listOf(it.song), true); ui.message = if (it.inLibrary) "Playing next" else "Downloading · playing next" }.onFailure { fail(it, "Download failed") }
                    } } }
                    ActionRow(Icons.AutoMirrored.Filled.QueueMusic, if (t.inLibrary) "Add to queue" else "Download and add to queue") { act { scope.launch {
                        runCatching { a.api.ytDownload(t) }.onSuccess { a.connect.addToQueue(listOf(it.song), false); ui.message = if (it.inLibrary) "Added to queue" else "Downloading · added to queue" }.onFailure { fail(it, "Download failed") }
                    } } }
                    if (!t.inLibrary) ActionRow(Icons.Filled.Download, "Download to library") { act { scope.launch {
                        runCatching { a.api.ytDownload(t) }.onSuccess { ui.message = if (it.inLibrary) "Already in your library" else "Downloading…" }.onFailure { fail(it, "Download failed") }
                    } } }
                }
                is Pick.YtList -> {
                    val id = p.h.id
                    fun play(shuffle: Boolean) = act { scope.launch {
                        runCatching { a.api.ytPlayPlaylist(id, 0) }.onSuccess { a.connect.playQueue(it.ids, if (shuffle) it.ids.indices.random() else it.index, shuffle, it.name, playlist = true) }.onFailure { fail(it, "Could not start playback") }
                    } }
                    ActionRow(Icons.Filled.PlayArrow, "Play") { play(false) }
                    ActionRow(Icons.Filled.Shuffle, "Shuffle") { play(true) }
                    ActionRow(Icons.Filled.Download, "Download playlist to library") { act { scope.launch {
                        runCatching { a.api.ytAddPlaylist(id) }.onSuccess { ui.message = "Adding the playlist to your library…" }.onFailure { fail(it, "Could not add the playlist") }
                    } } }
                    ActionRow(Icons.AutoMirrored.Filled.QueueMusic, "Open playlist") { act { open("ytpl/" + Uri.encode(id)) } }
                }
            }
        }
    }
}

@Composable
private fun ActionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = C.muted, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(18.dp))
        Text(label, color = C.text, style = MaterialTheme.typography.bodyLarge)
    }
}

/** The last searches, newest first: tap one to search it again, × to forget it. */
@Composable
private fun RecentSearches(recents: List<String>, onPick: (String) -> Unit, onRemove: (String) -> Unit, onClear: () -> Unit) {
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent searches", color = C.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                androidx.compose.material3.TextButton(onClick = onClear) { Text("Clear", color = C.muted) }
            }
        }
        items(recents, key = { it }) { s ->
            Row(Modifier.fillMaxWidth().clickable { onPick(s) }.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.History, null, tint = C.muted, modifier = Modifier.size(20.dp))
                Text(s, color = C.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 14.dp).weight(1f))
                IconButton({ onRemove(s) }) { Icon(Icons.Filled.Close, "Remove $s", tint = C.muted, modifier = Modifier.size(18.dp)) }
            }
        }
    }
}
