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
        connect = Connect(deviceId)
        connect.owner = object : Connect.Owner {
            override fun joined(user: String, token: String) {
                scope.launch {
                    use(Account(account.server, user, token))
                    show()
                }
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
    }

    fun defaultName() = "TV " + Build.MODEL.orEmpty().replace('_', ' ').trim()

    /** With a server set, the TV is one of the account's devices, and the service keeps it so when the app is not on the screen. */
    fun connectNow() {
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
                    val guest = guestAccount(account.server)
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
    fun use(next: Account) {
        val other = next.user != account.user || next.server != account.server
        // First, while the old account's connection can still be told to pause.
        if (other && signedIn) player.leave()
        account = next
        if (other || api == null) {
            api = Api(next, cacheDir)
            FocusMemory.forget("home")
        } else api?.account = next
        problem = null
        save()
        connectNow()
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
    private fun show() {
        runCatching { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w("BeeSonicTV", "show: ${it.message}") }
    }
}
