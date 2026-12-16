package com.beesonic.tv.ui

import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beesonic.tv.data.Account
import com.beesonic.tv.data.Card
import com.beesonic.tv.data.Section
import com.beesonic.tv.data.Song
import kotlinx.coroutines.launch

/** A text box the remote can leave: up and down move to the next thing instead of being kept by the box. */
@Composable
fun TvField(
    value: String,
    onValue: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    action: ImeAction = ImeAction.Next,
    onDone: () -> Unit = {},
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value, onValue, label = { Text(label) }, singleLine = true,
        modifier = modifier.onPreviewKeyEvent {
            val direction = when (it.key) {
                Key.DirectionDown -> FocusDirection.Down
                Key.DirectionUp -> FocusDirection.Up
                else -> return@onPreviewKeyEvent false
            }
            if (it.type == KeyEventType.KeyDown) focus.moveFocus(direction)
            true
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = action, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }, onDone = { onDone() },
            // The keyboard covers the results: it goes, and the remote moves down to them.
            onSearch = { keyboard?.hide(); onDone(); focus.moveFocus(FocusDirection.Down) }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Accent, unfocusedBorderColor = Color(0xFF3F3F46), focusedTextColor = Color.White,
            unfocusedTextColor = Color.White, cursorColor = Accent, focusedLabelColor = Accent, unfocusedLabelColor = Dim,
        ),
    )
}

