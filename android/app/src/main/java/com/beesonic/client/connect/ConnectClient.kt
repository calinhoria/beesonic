package com.beesonic.client.connect

import com.beesonic.client.data.Api
import com.beesonic.client.data.Device
import com.beesonic.client.data.PState
import com.beesonic.client.data.Prefs
import com.beesonic.client.data.Track
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/**
 * Spotify-Connect-style sync: one authoritative player state per user lives on the server.
 * This device is one "device" of that user; it controls the shared state and, when it is the
 * active device, plays the audio (see PlaybackService).
 */
class ConnectClient(private val prefs: Prefs, private val api: Api) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<PState?>(null)
    /** YouTube download progress by video id (done/error stay in the map so rows can show a check) and by song id (only while running). */
    private val _yt = MutableStateFlow<Map<String, com.beesonic.client.data.YtProg>>(emptyMap())
    val yt: StateFlow<Map<String, com.beesonic.client.data.YtProg>> = _yt
    private val _ytSong = MutableStateFlow<Map<Long, com.beesonic.client.data.YtProg>>(emptyMap())
    val ytSong: StateFlow<Map<Long, com.beesonic.client.data.YtProg>> = _ytSong
    /** Bumped on every download-queue change ("dl"), so lists reload. */
    private val _dl = MutableStateFlow(0L)
    val dl: StateFlow<Long> = _dl
    /** Live progress of the song each queue item is fetching, by item id. */
    private val _dlLive = MutableStateFlow<Map<Long, com.beesonic.client.data.YtProg>>(emptyMap())
    val dlLive: StateFlow<Map<Long, com.beesonic.client.data.YtProg>> = _dlLive
    private val _ytAdd = MutableStateFlow<Map<String, com.beesonic.client.data.YtAddProg>>(emptyMap())
    val ytAdd: StateFlow<Map<String, com.beesonic.client.data.YtAddProg>> = _ytAdd
    private val _offline = MutableStateFlow(false)
    /** Offline mode: no server; the queue and transport are handled here, with songs from the offline store. */
    val offline: StateFlow<Boolean> = _offline
    private var automaticOffline = false
    @Volatile var store: com.beesonic.client.data.OfflineStore? = null
    private var lq = emptyList<Long>(); private var li = 0; private var lPlaying = false; private var lPos = 0L
    private var lVol = 80; private var lShuf = false; private var lRep = "off"; private var lVer = 0L
    private var lFade = 0
    private var lCurve = "equal_power"
    private var lFadeNext = false
    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    private val _connected = MutableStateFlow(false)
    private val _authFailed = MutableStateFlow(false)
    val state: StateFlow<PState?> = _state
    val devices: StateFlow<List<Device>> = _devices

    /** The TV whose own session this phone has joined: what is shown and controlled is that TV's, not this phone's. */
    private val _joined = MutableStateFlow<Device?>(null)
    val joined: StateFlow<Device?> = _joined
    fun joinSession(id: String) = cmd("joinsession") { put("device", id) }

    /** Somebody at home who asks to take over a TV that this account has. */
    data class TakeRequest(val rid: Long, val from: String, val tv: String)
    private val _takeRequest = MutableStateFlow<TakeRequest?>(null)
    val takeRequest: StateFlow<TakeRequest?> = _takeRequest
    fun answerTake(rid: Long, ok: Boolean) { _takeRequest.value = null; cmd("takeanswer") { put("rid", rid); put("on", ok) } }
    /** Asks the account that has a TV for it. The server lets an account ask once in a session. */
    fun requestTake(id: String, play: Boolean) = cmd("requesttake") { put("device", id); put("play", play) }

    /** Who joined this phone's session on a TV, and whether joining is on. */
    data class Session(val allow: Boolean = false, val guests: List<String> = emptyList())
    private val _session = MutableStateFlow(Session())
    val session: StateFlow<Session> = _session
    fun setAllowJoin(on: Boolean) = cmd("allowjoin") { put("on", on) }
    /** Hides a device from this account's device list, or shows it again (kept by the server for every device). */
    fun hideDevice(id: String, hide: Boolean) = cmd("hidedevice") { put("device", id); put("on", hide) }

    /** Short things to tell the person: the answer to a request. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice
    fun noticeShown() { _notice.value = null }
    fun leaveSession() = cmd("leavesession")
    val connected: StateFlow<Boolean> = _connected
    val authFailed: StateFlow<Boolean> = _authFailed

    /** The user picked another device in the Connect picker: keep playing there instead of "play here". */
    @Volatile var preferRemote = false

    @Volatile private var ws: WebSocket? = null
    @Volatile private var offset = 0L
    @Volatile private var bestRtt = Long.MAX_VALUE
    @Volatile private var running = false
    private var tries = 0
    private var loop: Job? = null

    val deviceId get() = prefs.deviceId
    fun serverNow() = System.currentTimeMillis() + offset

    fun durationMs(s: PState? = _state.value): Long = (s?.track?.durationSec ?: 0) * 1000L
    fun positionMs(s: PState? = _state.value): Long {
        if (s == null) return 0
        var p = s.posMs
        if (s.playing) {
            val elapsed = serverNow() - s.ts
            p += if (s.active.startsWith("speaker-linkplay-")) elapsed.coerceIn(0L, 1000L) else elapsed
        }
        val d = durationMs(s)
        return if (d > 0) p.coerceIn(0, d) else maxOf(p, 0)
    }

    fun isActiveHere(s: PState? = _state.value) = s != null && s.active == prefs.deviceId
    fun activeDevice(s: PState? = _state.value): Device? = _devices.value.firstOrNull { it.id == s?.active }

    fun start() {
        if (running || !prefs.loggedIn) return
        if (prefs.offlineMode) { synchronized(this) { if (!_offline.value) enterOffline(automatic = false) }; return }
        running = true; _authFailed.value = false
        loop = scope.launch { runLoop() }
    }

    /** Reconnects now, for a setting the server learns of when the socket opens. */
    fun reconnect() { ws?.close(1000, "settings") }

    @Synchronized
    fun stop() {
        running = false
        loop?.cancel(); ws?.close(1000, "bye"); ws = null
        _connected.value = false; _state.value = null; _devices.value = emptyList(); _joined.value = null; _takeRequest.value = null; _session.value = Session()
        api.useLocalAddress(null)
        _ytSong.value = emptyMap()
        automaticOffline = false
        _offline.value = false
    }

    private suspend fun runLoop() {
        var skipLocal = false
        while (running) {
            val candidate = api.localCandidate.value
            var socket: WebSocket? = null
            try {
                val local = if (skipLocal) null else candidate?.takeIf { address ->
                    try {
                        api.cookieLogin(address, local = true)
                        true
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                }
                skipLocal = false
                val address = local ?: prefs.server
                if (local == null) api.cookieLogin(address)
                if (candidate != api.localCandidate.value) continue
                val closed = CompletableDeferred<Unit>()
                val url = address.toHttpUrl().newBuilder().addPathSegment("ws")
                    .addQueryParameter("device", prefs.deviceId).addQueryParameter("name", prefs.deviceName)
                    .addQueryParameter("type", "phone").apply { if (prefs.allowAsTarget) addQueryParameter("target", "1") }.build()
                socket = api.http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        if (ws !== webSocket) return
                        tries = 0; _connected.value = true; bestRtt = Long.MAX_VALUE
                        api.useLocalAddress(local)
                        scope.launch { repeat(4) { webSocket.send("""{"t":"ping","client":${System.currentTimeMillis()}}"""); delay(250) } }
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (ws === webSocket) runCatching { handle(JSONObject(text)) }
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { closed.complete(Unit) }
                })
                ws = socket
                val routeChanged = coroutineScope {
                    val changed = async { api.localCandidate.first { it != candidate } }
                    try {
                        select {
                            closed.onAwait { false }
                            changed.onAwait { true }
                        }
                    } finally {
                        changed.cancel()
                    }
                }
                if (routeChanged) tries = 0
                else if (local != null) skipLocal = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: com.beesonic.client.data.ApiException) {
                if (e.message?.startsWith("Wrong") == true) { _authFailed.value = true; running = false; break }
            } catch (_: Exception) { } finally {
                if (ws === socket) {
                    ws = null
                    // A route change can reconnect before the server sees the old socket close.
                    // Keep the local player silent until a fresh session requests playback.
                    val last = _state.value
                    if (!_offline.value && last != null && isActiveHere(last)) {
                        _state.value = last.copy(playing = false, posMs = positionMs(last), ts = serverNow(), active = "")
                    }
                }
                socket?.cancel()
            }
            _connected.value = false
            _joined.value = null // a new connection starts in this phone's own session
            _takeRequest.value = null; _session.value = Session()
            // A download can finish while the socket is down, so its last progress is no longer live.
            _ytSong.value = emptyMap()
            if (!running) break
            if (candidate != api.localCandidate.value || skipLocal) continue
            val retryDelay = min(15000L, 400L * (1L shl min(tries++, 6))) + (0..300).random()
            kotlinx.coroutines.withTimeoutOrNull(retryDelay) { api.localCandidate.first { it != candidate } }
        }
    }

    private fun verifyLocalNetwork(address: String) {
        val socket = ws ?: return
        val url = runCatching { address.toHttpUrl() }.getOrNull() ?: return
        if (!url.encodedPath.matches(Regex("/lan-check/[a-f0-9]{40}")) ||
            com.beesonic.client.data.LocalServer.normalize(address) == null) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val client = api.http.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES)
                    .followRedirects(false).callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
                client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    val proof = r.peekBody(65).string()
                    if (r.isSuccessful && ws === socket && proof.matches(Regex("[a-f0-9]{64}"))) {
                        api.lanProof = proof
                        socket.send(JSONObject().put("t", "lan").put("device", proof).toString())
                    }
                }
            }
        }
    }

    private fun handle(m: JSONObject) {
        when (m.optString("t")) {
            "lan" -> verifyLocalNetwork(m.optString("url"))
            "hello" -> {
                api.lanProof = null
                offset = m.optLong("now") - System.currentTimeMillis()
            }
            "pong" -> {
                val rtt = System.currentTimeMillis() - m.optLong("client")
                if (rtt < bestRtt) { bestRtt = rtt; offset = m.optLong("now") + rtt / 2 - System.currentTimeMillis() }
            }
            "state" -> acceptServerState(parseState(m.getJSONObject("s")))
            "changed" -> m.optJSONArray("k")?.let { a -> api.invalidate(List(a.length()) { a.getString(it) }) }
            "devices" -> _devices.value = parseDevices(m.optJSONArray("d"))
            "joined" -> _joined.value = m.optString("device").takeIf { it.isNotEmpty() }?.let { Device(it, m.optString("name"), "tv", false, guest = m.optBoolean("guest")) }
            // The TV that was joined is gone: back to this phone's own session.
            "sessionended" -> cmd("leavesession")
            "session" -> _session.value = Session(m.optBoolean("allow"), m.optJSONArray("guests").let { a -> List(a?.length() ?: 0) { a!!.optString(it) } })
            "takeover" -> _takeRequest.value = TakeRequest(m.optLong("rid"), m.optString("from"), m.optString("tv"))
            "takeresult" -> _notice.value = when {
                m.optBoolean("ok") -> "${m.optString("tv")} is yours"
                m.optString("why") == "asked" -> "You have asked for ${m.optString("tv")} already"
                m.optString("why") == "away" -> "Nobody is on to answer for ${m.optString("tv")}"
                m.optString("why") == "timeout" -> "No answer about ${m.optString("tv")}"
                m.optString("why") == "gone" -> "${m.optString("tv")} has changed hands"
                else -> "${m.optString("tv")} was not given"
            }
            "searches" -> m.optJSONArray("q")?.let { a -> prefs.saveRecent(List(a.length()) { a.optString(it) }.filter { it.isNotBlank() }) }
            "yt" -> {
                val id = m.optString("id"); val sid = m.optLong("sid"); val st = m.optString("st")
                val pr = com.beesonic.client.data.YtProg(st, m.optDouble("p", 0.0).toFloat())
                _yt.value = _yt.value + (id to pr)
                if (sid > 0) {
                    _ytSong.value = when (st) {
                        "queued", "downloading", "converting" -> _ytSong.value + (sid to pr)
                        else -> _ytSong.value - sid
                    }
                }
                val item = m.optLong("item")
                if (item != 0L) _dlLive.value = if (st == "done" || st == "error") _dlLive.value - item else _dlLive.value + (item to pr)
            }
            "dl" -> _dl.value = _dl.value + 1
            "ytadd" -> _ytAdd.value = _ytAdd.value + (m.optString("id") to com.beesonic.client.data.YtAddProg(m.optString("state"), m.optInt("done"), m.optInt("total"), m.optString("err")))
        }
    }

    private fun parseState(o: JSONObject): PState {
        val q = o.optJSONArray("queue")
        val queue = if (q == null) emptyList() else List(q.length()) { q.getLong(it) }
        val t = o.optJSONObject("track")?.let {
            Track(it.optLong("id"), it.optString("title"), it.optString("artist"), it.optString("album"), it.optLong("albumId"),
                0, it.optInt("dur"), it.optBoolean("starred"))
        }
        return PState(o.optLong("v"), queue, o.optInt("index"), o.optBoolean("playing"), o.optLong("posMs"), o.optLong("ts"),
            o.optInt("volume", 80), o.optBoolean("shuffle"), o.optString("repeat", "off"), o.optString("active"), t, o.optString("by"), o.optString("src"),
            o.optInt("fade"), o.optString("fadeCurve", "equal_power"), o.optBoolean("fadeNext"), o.optBoolean("endless"),
            o.optBoolean("noYoutube"), o.optBoolean("noAutoDownload"), o.optString("speakerPreset"), o.optLong("seek"))
    }

    private fun parseDevices(a: JSONArray?): List<Device> =
        if (a == null) emptyList() else List(a.length()) { a.getJSONObject(it).let { d -> Device(d.optString("id"), d.optString("name"), d.optString("type"), d.optBoolean("active"), d.optBoolean("shared"), d.optBoolean("guest"), d.optString("host"), d.optBoolean("join"), d.optBoolean("hidden"), d.optString("web"), d.optBoolean("unavailable")) } }

    // ---------- recent searches (kept per account on the server, shown on every device) ----------
    val searches: StateFlow<List<String>> get() = prefs.recentSearches
    fun addSearch(q: String) { prefs.addRecentSearch(q); send(JSONObject().put("t", "cmd").put("c", "search").put("q", q)) }
    fun removeSearch(q: String) { prefs.removeRecentSearch(q); send(JSONObject().put("t", "cmd").put("c", "searchDel").put("q", q)) }
    fun clearSearches() { prefs.clearRecentSearches(); send(JSONObject().put("t", "cmd").put("c", "searchClear")) }

    // ---------- outgoing ----------
    fun send(o: JSONObject): Boolean = ws?.send(o.toString()) ?: false

    fun cmd(c: String, build: JSONObject.() -> Unit = {}): Boolean {
        val o = JSONObject().put("t", "cmd").put("c", c); o.build()
        if (_offline.value) { localCmd(c, o); return true }
        return send(o)
    }

    @Synchronized
    private fun acceptServerState(state: PState) {
        if (!running || (_offline.value && !automaticOffline)) return
        if (automaticOffline) {
            automaticOffline = false
            lPlaying = false
            _offline.value = false
        }
        _state.value = state
        stateFrom = ws
        rememberQueue(state.queue, state.index)
        takeForCar(state)
    }

    /** The connection the state came from: after a reconnect the old state is still shown until the new one is here. */
    private var stateFrom: WebSocket? = null
    /** The phone is in a car and playback has yet to move to it. */
    @Volatile private var carWaiting = false

    /**
     * Android Auto started or ended. In the car the phone is the speaker, so what another device plays moves here, once:
     * a device picked during the drive is left alone.
     */
    @Synchronized
    fun setInCar(on: Boolean) {
        carWaiting = on
        val s = _state.value
        if (on && s != null && _connected.value && !_offline.value && stateFrom === ws) takeForCar(s)
    }

    /**
     * Asked again with every state until the server says this phone is the player: the phone often leaves the home
     * Wi-Fi as it connects to the car, and what was sent just then is lost.
     */
    private fun takeForCar(s: PState) {
        if (!carWaiting) return
        when {
            // Somebody else's TV: back to this phone's own session, whose state comes next.
            _joined.value != null -> leaveSession()
            s.active.isEmpty() || isActiveHere(s) -> carWaiting = false
            else -> transfer(prefs.deviceId, null)
        }
    }

    private fun rememberQueue(queue: List<Long>, index: Int) {
        val v = if (queue.isEmpty()) "" else "${queue.getOrNull(index) ?: queue[0]}:${queue.joinToString(",")}"
        if (v != prefs.lastQueue) prefs.lastQueue = v
    }

    /** The saved songs were read (or changed): an offline queue can name its playing song now. */
    @Synchronized
    fun refreshLocal() { if (_offline.value && _state.value?.track == null && lq.isNotEmpty()) publishLocal() }

    @Synchronized
    fun useOfflineFallback() {
        if (running && !_connected.value && !_offline.value && prefs.offlineBudget < 0) enterOffline(automatic = true)
    }

    @Synchronized
    fun setOffline(on: Boolean) {
        prefs.offlineMode = on
        if (on == _offline.value) return
        if (on) enterOffline(automatic = false)
        else {
            automaticOffline = false
            _offline.value = false; lPlaying = false; _state.value = null
            start()
        }
    }

    private fun enterOffline(automatic: Boolean) {
        val s = _state.value
        val pos = positionMs(s)
        if (!automatic) stop()
        automaticOffline = automatic
        // With no server since the app started there is no session: the queue is the last one seen.
        val kept = prefs.lastQueue
        val queue = s?.queue?.takeIf { it.isNotEmpty() } ?: kept.substringAfter(':', "").split(',').mapNotNull { it.toLongOrNull() }
        val current = s?.track?.id ?: kept.substringBefore(':').toLongOrNull()
        val listed = store?.entries?.value.orEmpty().isNotEmpty() // not read yet at app start: keep them all
        lq = queue.filter { !listed || store?.has(it) == true }.distinct()
        li = current?.let { lq.indexOf(it) }?.coerceAtLeast(0) ?: 0
        val sameTrack = s?.track != null && lq.getOrNull(li) == s.track.id
        lPos = if (sameTrack) pos else 0L
        lPlaying = false
        lFade = s?.fade ?: 0; lCurve = s?.fadeCurve ?: "equal_power"; lFadeNext = s?.fadeNext == true
        lVol = s?.volume ?: 80; lShuf = s?.shuffle ?: false; lRep = s?.repeat ?: "off"
        _offline.value = true
        publishLocal()
    }

    private fun publishLocal() {
        val id = lq.getOrNull(li)
        val t = id?.let { store?.entries?.value?.get(it)?.track }
        rememberQueue(lq, li)
        _state.value = PState(++lVer, lq, li, lPlaying && t != null, lPos, serverNow(), lVol, lShuf, lRep, prefs.deviceId, t, "offline", "Offline", lFade, lCurve, lFadeNext, seek = lSeek)
    }

    private var lSeek = 0L

    private fun localEnded() {
        lSeek++
        when {
            lRep == "one" -> { lPos = 0; lPlaying = true }
            li + 1 < lq.size -> { li++; lPos = 0; lPlaying = true }
            lRep == "all" && lq.isNotEmpty() -> { li = 0; lPos = 0; lPlaying = true }
            else -> { lPlaying = false; lPos = 0 }
        }
        publishLocal()
    }

    private fun localCmd(c: String, o: JSONObject) {
        val cur = positionMs()
        val cached = { id: Long -> store?.has(id) == true }
        fun ids(): List<Long> = o.optJSONArray("ids")?.let { a -> List(a.length()) { a.getLong(it) } } ?: emptyList()
        if (c in setOf("seek", "next", "prev", "play_index", "set_queue", "play_one", "remove", "clear")) lSeek++
        when (c) {
            "play" -> { lPos = cur; lPlaying = lq.isNotEmpty() }
            "pause" -> { lPos = cur; lPlaying = false }
            "toggle" -> { lPos = cur; lPlaying = !lPlaying && lq.isNotEmpty() }
            "seek" -> lPos = o.optLong("pos")
            "next" -> if (li + 1 < lq.size) { li++; lPos = 0 } else if (lRep == "all" && lq.isNotEmpty()) { li = 0; lPos = 0 }
            "prev" -> if (cur > 3000 || li == 0) lPos = 0 else { li--; lPos = 0 }
            "play_index" -> { li = o.optInt("index").coerceIn(0, maxOf(0, lq.lastIndex)); lPos = 0; lPlaying = lq.isNotEmpty() }
            "move" -> { val f = o.optInt("from"); val t = o.optInt("to")
                if (f in lq.indices && t in lq.indices && f != t) {
                    val curId = lq.getOrNull(li)
                    lq = lq.toMutableList().also { it.add(t, it.removeAt(f)) }
                    if (curId != null) li = lq.indexOf(curId).coerceAtLeast(0)
                } }
            "remove" -> { val i = o.optInt("index"); if (i in lq.indices) { lq = lq.toMutableList().also { it.removeAt(i) }; if (i < li) li-- else if (i == li) lPos = 0; li = li.coerceIn(0, maxOf(0, lq.lastIndex)) } }
            "clear" -> { lq = emptyList(); li = 0; lPos = 0; lPlaying = false }
            "add_queue" -> {
                // a song already in the queue moves to the new place instead of being added twice; the playing one stays
                val curId = lq.getOrNull(li)
                val add = ids().filter(cached).distinct().filter { it != curId }
                val rest = lq.filter { it !in add }
                li = curId?.let { rest.indexOf(it) }?.coerceAtLeast(0) ?: 0
                lq = if (o.optBoolean("next") && rest.isNotEmpty()) rest.toMutableList().also { it.addAll((li + 1).coerceAtMost(it.size), add) } else rest + add
            }
            "play_one" -> {
                val add = ids().filter(cached).distinct()
                if (add.isNotEmpty()) {
                    val there = if (add.size == 1) lq.indexOf(add[0]) else -1
                    if (there >= 0) li = there else {
                        val at = if (lq.isEmpty()) 0 else (li + 1).coerceAtMost(lq.size)
                        val before = lq.take(at).filter { it !in add }
                        lq = before + add + lq.drop(at).filter { it !in add }
                        li = before.size
                    }
                    lPos = 0; lPlaying = true
                }
            }
            "set_queue" -> {
                val all = ids(); val start = all.getOrNull(o.optInt("index"))
                lq = all.filter(cached).distinct(); li = start?.let { lq.indexOf(it) }?.coerceAtLeast(0) ?: 0
                lPos = 0; lPlaying = o.optBoolean("play", true) && lq.isNotEmpty()
            }
            "volume" -> lVol = o.optInt("vol", 80)
            "shuffle" -> lShuf = o.optBoolean("on")
            "repeat" -> lRep = o.optString("mode", "off")
        }
        publishLocal()
    }

    fun sendProgress(song: Long, posMs: Long, seek: Long) { if (_offline.value) { lPos = posMs; return }; send(JSONObject().put("t", "progress").put("song", song).put("pos", posMs).put("ts", serverNow()).put("seek", seek)) }
    fun sendEnded(song: Long, index: Int): Boolean { if (_offline.value) { localEnded(); return true }; return send(JSONObject().put("t", "ended").put("song", song).put("index", index)) }

    // ---------- high-level helpers ----------
    fun play() = cmd("play"); fun pause() = cmd("pause"); fun toggle() = cmd("toggle")
    fun next() = cmd("next"); fun prev() = cmd("prev")
    fun seek(posMs: Long) = cmd("seek") { put("pos", posMs) }
    fun setVolume(v: Int) = cmd("volume") { put("vol", v.coerceIn(0, 100)) }
    fun setShuffle(on: Boolean) = cmd("shuffle") { put("on", on) }
    fun setEndless(on: Boolean) = cmd("endless") { put("on", on) }
    fun cycleRepeat() = cmd("repeat") { put("mode", when (_state.value?.repeat) { "off" -> "all"; "all" -> "one"; else -> "off" }) }
    /** In somebody else's session: songs are added one at a time and played, and nothing is taken out or moved. */
    val limitedSession: Boolean get() = _joined.value?.let { !it.guest } == true
    private fun notAllowed(): Boolean { _notice.value = "In someone else's session you can add and play songs, one at a time"; return false }

    fun playIndex(i: Int) = cmd("play_index") { put("index", i) }
    fun removeAt(i: Int) = if (limitedSession) notAllowed() else cmd("remove") { put("index", i) }
    /** Moves the queue entry at [from] to position [to] (the playing song keeps playing). */
    fun move(from: Int, to: Int) = if (limitedSession) notAllowed() else cmd("move") { put("from", from); put("to", to) }
    fun clearQueue() = if (limitedSession) notAllowed() else cmd("clear")
    fun addToQueue(ids: List<Long>, next: Boolean) =
        if (limitedSession && ids.size != 1) notAllowed() else cmd("add_queue") { put("ids", JSONArray(ids)); put("next", next) }
    /** [play] null: goes on playing, or stays paused, as it is on the server. */
    fun transfer(deviceId: String, play: Boolean?) {
        preferRemote = deviceId != prefs.deviceId
        if (preferRemote) carWaiting = false
        cmd("transfer") { put("device", deviceId); if (play != null) put("play", play) }
    }

    /** Replace the queue (windowed like the web client) and start playing — here unless a remote device was chosen. */
    /** [ref]: what is played, when it is one thing ("playlist:12"), for the server's "Last played". */
    fun playQueue(ids: List<Long>, index: Int, shuffle: Boolean = false, src: String = "", forceLocal: Boolean = false, ref: String = "", playlist: Boolean = ref.startsWith("playlist:")) {
        if (ids.isEmpty()) return
        if (limitedSession) { // the song picked is added after the playing one, and plays
            cmd("play_one") { put("ids", JSONArray(listOf(ids[index.coerceIn(0, ids.lastIndex)]))) }
            return
        }
        if (!playlist) { // only a playlist replaces the queue: the rest goes after the playing song
            val now = if (shuffle) ids.shuffled() else ids.drop(index.coerceIn(0, ids.lastIndex))
            cmd("play_one") { put("ids", JSONArray(now.take(500))) }
            playHereUnlessRemote(forceLocal)
            return
        }
        if (shuffle && _state.value?.shuffle != true) setShuffle(true)
        val (win, i) = if (ids.size <= 500) ids to index else {
            val s = maxOf(0, minOf(index - 100, ids.size - 500)); ids.subList(s, s + 500) to (index - s)
        }
        cmd("set_queue") { put("ids", JSONArray(win)); put("index", i); put("play", true); put("src", src); if (ref.isNotEmpty()) put("ref", ref) }
        playHereUnlessRemote(forceLocal)
    }

    private fun playHereUnlessRemote(forceLocal: Boolean) {
        val s = _state.value
        if ((forceLocal || !preferRemote) && s != null && s.active != prefs.deviceId) transfer(prefs.deviceId, true)
    }
}
