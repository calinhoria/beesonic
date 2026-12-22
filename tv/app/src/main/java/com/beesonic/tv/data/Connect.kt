package com.beesonic.tv.data

import android.util.Log
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

data class Device(val id: String, val name: String, val type: String)

/** The server's player state: one per user, the same on every device. */
data class ServerState(
    val queue: List<Long>, val index: Int, val playing: Boolean, val posMs: Long, val ts: Long, val volume: Int,
    val shuffle: Boolean, val repeat: String, val active: String, val src: String,
    val trackId: Long, val title: String, val artist: String, val durationSec: Int,
    val fade: Int = 0, val fadeCurve: String = "equal_power", val fadeNext: Boolean = false,
    /** The device whose command or report made this state. */
    val by: String = "",
    /** Radio mode: the server keeps adding songs to the queue. */
    val endless: Boolean = false,
    /** The account has turned YouTube off. */
    val noYoutube: Boolean = false,
    /** Played YouTube songs are not saved to the library. */
    val noAutoDownload: Boolean = false,
    /** Counts the position moves a command asked for; the device that plays seeks only when it changes. */
    val seek: Long = 0,
)

/**
 * The WebSocket to beesonic. The server owns the queue and what is playing; every device is told of each change and
 * sends commands, and only the active device makes sound.
 */
class Connect(val deviceId: String) {
    /** What the server says about who this TV is. Called on the socket's thread. */
    interface Owner {
        /** Somebody picked this TV. */
        fun joined(user: String, token: String)
        /** This TV is let go by whoever picked it: back to its own account, with the queue it had. */
        fun released(user: String, token: String)
        /** A fresh token for the same account, before the old one runs out. */
        fun renewed(token: String)
        /** The token is no longer good. */
        fun refused()
    }