/** The settings page, for changing things from a phone or computer instead of typing with the remote. */
@Composable
fun SetupHelp(address: String?) {
    if (address == null) {
        Text("Connect the TV to your network to set it up from a phone.", color = Dim, fontSize = 13.sp)
        return
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        // A phone's camera opens the settings page from the code, with nothing to type.
        QrCode(address, Modifier.size(150.dp).clip(RoundedCornerShape(8.dp)))
        Spacer(Modifier.height(8.dp))
        Text("Scan with your phone, or open in a browser on your network:", color = Dim, fontSize = 12.sp)
        Text(address, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

/** All the TV needs is where the server is; who it plays for is chosen later, from that person's own app. */
@Composable
fun SetupScreen(initial: String, error: String?, busy: Boolean, setup: @Composable () -> Unit, onConnect: (String) -> Unit) {
    var server by remember(initial) { mutableStateOf(initial) }
    val submit = {
        val address = serverAddress(server)
        if (address.isNotEmpty() && !busy) onConnect(address)
    }
    Row(Modifier.fillMaxSize().padding(32.dp), horizontalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        setup()
        Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(com.beesonic.tv.R.drawable.logo), null, Modifier.size(80.dp))
            Spacer(Modifier.height(10.dp))
            Text("BeeSonic TV", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(20.dp))
            TvField(server, { server = it }, "Server address", Modifier.width(380.dp).remembered("login", "server", first = true), action = ImeAction.Done, onDone = submit)
            Spacer(Modifier.height(16.dp))
            Pill(if (busy) "Connecting…" else "Connect", onClick = submit)
            error?.let { Text(it, color = Color(0xFFF87171), modifier = Modifier.padding(top = 12.dp).width(380.dp)) }
        }
    }
}

fun serverAddress(typed: String): String {
    var address = typed.trim().trimEnd('/')
    if (address.isNotEmpty() && !address.startsWith("http")) address = "http://$address"
    return address
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    name: String, city: String, account: Account, connected: Boolean,
    /** Crossfade seconds and whether skipping fades too; null until the server has said. */
    fade: Pair<Int, Boolean>?, onFadeNext: (Boolean) -> Unit,
    /** Whether the account uses YouTube; null when it cannot be changed here. */
    youtube: Boolean?, onYoutube: (Boolean) -> Unit,
    videoHeight: Int, onVideoHeight: (Int) -> Unit,
    fullStart: Boolean, onFullStart: (Boolean) -> Unit,
    cast: Boolean, onCast: (Boolean) -> Unit,
    viz: Boolean, onViz: (Boolean) -> Unit,
    vizFull: Boolean, onVizFull: (Boolean) -> Unit,
    vizPack: com.beesonic.tv.viz.PresetPack, onVizPack: (com.beesonic.tv.viz.PresetPack) -> Unit,
    vizFps: Boolean, onVizFps: (Boolean) -> Unit,
    vizQuality: com.beesonic.tv.viz.VizQuality, onVizQuality: (com.beesonic.tv.viz.VizQuality) -> Unit,
    setup: @Composable () -> Unit, onLeave: () -> Unit,
) {
    Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            listOf("Device name" to name, "City for the temperature" to city.ifEmpty { "Automatic" }, "Server" to account.server, "Playing for" to if (account.guest) "Guest: YouTube and radio" else account.user, "Live sync" to if (connected) "Connected" else "Reconnecting…").forEach { (label, value) ->
                Text(label, color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
                Text(value, color = Color.White, fontSize = 17.sp)
            }
            Spacer(Modifier.height(16.dp))
            setup()
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text("YouTube video, at most", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (height in com.beesonic.tv.youtube.Youtube.HEIGHTS) {
                    Pill("${height}p", Modifier.remembered("settings", "video$height"), active = height == videoHeight) { onVideoHeight(height) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Pill(if (fullStart) "Full-screen video: on" else "Full-screen video: off", Modifier.remembered("settings", "fullstart"), active = fullStart) { onFullStart(!fullStart) }
            Text("Each song that starts shows its video over the whole screen. Back shows the player until the next one.", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(12.dp))
            if (com.beesonic.tv.viz.Milkdrop.available) {
                Pill(if (viz) "Visualizer: on" else "Visualizer: off", Modifier.remembered("settings", "viz"), active = viz) { onViz(!viz) }
                Text("In audio mode, MilkDrop pictures move with the music in the cover's place. Up and down change the picture in full screen.", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(12.dp))
                if (viz) {
                    Pill(if (vizFull) "Full-screen visualizer: on" else "Full-screen visualizer: off", Modifier.remembered("settings", "vizfull"), active = vizFull) { onVizFull(!vizFull) }
                    Text("In audio mode, each song that starts shows the visualizer over the whole screen.", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.height(12.dp))
                    Text("Visualizer presets", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (pack in com.beesonic.tv.viz.PresetPack.entries) {
                            Pill(pack.label, Modifier.remembered("settings", "vizpack-${pack.key}"), active = pack == vizPack) { onVizPack(pack) }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("Visualizer quality", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (quality in com.beesonic.tv.viz.VizQuality.entries) {
                            Pill(quality.label, Modifier.remembered("settings", "vizquality-${quality.key}"), active = quality == vizQuality) { onVizQuality(quality) }
                        }
                    }
                    Text("How fine the picture is. Finer pictures may move less smoothly on a small box.", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.height(12.dp))
                    Pill(if (vizFps) "Frame rate: shown" else "Frame rate: hidden", Modifier.remembered("settings", "vizfps"), active = vizFps) { onVizFps(!vizFps) }
                    Text("Frames a second and milliseconds of work for each, in a corner, to see how this TV copes.", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.height(12.dp))
                }
            } else {
                Text("The visualizer is not available on this TV.", color = Dim, fontSize = 12.sp)
                Spacer(Modifier.height(12.dp))
            }
            Pill(if (cast) "YouTube cast: on" else "YouTube cast: off", Modifier.remembered("settings", "cast"), active = cast) { onCast(!cast) }
            Text("Shows this TV in the cast list of the YouTube and YouTube Music apps.", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Spacer(Modifier.height(12.dp))
            fade?.let { (seconds, onNext) ->
                Pill(if (onNext) "Fade on Next: on" else "Fade on Next: off", Modifier.remembered("settings", "fade"), active = onNext) { onFadeNext(!onNext) }
                Text(
                    if (seconds > 0) "Crossfade is $seconds seconds, for all your devices." else "Crossfade is off. Set its length in the web app, under Settings.",
                    color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(12.dp))
            }
            youtube?.let { on ->
                Pill(if (on) "YouTube: on" else "YouTube: off", Modifier.remembered("settings", "youtube"), active = on) { onYoutube(!on) }
                Text("For all your devices.", color = Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(12.dp))
            }
            if (account.guest) Text("For your library, choose this TV in the device list of BeeSonic on your phone or computer.", color = Dim, fontSize = 12.sp)
            else Pill("Disconnect ${account.user}", Modifier.remembered("settings", "out", first = true), onClick = onLeave)
        }
    }
}

private const val HOME = "home"

private fun source(section: Section) = when (section.kind) { "yt" -> "yt"; "radio" -> "radio"; else -> "lib" }

/** The three sources, as the web and the phone filter them. A guest has no library. */
val Sources = listOf(
    Triple("lib", "Library", Icons.Filled.LibraryMusic),
    Triple("yt", "YouTube", Icons.Filled.SmartDisplay),
    Triple("radio", "Radios", Icons.Filled.Radio),
)

/**
 * Home as the server builds it, laid out like the web's and the phone's: the filters, playlist tiles, the library's
 * song lists side by side, new singles in columns, and rows of cards. [filter] is null for everything.
 */
@Composable
fun HomeScreen(
    sections: List<Section>?, library: Boolean, youtube: Boolean, filter: String?, onFilter: (String?) -> Unit,
    /** The first name to greet; empty for none. */
    who: String,
    /** The YouTube section being read again, if one is. */
    refreshing: String?, onRefresh: (String) -> Unit,
    onCard: (Card) -> Unit, onSong: (Section, Int) -> Unit,
) {
    if (sections == null) {
        Text("Loading…", color = Dim, modifier = Modifier.padding(24.dp))
        return
    }
    val shown = sections.filter { filter == null || source(it) == filter }
    var plList by remember { mutableStateOf<String?>(null) } // fav | added | played | null = favorites when there are some
    val librarySongs = shown.filter { it.kind == "songs" }
    val first = shown.firstOrNull()?.key
    val hour = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
    val greeting = when { hour < 5 -> "Good night"; hour < 12 -> "Good morning"; hour < 18 -> "Good afternoon"; else -> "Good evening" }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 36.dp, end = 36.dp, bottom = 48.dp)) {
        item("filters") {
            Row(Modifier.padding(start = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (who.isNotEmpty()) "$greeting, $who" else greeting, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 14.dp))
                Sources.filter { (library || it.first != "lib") && (youtube || it.first != "yt") }.forEach { (key, label, icon) -> Pill(label, icon = icon, active = filter == key) { onFilter(if (filter == key) null else key) } }
            }
        }
        shown.forEach { sec ->
            when {
                // Favorites (the default when there are some), newest added, or last played.
                sec.kind == "playlists" -> item(sec.key) {
                    val lists = sec.lists
                    val pick = plList ?: if (lists["fav"].orEmpty().isNotEmpty()) "fav" else "added"
                    val tiles = if (lists.isEmpty()) sec.items else lists[pick].orEmpty()
                    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (lists.isNotEmpty()) Row(Modifier.padding(start = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf(Triple("fav", "Favorites", Icons.Filled.Favorite), Triple("added", "Added", Icons.Filled.Add), Triple("played", "Last played", Icons.Filled.History)).forEach { (k, label, icon) ->
                                Pill(label, Modifier.remembered(HOME, "pl:$k"), icon, active = pick == k) { plList = k }
                            }
                        }
                        if (tiles.isEmpty()) Text(
                            when (pick) { "fav" -> "No favorite playlists yet. Open a playlist and choose Add to favorites."; "played" -> "No playlist played yet."; else -> "No playlists yet." },
                            color = Dim, fontSize = 14.sp, modifier = Modifier.padding(6.dp),
                        )
                        tiles.withIndex().chunked(3).forEach { line ->
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                line.forEach { (i, c) ->
                                    Focusable(Modifier.weight(1f).remembered(HOME, "${sec.key}:${c.id}", sec.key == first && i == 0), radius = 8.dp, fill = Panel, scale = 1.03f, onClick = { onCard(c) }) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Art(c.cover, Modifier.size(52.dp))
                                            Text(c.title, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp).weight(1f, fill = false))
                                            if (c.starred) Icon(Icons.Filled.Favorite, "Favorite", tint = Accent, modifier = Modifier.padding(end = 10.dp).size(14.dp))
                                        }
                                    }
                                }
                                repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                sec.kind == "songs" -> if (sec == librarySongs.first()) item("library-songs") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        librarySongs.forEach { column ->
                            Column(Modifier.weight(1f)) {
                                Heading(column.title)
                                column.items.forEachIndexed { i, c ->
                                    SongRow(c.title, c.subtitle, c.cover, Modifier.remembered(HOME, "${column.key}:${c.id}", column.key == first && i == 0)) { onSong(column, i) }
                                }
                            }
                        }
                    }
                }
                sec.key == "singles" -> item(sec.key) {
                    YoutubeHeading(sec, refreshing, onRefresh)
                    sec.items.withIndex().chunked(3).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            line.forEach { (i, c) ->
                                SongRow(c.title, c.subtitle, c.cover, Modifier.weight(1f).remembered(HOME, "${sec.key}:${c.id}", sec.key == first && i == 0)) { onSong(sec, i) }
                            }
                            repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                else -> item(sec.key) {
                    if (sec.kind == "yt") YoutubeHeading(sec, refreshing, onRefresh) else Heading(sec.title)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(6.dp)) {
                        itemsIndexed(sec.items, key = { _, c -> c.id }) { i, c ->
                            Tile(c.title, c.subtitle, c.cover, Modifier.remembered(HOME, "${sec.key}:${c.id}", sec.key == first && i == 0)) { onCard(c) }
                        }
                    }
                }
            }
        }
    }
}

/** A YouTube section is read again as a whole, from beside its title. */
@Composable
private fun YoutubeHeading(section: Section, refreshing: String?, onRefresh: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Heading(section.title)
        Spacer(Modifier.width(12.dp))
        Pill(
            if (refreshing == section.key) "Refreshing…" else "Refresh",
            Modifier.padding(top = 8.dp).remembered(HOME, "refresh:${section.key}"), Icons.Filled.Refresh,
        ) { onRefresh(section.key) }
    }
}

