package com.beesonic.tv.cast

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.util.Log
import com.beesonic.tv.BeeSonicApp
import com.beesonic.tv.MainActivity
import com.beesonic.tv.data.Song
import com.beesonic.tv.youtube.Youtube
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Makes the TV a cast target of the YouTube and YouTube Music apps, as tv-dlna does. What they cast goes into the
 * server's shared queue and plays on this TV like anything else, so every BeeSonic device sees it and can control it.
 *
 * Everything but the network calls runs on the main thread, which is the player's.
 */
class CastReceiver(private val app: BeeSonicApp) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, e -> Log.e(TAG, "error in the cast receiver", e) },
    )
    private val network = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            CoroutineExceptionHandler { _, e -> Log.e(TAG, "error in the cast connection", e) },
    )
    private val prefs = app.getSharedPreferences("yt_cast", Context.MODE_PRIVATE)
    private val audio = app.getSystemService(AudioManager::class.java)
    private val http = OkHttpClient()

    private val pid = stored("pid")
    private val cpn = UUID.randomUUID().toString().replace("-", "").take(16)
    private val incoming = Channel<Pair<LoungeSession, List<InMessage>>>(Channel.UNLIMITED)
    private val sessions = listOf(CastClient.YOUTUBE, CastClient.YOUTUBE_MUSIC).map { client ->
        LoungeSession(client, prefs, "${client.name} on ${app.deviceName}", "ytcr", "BeeSonic", "TV", network) { session, messages ->
            incoming.trySend(session to messages)
        }
    }
    private val dial = DialServer(app, { app.deviceName }, stored("uuid"), PORT, { pid }, ::launch)

    @Volatile private var active: LoungeSession? = null
    private val senders = HashMap<LoungeSession, MutableSet<String>>()

    // The sender's list, and which song of the shared queue each of its videos became.
    private var list: List<String> = emptyList()
    private var listId: String? = null
    private var ctt: String? = null
    private var params: String? = null
    private val songOf = ConcurrentHashMap<String, Long>()
    private val videoOf = ConcurrentHashMap<Long, String>()
    /** The video asked for, until the shared queue plays it. */
    private var wanted: String? = null
    private var queueing: Job? = null
    private var reported: CastState? = null

    private fun stored(name: String): String =
        prefs.getString(name, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(name, it).apply() }

    fun start() {
        scope.launch {
            for ((session, messages) in incoming) {
                for (message in messages) {
                    try {
                        handle(session, message)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "${message.name} failed", e)
                    }
                }
            }
        }
        scope.launch {
            while (true) {
                delay(1000)
                report()
            }
        }
        dial.start()
        sessions.forEach { session ->
            network.launch {
                // The network may not be up yet, as just after the TV has started.
                while (isActive) {
                    try {
                        session.begin()
                        break
                    } catch (e: Exception) {
                        Log.w(TAG, "(${session.client.name}) could not start the session, trying again: ${e.message}")
                        delay(15_000)
                    }
                }
            }
        }
    }

    fun stop() {
        dial.stop()
        scope.cancel()
        incoming.close()
        // Tells the sender apps the TV is gone, which takes the network: not waited for.
        CoroutineScope(Dispatchers.IO).launch {
            sessions.forEach { runCatching { it.end() } }
            network.cancel()
        }
    }

    /** A sender app launches the "YouTube app" on the TV with a code to pair with. Runs on the web server's thread. */
    private fun launch(data: String): String? {
        val fields = data.split("&").filter { it.contains("=") }.associate {
            Uri.decode(it.substringBefore("=")) to Uri.decode(it.substringAfter("=").replace('+', ' '))
        }
        val code = fields["pairingCode"] ?: return null
        val session = sessions.firstOrNull { it.client.theme == fields["theme"] } ?: return null
        active = session
        kotlinx.coroutines.runBlocking { session.registerPairingCode(code) }
        return pid
    }

    // ---------- what the sender apps send ----------

    private suspend fun handle(session: LoungeSession, m: InMessage) {
        Log.d(TAG, "(${session.client.name}) incoming ${m.name}")
        if (m.name == "loungeStatus") return loungeStatus(session, m)
        if (m.name == "getNowPlaying") return session.send(CastMessages.nowPlaying(m.aid, if (session === active) state() else null))
        if (m.name == "getVolume") return session.send(volumeMessage(m.aid))
        if (session !== active) return
        val player = app.player
        when (m.name) {
            // A whole list replaces what plays only on a TV nobody has picked. On somebody's account a sender can add.
            "setPlaylist" -> if (app.account.guest) setPlaylist(m) else addFromSender(session, m)
            "updatePlaylist" -> if (app.account.guest) updatePlaylist(m)
            "addVideo", "addVideos", "insertVideo", "insertVideos" -> add(m)
            "next" -> skip(1)
            "previous" -> if (player.position() > 3000) seek(0) else skip(-1)
            "pause", "stopVideo" -> if (ours()) player.pause()
            "play" -> if (ours()) player.resume() else wanted?.let { play(it, 0) }
            "seekTo" -> m.field("newTime")?.toDoubleOrNull()?.let { if (ours()) seek((it * 1000).toLong()) }
            "setVolume" -> m.field("volume")?.toIntOrNull()?.let { level ->
                // The player notices the TV's volume changing and shares it with the other devices.
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(level.coerceIn(0, 100) * max / 100f), 0)
                session.send(volumeMessage(m.aid))
            }
            "setAutoplayMode" -> session.send(CastMessages.onAutoplayModeChanged(m.aid))
        }
    }

    private fun videos(m: InMessage): List<String> =
        (m.field("videoIds") ?: m.field("videoId"))?.split(",")?.filter { it.isNotBlank() } ?: emptyList()

    private fun setPlaylist(m: InMessage) {
        val ids = videos(m)
        val index = CastQueue.indexOf(ids, m.field("currentIndex")?.toIntOrNull() ?: 0, m.field("videoId"))
        val video = ids.getOrNull(index) ?: return
        val sameList = ids == list
        list = ids
        listId = m.field("listId")?.takeIf { it.isNotBlank() }
        ctt = m.field("ctt")
        params = m.field("params")
        // The sender only gave the list again.
        if (sameList && ours() && currentVideo() == video) return
        app.startActivity(
            Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_PLAYING, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        play(video, ((m.field("currentTime")?.toDoubleOrNull() ?: 0.0) * 1000).toLong())
    }

    /** Plays one video of the list at once, then fills the shared queue with the songs around it. */
    private fun play(video: String, fromMs: Long) {
        wanted = video
        queueing?.cancel()
        queueing = scope.launch {
            report()
            try {
                val first = songId(video, resolve = true) ?: return@launch
                app.player.playCast(listOf(first), 0, fromMs, playing = true)
                fill()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not play $video: ${e.message}")
                wanted = null
            }
        }
    }

    /** Puts the sender's list in the shared queue around the song that plays, which goes on playing. */
    private suspend fun fill() {
        val video = wanted ?: currentVideo() ?: return
        val (ids, _) = CastQueue.window(list, list.indexOf(video).coerceAtLeast(0))
        if (ids.size < 2) return
        val gate = Semaphore(4)
        val songs = coroutineScope {
            ids.map { id -> async { gate.withPermit { runCatching { songId(id, resolve = false) }.getOrNull() } } }.awaitAll()
        }.filterNotNull().distinct()
        // The song may have been changed meanwhile, here or on another device.
        if (!waitFor(songOf[video] ?: return)) return
        val at = songs.indexOf(songOf[video])
        if (at < 0) return
        app.player.playCast(songs, at, app.player.position(), app.connect.state.value?.playing == true)
    }

    /** The server answers a command a moment later. */
    private suspend fun waitFor(song: Long): Boolean {
        repeat(50) {
            val s = app.connect.state.value
            if (s != null && s.trackId == song && s.active == app.connect.deviceId) return true
            delay(100)
        }
        return false
    }

    private suspend fun updatePlaylist(m: InMessage) {
        val ids = videos(m)
        if (ids.isEmpty()) {
            list = emptyList()
            queueing?.cancel()
            return
        }
        list = ids
        listId = m.field("listId")?.takeIf { it.isNotBlank() }
        if (!ours()) return
        queueing?.cancel()
        queueing = scope.launch { fill() }
    }

    /** A play from a sender on somebody's account: the video comes next, a list comes at the end. */
    private fun addFromSender(session: LoungeSession, m: InMessage) {
        val ids = videos(m)
        if (ids.isEmpty()) return
        val index = CastQueue.indexOf(ids, m.field("currentIndex")?.toIntOrNull() ?: 0, m.field("videoId"))
        val picked = if (ids.size == 1) ids else ids.drop(index.coerceIn(0, ids.size))
        add(picked, next = ids.size == 1)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(app, "Added by ${session.client.name}", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun add(m: InMessage) = add(videos(m), m.name.startsWith("insert"))

    private fun add(ids: List<String>, next: Boolean) {
        if (ids.isEmpty()) return
        scope.launch {
            // The list keeps only what was queued, so that it and the server's queue go on agreeing.
            val found = ids.take(CastQueue.MAX).mapNotNull { id -> runCatching { songId(id, resolve = false) }.getOrNull()?.let { id to it } }
            if (found.isEmpty()) return@launch
            val at = list.indexOf(currentVideo()) + 1
            val videos = found.map { it.first }
            list = if (next && at > 0) list.toMutableList().apply { addAll(at, videos) } else list + videos
            app.connect.command("add_queue") { put("ids", JSONArray(found.map { it.second })); put("next", next) }
        }
    }

    private fun skip(step: Int) {
        if (!app.account.guest && !ours()) return
        val index = list.indexOf(wanted ?: currentVideo())
        val target = list.getOrNull(index + step) ?: return
        val song = songOf[target]
        val at = app.connect.state.value?.queue?.indexOf(song) ?: -1
        if (ours() && song != null && at >= 0) {
            wanted = target
            app.connect.command("play_index") { put("index", at) }
        } else play(target, 0)
    }

    private fun seek(ms: Long) { app.connect.command("seek") { put("pos", ms) } }

    /** The song id of a video in the shared queue. The server downloads nothing for this. */
    private suspend fun songId(video: String, resolve: Boolean): Long? {
        songOf[video]?.let { return it }
        val about = withContext(Dispatchers.IO) { if (resolve) full(video) else brief(video) }
        val id = app.api!!.youtubeSongIds(about).firstOrNull() ?: return null
        songOf[video] = id
        videoOf[id] = video
        return id
    }

    /** For the song about to play: its stream address is asked for too, and is then ready. */
    private fun full(video: String): Song {
        val stream = Youtube.resolve(video)
        return Song(stream.title, stream.artist, cover(video), videoId = video, durationSec = stream.durationSec.toInt())
    }

    /** Title and artist only, which YouTube gives far faster than the streams. */
    private fun brief(video: String): Song {
        val url = "https://www.youtube.com/oembed?format=json&url=" + Uri.encode("https://www.youtube.com/watch?v=$video")
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            // Some videos may not be embedded, and are refused here.
            if (!r.isSuccessful) return full(video)
            val o = JSONObject(r.body!!.string())
            return Song(o.optString("title"), o.optString("author_name").removeSuffix(" - Topic"), cover(video), videoId = video)
        }
    }

    private fun cover(video: String) = "https://i.ytimg.com/vi/$video/hqdefault.jpg"

    private fun loungeStatus(session: LoungeSession, m: InMessage) {
        val devices = runCatching { JSONArray(m.field("devices") ?: "[]") }.getOrDefault(JSONArray())
        val current = (0 until devices.length()).mapNotNull { devices.optJSONObject(it) }
            .filter { it.optString("type") == "REMOTE_CONTROL" }.map { it.optString("id") }.filter { it.isNotEmpty() }.toSet()
        val known = senders.getOrPut(session) { mutableSetOf() }
        val joined = current - known
        val left = known - current
        known.clear()
        known.addAll(current)
        if (joined.isNotEmpty()) active = session
        session.send(CastMessages.onHasPreviousNextChanged(m.aid, hasPrevious(), hasNext()), CastMessages.onAutoplayModeChanged(m.aid))
        if (joined.isNotEmpty()) {
            val state = state()
            session.send(CastMessages.nowPlaying(m.aid, state), CastMessages.onStateChange(m.aid, state), volumeMessage(m.aid))
        }
        // The TV stops when the user disconnects the last sender, not when one just goes away, such as a locked phone.
        val explicit = m.field("connectionEventDetails")?.let { runCatching { JSONObject(it) }.getOrNull() }?.optString("ui") == "true"
        if (left.isNotEmpty() && explicit && senders.values.all { it.isEmpty() } && ours()) app.player.pause()
    }

    // ---------- what the sender apps are told ----------

    private fun currentVideo(): String? = app.connect.state.value?.let { videoOf[it.trackId] }

    /** Whether this TV is playing a song that was cast to it. */
    private fun ours(): Boolean = app.connect.state.value?.active == app.connect.deviceId && currentVideo() != null

    private fun hasPrevious() = list.indexOf(wanted ?: currentVideo()) > 0
    private fun hasNext() = list.indexOf(wanted ?: currentVideo()) in 0 until list.size - 1

    /** The video asked for is now the one the shared queue plays. */
    private fun arrived() {
        if (ours() && currentVideo() == wanted) wanted = null
    }

    private fun state(): CastState {
        val queue = app.player.queue.value
        arrived()
        val video = wanted ?: currentVideo().takeIf { ours() }
        val status = when {
            video == null -> Status.IDLE
            wanted != null || queue.loading -> Status.LOADING
            queue.playing -> Status.PLAYING
            else -> Status.PAUSED
        }
        val loaded = status == Status.PLAYING || status == Status.PAUSED
        return CastState(
            status, video,
            positionSeconds = if (loaded) app.player.position() / 1000.0 else 0.0,
            durationSeconds = if (loaded) app.player.duration() / 1000.0 else 0.0,
            listId = listId, index = list.indexOf(video), ctt = ctt, params = params, cpn = cpn,
        )
    }

    private fun volumeMessage(aid: Long?): OutMessage {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return CastMessages.onVolumeChanged(aid, audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max, audio.isStreamMute(AudioManager.STREAM_MUSIC))
    }

    /** Tells the connected sender what changed since the last time. */
    private fun report() {
        // Also with no sender connected, or "next" would later go on from an old song.
        arrived()
        val session = active ?: return
        if (senders[session].isNullOrEmpty()) return
        val state = state()
        val last = reported
        val newSong = last == null || last.videoId != state.videoId || last.index != state.index
        val newStatus = last == null || last.status != state.status
        // While playing the sender counts the time itself; it only has to hear of jumps.
        val jumped = last != null && state.status == Status.PLAYING && abs(state.positionSeconds - last.positionSeconds - 1) > 3
        val resized = last != null && abs(state.durationSeconds - last.durationSeconds) > 1
        reported = state
        if (!newSong && !newStatus && !jumped && !resized) return
        session.send(CastMessages.onStateChange(null, state))
        if (newSong || newStatus) {
            session.send(CastMessages.nowPlaying(null, state), CastMessages.onHasPreviousNextChanged(null, hasPrevious(), hasNext()))
        }
    }

    private companion object {
        const val TAG = "YtCast"
        /** Not tv-dlna's 3000, so the two can run on one TV. */
        const val PORT = 8586
    }
}
