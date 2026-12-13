package com.beesonic.tv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beesonic.tv.data.Api
import com.beesonic.tv.data.Card
import com.beesonic.tv.data.Found
import com.beesonic.tv.data.Song
import com.beesonic.tv.data.Station
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the search holds; kept while the app runs so that coming back shows it again. */
class SearchState(from: String = "lib") {
    var query by mutableStateOf("")
    /** lib | yt | radio */
    var source by mutableStateOf(from)
    /** all | songs | playlists | albums | artists (YouTube: all, songs, playlists) */
    var filter by mutableStateOf("all")
    var found by mutableStateOf(Found())
    var youtube by mutableStateOf<List<Song>>(emptyList())
    var youtubeLists by mutableStateOf<List<Card>>(emptyList())
    var stations by mutableStateOf<List<Station>>(emptyList())
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    /** The source, query and filter the results are for. */
    var shown by mutableStateOf<Triple<String, String, String>?>(null)
}

/** The account's recent searches (kept by the server): none for a guest, whose searches nobody keeps. */
class SearchHistory(
    val list: List<String>,
    val add: (String) -> Unit,
    val remove: (String) -> Unit,
    val clear: () -> Unit,
)

private val LibraryKinds = listOf("all" to "All", "songs" to "Songs", "playlists" to "Playlists", "albums" to "Albums", "artists" to "Artists")
private val YoutubeKinds = LibraryKinds.take(3)

class SearchActions(
    val song: (Song) -> Unit,
    val open: (Card) -> Unit,
    val play: (Card, Boolean) -> Unit,
    /** Adds to the shared queue: true = right after the current song, false = at the end. */
    val queueSong: (Song, Boolean) -> Unit,
    val queueCard: (Card, Boolean) -> Unit,
    /** Saves a YouTube song to the library. */
    val download: (Song) -> Unit,
)

private const val TYPING_MS = 400L

private fun hint(source: String) = when (source) {
    "yt" -> "Search YouTube songs and playlists…"
    "radio" -> "Search internet radio stations…"
    else -> "Search songs, albums, artists…"
}

