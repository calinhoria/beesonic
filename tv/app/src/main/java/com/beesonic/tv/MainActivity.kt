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
import com.beesonic.tv.data.AccountSettings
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
import com.beesonic.tv.viz.PresetPack
import com.beesonic.tv.viz.VizQuality
import com.beesonic.tv.viz.presetNames
import com.beesonic.tv.viz.PresetOrder
import com.beesonic.tv.viz.CYCLE_AUTO
import com.beesonic.tv.viz.CYCLE_OFF
import com.beesonic.tv.ui.NowPlayingPill
import com.beesonic.tv.ui.PlaylistsScreen
import com.beesonic.tv.ui.SearchActions
import com.beesonic.tv.ui.SearchScreen
import com.beesonic.tv.ui.SearchHistory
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
    // Here, not in the screen, because the settings page changes them too.
    private var videoHeight by mutableStateOf(720)
    private var fullStart by mutableStateOf(false)
    /** The MilkDrop visualizer in audio mode, and whether each song starts it over the whole screen. */
    private var viz by mutableStateOf(false)
    private var vizFull by mutableStateOf(false)
    /** Which preset pack the visualizer plays, and whether it shows its frame rate. */
    private var vizPack by mutableStateOf(PresetPack.CLASSIC)
    private var vizFps by mutableStateOf(false)
    private var vizQuality by mutableStateOf(VizQuality.NORMAL)
    /** The one preset the visualizer keeps to; empty: any of the pack's. */
    private var vizPreset by mutableStateOf("")
    private var vizOrder by mutableStateOf(PresetOrder.PACK)
    private var vizFavorites by mutableStateOf(emptySet<String>())
    private var vizCycle by mutableStateOf(CYCLE_AUTO)
    /** The preset the settings page asked for, until it shows, and the one showing. */
    private var vizAsked by mutableStateOf<String?>(null)
    private var vizNow = ""
    private var castOn by mutableStateOf(true)
    /** Goes up when the home screen's card or the notification asks for the player. */
    private var showPlayer by mutableStateOf(0)

    private val client get() = api!!

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        city = prefs.getString("city", "") ?: ""
        videoHeight = prefs.getInt("videoHeight", 720)
        fullStart = prefs.getBoolean("fullStart", false)
        viz = prefs.getBoolean("viz", false)
        vizFull = prefs.getBoolean("vizFull", false)
        vizPack = PresetPack.of(prefs.getString("vizPack", null))
        vizFps = prefs.getBoolean("vizFps", false)
        vizQuality = VizQuality.of(prefs.getString("vizQuality", null))
        vizPreset = prefs.getString("vizPreset", "") ?: ""
        vizOrder = PresetOrder.of(prefs.getString("vizOrder", null))
        vizFavorites = prefs.getStringSet("vizFavorites", null).orEmpty().toSet()
        vizCycle = prefs.getInt("vizCycle", CYCLE_AUTO)
        castOn = app.castEnabled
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

    private fun chooseVideoHeight(height: Int) {
        videoHeight = height
        com.beesonic.tv.youtube.Youtube.maxHeight = height
        prefs.edit().putInt("videoHeight", height).apply()
    }

    private fun chooseFullStart(on: Boolean) {
        fullStart = on
        prefs.edit().putBoolean("fullStart", on).apply()
    }

    private fun chooseViz(on: Boolean) {
        viz = on
        prefs.edit().putBoolean("viz", on).apply()
    }

    private fun chooseVizFull(on: Boolean) {
        vizFull = on
        prefs.edit().putBoolean("vizFull", on).apply()
    }

    private fun chooseVizOrder(order: PresetOrder) {
        vizOrder = order
        prefs.edit().putString("vizOrder", order.key).apply()
    }

    /** The settings page starred or unstarred a preset. */
    private suspend fun favorite(name: String, on: Boolean) = withContext(Dispatchers.Main) {
        vizFavorites = if (on) vizFavorites + name else vizFavorites - name
        prefs.edit().putStringSet("vizFavorites", vizFavorites).apply()
    }

    /** The settings page asked for a preset now: the visualizer goes on and the player comes up with it. */
    private suspend fun playPreset(pack: String, name: String) = withContext(Dispatchers.Main) {
        chooseViz(true)
        chooseVizPack(PresetPack.of(pack))
        chooseVizPreset(name)
        vizAsked = name
        showPlayer++
    }

    private fun chooseVizCycle(seconds: Int) {
        vizCycle = seconds
        prefs.edit().putInt("vizCycle", seconds).apply()
    }

    /** The settings page changed what the visualizer plays: at once, without Save. */
    private suspend fun playlist(wanted: TvSettings) = withContext(Dispatchers.Main) {
        chooseVizPack(PresetPack.of(wanted.vizPack))
        chooseVizPreset(wanted.vizPreset)
        chooseVizOrder(PresetOrder.of(wanted.vizOrder))
        chooseVizCycle(wanted.vizCycle)
        chooseVizQuality(VizQuality.of(wanted.vizQuality))
    }

    private fun chooseVizPreset(name: String) {
        vizPreset = name
        prefs.edit().putString("vizPreset", name).apply()
    }

    private fun chooseVizPack(pack: PresetPack) {
        // A preset belongs to its pack.
        if (pack != vizPack) chooseVizPreset("")
        vizPack = pack
        prefs.edit().putString("vizPack", pack.key).apply()
    }

    private fun chooseVizFps(on: Boolean) {
        vizFps = on
        prefs.edit().putBoolean("vizFps", on).apply()
    }

    private fun chooseVizQuality(quality: VizQuality) {
        vizQuality = quality
        prefs.edit().putString("vizQuality", quality.key).apply()
    }

    private fun chooseCast(on: Boolean) {
        castOn = on
        app.castEnabled = on
    }

    /** What the settings page shows. */
    private fun settings() = TvSettings(
        deviceName, account.server, city, videoHeight, fullStart, castOn, viz = viz, vizFull = vizFull, vizPack = vizPack.key, vizFps = vizFps, vizQuality = vizQuality.key, vizPreset = vizPreset, vizOrder = vizOrder.key, vizFavorites = vizFavorites, vizNow = vizNow, vizCycle = vizCycle,
        account = connect.state.value?.takeIf { !account.guest && app.signedIn }?.let {
            AccountSettings(account.user, it.fade, it.fadeCurve, it.fadeNext, !it.noYoutube, !it.noAutoDownload)
        },
    )

    /** From the settings page. */
    private suspend fun save(wanted: TvSettings): String? = withContext(Dispatchers.Main) {
        if (wanted.leave) {
            app.leaveAccount()
            return@withContext null
        }
        val server = serverAddress(wanted.server)
        deviceName = wanted.name.ifEmpty { app.defaultName() }
        city = wanted.city
        prefs.edit().putString("name", deviceName).putString("city", city).apply()
        chooseVideoHeight(wanted.videoHeight)
        chooseFullStart(wanted.fullVideo)
        chooseCast(wanted.cast)
        chooseViz(wanted.viz)
        chooseVizFull(wanted.vizFull)
        chooseVizPack(PresetPack.of(wanted.vizPack))
        chooseVizFps(wanted.vizFps)
        chooseVizQuality(VizQuality.of(wanted.vizQuality))
        chooseVizPreset(wanted.vizPreset)
        chooseVizOrder(PresetOrder.of(wanted.vizOrder))
        chooseVizCycle(wanted.vizCycle)
        wanted.account?.let { a ->
            connect.command("fade") { put("sec", a.fade); put("mode", a.curve); put("on", a.fadeNext) }
            connect.command("youtube") { put("on", a.youtube) }
            connect.command("autodownload") { put("on", a.autoDownload) }
        }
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
        var lan by remember { mutableStateOf<LanServer?>(null) }
        DisposableEffect(Unit) {
            val server = LanServer.start(
                current = ::settings,
                save = ::save,
                play = ::playPreset,
                favorite = ::favorite,
                playlist = ::playlist,
                presets = PresetPack.entries.associate { it.key to presetNames(this@MainActivity, it) },
            )
            lan = server
                onDispose { server?.close() }
        }
        val setup: @Composable () -> Unit = { SetupHelp(lan?.address) }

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
        val recentSearches by connect.searches.collectAsState()
        val fade = shared?.let { it.fade to it.fadeNext }
        val youtubeOn = shared?.noYoutube != true
        // Everything shown belongs to the account: another one starts empty.
        var home by remember(client) { mutableStateOf<List<Section>?>(null) }
        var playlists by remember(client) { mutableStateOf<List<Card>?>(null) }
        val tracks = remember(client) { mutableStateMapOf<String, List<Song>>() }
        val albums = remember(client) { mutableStateMapOf<String, List<Card>>() }
        val trackErrors = remember(client) { mutableStateMapOf<String, String>() }
        /** Favorite playlists changed on this TV, by id. */
        val favorites = remember(client) { mutableStateMapOf<String, Boolean>() }
        val guest = account.guest
        val search = remember(client) { SearchState(if (guest) "yt" else "lib") }
        var filter by remember(client) { mutableStateOf<String?>(null) }
        var refreshing by remember(client) { mutableStateOf<String?>(null) }
        var videoOn by remember { mutableStateOf(prefs.getBoolean("video", false)) }
        var full by remember { mutableStateOf(false) }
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

        /** The player for music that has just been started: in full-screen video when the TV is set to. */
        fun showStarted(picture: Boolean = true) {
            if (picture && fullStart) {
                videoOn = true
                prefs.edit().putBoolean("video", true).apply()
                full = true
            } else if (!videoOn && viz && vizFull) full = true
            push(Screen.Playing)
        }

        /** Starting music goes to the full player. A second press replaces the first. */
        fun start(picture: Boolean = true, work: suspend () -> Unit) {
            starting?.cancel()
            message = "Starting…"
            starting = scope.launch {
                try {
                    work()
                    message = null
                    showStarted(picture)
                } catch (e: Exception) {
                    failure(e)
                }
            }
        }

        suspend fun songsOf(card: Card): List<Song> = when (card.kind) {
            "playlist" -> client.playlist(card.id).second
            "album" -> client.album(card.id).second
            "artist" -> client.artistAlbums(card.id).flatMap { client.album(it.id).second }
            else -> client.youtubePlaylist(card.id).second
        }

        // Adds songs to the shared queue without stopping what plays: right after the current song, or at the end.
        fun queue(what: String, next: Boolean, ids: suspend () -> List<Long>) {
            scope.launch {
                try {
                    val l = ids()
                    message = when {
                        l.isEmpty() -> "Nothing to add"
                        !connect.command("add_queue") { put("ids", org.json.JSONArray(l)); put("next", next) } -> "Not connected to the server"
                        next -> "Playing next: $what"
                        else -> "Added to the queue: $what"
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure(e)
                }
            }
        }
        fun queueSong(s: Song, next: Boolean) = queue(s.title, next) { if (s.songId != 0L) listOf(s.songId) else client.youtubeSongIds(s) }
        fun queueCard(card: Card, next: Boolean) = queue(card.title, next) {
            if (card.kind == "yt") client.youtubeListIds(card.id) else songsOf(card).map { it.songId }.filter { it != 0L }
        }
        fun download(s: Song) {
            scope.launch {
                try {
                    message = if (client.youtubeDownload(s)) "Already in your library" else "Downloading “${s.title}” to the library…"
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure(e)
                }
            }
        }

        fun playCard(card: Card, shuffle: Boolean) = start {
            if (card.kind == "yt") player.playYoutubeList(card.title, card.id, shuffle = shuffle)
            else player.play(card.title, songsOf(card), 0, shuffle, ref = if (card.kind == "playlist") "playlist:${card.id}" else "")
        }

        fun open(card: Card) {
            when (card.kind) {
                "radio" -> start(picture = false) { player.playRadio(card.id) }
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
            var song = 0L
            connect.state.collect { s ->
                val now = if (s != null && s.active == connect.deviceId && s.playing) s.trackId else 0L
                val there = stack.last()
                val sent = now != 0L && now != heard && s?.by != connect.deviceId && there != Screen.Playing
                // Set to full-screen video, every new song takes the screen again, but not from somebody searching or
                // looking through lists or settings. A pause is not a new song.
                val changed = now != 0L && now != song && (fullStart || (!videoOn && viz && vizFull)) && (there == Screen.Playing || there == Screen.Home)
                if (sent || changed) showStarted()
                if (now != 0L) song = now
                heard = now
            }
        }

        LaunchedEffect(screen) { if (screen != Screen.Playing) full = false }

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
                    Screen.Home -> HomeScreen(home, !guest, youtubeOn, filter, { filter = it }, refreshing, ::refresh, ::open) { section, index ->
                        val item = section.items[index]
                        if (section.key == "singles") start { player.playYoutubeList(item.title, item.id) }
                        else start { player.play(section.title, section.items.map { Song(it.title, it.subtitle, it.cover, songId = it.id.toLongOrNull() ?: 0) }, index) }
                    }
                    Screen.Playlists -> {
                        LaunchedEffect(Unit) { try { playlists = client.playlists() } catch (e: Exception) { failure(e) } }
                        PlaylistsScreen(playlists, ::open)
                    }
                    Screen.Search -> SearchScreen(
                        search, client, !guest, youtubeOn,
                        recentSearches.takeIf { !guest }?.let { SearchHistory(it, { q -> connect.addSearch(q) }, { q -> connect.removeSearch(q) }, { connect.clearSearches() }) },
                        SearchActions(song = { s -> start { player.play(s.title, listOf(s)) } }, open = ::open, play = ::playCard,
                            queueSong = ::queueSong, queueCard = ::queueCard, download = ::download),
                    )
                    Screen.Settings -> SettingsScreen(deviceName, city, account, connected, fade, { connect.command("fade") { put("on", it) } },
                        // A guest's settings would be every unpicked TV's, so it has none.
                        shared?.takeIf { !guest }?.let { !it.noYoutube }, { connect.command("youtube") { put("on", it) } },
                        videoHeight, ::chooseVideoHeight, fullStart, ::chooseFullStart, castOn, ::chooseCast,
                        viz, ::chooseViz, vizFull, ::chooseVizFull, vizPack, ::chooseVizPack, vizFps, ::chooseVizFps, vizQuality, ::chooseVizQuality, setup) { app.leaveAccount() }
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
                        // A playlist can be made a favorite here: it is then first on Home.
                        val fav = if (card.kind == "playlist" && tracks[screen.key] != null && !guest) favorites[card.id] ?: client.playlistStars[card.id] ?: card.starred else null
                        TracksScreen(screen.key, card, tracks[screen.key], trackErrors[screen.key], fav, {
                            val on = fav != true
                            favorites[card.id] = on
                            scope.launch {
                                try {
                                    client.starPlaylist(card.id, on)
                                    message = if (on) "Added to favorite playlists" else "Removed from favorite playlists"
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    favorites[card.id] = !on
                                    failure(e)
                                }
                            }
                        }) { index, shuffle ->
                            start {
                                if (card.kind == "yt") player.playYoutubeList(card.title, card.id, index, shuffle)
                                else player.play(card.title, tracks[screen.key].orEmpty(), index, shuffle, ref = if (card.kind == "playlist") "playlist:${card.id}" else "")
                            }
                        }
                    }
                    Screen.Playing -> PlayerScreen(player, connect, videoOn, { videoOn = it; prefs.edit().putBoolean("video", it).apply() }, full, { full = it }, viz, vizPack, vizFps, vizQuality, vizPreset, vizOrder, vizFavorites, vizCycle,
                        // With changing off, a visualizer made again starts where the last one was.
                        vizAsked ?: vizNow.takeIf { vizCycle == CYCLE_OFF && it.isNotEmpty() }, { vizNow = it; if (it == vizAsked) vizAsked = null })
                }
            }
        }
    }

    companion object {
        const val EXTRA_PLAYING = "playing"
    }
}