    var owner: Owner? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).followRedirects(false).build()
    private val _state = MutableStateFlow<ServerState?>(null)
    val state: StateFlow<ServerState?> = _state
    private val _searches = MutableStateFlow<List<String>>(emptyList())
    /** The account's recent searches, newest first, kept by the server for all its devices. */
    val searches: StateFlow<List<String>> = _searches
    fun addSearch(q: String) = command("search") { put("q", q) }
    fun removeSearch(q: String) = command("searchDel") { put("q", q) }
    fun clearSearches() = command("searchClear")
    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected
    private val _changes = MutableStateFlow(0)
    /**
     * Goes up when what the TV has cached may be out of date: the server says something changed, or the connection has
     * just been made and changes may have been missed.
     */
    val changes: StateFlow<Int> = _changes

    @Volatile private var socket: WebSocket? = null
    @Volatile private var offset = 0L
    private var loop: Job? = null
    @Volatile private var account: Account? = null
    private var deviceName = ""

    /** The song's position now: the server says where it was at a moment of its own clock. */
    fun position(s: ServerState? = _state.value): Long {
        if (s == null) return 0
        var p = s.posMs
        if (s.playing) {
            val elapsed = System.currentTimeMillis() + offset - s.ts
            p += if (s.active.startsWith("speaker-linkplay-")) elapsed.coerceIn(0L, 1000L) else elapsed
        }
        return if (s.durationSec > 0) p.coerceIn(0, s.durationSec * 1000L) else maxOf(p, 0)
    }

    fun start(account: Account, name: String) {
        if (this.account == account && deviceName == name && loop?.isActive == true) return
        stop()
        this.account = account
        deviceName = name
        loop = scope.launch { run() }
    }

    /** The same account with a new token: used from the next connection on, without breaking this one. */
    fun renew(account: Account) {
        if (this.account != null) this.account = account
    }

    fun stop() {
        loop?.cancel()
        loop = null
        socket?.close(1000, "bye")
        socket = null
        _connected.value = false
        _state.value = null
        _devices.value = emptyList()
        _searches.value = emptyList()
    }

    private suspend fun run() {
        var tries = 0
        while (true) {
            var mine: WebSocket? = null
            try {
                val account = this.account ?: return
                val server = account.server.trimEnd('/')
                val closed = CompletableDeferred<Unit>()
                val url = server.toHttpUrl().newBuilder().addPathSegment("ws")
                    .addQueryParameter("device", deviceId).addQueryParameter("name", deviceName).addQueryParameter("type", "tv")
                    // Offered to the other accounts at home too.
                    .addQueryParameter("shared", "1").build()
                mine = http.newWebSocket(Request.Builder().url(url).header("Authorization", "Bearer ${account.token}").build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        tries = 0
                        _connected.value = true
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (socket === webSocket) runCatching { handle(JSONObject(text)) }.onFailure { Log.w(TAG, "message", it) }
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (response?.code == 401) owner?.refused()
                        closed.complete(Unit)
                    }
                })
                socket = mine
                closed.await()
            } catch (e: CancellationException) {
                mine?.cancel()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "connect: ${e.message}")
            }
            if (socket === mine) {
                socket = null
                val last = _state.value
                if (last != null && last.active == deviceId) {
                    _state.value = last.copy(playing = false, posMs = position(last), ts = System.currentTimeMillis() + offset, active = "")
                }
            }
            mine?.cancel()
            _connected.value = false
            delay(min(15_000L, 500L shl min(tries++, 5)))
        }
    }

    private fun handle(m: JSONObject) {
        when (m.optString("t")) {
            "hello" -> {
                offset = m.optLong("now") - System.currentTimeMillis()
                m.optString("token").takeIf { it.isNotEmpty() }?.let { owner?.renewed(it) }
                _changes.update { it + 1 }
            }
            "join" -> owner?.joined(m.optString("user"), m.optString("token"))
            "release" -> owner?.released(m.optString("user"), m.optString("token"))
            "changed" -> _changes.update { it + 1 }
            "state" -> _state.value = parse(m.getJSONObject("s"))
            "searches" -> _searches.value = m.optJSONArray("q").let { a -> (0 until (a?.length() ?: 0)).map { a!!.optString(it) }.filter { it.isNotBlank() } }
            "devices" -> {
                val a = m.optJSONArray("d")
                _devices.value = (0 until (a?.length() ?: 0)).map { i ->
                    a!!.getJSONObject(i).let { Device(it.optString("id"), it.optString("name"), it.optString("type")) }
                }
            }
        }
    }

    private fun parse(o: JSONObject): ServerState {
        val q = o.optJSONArray("queue")
        val t = o.optJSONObject("track")
        return ServerState(
            (0 until (q?.length() ?: 0)).map { q!!.getLong(it) }, o.optInt("index"), o.optBoolean("playing"), o.optLong("posMs"), o.optLong("ts"),
            o.optInt("volume", 80), o.optBoolean("shuffle"), o.optString("repeat", "off"), o.optString("active"), o.optString("src"),
            t?.optLong("id") ?: 0, t?.optString("title").orEmpty(), t?.optString("artist").orEmpty(), t?.optInt("dur") ?: 0,
            o.optInt("fade"), o.optString("fadeCurve", "equal_power"), o.optBoolean("fadeNext"), o.optString("by"), o.optBoolean("endless"),
            o.optBoolean("noYoutube"), o.optBoolean("noAutoDownload"), o.optLong("seek"),
        )
    }

    /** False when there is no connection to send it on. */
    private fun send(o: JSONObject) = socket?.takeIf { _connected.value }?.send(o.toString()) ?: false

    fun command(name: String, build: JSONObject.() -> Unit = {}) = send(JSONObject().put("t", "cmd").put("c", name).apply(build))
    fun progress(song: Long, posMs: Long, seek: Long) = send(JSONObject().put("t", "progress").put("song", song).put("pos", posMs).put("ts", System.currentTimeMillis() + offset).put("seek", seek))
    fun ended(song: Long, index: Int) = send(JSONObject().put("t", "ended").put("song", song).put("index", index))

    private companion object { const val TAG = "BeeSonicTV" }
}
