package com.beesonic.client.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Edit
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.launch
import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beesonic.client.data.HomeItem
import com.beesonic.client.data.Track
import com.beesonic.client.ui.components.TrackRow
import com.beesonic.client.ui.playTracks
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beesonic.client.data.HomeSection
import com.beesonic.client.ui.C
import com.beesonic.client.ui.components.Cover
import com.beesonic.client.ui.components.RemoteCover
import com.beesonic.client.ui.components.SectionTitle
import com.beesonic.client.ui.components.SquareCard
import com.beesonic.client.ui.components.app
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.History
import java.util.Calendar

private fun savedHome(store: com.beesonic.client.data.OfflineStore): List<HomeSection> {
    val saved = store.entries.value
    fun section(key: String, title: String, tracks: List<Track>) = HomeSection(key, title, "songs",
        tracks.map { HomeItem("song", "${it.id}", it.title, it.artist, "") })
    val lists = store.playlists.value.map { (id, p) -> section("saved-pl-$id", p.name, p.ids.mapNotNull { saved[it]?.track }) }
    val recent = section("saved-recent", "On this phone", saved.values.sortedByDescending { it.lastUsed }.take(50).map { it.track })
    return (lists + recent).filter { it.items.isNotEmpty() }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(nav: (String) -> Unit) {
    val a = app()
    var sections by remember { mutableStateOf<List<HomeSection>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val ui = com.beesonic.client.ui.LocalUi.current
    val st by a.connect.state.collectAsStateWithLifecycle()
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    var refreshing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf<String?>(null) } // lib | yt | radio | null = everything
    var plList by remember { mutableStateOf<String?>(null) } // fav | added | played | null = favorites when there are some
    suspend fun reload() {
        runCatching { sections = a.api.home() }
        // Offline with no Home ever seen: made again from what is saved on the phone.
        if (offline && sections.isEmpty()) sections = savedHome(a.offline)
    }
    val ver by a.api.changes.collectAsStateWithLifecycle()
    LaunchedEffect(ver, offline) { if (!offline || sections.isEmpty()) reload() }
    LaunchedEffect(offline) { if (!offline) runCatching { a.api.refreshProfile() } }
    val avVer by a.api.avatarVer.collectAsStateWithLifecycle()
    var first by remember(avVer) { mutableStateOf(a.prefs.firstName) }
    LaunchedEffect(sections) { first = a.prefs.firstName }
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val greeting = when { hour < 5 -> "Good night"; hour < 12 -> "Good morning"; hour < 18 -> "Good afternoon"; else -> "Good evening" }

    // Filtering and the track lists are worked out once per data change, not on every frame of a scroll.
    val shown = remember(sections, filter) {
        sections.filter { sec -> filter == null || filter == when (sec.kind) { "yt" -> "yt"; "radio" -> "radio"; else -> "lib" } }
            .map { sec -> sec to if (sec.kind == "songs") sec.items.map { Track(it.id.toLongOrNull() ?: 0L, it.title, it.subtitle, "", 0L) } else emptyList() }
    }
    val homeList = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("home", homeList)
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = {
            if (!refreshing && !offline) {
                refreshing = true
                scope.launch {
                    try {
                        sections = a.api.home(refresh = true)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ui.message = "Couldn’t refresh Home"
                    } finally {
                        refreshing = false
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
    ) {
        LazyColumn(Modifier.fillMaxSize(), state = homeList, contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (first.isNotBlank()) "$greeting, $first" else greeting, style = MaterialTheme.typography.headlineMedium, color = C.text, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    com.beesonic.client.ui.components.Avatar(a.prefs.user, 32.dp, Modifier.clickable { nav("settings") })
                    IconButton(onClick = { nav("settings") }) { Icon(Icons.Filled.Settings, "Settings", tint = C.muted) }
                }
            }
            item("pills") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(Triple("lib", "Library", Icons.Filled.LibraryMusic), Triple("yt", "YouTube", Icons.Filled.SmartDisplay), Triple("radio", "Radios", Icons.Filled.Radio)).filter { st?.noYoutube != true || it.first != "yt" }.forEach { (k, label, icon) ->
                        androidx.compose.material3.FilterChip(
                            selected = filter == k, onClick = { filter = if (filter == k) null else k }, modifier = Modifier.weight(1f),
                            label = { Text(label, fontSize = 12.sp, maxLines = 1, softWrap = false) }, leadingIcon = { Icon(icon, null, Modifier.size(16.dp)) },
                            colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = C.accent, selectedLabelColor = Color.White, selectedLeadingIconColor = Color.White, labelColor = C.muted, iconColor = C.muted),
                        )
                    }
                }
            }
            shown.forEach { (sec, tracks) ->
                // New YouTube singles are single songs: rows, like the library's, not cards.
                // A YouTube section is refreshed as a whole, from its title.
                val ytTitle: @Composable () -> Unit = {
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionTitle(sec.title, Modifier.weight(1f))
                        if (!offline) IconButton({
                            if (busy == null) {
                                busy = sec.key
                                scope.launch {
                                    runCatching { a.api.ytRefreshSection(sec.key) }.onFailure { ui.message = it.message }
                                    reload()
                                    busy = null
                                }
                            }
                        }, Modifier.padding(end = 8.dp), enabled = busy == null) {
                            if (busy == sec.key) androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), color = C.muted, strokeWidth = 2.dp)
                            else Icon(Icons.Filled.Refresh, "Refresh ${sec.title}", tint = C.muted, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                if (sec.key == "singles") {
                    item(sec.key) { ytTitle() }
                    items(sec.items, key = { "${sec.key}:${it.id}" }, contentType = { "single" }) { s ->
                        SingleRow(s) { scope.launch { runCatching { a.api.ytPlayPlaylist(s.id, 0) }.onSuccess { r -> a.connect.playQueue(r.ids, r.index, false, r.name, playlist = true) }.onFailure { e -> ui.message = e.message } } }
                    }
                } else when (sec.kind) {
                    // Spotify-style quick tiles: 2 columns of compact playlist shortcuts.
                    // Favorites (the default when there are some), newest added, or last played. A long press stars.
                    "playlists" -> item(sec.key) {
                        val lists = sec.lists
                        val pick = plList ?: if (lists["fav"].orEmpty().isNotEmpty()) "fav" else "added"
                        val tiles = if (lists.isEmpty()) sec.items else lists[pick].orEmpty()
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (lists.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(Triple("fav", "Favorites", Icons.Filled.Favorite), Triple("added", "Added", Icons.Filled.Add), Triple("played", "Last played", Icons.Filled.History)).forEach { (k, label, icon) ->
                                    androidx.compose.material3.FilterChip(
                                        selected = pick == k, onClick = { plList = k },
                                        label = { Text(label, fontSize = 12.sp, maxLines = 1, softWrap = false) }, leadingIcon = { Icon(icon, null, Modifier.size(16.dp)) },
                                        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = C.accent.copy(alpha = 0.25f), selectedLabelColor = C.text, selectedLeadingIconColor = C.text, labelColor = C.muted, iconColor = C.muted),
                                    )
                                }
                            }
                            if (tiles.isEmpty()) Text(
                                when (pick) { "fav" -> "No favorite playlists yet. Long-press a playlist, or tap the heart on its page."; "played" -> "No playlist played yet."; else -> "No playlists yet." },
                                color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                            )
                            tiles.chunked(2).forEach { pair ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    pair.forEach { p ->
                                        QuickTile(p, Modifier.weight(1f), onLongClick = if (offline || lists.isEmpty()) null else ({
                                            val on = !p.starred
                                            scope.launch {
                                                runCatching { a.api.starPlaylist(p.id.toLong(), on) }
                                                    .onSuccess { ui.message = if (on) "Added ${p.title} to favorites" else "Removed ${p.title} from favorites"; reload() }
                                                    .onFailure { ui.message = it.message }
                                            }
                                        })) { nav("playlist/${p.id}") }
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    "songs" -> {
                        item(sec.key) { SectionTitle(sec.title, Modifier.padding(top = 12.dp)) }
                        items(tracks.size, key = { i -> "${sec.key}:$i:${tracks[i].id}" }, contentType = { "track" }) { i ->
                            val t = tracks[i]
                            TrackRow(t, st?.track?.id == t.id, st?.playing == true, { a.playTracks(listOf(t), 0, src = sec.title) }, { ui.menuTrack = t })
                        }
                    }
                    else -> item(sec.key) {
                        if (sec.kind == "yt") ytTitle() else SectionTitle(sec.title, Modifier.padding(top = 12.dp))
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(sec.items, key = { it.id }) { it2 ->
                                if (it2.kind == "radio") RadioCard(it2, a.api.absUrl(it2.cover), { it2.id.removePrefix("saved-").toLongOrNull()?.let { rid -> ui.radioEdit = rid } }) { scope.launch { runCatching { a.api.radioPlay(it2.id) }.onSuccess { r -> a.connect.playQueue(r.ids, r.index, false, r.name) }.onFailure { e -> ui.message = e.message } } }
                                else if (it2.kind == "yt") YtCard(it2) { nav("ytpl/" + Uri.encode(it2.id)) }
                                else SquareCard(it2.cover, it2.title, it2.subtitle, { nav("album/${it2.id}") })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RadioCard(it: HomeItem, cover: String, onEdit: () -> Unit, onClick: () -> Unit) {
    Column(Modifier.width(150.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(bottom = 4.dp)) {
        Box(Modifier.size(150.dp).clip(RoundedCornerShape(8.dp)).background(C.surface2), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Radio, null, tint = C.muted, modifier = Modifier.size(48.dp))
            if (cover.isNotEmpty()) coil.compose.AsyncImage(model = cover, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Fit, modifier = Modifier.size(150.dp).padding(12.dp))
            IconButton(onEdit, Modifier.align(Alignment.TopEnd).padding(4.dp).size(32.dp).background(Color.Black.copy(.55f), androidx.compose.foundation.shape.CircleShape)) {
                Icon(Icons.Filled.Edit, "Edit radio", tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(it.title, color = C.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (it.subtitle.isNotEmpty()) Text(it.subtitle, color = C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SingleRow(s: HomeItem, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RemoteCover(s.cover, Modifier.size(48.dp), RoundedCornerShape(6.dp))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(s.title, color = C.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (s.subtitle.isNotEmpty()) Text(s.subtitle, color = C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun YtCard(it: HomeItem, onClick: () -> Unit) {
    Column(Modifier.width(150.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(bottom = 4.dp)) {
        RemoteCover(it.cover, Modifier.size(150.dp), RoundedCornerShape(8.dp))
        Spacer(Modifier.height(8.dp))
        Text(it.title, color = C.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (it.subtitle.isNotEmpty()) Text(it.subtitle, color = C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun QuickTile(p: HomeItem, modifier: Modifier, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(modifier.height(56.dp).clip(RoundedCornerShape(6.dp)).background(C.surface2).combinedClickable(onClick = onClick, onLongClick = onLongClick), verticalAlignment = Alignment.CenterVertically) {
        Cover(p.cover, 128, Modifier.size(56.dp), RoundedCornerShape(0.dp))
        Text(p.title, color = C.text, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp, end = if (p.starred) 4.dp else 10.dp).weight(1f))
        if (p.starred) Icon(Icons.Filled.Favorite, "Favorite", tint = C.accentLight, modifier = Modifier.padding(end = 8.dp).size(14.dp))
    }
}
