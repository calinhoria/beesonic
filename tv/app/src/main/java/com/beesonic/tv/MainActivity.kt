package com.beesonic.tv

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.produceState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beesonic.tv.data.Account
import com.beesonic.tv.data.Api
import com.beesonic.tv.data.Card
import com.beesonic.tv.data.LanServer
import com.beesonic.tv.data.Section
import com.beesonic.tv.data.Song
import com.beesonic.tv.data.TvSettings
import com.beesonic.tv.data.Weather
import com.beesonic.tv.data.guestAccount
import com.beesonic.tv.ui.Accent
import com.beesonic.tv.ui.Bg
import com.beesonic.tv.ui.CoverBackdrop
import com.beesonic.tv.ui.IdleAccent
import com.beesonic.tv.ui.rememberCoverAccent
import com.beesonic.tv.ui.FocusMemory
import com.beesonic.tv.ui.HomeScreen
import com.beesonic.tv.ui.LocalTemperature
import com.beesonic.tv.ui.Pill
import com.beesonic.tv.ui.PlayerScreen
import com.beesonic.tv.ui.NowPlayingPill
import com.beesonic.tv.ui.PlaylistsScreen
import com.beesonic.tv.ui.SearchActions
import com.beesonic.tv.ui.SearchScreen
import com.beesonic.tv.ui.SearchState
import com.beesonic.tv.ui.SettingsScreen
import com.beesonic.tv.ui.SetupHelp
import com.beesonic.tv.ui.SetupScreen
import com.beesonic.tv.ui.TracksScreen
import com.beesonic.tv.ui.serverAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed class Screen(val key: String) {
    data object Home : Screen("home")
    data object Playlists : Screen("playlists")
    data object Search : Screen("search")
    data object Playing : Screen("player")
    data object Settings : Screen("settings")
    data class Tracks(val card: Card) : Screen("tracks:${card.kind}:${card.id}")
    data class Artist(val card: Card) : Screen("artist:${card.id}")
}

class MainActivity : ComponentActivity() {
    private val app get() = application as BeeSonicApp
    private val prefs get() = app.prefs
    private val player get() = app.player
    private val connect get() = app.connect
    private var api: Api? get() = app.api
        set(value) { app.api = value }
    private val account: Account get() = app.account
    private var deviceName: String get() = app.deviceName
        set(value) { app.deviceName = value }
    private var city by mutableStateOf("")
    /** Goes up when the home screen's card or the notification asks for the player. */
    private var showPlayer by mutableStateOf(0)

