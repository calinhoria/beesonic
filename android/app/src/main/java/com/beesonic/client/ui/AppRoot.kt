package com.beesonic.client.ui

import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBarsPadding

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.beesonic.client.Hud
import com.beesonic.client.ui.components.DevicesSheet
import com.beesonic.client.ui.components.TakeOverAsk
import com.beesonic.client.ui.components.MiniPlayer
import com.beesonic.client.ui.components.NowPlaying
import com.beesonic.client.ui.components.PlaylistPicker
import com.beesonic.client.ui.components.TrackMenu
import com.beesonic.client.ui.components.RadioEditor
import com.beesonic.client.ui.components.VolumeHud
import com.beesonic.client.ui.components.app
import com.beesonic.client.ui.screens.AlbumScreen
import com.beesonic.client.ui.screens.ArtistScreen
import com.beesonic.client.ui.screens.HomeScreen
import com.beesonic.client.ui.screens.LibraryScreen
import com.beesonic.client.ui.screens.LoginScreen
import com.beesonic.client.ui.screens.OfflineScreen
import com.beesonic.client.ui.screens.PlaylistScreen
import com.beesonic.client.ui.screens.SearchScreen
import com.beesonic.client.ui.screens.SettingsScreen
import com.beesonic.client.ui.screens.YtPlaylistScreen

@Composable
fun AppRoot(hud: MutableState<Hud?>, ui: UiState) {
    val a = app()
    val nav = rememberNavController()
    val authFailed by a.connect.authFailed.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    ui.navigate = { route -> nav.navigate(route) { launchSingleTop = true } }
    LaunchedEffect(authFailed) { if (authFailed) { a.prefs.signOut(); nav.navigate("login") { popUpTo(0) } } }
    LaunchedEffect(ui.message) { ui.message?.let { snack.showSnackbar(it); ui.message = null } }
    val notice by a.connect.notice.collectAsStateWithLifecycle()
    LaunchedEffect(notice) { notice?.let { ui.message = it; a.connect.noticeShown() } }

    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route ?: "home"
    val onLogin = route == "login"
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    val connected by a.connect.connected.collectAsStateWithLifecycle()
    val budget by a.prefs.offlineBudgets.collectAsStateWithLifecycle()
    var lost by remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(connected, offline) { lost = false; if (!connected && !offline && a.prefs.loggedIn) { kotlinx.coroutines.delay(8000); lost = true } }
    val showOffline = !onLogin && (offline || lost)
    LaunchedEffect(offline, budget) {
        if (route == "offline") nav.navigate("home") { popUpTo(0) }
    }
    // The tab the current screen belongs to (Settings and albums opened from Home still count as Home).
    var curTab by remember { androidx.compose.runtime.mutableStateOf("home") }
    LaunchedEffect(route) { if (route == "home" || route == "search" || route == "library") curTab = route }
    val tabs = listOf(Triple("home", "Home", Icons.Filled.Home), Triple("search", "Search", Icons.Filled.Search), Triple("library", "Library", Icons.Filled.LibraryMusic))

    androidx.compose.runtime.CompositionLocalProvider(LocalUi provides ui) {
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = C.bg,
                snackbarHost = { SnackbarHost(snack) },
                topBar = {
                    if (showOffline) Text(
                        "Offline", color = C.muted, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                },
                bottomBar = {
                    // Give the playback and navigation controls priority over overlapping screen content.
                    if (!onLogin) Column(Modifier.zIndex(1f)) {
                        MiniPlayer()
                        NavigationBar(containerColor = Color(0xF2121214)) {
                            tabs.forEach { (r, label, icon) ->
                                NavigationBarItem(
                                    selected = curTab == r, label = { Text(label) }, icon = { Icon(icon, label) },
                                    colors = NavigationBarItemDefaults.colors(selectedIconColor = Color.White, selectedTextColor = Color.White, unselectedIconColor = C.muted, unselectedTextColor = C.muted, indicatorColor = C.surface2),
                                    onClick = {
                                        when {
                                            // Same tab, on its main screen: scroll it to the top.
                                            curTab == r && route == r -> { ui.reselectTab = r; ui.reselect++ }
                                            // Same tab, deeper in (Settings, an album…): back to the tab's main screen.
                                            curTab == r && nav.popBackStack(r, false) -> {}
                                            // Search picked from another tab starts empty, showing the recent searches.
                                            else -> { if (r == "search") com.beesonic.client.ui.screens.SearchMemory.q = ""; nav.navigate(r) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true } }
                                        }
                                    },
                                )
                            }
                        }
                    }
                },
            ) { pad ->
                val chrome = PaddingValues(top = if (showOffline) pad.calculateTopPadding() else 0.dp, bottom = pad.calculateBottomPadding())
                NavHost(nav, startDestination = if (a.prefs.loggedIn) "home" else "login",
                    modifier = Modifier.padding(chrome).consumeWindowInsets(PaddingValues(top = chrome.calculateTopPadding()))) {
                    composable("login") { LoginScreen { nav.navigate("home") { popUpTo(0) } } }
                    composable("offline") { OfflineScreen { nav.navigate("settings/offline") } }
                    composable("home") { HomeScreen { nav.navigate(it) } }
                    composable("search") { SearchScreen { nav.navigate(it) } }
                    composable("library") {
                        // Offline with a limited cache, the library is what is saved on this phone.
                        if (offline && budget >= 0) OfflineScreen { nav.navigate("settings/offline") } else LibraryScreen { nav.navigate(it) }
                    }
                    composable("settings") { SettingsScreen({ nav.popBackStack() }) { nav.navigate("login") { popUpTo(0) } } }
                    composable("settings/offline") { SettingsScreen({ nav.popBackStack() }, "offline") { nav.navigate("login") { popUpTo(0) } } }
                    composable("album/{id}", listOf(navArgument("id") { type = NavType.LongType })) { AlbumScreen(it.arguments!!.getLong("id"), { r -> nav.navigate(r) }) { nav.popBackStack() } }
                    composable("artist/{id}", listOf(navArgument("id") { type = NavType.LongType })) { ArtistScreen(it.arguments!!.getLong("id"), { r -> nav.navigate(r) }) { nav.popBackStack() } }
                    composable("ytpl/{id}", listOf(navArgument("id") { type = NavType.StringType })) { YtPlaylistScreen(it.arguments!!.getString("id")!!) { nav.popBackStack() } }
                    composable("playlist/{id}", listOf(navArgument("id") { type = NavType.LongType })) { PlaylistScreen(it.arguments!!.getLong("id")) { nav.popBackStack() } }
                }
            }
            NowPlaying()
            TrackMenu(); PlaylistPicker(); DevicesSheet(); TakeOverAsk(); RadioEditor()
            VolumeHud(hud)
        }
    }
}