/** The web's quick search: one box, three sources, results as you type. Songs and playlists are side by side. */
@Composable
fun SearchScreen(state: SearchState, api: Api, library: Boolean, youtube: Boolean, history: SearchHistory?, given: SearchActions) {
    // Turned off while it was the source: a guest has no library, so radio.
    LaunchedEffect(youtube, state.source) { if (!youtube && state.source == "yt") state.source = if (library) "lib" else "radio" }
    val scope = rememberCoroutineScope()
    // Using a result keeps the query in the recent searches.
    val keep = { history?.add?.invoke(state.query.trim()); Unit }
    val actions = SearchActions(
        song = { keep(); given.song(it) },
        open = { keep(); given.open(it) },
        play = { c, shuffle -> keep(); given.play(c, shuffle) },
        queueSong = { s, next -> keep(); given.queueSong(s, next) },
        queueCard = { c, next -> keep(); given.queueCard(c, next) },
        download = { keep(); given.download(it) },
    )
    val filter = when (state.source) {
        "radio" -> "all"
        "yt" -> state.filter.takeIf { f -> YoutubeKinds.any { it.first == f } } ?: "all"
        else -> state.filter
    }
    val wanted = Triple(state.source, state.query.trim(), filter)
    LaunchedEffect(wanted) {
        if (state.shown == wanted) return@LaunchedEffect
        val (source, q) = wanted
        state.error = null
        // Radios show the popular stations before anything is typed.
        if (q.isEmpty() && source != "radio") {
            state.busy = false
            state.shown = wanted
            return@LaunchedEffect
        }
        delay(TYPING_MS)
        state.busy = true
        try {
            when (source) {
                "yt" -> coroutineScope {
                    val songs = async { if (filter == "playlists") emptyList() else api.youtubeSongs(q).take(if (filter == "songs") 60 else 30) }
                    val lists = async { if (filter == "songs") emptyList() else api.youtubePlaylists(q).take(if (filter == "playlists") 60 else 20) }
                    state.youtube = songs.await()
                    state.youtubeLists = lists.await()
                }
                "radio" -> state.stations = if (q.isEmpty()) api.radioPopular() else api.radioSearch(q)
                else -> state.found = api.searchLibrary(q, filter)
            }
            state.shown = wanted
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state.error = e.message ?: "Search failed"
        }
        state.busy = false
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 36.dp)) {
        // Down from the box goes to the source in use, not to whichever chip is under its middle.
        val chips = remember { Sources.associate { it.first to FocusRequester() } }
        TvField(
            state.query, { state.query = it }, hint(state.source),
            Modifier.fillMaxWidth().remembered("search", "field", first = true).focusProperties { down = chips.getValue(state.source) },
            action = ImeAction.Search,
            onDone = keep,
        )
        Row(Modifier.padding(top = 10.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Sources.filter { (library || it.first != "lib") && (youtube || it.first != "yt") }.forEach { (key, label, icon) -> Pill(label, Modifier.focusRequester(chips.getValue(key)).remembered("search", "src:$key"), icon, active = state.source == key) { state.source = key } }
            if (state.busy) Text("Searching…", color = Dim, fontSize = 13.sp)
            state.error?.let { Text(it, color = Color(0xFFF87171), fontSize = 13.sp, maxLines = 1) }
        }
        // What kind of result to show: everything, or one kind only.
        if (state.source != "radio") Row(Modifier.padding(top = 6.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (if (state.source == "yt") YoutubeKinds else LibraryKinds).forEach { (key, label) ->
                Pill(label, Modifier.remembered("search", "kind:$key"), active = filter == key) { state.filter = key }
            }
        }
        val q = state.query.trim()
        val current = state.shown?.first == state.source
        when {
            state.source != "radio" && q.isEmpty() && !history?.list.isNullOrEmpty() -> Results(Modifier.fillMaxWidth(0.6f)) {
                item("h:recent") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Heading("Recent searches", Modifier.weight(1f))
                        Pill("Clear", Modifier.remembered("search", "recent:clear"), onClick = history!!.clear)
                    }
                }
                items(history!!.list.size, key = { "recent:" + history.list[it] }) { i ->
                    val r = history.list[i]
                    Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Pill(r, Modifier.weight(1f).remembered("search", "recent:$i"), icon = Icons.Filled.Search) { state.query = r; history.add(r) }
                        Spacer(Modifier.width(10.dp))
                        RoundButton(Icons.Filled.Close, "Forget $r", 36.dp) { history.remove(r) }
                    }
                }
            }
            state.source != "radio" && q.isEmpty() -> Note("Type to search songs and playlists.")
            !current -> Unit
            state.source == "radio" -> {
                if (state.stations.isEmpty()) Note("No stations match “$q”.")
                Results(Modifier.fillMaxSize()) {
                    group(if (q.isEmpty()) "Popular stations" else "Radio stations", state.stations) { _, station ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val c = station.card
                            SongRow(c.title, c.subtitle, c.cover, Modifier.weight(1f).remembered("search", "r:${c.id}")) { actions.open(c) }
                            Spacer(Modifier.width(10.dp))
                            if (station.saved) Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { Icon(Icons.Filled.Check, "Saved", tint = Color(0xFF34D399)) }
                            else RoundButton(Icons.Filled.Add, "Add to my radios", 36.dp) {
                                scope.launch {
                                    try {
                                        api.radioAdd(c.id)
                                        state.stations = state.stations.map { if (it.card.id == c.id) it.copy(saved = true) else it }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        state.error = e.message
                                    }
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                val yt = state.source == "yt"
                val songs = if (yt) state.youtube else state.found.songs
                val playlists = if (yt) state.youtubeLists else state.found.playlists
                val albums = if (yt) emptyList() else state.found.albums
                val artists = if (yt) emptyList() else state.found.artists
                val none = when (filter) {
                    "songs" -> songs.isEmpty()
                    "playlists" -> playlists.isEmpty()
                    "albums" -> albums.isEmpty()
                    "artists" -> artists.isEmpty()
                    else -> songs.isEmpty() && playlists.isEmpty() && albums.isEmpty() && artists.isEmpty()
                }
                // Select plays the song now; the buttons put it next, at the end of the queue, or in the library.
                val songRow: @Composable (Int, Song) -> Unit = { i, s ->
                    val under = if (yt) s.artist + if (s.inLibrary) " · In library" else "" else listOf(s.artist, s.album).filter { it.isNotEmpty() }.joinToString(" · ")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SongRow(s.title, under, s.cover, Modifier.weight(1f).remembered("search", "${state.source}:s:$i")) { actions.song(s) }
                        QueueButtons(s.title, { actions.queueSong(s, it) })
                        if (yt && !s.inLibrary) {
                            Spacer(Modifier.width(8.dp))
                            RoundButton(Icons.Filled.Download, "Download ${s.title} to the library", 36.dp) { actions.download(s) }
                        }
                    }
                }
                val artistRow: @Composable (Int, Card) -> Unit = { _, c -> Entry(c, actions, shuffle = true) }
                if (none) {
                    Note(if (filter == "all") "Nothing matches “$q”." else "No $filter match “$q”.")
                    if (!yt && youtube) Pill("Search YouTube", icon = Sources[1].third) { state.source = "yt" }
                } else if (filter != "all") Results(Modifier.fillMaxWidth(0.7f)) {
                    // One kind only: a single long list.
                    when (filter) {
                        "songs" -> group("Songs", songs, songRow)
                        "playlists" -> group("Playlists", playlists) { _, c -> Entry(c, actions, shuffle = true) }
                        "albums" -> group("Albums", albums) { _, c -> Entry(c, actions, shuffle = true) }
                        "artists" -> group("Artists", artists, artistRow)
                    }
                } else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Results(Modifier.weight(1f)) {
                        if (songs.isEmpty()) note("No songs.")
                        group("Songs", songs, songRow)
                    }
                    Results(Modifier.weight(1f)) {
                        if (playlists.isEmpty()) note("No playlists.")
                        group("Playlists", playlists) { _, c -> Entry(c, actions, shuffle = true) }
                        group("Albums", albums) { _, c -> Entry(c, actions, shuffle = true) }
                        group("Artists", artists, artistRow)
                    }
                }
            }
        }
    }
}