    private val client get() = api!!

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        city = prefs.getString("city", "") ?: ""
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_PLAYING, false)) showPlayer++
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = IdleAccent, background = Bg)) {
                // Asked again every half hour, sooner while it cannot be had.
                val temperature by produceState<Int?>(null, city) {
                    value = null
                    while (true) {
                        val now = Weather.temperature(city)
                        if (now != null) value = now
                        delay(if (now != null) 30 * 60_000L else 60_000L)
                    }
                }
                CompositionLocalProvider(LocalTemperature provides temperature) {
                    Box(Modifier.fillMaxSize().background(Bg)) { App() }
                }
            }
        }
    }

    /** Moves to a server that answers; null when it does, otherwise why not. */
    private suspend fun connectTo(server: String): String? {
        if (server == account.server && app.signedIn) return null
        val guest = try {
            guestAccount(server)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return e.message ?: "Cannot reach $server"
        }
        app.use(guest)
        return null
    }

    /** From the settings page. */
    private suspend fun save(wanted: TvSettings): String? = withContext(Dispatchers.Main) {
        val server = serverAddress(wanted.server)
        deviceName = wanted.name.ifEmpty { app.defaultName() }
        city = wanted.city
        prefs.edit().putString("name", deviceName).putString("city", city).apply()
        val problem = if (server.isEmpty()) null else connectTo(server)
        app.connectNow()
        problem
    }

    /** The remote's play, pause and skip keys work on every screen. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val action: (() -> Unit)? = when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> player::toggle
            KeyEvent.KEYCODE_MEDIA_PLAY -> player::resume
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> player::pause
            KeyEvent.KEYCODE_MEDIA_NEXT -> player::next
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> player::previous
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { { player.seekBy(10_000) } }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { { player.seekBy(-10_000) } }
            else -> null
        }
        if (action == null) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) action()
        return true
    }

    // The music goes on, and the TV stays one of the user's devices, when the app leaves the screen.
    override fun onStart() {
        super.onStart()
        app.connectNow()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_PLAYING, false)) showPlayer++
    }

    @Composable
    private fun App() {
        val scope = rememberCoroutineScope()
        var signingIn by remember { mutableStateOf(false) }
        var loginError by remember { mutableStateOf<String?>(null) }

        // The settings page listens for as long as the app is open.
        var pin by remember { mutableStateOf("") }
        var lan by remember { mutableStateOf<LanServer?>(null) }
        DisposableEffect(Unit) {
            val server = LanServer.start(
                current = { TvSettings(deviceName, account.server, city) },
                save = ::save,
                onPin = { pin = it },
            )
            lan = server
            pin = server?.pin.orEmpty()
            onDispose { server?.close() }
        }
        val setup: @Composable () -> Unit = { SetupHelp(lan?.address, pin) }

        if (!app.signedIn) {
            SetupScreen(account.server, loginError ?: app.problem, signingIn, setup) { server ->
                signingIn = true
                loginError = null
                scope.launch {
                    loginError = connectTo(server)
                    signingIn = false
                }
            }
            return
        }

        val stack = remember { mutableStateListOf<Screen>(Screen.Home) }
        val screen = stack.last()
        val holder = rememberSaveableStateHolder()
        val queue by player.queue.collectAsState()
        val connected by connect.connected.collectAsState()
        var message by remember { mutableStateOf<String?>(null) }
        val shared by connect.state.collectAsState()
        val fade = shared?.let { it.fade to it.fadeNext }
        // Everything shown belongs to the account: another one starts empty.
        var home by remember(client) { mutableStateOf<List<Section>?>(null) }
        var playlists by remember(client) { mutableStateOf<List<Card>?>(null) }
        val tracks = remember(client) { mutableStateMapOf<String, List<Song>>() }
        val albums = remember(client) { mutableStateMapOf<String, List<Card>>() }
        val trackErrors = remember(client) { mutableStateMapOf<String, String>() }
        val guest = account.guest
        val search = remember(client) { SearchState(if (guest) "yt" else "lib") }
        var filter by remember(client) { mutableStateOf<String?>(null) }
        var refreshing by remember(client) { mutableStateOf<String?>(null) }
        var videoOn by remember { mutableStateOf(prefs.getBoolean("video", false)) }
        var videoHeight by remember { mutableStateOf(com.beesonic.tv.youtube.Youtube.maxHeight) }
        var castOn by remember { mutableStateOf(app.castEnabled) }
        var starting by remember { mutableStateOf<Job?>(null) }

        LaunchedEffect(message) { if (message != null) { delay(4000); message = null } }
        LaunchedEffect(queue.playing && queue.here) {
            // No screensaver over a party.
            if (queue.playing && queue.here) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        fun failure(e: Exception) {
            if (e is CancellationException) throw e
            message = e.message ?: "The server did not answer"
        }

        fun push(next: Screen) {
            if (stack.last() != next) stack.add(next)
        }

        fun pop() {
            val gone = stack.removeAt(stack.lastIndex)
            if (gone is Screen.Tracks || gone is Screen.Artist) {
                // Forgotten, so it opens at the top next time.
                holder.removeState(gone.key)
                FocusMemory.forget(gone.key)
                tracks.remove(gone.key)
                albums.remove(gone.key)
                trackErrors.remove(gone.key)
            }
        }

        fun tab(target: Screen) {
            while (stack.size > 1) pop()
            if (target != Screen.Home) push(target)
        }

        /** Starting music goes to the full player. A second press replaces the first. */
        fun start(work: suspend () -> Unit) {
            starting?.cancel()
            message = "Starting…"
            starting = scope.launch {
                try {
                    work()
                    message = null
                    push(Screen.Playing)
                } catch (e: Exception) {
                    failure(e)
                }
            }
        }

        suspend fun songsOf(card: Card): List<Song> = when (card.kind) {
            "playlist" -> client.playlist(card.id)
            "album" -> client.album(card.id)
            else -> client.youtubePlaylist(card.id)
        }.second

        fun playCard(card: Card, shuffle: Boolean) = start {
            if (card.kind == "yt") player.playYoutubeList(card.title, card.id, shuffle = shuffle)
            else player.play(card.title, songsOf(card), 0, shuffle)
        }

        fun open(card: Card) {
            when (card.kind) {
                "radio" -> start { player.playRadio(card.id) }
                "artist" -> push(Screen.Artist(card))
                else -> push(Screen.Tracks(card))
            }
        }

        // What was open belonged to whoever was here before.
        var owner by remember { mutableStateOf(account.user) }
        LaunchedEffect(account.user) {
            if (owner != account.user) {
                owner = account.user
                stack.removeAll { it != Screen.Home && it != Screen.Playing && it != Screen.Settings }
                playlists = null
            }
        }

        // Back goes between Home and Now Playing; deeper screens go up one first. With nothing queued, Back on Home
        // leaves the app.
        BackHandler(enabled = stack.size > 1 || queue.current != null) {
            when {
                screen == Screen.Playing -> tab(Screen.Home)
                stack.size > 1 -> pop()
                else -> push(Screen.Playing)
            }
        }

        fun refresh(section: String) {
            if (refreshing != null) return
            refreshing = section
            scope.launch {
                try {
                    client.refreshSection(section)
                    home = client.freshHome()
                } catch (e: Exception) {
                    failure(e)
                } finally {
                    refreshing = null
                }
            }
        }

        LaunchedEffect(showPlayer) { if (showPlayer > 0) push(Screen.Playing) }

        // Music sent here from another device shows itself, as music chosen with the remote does.
        LaunchedEffect(Unit) {
            var heard = 0L
            connect.state.collect { s ->
                val now = if (s != null && s.active == connect.deviceId && s.playing) s.trackId else 0L
                if (now != 0L && now != heard && s?.by != connect.deviceId) push(Screen.Playing)
                heard = now
            }
        }

        // Home comes from the TV's cache; it is asked for again only when the server says something changed.
        val changes by connect.changes.collectAsState()
        LaunchedEffect(client, changes) {
            if (home == null) home = client.cachedHome()
            if (home != null && !connected) return@LaunchedEffect
            // A scan or a download reports many changes in a row.
            delay(500)
            try { home = client.freshHome() } catch (e: Exception) { failure(e); if (home == null) home = emptyList() }
        }

        // The cover of what plays gives the interface its highlight colour, and Home and Now Playing their background.
        val cover = queue.current?.cover.orEmpty()
        val picked = rememberCoverAccent(cover)
        LaunchedEffect(picked, cover.isEmpty()) {
            snapshotFlow { picked.value }.collect { Accent = if (cover.isEmpty()) IdleAccent else it }
        }
        if (cover.isNotEmpty() && (screen == Screen.Home || screen == Screen.Playing)) CoverBackdrop(cover)

        Column(Modifier.fillMaxSize()) {
            if (screen != Screen.Playing) Row(
                Modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Pill("Home", icon = Icons.Filled.Home, active = screen == Screen.Home) { tab(Screen.Home) }
                if (!guest) Pill("Playlists", icon = Icons.Filled.QueueMusic, active = screen == Screen.Playlists) { tab(Screen.Playlists) }
                Pill("Search", icon = Icons.Filled.Search, active = screen == Screen.Search) { tab(Screen.Search) }
                queue.current?.let { song ->
                    NowPlayingPill(
                        song.title, song.artist, song.cover,
                        { player.duration().let { if (it > 0) (player.position().toFloat() / it).coerceIn(0f, 1f) else 0f } },
                    ) { push(Screen.Playing) }
                }
                Spacer(Modifier.weight(1f))
                (message ?: if (connected) null else "Reconnecting…")?.let { Text(it, color = Color(0xFFFBBF24), fontSize = 13.sp, maxLines = 1) }
                if (!guest) Text(account.user, color = Color(0xFFA1A1AA), fontSize = 13.sp, maxLines = 1)
                Pill("Settings", icon = Icons.Filled.Settings, active = screen == Screen.Settings) { tab(Screen.Settings) }
            }
            holder.SaveableStateProvider(screen.key) {
                when (screen) {
                    Screen.Home -> HomeScreen(home, !guest, filter, { filter = it }, refreshing, ::refresh, ::open) { section, index ->
                        val item = section.items[index]
                        if (section.key == "singles") start { player.playYoutubeList(item.title, item.id) }
                        else start { player.play(section.title, section.items.map { Song(it.title, it.subtitle, it.cover, songId = it.id.toLongOrNull() ?: 0) }, index) }
                    }
                    Screen.Playlists -> {
                        LaunchedEffect(Unit) { try { playlists = client.playlists() } catch (e: Exception) { failure(e) } }
                        PlaylistsScreen(playlists, ::open)
                    }
                    Screen.Search -> SearchScreen(
                        search, client, !guest,
                        SearchActions(song = { s -> start { player.play(s.title, listOf(s)) } }, open = ::open, play = ::playCard),
                    )
                    Screen.Settings -> SettingsScreen(deviceName, city, account, connected, fade, { connect.command("fade") { put("on", it) } }, videoHeight, {
                        videoHeight = it
                        com.beesonic.tv.youtube.Youtube.maxHeight = it
                        prefs.edit().putInt("videoHeight", it).apply()
                    }, castOn, { castOn = it; app.castEnabled = it }, setup) { app.leaveAccount() }
                    is Screen.Artist -> {
                        LaunchedEffect(screen.key) { try { albums[screen.key] = client.artistAlbums(screen.card.id) } catch (e: Exception) { failure(e) } }
                        PlaylistsScreen(albums[screen.key], ::open)
                    }
                    is Screen.Tracks -> {
                        val card = screen.card
                        LaunchedEffect(screen.key) {
                            if (tracks[screen.key] == null) try {
                                tracks[screen.key] = songsOf(card)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                trackErrors[screen.key] = e.message ?: "Could not load"
                            }
                        }
                        TracksScreen(screen.key, card, tracks[screen.key], trackErrors[screen.key]) { index, shuffle ->
                            start {
                                if (card.kind == "yt") player.playYoutubeList(card.title, card.id, index, shuffle)
                                else player.play(card.title, tracks[screen.key].orEmpty(), index, shuffle)
                            }
                        }
                    }
                    Screen.Playing -> PlayerScreen(player, connect, videoOn) { videoOn = it; prefs.edit().putBoolean("video", it).apply() }
                }
            }
        }
    }

    companion object {
        const val EXTRA_PLAYING = "playing"
    }
}
