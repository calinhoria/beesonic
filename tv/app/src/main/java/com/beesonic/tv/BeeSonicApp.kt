package com.beesonic.tv

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.beesonic.tv.data.Account
import com.beesonic.tv.data.Api
import com.beesonic.tv.data.Connect
import com.beesonic.tv.data.LanServer
import com.beesonic.tv.data.ServerState
import com.beesonic.tv.viz.Presets
import com.beesonic.tv.data.guestAccount
import com.beesonic.tv.playback.PlaybackService
import com.beesonic.tv.playback.Player
import com.beesonic.tv.ui.FocusMemory
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What lives as long as the app's process, with or without a screen: who is signed in, the connection to the server and
 * the player.
 */
class BeeSonicApp : Application() {
    lateinit var prefs: SharedPreferences
        private set
    lateinit var player: Player
        private set
    lateinit var connect: Connect
        private set
    // Read by the screens, and replaced when somebody picks the TV or the settings page changes the server.
    var api by mutableStateOf<Api?>(null)
    var account by mutableStateOf(Account("", "", ""))
    var deviceName by mutableStateOf("")
    /** Why the TV is not on the server yet, while it has no account at all. */
    var problem by mutableStateOf<String?>(null)
    val signedIn: Boolean get() = account.token.isNotEmpty()
    private val scope = MainScope()
    private var asking: Job? = null
    private var cast: com.beesonic.tv.cast.CastReceiver? = null

    val control by lazy { TvControl(this) }
    /** The settings page, for as long as the app runs, on the screen or not. */
    var lan by mutableStateOf<LanServer?>(null)
        private set

    private fun serveSettings() {
        if (lan?.moved() == false) return
        lan?.close()
        lan = LanServer.start(
            current = control::settings,
            save = control::save,
            play = control::playPreset,
            favorite = control::favorite,
            playlist = control::playlist,
            presets = Presets.all(this).map { it.name },
            packs = com.beesonic.tv.viz.VizPack.entries.associate { pack -> pack.key to Presets.all(this).filter(pack::has).map { it.name }.toSet() },
        )
    }

    /** Whether the YouTube apps can cast to this TV. */
    var castEnabled: Boolean
        get() = prefs.getBoolean("cast", true)
        set(value) {
            prefs.edit().putBoolean("cast", value).apply()
            applyCast()
        }

    /** Brings the cast receiver in line with the setting; it runs only while signed in. */
    fun applyCast() {
        if (signedIn && castEnabled) {
            if (cast == null) cast = com.beesonic.tv.cast.CastReceiver(this).also { it.start() }
        } else {
            cast?.stop()
            cast = null
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("beesonic", Context.MODE_PRIVATE)
        com.beesonic.tv.youtube.Youtube.maxHeight = prefs.getInt("videoHeight", 720)
        account = Account(prefs.getString("server", "") ?: "", prefs.getString("user", "") ?: "", prefs.getString("token", "") ?: "")
        deviceName = prefs.getString("name", null) ?: defaultName()
        val deviceId = prefs.getString("device", null) ?: UUID.randomUUID().toString().replace("-", "").take(10).also { prefs.edit().putString("device", it).apply() }
        api = Api(account, cacheDir)
        // The visualizer reads its presets as files: made now, so the first one does not wait for it.
        Thread { runCatching { com.beesonic.tv.viz.Presets.files(this) } }.apply { priority = Thread.MIN_PRIORITY }.start()
        connect = Connect(deviceId)
        connect.owner = object : Connect.Owner {
            override fun joined(user: String, token: String) {
                scope.launch {
                    use(Account(account.server, user, token))
                    show()
                }
            }

            override fun released(user: String, token: String) {
                scope.launch { use(Account(account.server, user, token), pause = false) }
            }

            override fun renewed(token: String) {
                scope.launch {
                    account = account.copy(token = token)
                    api?.account = account
                    connect.renew(account)
                    save()
                }
            }

            override fun refused() {
                scope.launch { leaveAccount() }
            }
        }
        player = Player(this, { api!! }, connect)
        scope.launch { comeForSongs() }
    }

    /** Whether the app is on the screen. */
    var onScreen = false

    /**
     * A song started here from another device brings the app to the screen. Not the next song of a queue that plays by
     * itself (this TV asks for that one), so music behind another app does not keep pulling it away.
     */
    private suspend fun comeForSongs() {
        var last: ServerState? = null
        connect.state.collect { s ->
            val before = last
            last = s
            if (before == null || s == null || onScreen) return@collect
            val here = s.active == connect.deviceId && s.playing
            val was = before.active == connect.deviceId && before.playing
            if (here && s.by != connect.deviceId && (!was || before.trackId != s.trackId)) show(playing = true)
        }
    }

    /** What only this TV knows, so that the server gives its account to nobody else at home. */
    fun deviceSecret(): String = prefs.getString("secret", null) ?: UUID.randomUUID().toString().replace("-", "").also { prefs.edit().putString("secret", it).apply() }

    fun defaultName() = "TV " + Build.MODEL.orEmpty().replace('_', ' ').trim()

    /** With a server set, the TV is one of the account's devices, and the service keeps it so when the app is not on the screen. */
    fun connectNow() {
        serveSettings()
        if (account.server.isEmpty()) return
        // Newer Androids refuse this in some situations; the app then works while it is on the screen.
        runCatching { startForegroundService(Intent(this, PlaybackService::class.java)) }
            .onFailure { Log.w("BeeSonicTV", "service: ${it.message}") }
        online()
    }

    /** Connects with the account, first asking the server for the guest's when there is none. */
    fun online() {
        if (account.server.isEmpty()) return
        if (signedIn) {
            connect.start(account, deviceName)
            applyCast()
            return
        }
        if (asking?.isActive == true) return
        asking = scope.launch {
            var wait = 1000L
            while (!signedIn) {
                try {
                    val guest = guestAccount(account.server, connect.deviceId, deviceSecret())
                    if (guest.server == account.server) use(guest)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    problem = e.message ?: "Cannot reach ${account.server}"
                    delay(wait)
                    wait = minOf(wait * 2, 15_000)
                }
            }
        }
    }

    /** Becomes this account. Whoever was here before stops hearing from this TV. */
    fun use(next: Account, pause: Boolean = true) {
        val other = next.user != account.user || next.server != account.server
        // First, while the old account's connection can still be told to pause.
        if (other && signedIn) player.leave(pause)
        account = next
        if (other || api == null) {
            api = Api(next, cacheDir)
            FocusMemory.forget("home")
        } else api?.account = next
        problem = null
        save()
        connectNow()
    }

    /** Lets go of whoever picked this TV: the server sends it back to its own account, with the queue it had. */
    fun disconnect() {
        if (account.guest || !connect.connected.value || !connect.command("release")) return leaveAccount()
        // An older server does not know the command, and one that cannot do it says nothing: then it is done here.
        val asked = account
        scope.launch {
            delay(4000)
            if (account == asked) leaveAccount()
        }
    }

    /** Back to the guest, or to another server. */
    fun leaveAccount(server: String = account.server) {
        asking?.cancel()
        cast?.stop()
        cast = null
        if (signedIn) player.leave()
        connect.stop()
        account = Account(server, "", "")
        api = Api(account, cacheDir)
        save()
        online()
    }

    private fun save() {
        prefs.edit().putString("server", account.server).putString("user", account.user).putString("token", account.token).remove("password").apply()
    }

    /** Brings the app to the screen, for somebody who has just picked this TV. */
    fun show(playing: Boolean = false) {
        runCatching { startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PLAYING, playing).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w("BeeSonicTV", "show: ${it.message}") }
    }
}
