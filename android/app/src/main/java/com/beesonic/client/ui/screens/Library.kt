package com.beesonic.client.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beesonic.client.data.AlbumItem
import com.beesonic.client.data.ArtistItem
import com.beesonic.client.data.PlaylistItem
import com.beesonic.client.data.Track
import com.beesonic.client.ui.C
import com.beesonic.client.ui.LocalUi
import com.beesonic.client.ui.components.AlbumCard
import com.beesonic.client.ui.components.ArtistCard
import com.beesonic.client.ui.components.Cover
import com.beesonic.client.ui.components.PlaylistCard
import com.beesonic.client.ui.components.TrackRow
import com.beesonic.client.ui.components.app
import com.beesonic.client.ui.playTracks

private const val OFFLINE_PAGE_SIZE = 200

@Composable
fun LibraryScreen(nav: (String) -> Unit) {
    val a = app(); val ui = LocalUi.current
    // one scroll position per list; tapping Library again scrolls the visible one to the top
    val plState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("library", plState)
    val alState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(); com.beesonic.client.ui.ScrollTopOnReselect("library", alState)
    val arState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("library", arState)
    val lkState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("library", lkState)
    val dlState = androidx.compose.foundation.lazy.rememberLazyListState(); com.beesonic.client.ui.ScrollTopOnReselect("library", dlState)
    val st by a.connect.state.collectAsStateWithLifecycle()
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    val catalog by a.api.catalog.collectAsStateWithLifecycle()
    val pins by a.offline.playlists.collectAsStateWithLifecycle()
    var tab by remember { mutableStateOf("Playlists") }
    var playlists by remember { mutableStateOf<List<PlaylistItem>?>(null) }
    var albums by remember { mutableStateOf<List<AlbumItem>?>(null) }
    var artists by remember { mutableStateOf<List<ArtistItem>?>(null) }
    var liked by remember { mutableStateOf<List<Track>?>(null) }
    var sort by remember { mutableStateOf("Added") }
    var sortMenu by remember { mutableStateOf(false) }
    val tabs = if (offline) listOf("Songs", "Playlists", "Albums", "Artists", "Liked") else listOf("Playlists", "Albums", "Artists", "Liked", "Downloads")
    val currentTab = tab.takeIf { it in tabs } ?: tabs.first()
    var page by remember(catalog, currentTab, offline) { mutableStateOf(0) }
    var more by remember(catalog, currentTab, offline) { mutableStateOf(false) }
    var localSongs by remember(catalog, currentTab, offline) { mutableStateOf(emptyList<Track>()) }
    var localAlbums by remember(catalog, currentTab, offline) { mutableStateOf(emptyList<AlbumItem>()) }
    var localArtists by remember(catalog, currentTab, offline) { mutableStateOf(emptyList<ArtistItem>()) }
    var localPlaylists by remember(catalog, currentTab, offline) { mutableStateOf(emptyList<PlaylistItem>()) }
    LaunchedEffect(catalog, currentTab, offline, page) {
        val snapshot = catalog?.takeIf { offline } ?: return@LaunchedEffect
        val offset = page * OFFLINE_PAGE_SIZE
        more = false
        when (currentTab) {
            "Songs", "Liked" -> {
                val next = if (currentTab == "Songs") snapshot.songs(offset, OFFLINE_PAGE_SIZE) else snapshot.liked(offset, OFFLINE_PAGE_SIZE)
                localSongs += next
                more = next.size == OFFLINE_PAGE_SIZE
            }
            "Albums" -> {
                val next = snapshot.albums(offset, OFFLINE_PAGE_SIZE)
                localAlbums += next
                more = next.size == OFFLINE_PAGE_SIZE
            }
            "Artists" -> {
                val next = snapshot.artists(offset, OFFLINE_PAGE_SIZE)
                localArtists += next
                more = next.size == OFFLINE_PAGE_SIZE
            }
            "Playlists" -> localPlaylists = snapshot.playlists()
        }
    }
    val loadedPageSize = localSongs.size + localAlbums.size + localArtists.size
    val canLoadMore = more && loadedPageSize == (page + 1) * OFFLINE_PAGE_SIZE
    val ver by a.api.changes.collectAsStateWithLifecycle()
    LaunchedEffect(currentTab, ver, offline) {
        if (offline) return@LaunchedEffect
        runCatching {
            when (currentTab) {
                "Playlists" -> playlists = a.api.playlists()
                "Albums" -> albums = a.api.albumList("alphabeticalByName", 500)
                "Artists" -> artists = a.api.artists()
                "Liked" -> liked = a.api.starredSongs()
            }
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Text("Your Library", style = MaterialTheme.typography.headlineMedium, color = C.text, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tabs) { t ->
                FilterChip(selected = currentTab == t, onClick = { tab = t }, label = { Text(t) }, shape = CircleShape,
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = C.accent, selectedLabelColor = androidx.compose.ui.graphics.Color.White, containerColor = C.surface2, labelColor = C.text),
                    border = null)
            }
        }
        if (offline && catalog == null && currentTab != "Songs" && (currentTab != "Playlists" || pins.isEmpty())) {
            Text("Connect to sync this part of your library", color = C.muted, modifier = Modifier.padding(16.dp))
            return@Column
        }
        when (currentTab) {
            "Playlists" -> {
                Row(Modifier.padding(start = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { sortMenu = true }) { Icon(Icons.Filled.SwapVert, "Sort", tint = C.muted) }
                    Text(sort, color = C.muted, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clickable { sortMenu = true })
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        listOf("Added", "Updated", "A–Z", "Most songs").forEach { s -> DropdownMenuItem(text = { Text(s) }, onClick = { sort = s; sortMenu = false }) }
                    }
                }
                val list = (if (!offline) playlists.orEmpty() else if (catalog != null) localPlaylists
                    else pins.keys.mapNotNull { a.offline.pinnedPlaylist(it)?.playlist }).let { l ->
                    when (sort) { "Updated" -> l.sortedByDescending { it.changed }; "A–Z" -> l.sortedBy { it.name.lowercase() }; "Most songs" -> l.sortedByDescending { it.songCount }; else -> l.sortedByDescending { it.created } }
                }
                LazyColumn(state = plState, contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(list) { p ->
                        Row(Modifier.fillMaxWidth().clickable { nav("playlist/${p.id}") }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Cover("pl_${p.id}", 160, Modifier.size(60.dp))
                            Spacer(Modifier.width(14.dp))
                            Column {
                                Text(p.name, color = C.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                                Text("Playlist · ${p.songCount} songs · ${p.owner}", color = C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            }
                        }
                    }
                }
            }
            "Albums" -> LazyVerticalGrid(GridCells.Fixed(2), state = alState, contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                gridItems(if (offline) localAlbums else albums.orEmpty()) { AlbumCard(it, { nav("album/${it.id}") }, width = 160.dp) }
                if (canLoadMore) item(span = { GridItemSpan(maxLineSpan) }) { LoadCatalogPage(page) { page++ } }
            }
            "Artists" -> LazyColumn(state = arState, contentPadding = PaddingValues(bottom = 24.dp)) {
                items(if (offline) localArtists else artists.orEmpty()) { ar ->
                    Row(Modifier.fillMaxWidth().clickable { nav("artist/${ar.id}") }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover("ar_${ar.id}", 160, Modifier.size(56.dp), CircleShape)
                        Spacer(Modifier.width(14.dp))
                        Column { Text(ar.name, color = C.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1); Text("Artist", color = C.muted, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                if (canLoadMore) item { LoadCatalogPage(page) { page++ } }
            }
            "Downloads" -> DownloadsList(dlState)
            "Songs" -> {
                val saved by a.offline.entries.collectAsStateWithLifecycle()
                val songs = if (catalog != null) localSongs else remember(saved) { saved.values.map { it.track }.sortedBy { it.title.lowercase() } }
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(songs.size) { i ->
                        val t = songs[i]
                        TrackRow(t, st?.track?.id == t.id, st?.playing == true, { a.playTracks(listOf(t), 0, src = "Library") }, { ui.menuTrack = t })
                    }
                    if (canLoadMore) item { LoadCatalogPage(page) { page++ } }
                }
            }
            else -> LazyColumn(state = lkState, contentPadding = PaddingValues(bottom = 24.dp)) {
                val l = if (offline) localSongs else liked.orEmpty()
                items(l.size) { i ->
                    val t = l[i]
                    TrackRow(t, st?.track?.id == t.id, st?.playing == true, { a.playTracks(listOf(t), 0, src = "Liked songs") }, { ui.menuTrack = t })
                }
                if (canLoadMore) item { LoadCatalogPage(page) { page++ } }
            }
        }
    }
}

@Composable
private fun LoadCatalogPage(page: Int, load: () -> Unit) {
    LaunchedEffect(page) { load() }
    androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
}