@Composable
private fun Results(modifier: Modifier, content: LazyListScope.() -> Unit) {
    LazyColumn(modifier.fillMaxHeight(), contentPadding = PaddingValues(6.dp, 0.dp, 6.dp, 48.dp), content = content)
}

@Composable
private fun Note(text: String) {
    Text(text, color = Dim, fontSize = 14.sp, modifier = Modifier.padding(vertical = 16.dp))
}

private fun LazyListScope.note(text: String) {
    item(text) { Text(text, color = Dim, fontSize = 14.sp, modifier = Modifier.padding(vertical = 16.dp)) }
}

private fun <T> LazyListScope.group(title: String, list: List<T>, row: @Composable (Int, T) -> Unit) {
    if (list.isEmpty()) return
    item("h:$title") { Heading(title) }
    items(list.size, key = { "$title:$it" }) { row(it, list[it]) }
}

/** A playlist or album: select opens it, the buttons play it straight away. */
@Composable
private fun Entry(card: Card, actions: SearchActions, shuffle: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SongRow(card.title, card.subtitle, card.cover, Modifier.weight(1f).remembered("search", "${card.kind}:${card.id}")) { actions.open(card) }
        Spacer(Modifier.width(10.dp))
        RoundButton(Icons.Filled.PlayArrow, "Play ${card.title}", 36.dp) { actions.play(card, false) }
        if (shuffle) {
            Spacer(Modifier.width(8.dp))
            RoundButton(Icons.Filled.Shuffle, "Shuffle ${card.title}", 36.dp) { actions.play(card, true) }
        }
        QueueButtons(card.title, { actions.queueCard(card, it) })
    }
}

/** Play next and add to queue, after a song, playlist, album or artist. */
@Composable
private fun QueueButtons(title: String, queue: (next: Boolean) -> Unit) {
    Spacer(Modifier.width(8.dp))
    RoundButton(Icons.Filled.SkipNext, "Play $title next", 36.dp) { queue(true) }
    Spacer(Modifier.width(8.dp))
    RoundButton(Icons.AutoMirrored.Filled.QueueMusic, "Add $title to the queue", 36.dp) { queue(false) }
}