@Composable
fun PlaylistsScreen(playlists: List<Card>?, onOpen: (Card) -> Unit) {
    when {
        playlists == null -> Text("Loading…", color = Dim, modifier = Modifier.padding(24.dp))
        playlists.isEmpty() -> Text("No playlists yet", color = Dim, modifier = Modifier.padding(24.dp))
        else -> LazyVerticalGrid(GridCells.Adaptive(144.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(36.dp, 12.dp, 36.dp, 48.dp)) {
            itemsIndexed(playlists, key = { _, p -> p.id }) { i, p ->
                Tile(p.title, p.subtitle, p.cover, Modifier.remembered("playlists", p.id, i == 0)) { onOpen(p) }
            }
        }
    }
}

/** The songs of a playlist or album, from the library or from YouTube. Opens at the top, on Play. */
@Composable
fun TracksScreen(
    screen: String, card: Card, songs: List<Song>?, error: String?,
    /** Null when it cannot be a favorite (not a playlist, or not loaded yet). */
    favorite: Boolean?, onFavorite: () -> Unit,
    onPlay: (index: Int, shuffle: Boolean) -> Unit,
) {
    Row(Modifier.fillMaxSize().padding(start = 48.dp, end = 36.dp, top = 12.dp)) {
        Column(Modifier.width(220.dp)) {
            Art(card.cover, Modifier.size(220.dp).clip(RoundedCornerShape(10.dp)))
            Text(card.title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
            Text(songs?.let { "${it.size} songs" } ?: "Loading…", color = Dim, fontSize = 13.sp)
            error?.let { Text(it, color = Color(0xFFF87171), fontSize = 13.sp) }
            if (!songs.isNullOrEmpty()) Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Play", Modifier.remembered(screen, "play", first = true), Icons.Filled.PlayArrow) { onPlay(0, false) }
                Pill("Shuffle", Modifier.remembered(screen, "shuffle"), Icons.Filled.Shuffle) { onPlay(0, true) }
            }
            if (favorite != null) Pill(if (favorite) "Favorite" else "Add to favorites", Modifier.padding(top = 10.dp).remembered(screen, "fav"),
                if (favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, active = favorite, onClick = onFavorite)
        }
        Spacer(Modifier.width(24.dp))
        LazyColumn(Modifier.weight(1f).fillMaxSize(), contentPadding = PaddingValues(8.dp, 0.dp, 8.dp, 48.dp)) {
            itemsIndexed(songs.orEmpty(), key = { i, s -> "$i:${s.songId}:${s.videoId}" }) { i, s ->
                SongRow(s.title, s.artist, s.cover, Modifier.remembered(screen, "song:$i")) { onPlay(i, false) }
            }
        }
    }
}
