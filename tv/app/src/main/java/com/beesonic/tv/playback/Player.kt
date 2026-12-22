package com.beesonic.tv.playback

import android.content.Context
import android.media.AudioManager
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player as MediaPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.beesonic.tv.data.Api
import com.beesonic.tv.data.ApiException
import com.beesonic.tv.data.Connect
import com.beesonic.tv.data.ServerState
import com.beesonic.tv.data.Song
import com.beesonic.tv.youtube.Youtube
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A player whose sound also goes to [tap], before the volume: the visualizer moves the same at any volume. */
private fun tapped(context: Context, tap: AudioTap): ExoPlayer {
    val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(TeeAudioProcessor(tap)))
                .build()
    }
    return ExoPlayer.Builder(context, renderers).build()
}

/** The shared queue as the screens show it. */
data class Queue(
    val name: String = "",
    val songs: List<Song> = emptyList(),
    val index: Int = 0,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val shuffled: Boolean = false,
    val repeat: String = "off",
    val error: String? = null,
    /** This TV is the device that makes the sound. */
    val here: Boolean = false,
    /** The id of the active device, empty when none is. */
    val active: String = "",
    /** Crossfade seconds, 0 when off. */
    val fade: Int = 0,
    /** The song that follows this one, when it is known. */
    val next: Song? = null,
    /** While one song fades into the next: when the fade will be done. 0 otherwise. */
    val fadeEnds: Long = 0,
    val endless: Boolean = false,
) {
    val current: Song? get() = songs.getOrNull(index)
}

/**
 * The TV's side of the server's player: it shows the shared queue, sends what the remote asks as commands, and makes
 * the sound while the TV is the active device. Library files come from the server; what is only on YouTube is streamed
 * from there by the TV.
 */
