package com.beesonic.client

import android.app.Application
import android.content.ComponentName
import android.widget.Toast
import androidx.car.app.connection.CarConnection
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.beesonic.client.connect.ConnectClient
import com.beesonic.client.data.Api
import com.beesonic.client.data.CatalogRefreshJob
import com.beesonic.client.data.Prefs
import com.beesonic.client.playback.PlaybackService
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext

/** Volume HUD request: percent 0..100, label shown under the bar (device name). */
data class Hud(val percent: Int, val label: String)

class BeeSonicApp : Application() {
    lateinit var prefs: Prefs
    lateinit var api: Api
    lateinit var connect: ConnectClient
    lateinit var offline: com.beesonic.client.data.OfflineStore
    val hud = MutableSharedFlow<Hud>(extraBufferCapacity = 8)
    private var binder: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        api = Api(this, prefs, cacheDir, filesDir)
        connect = ConnectClient(prefs, api)
        offline = com.beesonic.client.data.OfflineStore(this, prefs, api)
        connect.store = offline
        appScope.launch {
            api.localConnection.drop(1).collect { local ->
                if (connect.connected.value) withContext(Dispatchers.Main) {
                    val label = if (local != null) "Using local Wi-Fi address" else "Using server address"
                    Toast.makeText(this@BeeSonicApp, label, Toast.LENGTH_SHORT).show()
                }
            }
        }
        watchOffline()
        if (prefs.loggedIn) { connect.start(); bindService() }
        watchCatalog()
        watchCar()
    }

    /** Android Auto starts the playback service, and with it the app, so this also works when the app was not running. */
    private fun watchCar() {
        var inCar = false
        CarConnection(this).type.observeForever { type ->
            val now = type == CarConnection.CONNECTION_TYPE_PROJECTION
            if (now != inCar) { inCar = now; connect.setInCar(now) }
        }
    }

    /** A bound controller keeps the playback service (and its notification) alive in the background. */
    fun bindService() {
        if (binder != null) return
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        binder = MediaController.Builder(this, token).buildAsync()
    }

    fun unbindService() { binder?.let { MediaController.releaseFuture(it) }; binder = null }

    private val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    private fun watchCatalog() {
        appScope.launch {
            prefs.offlineBudgets.collect { CatalogRefreshJob.schedule(this@BeeSonicApp, it < 0) }
        }
        appScope.launch {
            combine(connect.connected, connect.offline, prefs.offlineBudgets) { connected, offline, budget ->
                !connected && !offline && budget < 0
            }
                .distinctUntilChanged().collectLatest { unavailable ->
                    if (unavailable) {
                        delay(3_000)
                        connect.useOfflineFallback()
                    }
                }
        }
        appScope.launch {
            combine(connect.connected, prefs.offlineBudgets) { connected, budget -> connected to budget }
                .collectLatest { (connected, budget) ->
                    if (budget >= 0 || !prefs.loggedIn) return@collectLatest
                    api.loadCatalog()
                    if (!connected) return@collectLatest
                    delay(750)
                    while (true) {
                        try {
                            val interval = CatalogRefreshJob.DAY_MS
                            api.refreshCatalog(maxAgeMillis = interval)
                            val syncedAt = api.catalog.value?.syncedAt ?: System.currentTimeMillis()
                            delay((interval - (System.currentTimeMillis() - syncedAt)).coerceIn(1_000L, interval))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.util.Log.w("BeeSonic", "Could not refresh offline catalog (${e.javaClass.simpleName})")
                            delay(30_000)
                        }
                    }
                }
        }
    }

    /** Android refuses this while the app is in the background: it is asked again when the app is opened. */
    fun showOfflineDownloads() {
        runCatching { androidx.core.content.ContextCompat.startForegroundService(this, android.content.Intent(this, com.beesonic.client.playback.OfflineService::class.java)) }
    }

    /** Starts the download notification while songs are queued, and keeps what is being played (plus what is next) on the phone. */
    private fun watchOffline() {
        appScope.launch { offline.entries.collect { connect.refreshLocal() } }
        // New songs on the server are saved right away, not only when something next starts playing. A download of a
        // whole list reports many changes: one pass after it goes quiet.
        appScope.launch {
            api.libraryChanges.collectLatest { n ->
                if (n == 0) return@collectLatest
                delay(10_000)
                if (!connect.offline.value) offline.libraryChanged()
            }
        }
        appScope.launch { offline.busy.collect { n ->
            if (n) showOfflineDownloads()
            // Nothing is being saved: no "downloading" notification may stay, also not one left by an app that was stopped.
            else getSystemService(android.app.NotificationManager::class.java)?.cancel(com.beesonic.client.playback.OfflineService.NOTE_ID)
        } }
        appScope.launch {
            var last = 0L
            connect.state.collect { s ->
                if (s != null && !connect.offline.value) offline.applyBudget(force = false)   // "All songs": keep syncing new songs
                val t = s?.track ?: return@collect
                if (t.id == last || connect.offline.value) return@collect
                last = t.id
                val upcoming = runCatching { api.playQueueEntries() }.getOrDefault(emptyList())
                val i = upcoming.indexOfFirst { it.id == t.id }
                offline.onPlayed(t, if (i >= 0) upcoming.drop(i + 1).take(3) else emptyList())
            }
        }
    }
}
