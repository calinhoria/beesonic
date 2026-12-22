package com.beesonic.tv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.beesonic.tv.data.AccountSettings
import com.beesonic.tv.data.TvSettings
import com.beesonic.tv.data.guestAccount
import com.beesonic.tv.ui.serverAddress
import com.beesonic.tv.viz.CYCLE_AUTO
import com.beesonic.tv.viz.PresetOrder
import com.beesonic.tv.viz.VizPack
import com.beesonic.tv.viz.VizQuality
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The TV's own settings. They live with the app, so the settings page reads and changes them with no screen open. */
class TvControl(private val app: BeeSonicApp) {
    private val prefs get() = app.prefs
    private val connect get() = app.connect
    private val account get() = app.account
    private var deviceName: String
        get() = app.deviceName
        set(value) { app.deviceName = value }

    var city by mutableStateOf("")
    // Here, not in the screen, because the settings page changes them too.
    var videoHeight by mutableStateOf(720)
    var fullStart by mutableStateOf(false)
    /** The visualizer in audio mode, and whether each song starts it over the whole screen. */
    var viz by mutableStateOf(false)
    var vizFull by mutableStateOf(false)
    /** Whether the visualizer shows its frame rate. */
    var vizFps by mutableStateOf(false)
    /** Whether it draws at most 30 frames a second. */
    var vizLimit by mutableStateOf(false)
    var vizQuality by mutableStateOf(VizQuality.NORMAL)
    /** The one preset the visualizer keeps to; empty: any. */
    var vizPreset by mutableStateOf("")
    var vizOrder by mutableStateOf(PresetOrder.RANDOM)
    var vizPack by mutableStateOf(VizPack.THEMES)
    var vizFavorites by mutableStateOf(emptySet<String>())
    var vizCycle by mutableStateOf(CYCLE_AUTO)
    /** The preset the settings page asked for, until it shows, and the one showing. */
    var vizAsked by mutableStateOf<String?>(null)
    var vizNow = ""
    var castOn by mutableStateOf(true)
    /** Goes up when the home screen's card or the notification asks for the player. */
    var showPlayer by mutableStateOf(0)

    init {
        city = prefs.getString("city", "") ?: ""
        videoHeight = prefs.getInt("videoHeight", 720)
        fullStart = prefs.getBoolean("fullStart", false)
        viz = prefs.getBoolean("viz", false)
        vizFull = prefs.getBoolean("vizFull", false)
        vizFps = prefs.getBoolean("vizFps", false)
        vizLimit = prefs.getBoolean("vizLimit", false)
        vizQuality = VizQuality.of(prefs.getString("vizQuality", null))
        vizPreset = prefs.getString("vizPreset", "") ?: ""
        vizOrder = PresetOrder.of(prefs.getString("vizOrder", null))
        vizPack = VizPack.of(prefs.getString("vizPack", null))
        vizFavorites = prefs.getStringSet("vizFavorites", null).orEmpty().toSet()
        vizCycle = prefs.getInt("vizCycle", CYCLE_AUTO)
        castOn = app.castEnabled
    }

    /** Moves to a server that answers; null when it does, otherwise why not. */
    suspend fun connectTo(server: String): String? {
        if (server == account.server && app.signedIn) return null
        val guest = try {
            guestAccount(server, app.connect.deviceId, app.deviceSecret())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return e.message ?: "Cannot reach $server"
        }
        app.use(guest)
        return null
    }

    fun chooseVideoHeight(height: Int) {
        videoHeight = height
        com.beesonic.tv.youtube.Youtube.maxHeight = height
        prefs.edit().putInt("videoHeight", height).apply()
    }

    fun chooseFullStart(on: Boolean) {
        fullStart = on
        prefs.edit().putBoolean("fullStart", on).apply()
    }

    fun chooseViz(on: Boolean) {
        viz = on
        prefs.edit().putBoolean("viz", on).apply()
    }

    fun chooseVizFull(on: Boolean) {
        vizFull = on
        prefs.edit().putBoolean("vizFull", on).apply()
    }

    fun chooseVizOrder(order: PresetOrder) {
        vizOrder = order
        prefs.edit().putString("vizOrder", order.key).apply()
    }

    fun chooseVizPack(pack: VizPack) {
        vizPack = pack
        prefs.edit().putString("vizPack", pack.key).apply()
    }

    /** The settings page starred or unstarred a preset. */
    suspend fun favorite(name: String, on: Boolean) = withContext(Dispatchers.Main) {
        vizFavorites = if (on) vizFavorites + name else vizFavorites - name
        prefs.edit().putStringSet("vizFavorites", vizFavorites).apply()
    }

    /** The settings page asked for a preset now: the visualizer goes on and the player comes up with it. */
    suspend fun playPreset(name: String) = withContext(Dispatchers.Main) {
        chooseViz(true)
        chooseVizPreset(name)
        vizAsked = name
        showPlayer++
        app.show()
    }

    fun chooseVizCycle(seconds: Int) {
        vizCycle = seconds
        prefs.edit().putInt("vizCycle", seconds).apply()
    }

    /** The settings page changed what the visualizer plays: at once, without Save. */
    suspend fun playlist(wanted: TvSettings) = withContext(Dispatchers.Main) {
        chooseVizPreset(wanted.vizPreset)
        chooseVizOrder(PresetOrder.of(wanted.vizOrder))
        chooseVizPack(VizPack.of(wanted.vizPack))
        chooseVizCycle(wanted.vizCycle)
        chooseVizQuality(VizQuality.of(wanted.vizQuality))
    }

    fun chooseVizPreset(name: String) {
        vizPreset = name
        prefs.edit().putString("vizPreset", name).apply()
    }

    fun chooseVizFps(on: Boolean) {
        vizFps = on
        prefs.edit().putBoolean("vizFps", on).apply()
    }

    fun chooseVizLimit(on: Boolean) {
        vizLimit = on
        prefs.edit().putBoolean("vizLimit", on).apply()
    }

    fun chooseVizQuality(quality: VizQuality) {
        vizQuality = quality
        prefs.edit().putString("vizQuality", quality.key).apply()
    }

    fun chooseCast(on: Boolean) {
        castOn = on
        app.castEnabled = on
    }

    /** What the settings page shows. */
    fun settings() = TvSettings(
        deviceName, account.server, city, videoHeight, fullStart, castOn, viz = viz, vizFull = vizFull, vizFps = vizFps, vizLimit = vizLimit, vizQuality = vizQuality.key, vizPreset = vizPreset, vizOrder = vizOrder.key, vizPack = vizPack.key, vizFavorites = vizFavorites, vizNow = vizNow, vizCycle = vizCycle,
        account = connect.state.value?.takeIf { !account.guest && app.signedIn }?.let {
            AccountSettings(account.user, it.fade, it.fadeCurve, it.fadeNext, !it.noYoutube, !it.noAutoDownload)
        },
    )

    /** From the settings page. */
    suspend fun save(wanted: TvSettings): String? = withContext(Dispatchers.Main) {
        if (wanted.leave) {
            app.disconnect()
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
        chooseVizFps(wanted.vizFps)
        chooseVizLimit(wanted.vizLimit)
        chooseVizQuality(VizQuality.of(wanted.vizQuality))
        chooseVizPreset(wanted.vizPreset)
        chooseVizOrder(PresetOrder.of(wanted.vizOrder))
        chooseVizPack(VizPack.of(wanted.vizPack))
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
}
