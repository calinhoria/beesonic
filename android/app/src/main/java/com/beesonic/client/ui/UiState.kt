package com.beesonic.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import com.beesonic.client.BeeSonicApp
import com.beesonic.client.data.Track
import kotlinx.coroutines.delay

/** App-wide transient UI state (sheets, full-screen player). */
class UiState {
    var nowPlaying by mutableStateOf(false)
    var queue by mutableStateOf(false)
    var devices by mutableStateOf(false)
    var menuTrack by mutableStateOf<Track?>(null)
    /** Set when the song menu was opened from the queue: (song id, queue position), for "Remove from queue". */
    var menuQueue by mutableStateOf<Pair<Long, Int>?>(null)
    var pickerTrack by mutableStateOf<Track?>(null)
    /** Saved radio station being edited (its id), or null. */
    var radioEdit by mutableStateOf<Long?>(null)
    var navigate: ((String) -> Unit)? = null
    /** Bumped when the tab you are already on is tapped again while on its main screen: that screen scrolls to the top. */
    var reselect by mutableStateOf(0)
    var reselectTab = ""
    var message by mutableStateOf<String?>(null)
    val likes = androidx.compose.runtime.mutableStateMapOf<Long, Boolean>()
}

val LocalUi = compositionLocalOf { UiState() }

fun BeeSonicApp.playTracks(list: List<Track>, index: Int, shuffle: Boolean = false, src: String = "", ref: String = "", playlist: Boolean = ref.startsWith("playlist:")) {
    if (list.isEmpty()) return
    val playable = if (connect.offline.value) list.filter { offline.has(it.id) } else list
    if (playable.isEmpty()) return
    val start = if (shuffle) playable.indices.random() else if (playable === list) index
    else playable.indexOfFirst { it.id == list.getOrNull(index)?.id }.coerceAtLeast(0)
    connect.playQueue(playable.map { it.id }, start, shuffle, src, ref = ref, playlist = playlist)
}

/** Playback position in ms, ticking ~4×/s, interpolated from the server clock. */
@Composable
fun rememberPositionMs(app: BeeSonicApp): androidx.compose.runtime.State<Long> =
    produceState(0L) { while (true) { value = app.connect.positionMs(); delay(250) } }

/** Scrolls this list to the top when its tab ("home", "search", "library") is tapped again. */
@Composable
fun ScrollTopOnReselect(tab: String, state: androidx.compose.foundation.lazy.LazyListState) {
    val ui = LocalUi.current
    val start = androidx.compose.runtime.remember { ui.reselect }
    androidx.compose.runtime.LaunchedEffect(ui.reselect) { if (ui.reselect != start && ui.reselectTab == tab) state.animateScrollToItem(0) }
}

@Composable
fun ScrollTopOnReselect(tab: String, state: androidx.compose.foundation.lazy.grid.LazyGridState) {
    val ui = LocalUi.current
    val start = androidx.compose.runtime.remember { ui.reselect }
    androidx.compose.runtime.LaunchedEffect(ui.reselect) { if (ui.reselect != start && ui.reselectTab == tab) state.animateScrollToItem(0) }
}