class Player(context: Context, private val api: () -> Api, private val connect: Connect) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val system = context.getSystemService(AudioManager::class.java)
    private val firstTap = AudioTap()
    private val secondTap = AudioTap()
    private val first = tapped(context, firstTap)
    private val second = tapped(context, secondTap)
    private val fader = Crossfade(scope, first, second, ::gain) { publish(); connect.state.value?.let(::prepareNext) }
    /** The player being heard; the two swap at each crossfade. */
    val audio: ExoPlayer get() = fader.current
    /** The sound of the player being heard, for the visualizer. Each player has its own, so a fade never mixes them up. */
    val tap: AudioTap get() = if (fader.current === first) firstTap else secondTap
    /** The song whose end the server was already told about, to fade out of it. */
    private var asked = 0L
    private var preparing: Job? = null
    private var preparingId = 0L
    private val _queue = MutableStateFlow(Queue())
    val queue: StateFlow<Queue> = _queue

    private val known = HashMap<Long, Song>()
    private var described: Job? = null
    /** The song in the audio player, 0 when none. */
    private var loaded = 0L
    /** The state's seek counter this player has obeyed: the position moves only when a command moved it. */
    private var seekSeen = 0L
    private var loading: Job? = null
    private var failures = 0
    private var retried = false
    private var error: String? = null
    /** Not null while this TV is playing and its volume is the shared one. */
    private var volume: VolumeSync? = null

    init {
        first.setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
        second.setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
        listen(first)
        listen(second)
        // In the last seconds of a song the server is asked to move on, and its answer starts the fade.
        scope.launch {
            while (true) {
                delay(100)
                val s = connect.state.value ?: continue
                if (s.fade <= 0 || !s.playing || s.active != connect.deviceId || loaded != s.trackId || asked == loaded) continue
                val length = audio.duration
                if (!audio.isPlaying || !fader.readyFor(nextId(s)) || length < s.fade * 2000L || length - audio.currentPosition > s.fade * 1000L) continue
                if (connect.ended(loaded, s.index)) asked = loaded
            }
        }
        scope.launch { connect.state.collectLatest { s -> if (s != null) { describe(s); sync(s); publish() } else { unload(); publish() } } }
        scope.launch {
            connect.connected.collectLatest { up ->
                if (!up) unload()
                publish()
            }
        }
        // The TV remote changes the volume without telling the app.
        scope.launch {
            while (true) {
                delay(500)
                volume?.local(system.getStreamVolume(AudioManager.STREAM_MUSIC))?.let(::shareVolume)
            }
        }
        scope.launch {
            while (true) {
                delay(4000)
                if (loaded != 0L && audio.isPlaying) connect.progress(loaded, audio.currentPosition, seekSeen)
            }
        }
    }

    /** Both players report; only the one being heard counts. */
    private fun listen(player: ExoPlayer) {
        player.addListener(object : MediaPlayer.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                val s = connect.state.value ?: return
                if (player !== audio || loaded == 0L || s.active != connect.deviceId) return
                if (state == MediaPlayer.STATE_ENDED && asked != loaded) connect.ended(loaded, s.index)
                if (state == MediaPlayer.STATE_READY) {
                    failures = 0
                    // The server's clock ran on while the song was loading.
                    connect.progress(loaded, audio.currentPosition, seekSeen)
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // Another app took the sound: the shared state has to say so.
                if (player === audio && reason == MediaPlayer.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) connect.command("pause")
            }

            override fun onPlayerError(failure: PlaybackException) {
                if (player !== audio) return
                Log.w(TAG, "playback: ${failure.errorCodeName}")
                val song = known[loaded]
                val s = connect.state.value ?: return
                // A YouTube address can stop working before it says it expires: ask for a new one, once.
                if (!retried && song?.videoId != null && song.onlyOnYoutube) {
                    retried = true
                    Youtube.forget(song.videoId)
                    load(s, retry = true)
                } else failed("Could not play ${s.title}")
            }
        })
    }

    private fun publish() {
        val s = connect.state.value
        if (s == null) { _queue.value = Queue(); return }
        val songs = s.queue.mapIndexed { i, id ->
            known[id] ?: if (i == s.index) Song(s.title, s.artist, "", id, durationSec = s.durationSec) else Song("…", "", "", id)
        }
        _queue.value = Queue(
            s.src, songs, s.index, s.playing, loading?.isActive == true, s.shuffle, s.repeat, error,
            here = s.active == connect.deviceId, active = s.active,
            fade = s.fade, next = known[nextId(s)]?.takeIf { !it.radio }, fadeEnds = fader.endsAt, endless = s.endless,
        )
    }

    /** The state only carries ids; the titles and covers of the queue are asked for when there are new ones. */
    private fun describe(s: ServerState) {
        if (s.queue.all { it in known } || described?.isActive == true) return
        described = scope.launch {
            try {
                api().queueSongs().forEach { known[it.songId] = it }
                publish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "queue", e)
            }
        }
    }

    private fun sync(s: ServerState) {
        if (s.active != connect.deviceId || s.trackId == 0L) { volume = null; unload(); return }
        applyVolume(s.volume)
        if (loaded != s.trackId) {
            seekSeen = s.seek
            error = null
            fader.cancel()
            // The new song fades in when it is the one loaded ahead, and either the old one reached its last seconds
            // here or skipping is set to fade too.
            if (s.fade > 0 && s.playing && s.posMs == 0L && loaded != 0L && loading?.isActive != true &&
                fader.readyFor(s.trackId) && audio.isPlaying && (asked == loaded || s.fadeNext)
            ) {
                loaded = s.trackId
                asked = 0
                retried = false
                failures = 0
                fader.start(s.fade, s.fadeCurve)
                preload()
            } else load(s)
            return
        }
        if (loading?.isActive == true) return
        val wanted = connect.position(s)
        val radio = known[loaded]?.radio == true
        if (audio.playbackState == MediaPlayer.STATE_ENDED) {
            // The same song again (repeat one).
            asked = 0
            if (s.playing) audio.seekTo(wanted)
        } else if (!radio && s.seek != seekSeen && audio.playbackState == MediaPlayer.STATE_READY) {
            audio.seekTo(wanted)
        }
        if (audio.playbackState != MediaPlayer.STATE_IDLE && audio.playbackState != MediaPlayer.STATE_BUFFERING) seekSeen = s.seek
        if (!s.playing) fader.cancel()
        audio.playWhenReady = s.playing
        prepareNext(s)
    }

    /** The app's own volume: the TV's volume is the shared one, except on a TV that does not let apps change it. */
    private fun gain(): Float =
        if (system.isVolumeFixed) ((connect.state.value?.volume ?: 100) / 100f).coerceIn(0f, 1f) else 1f

    private fun nextId(s: ServerState): Long {
        if (s.repeat == "one") return 0
        val id = s.queue.getOrNull(s.index + 1) ?: if (s.repeat == "all") s.queue.firstOrNull() else null
        return id?.takeIf { it != s.trackId } ?: 0
    }

    private suspend fun address(song: Song): String =
        if (song.onlyOnYoutube && !song.radio) {
            val video = song.videoId ?: throw ApiException("This song is not available")
            withContext(Dispatchers.IO) { Youtube.resolve(video) }.audioUrl
        } else api().streamUrl(song.songId)

    /** Loads the next song into the other player, so that the crossfade has it. */
    private fun prepareNext(s: ServerState) {
        val id = if (s.fade > 0 && s.playing && loaded == s.trackId) nextId(s) else 0
        if (id == 0L) {
            preparing?.cancel()
            preparingId = 0
            fader.dropSpare()
            return
        }
        if (id == fader.spareId || (id == preparingId && preparing?.isActive == true)) return
        preparing?.cancel()
        preparingId = id
        preparing = scope.launch {
            try {
                val song = known[id] ?: api().song(id).also { known[id] = it }
                if (!song.radio) fader.prepare(id, MediaItem.fromUri(address(song)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "next song", e)
            }
        }
    }

    private fun applyVolume(shared: Int) {
        // A TV that does not let apps change its volume: all that is left is to turn down the app's own sound.
        if (system.isVolumeFixed) { if (!fader.fading) audio.volume = (shared / 100f).coerceIn(0f, 1f); return }
        val sync = volume
        if (sync == null) {
            val new = VolumeSync(system.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1))
            volume = new
            new.begin(shared, system.getStreamVolume(AudioManager.STREAM_MUSIC))?.let(::shareVolume)
        } else sync.remote(shared)?.let { step ->
            if (step > 0 && system.isStreamMute(AudioManager.STREAM_MUSIC)) {
                system.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            system.setStreamVolume(AudioManager.STREAM_MUSIC, step, AudioManager.FLAG_SHOW_UI)
        }
    }

    private fun shareVolume(percent: Int) {
        connect.command("volume") { put("vol", percent) }
    }

    private fun unload() {
        preparing?.cancel()
        preparingId = 0
        fader.cancel()
        fader.dropSpare()
        if (loaded == 0L) return
        loading?.cancel()
        loaded = 0
        audio.stop()
        audio.clearMediaItems()
    }

    private fun load(s: ServerState, retry: Boolean = false) {
        val id = s.trackId
        val resumeAt = if (retry) audio.currentPosition else null
        loading?.cancel()
        if (!retry) retried = false
        loaded = id
        asked = 0
        fader.cancel()
        audio.volume = gain()
        audio.stop()
        audio.clearMediaItems()
        loading = scope.launch {
            try {
                val song = known[id] ?: api().song(id).also { known[id] = it }
                val url = address(song)
                val now = connect.state.value ?: return@launch
                // A song that has just begun begins here from its first note; a transfer carries on where it was.
                val at = resumeAt ?: if (now.posMs == 0L || song.radio) 0L else connect.position(now)
                audio.setMediaItem(MediaItem.fromUri(url), at)
                audio.playWhenReady = now.playing
                audio.prepare()
                loading = null
                publish()
                preload()
                connect.state.value?.let(::prepareNext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "load", e)
                loading = null
                failed(e.message ?: "Could not play this song")
            }
        }
        publish()
    }

    /** Asks YouTube for the next song's address ahead of time, so the change is quick. */
    private fun preload() {
        val s = connect.state.value ?: return
        val next = s.queue.getOrNull(s.index + 1)?.let { known[it] } ?: return
        val video = next.videoId ?: return
        if (next.onlyOnYoutube) scope.launch(Dispatchers.IO) { runCatching { Youtube.resolve(video) } }
    }

    /** A song that cannot play is passed over; after a few in a row it stops, as something else is wrong. */
    private fun failed(message: String) {
        error = message
        publish()
        val s = connect.state.value ?: return
        if (++failures < MAX_FAILURES) scope.launch { delay(600); connect.ended(s.trackId, s.index) }
        else connect.command("pause")
    }

    private fun need() {
        if (!connect.connected.value) throw ApiException("Not connected to the server")
    }

    /** Starts these songs on this TV, as the server's queue. */
    /** [ref]: what is played, when it is one thing ("playlist:12"), for the server's "Last played". */
    private fun start(name: String, ids: List<Long>, index: Int, shuffle: Boolean, ref: String = "", playlist: Boolean = ref.startsWith("playlist:")) {
        need()
        if (ids.isEmpty()) throw ApiException("Nothing to play")
        if (!playlist) { // only a playlist replaces the queue: the rest goes after the playing song
            val now = if (shuffle) ids.shuffled() else ids.drop(index.coerceIn(0, ids.lastIndex))
            failures = 0
            error = null
            connect.command("play_one") { put("ids", org.json.JSONArray(now.take(MAX_QUEUE))) }
            playHere()
            return
        }
        var i = if (shuffle) ids.indices.random() else index.coerceIn(0, ids.lastIndex)
        var window = ids
        if (ids.size > MAX_QUEUE) {
            val from = (i - 100).coerceIn(0, ids.size - MAX_QUEUE)
            window = ids.subList(from, from + MAX_QUEUE)
            i -= from
        }
        failures = 0
        error = null
        if (shuffle && connect.state.value?.shuffle != true) connect.command("shuffle") { put("on", true) }
        connect.command("set_queue") { put("ids", org.json.JSONArray(window)); put("index", i); put("play", false); put("src", name); if (ref.isNotEmpty()) put("ref", ref) }
        playHere()
    }

    suspend fun play(name: String, songs: List<Song>, index: Int = 0, shuffle: Boolean = false, ref: String = "") {
        need()
        val chosen = songs.getOrNull(index) ?: throw ApiException("Nothing to play")
        if (chosen.songId == 0L) start(name, api().youtubeSongIds(chosen), 0, shuffle = false)
        else {
            songs.forEach { if (it.file != null) known[it.songId] = it }
            val ids = songs.filter { it.songId != 0L }
            start(name, ids.map { it.songId }, ids.indexOf(chosen), shuffle, ref)
        }
    }

    suspend fun playYoutubeList(name: String, playlist: String, index: Int = 0, shuffle: Boolean = false) {
        need()
        start(name, api().youtubeListIds(playlist), index, shuffle, playlist = true)
    }

    suspend fun playRadio(station: String) {
        need()
        val (ids, index) = api().radioIds(station)
        start("Radio", ids, index, shuffle = false)
    }

    /** What a phone casts: this list becomes the server's queue, played here from [index] at [posMs]. */
    fun playCast(ids: List<Long>, index: Int, posMs: Long, playing: Boolean) {
        need()
        failures = 0
        error = null
        // The sender's order is the order.
        if (connect.state.value?.shuffle == true) connect.command("shuffle") { put("on", false) }
        // Already playing here, one command does it, with no pause in between. Otherwise the sound is brought here after.
        val here = connect.state.value?.active == connect.deviceId
        connect.command("set_queue") { put("ids", org.json.JSONArray(ids)); put("index", index); put("pos", posMs); put("play", here && playing); put("src", "YouTube cast") }
        if (!here) connect.command("transfer") { put("device", connect.deviceId); put("play", playing) }
    }

    fun playHere() = transfer(connect.deviceId)
    fun transfer(device: String) { connect.command("transfer") { put("device", device); put("play", true) } }

    fun select(index: Int) {
        if (index == _queue.value.index) toggle() else { failures = 0; connect.command("play_index") { put("index", index) } }
    }

    fun toggle() { connect.command("toggle") }
    fun resume() { connect.command("play") }
    fun pause() { connect.command("pause") }
    fun next() { connect.command("next") }
    fun previous() { connect.command("prev") }
    fun toggleShuffle() { connect.command("shuffle") { put("on", !_queue.value.shuffled) } }
    fun toggleEndless() { connect.command("endless") { put("on", !_queue.value.endless) } }
    fun cycleRepeat() {
        connect.command("repeat") { put("mode", when (_queue.value.repeat) { "off" -> "all"; "all" -> "one"; else -> "off" }) }
    }

    /** The timed lyrics of a library song; empty for others, or when they cannot be had. */
    suspend fun lyrics(song: Song): List<com.beesonic.tv.viz.Lyric> =
        if (song.songId == 0L || song.radio) emptyList()
        else try { api().lyrics(song.songId) } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }

    fun position(): Long = if (loaded != 0L && loading?.isActive != true) audio.currentPosition else connect.position()
    fun duration(): Long =
        audio.duration.takeIf { loaded != 0L && it > 0 } ?: ((connect.state.value?.durationSec ?: 0) * 1000L)

    fun seekBy(ms: Long) {
        val end = duration()
        if (end > 0) connect.command("seek") { put("pos", (position() + ms).coerceIn(0, end)) }
    }

    /** Signing out or in as somebody else: the music of this TV stops, music on another device is not touched. */
    fun leave(pause: Boolean = true) {
        // Not when the account has just taken the playback back to another device: that is playing now.
        if (pause && _queue.value.here) connect.command("pause")
        unload()
    }

    fun release() = fader.release()

    private companion object {
        const val TAG = "BeeSonicTV"
        const val MAX_FAILURES = 3
        const val MAX_QUEUE = 500
    }
}
