package com.beesonic.client.playback

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.DeviceInfo
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.SettableFuture
import android.os.Bundle
import com.beesonic.client.BeeSonicApp
import com.beesonic.client.remotePlaying
import com.beesonic.client.remoteVolume
import com.beesonic.client.MainActivity
import com.beesonic.client.data.PState
import com.beesonic.client.data.speakerControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Background playback. The ExoPlayer here only produces sound while this device is the *active*
 * device of the shared (server-side) player state; every transport action coming from the
 * notification, lock screen or headset is forwarded to the server as a command, exactly like a tap
 * on the in-app buttons, so all devices stay in sync.
 */
class PlaybackService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: BeeSonicApp
    private lateinit var fader: Crossfade
    private val exo get() = fader.current
    /** The song whose end the server was already told about, to fade out of it. */
    private var asked = 0L
    private var session: MediaLibrarySession? = null
    private lateinit var shared: SharedPlayer

    private var srcId = 0L
    /** The state's seek counter this player has obeyed: the position moves only when a command moved it. */
    private var seekSeen = 0L
    private var sourceServer: String? = null
    private var ignoreUntil = 0L
    private var errStreak = 0
    private var progressJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        app = application as BeeSonicApp
        fun player() = ExoPlayer.Builder(this).setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_NETWORK).build()
        val first = player()
        val second = player()
        fader = Crossfade(scope, first, second, { ((app.connect.state.value?.volume ?: 80) / 100f).coerceIn(0f, 1f) }) {
            app.connect.state.value?.let { prepareNext(it) }
        }
        listOf(first, second).forEach { listen(it) }

        shared = SharedPlayer()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaLibrarySession.Builder(this, shared, LibraryCallback()).setSessionActivity(open).build()
        setMediaNotificationProvider(androidx.media3.session.DefaultMediaNotificationProvider(this).also { it.setSmallIcon(com.beesonic.client.R.drawable.ic_stat) })

        scope.launch {
            combine(app.connect.state, app.api.localConnection, app.connect.connected) { state, _, _ -> state }.collectLatest { s ->
                if (s != null) sync(s)
                shared.refresh()
            }
        }
        progressJob = scope.launch {
            while (isActive) {
                delay(4000)
                val s = app.connect.state.value ?: continue
                if (app.connect.isActiveHere(s) && s.playing && s.track != null && exo.isPlaying) app.connect.sendProgress(s.track.id, exo.currentPosition, seekSeen)
            }
        }
        // In the last seconds of a song the server is asked to move on, and its answer starts the fade.
        scope.launch {
            while (isActive) {
                delay(100)
                val s = app.connect.state.value ?: continue
                val t = s.track ?: continue
                if (s.fade <= 0 || !s.playing || !app.connect.isActiveHere(s) || srcId != t.id || asked == t.id) continue
                val length = exo.duration
                if (!exo.isPlaying || !fader.readyFor(nextId(s)) || length < s.fade * 2000L || length - exo.currentPosition > s.fade * 1000L) continue
                asked = t.id
                if (!app.connect.sendEnded(t.id, s.index)) asked = 0
            }
        }
    }

    /** Both players report; only the one being heard counts. */
    private fun listen(player: ExoPlayer) {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player !== exo) return
                if (playbackState == Player.STATE_ENDED) {
                    val s = app.connect.state.value
                    if (s != null && app.connect.isActiveHere(s) && s.track != null && asked != s.track.id) app.connect.sendEnded(s.track.id, s.index)
                }
                if (playbackState == Player.STATE_READY) errStreak = 0
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // Changes we did not cause (audio focus lost/regained, headphones unplugged) are mirrored to the shared state.
                if (player !== exo || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST || System.currentTimeMillis() < ignoreUntil) return
                val s = app.connect.state.value ?: return
                if (!app.connect.isActiveHere(s)) return
                if (playWhenReady && !s.playing) app.connect.play() else if (!playWhenReady && s.playing) app.connect.pause()
            }

            override fun onPlayerError(error: PlaybackException) {
                val s = app.connect.state.value ?: return
                if (player !== exo || !app.connect.isActiveHere(s) || srcId == 0L) return
                errStreak++
                Handler(Looper.getMainLooper()).post { Toast.makeText(this@PlaybackService, "Could not play this track", Toast.LENGTH_SHORT).show() }
                if (errStreak <= 3 && s.track != null) scope.launch { delay(600); app.connect.sendEnded(s.track.id, s.index) }
            }
        })
    }

    private fun silently(block: () -> Unit) { ignoreUntil = System.currentTimeMillis() + 800; block() }

    private fun sync(s: PState) {
        if (!app.connect.isActiveHere(s)) {
            silently { fader.cancel(); fader.dropSpare() }
            if (srcId != 0L) silently { exo.stop(); exo.clearMediaItems(); srcId = 0 }
            return
        }
        val t = s.track
        if (t == null) { silently { exo.pause() }; return }
        if (!fader.fading) exo.volume = (s.volume / 100f).coerceIn(0f, 1f)
        val pos = app.connect.positionMs(s)
        val server = app.api.serverAddress
        if (srcId != t.id || (sourceServer != null && sourceServer != server)) {
            fader.cancel()
            seekSeen = s.seek
            // The new song fades in when it is the one loaded ahead, and either the old one reached its last seconds
            // here or skipping is set to fade too.
            val fade = s.fade > 0 && s.playing && s.posMs == 0L && srcId != 0L && srcId != t.id && fader.readyFor(t.id) &&
                exo.isPlaying && (asked == srcId || s.fadeNext)
            srcId = t.id
            asked = 0
            val local = app.offline.uri(t.id)
            sourceServer = server.takeIf { local == null }
            if (fade) {
                silently { fader.start(s.fade, s.fadeCurve) }
                return
            }
            exo.volume = (s.volume / 100f).coerceIn(0f, 1f)
            val art = if (local != null) null else Uri.parse(app.api.coverUrl("tr_${t.id}", 512))
            val item = MediaItem.Builder().setUri(if (local != null) local else Uri.parse(app.api.streamUrl(t.id))).setMediaId("tr_${t.id}")
                .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album)
                    .setArtworkUri(art).build()).build()
            silently { exo.setMediaItem(item, pos); exo.prepare() }
        } else if (s.seek != seekSeen || exo.playbackState == Player.STATE_ENDED) {
            seekSeen = s.seek
            silently { exo.seekTo(pos) }
        }
        silently {
            if (!s.playing) fader.cancel()
            exo.playWhenReady = s.playing
        }
        prepareNext(s)
    }

    private fun nextId(s: PState): Long {
        if (s.repeat == "one") return 0
        val id = s.queue.getOrNull(s.index + 1) ?: if (s.repeat == "all") s.queue.firstOrNull() else null
        return id?.takeIf { it != s.track?.id } ?: 0
    }

    private fun prepareNext(s: PState) {
        val id = if (s.fade > 0 && s.playing) nextId(s) else 0
        if (id == 0L) fader.dropSpare()
        else if (id != fader.spareId) fader.prepare(id, MediaItem.fromUri(app.offline.uri(id) ?: Uri.parse(app.api.streamUrl(id))))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!exo.playWhenReady && !app.remotePlaying()) stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        session?.release(); session = null
        shared.release()
        fader.release()
        super.onDestroy()
    }


    // ---- Android Auto / media browser tree: Playlists, Favorites, Search ----

    private fun <T> fut(block: suspend () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        scope.launch { try { f.set(block()) } catch (e: Exception) { f.setException(e) } }
        return f
    }

    /** "t:<songId>@<context>" for tracks that belong to a browse list; plain "tr_<id>" otherwise. */
    private fun idOf(mediaId: String): Long? = when {
        mediaId.startsWith("t:") -> mediaId.substring(2).substringBefore('@').toLongOrNull()
        mediaId.startsWith("tr_") -> mediaId.substring(3).toLongOrNull()
        else -> null
    }

    private fun folder(id: String, title: String, subtitle: String?, art: String?, type: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED): MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle)
            .setArtworkUri(art?.let { Uri.parse(it) }).setIsBrowsable(true).setIsPlayable(false).setMediaType(type).build()).build()

    private fun trackItem(t: com.beesonic.client.data.Track, ctx: String, src: String): MediaItem =
        MediaItem.Builder().setMediaId("t:${t.id}@$ctx").setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album)
            .setArtworkUri(Uri.parse(app.api.coverUrl("tr_${t.id}", 300))).setIsBrowsable(false).setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).setExtras(Bundle().apply { putString("src", src) }).build()).build()

    private suspend fun listFor(ctx: String): Pair<String, List<com.beesonic.client.data.Track>> = when {
        ctx == "fav" -> "Favorites" to app.api.starredSongs()
        ctx.startsWith("pl_") -> app.api.playlistDetail(ctx.substring(3).toLong()).let { it.playlist.name to it.tracks }
        ctx.startsWith("q=") -> "Search" to app.api.search(ctx.substring(2)).songs
        else -> "" to emptyList()
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        private val searches = HashMap<String, List<MediaItem>>()

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(folder("root", "BeeSonic", null, null), params))

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> = fut {
            val item = when {
                mediaId == "root" -> folder("root", "BeeSonic", null, null)
                mediaId == "playlists" -> folder("playlists", "Playlists", null, null, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS)
                mediaId == "fav" -> folder("fav", "Favorites", null, null)
                else -> return@fut LibraryResult.ofError<MediaItem>(SessionError.ERROR_BAD_VALUE)
            }
            LibraryResult.ofItem(item, null)
        }

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = fut {
            if (!app.prefs.loggedIn) return@fut LibraryResult.ofError<ImmutableList<MediaItem>>(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED)
            val items: List<MediaItem> = when {
                parentId == "root" -> listOf(
                    folder("playlists", "Playlists", null, null, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                    folder("fav", "Favorites", null, null),
                )
                parentId == "playlists" -> app.api.playlists().map { folder("pl_${it.id}", it.name, "${it.songCount} songs", app.api.coverUrl("pl_${it.id}", 300), MediaMetadata.MEDIA_TYPE_PLAYLIST) }
                else -> listFor(parentId).let { (name, tracks) -> tracks.map { trackItem(it, parentId, name) } }
            }
            val from = (page * pageSize).coerceAtMost(items.size)
            val to = if (pageSize <= 0) items.size else (from + pageSize).coerceAtMost(items.size)
            LibraryResult.ofItemList(ImmutableList.copyOf(items.subList(from, to)), params)
        }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, params: LibraryParams?): ListenableFuture<LibraryResult<Void>> = fut {
            val tracks = app.api.search(query).songs.take(40)
            searches[query] = tracks.map { trackItem(it, "q=$query", "Search") }
            session.notifySearchResultChanged(browser, query, tracks.size, params)
            LibraryResult.ofVoid()
        }

        override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String, page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = fut {
            val items = searches[query] ?: app.api.search(query).songs.take(40).map { trackItem(it, "q=$query", "Search") }
            val from = (page * pageSize).coerceAtMost(items.size)
            val to = if (pageSize <= 0) items.size else (from + pageSize).coerceAtMost(items.size)
            LibraryResult.ofItemList(ImmutableList.copyOf(items.subList(from, to)), params)
        }

        /**
         * Tapping a track in a list (or a voice command like "play X") hands us a single item:
         * expand it to the whole list it came from so next/previous continue through that playlist.
         */
        override fun onSetMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = fut {
            val first = mediaItems.firstOrNull()
            val voice = first?.requestMetadata?.searchQuery?.takeIf { it.isNotBlank() }
            when {
                voice != null -> {
                    val tracks = app.api.search(voice).songs.take(30)
                    MediaSession.MediaItemsWithStartPosition(tracks.map { trackItem(it, "q=$voice", "Search") }, 0, C.TIME_UNSET)
                }
                first != null && first.mediaId.startsWith("t:") && mediaItems.size == 1 -> {
                    val ctx = first.mediaId.substringAfter('@', "")
                    val id = idOf(first.mediaId)
                    val (name, tracks) = listFor(ctx)
                    val idx = tracks.indexOfFirst { it.id == id }
                    if (idx >= 0) MediaSession.MediaItemsWithStartPosition(tracks.map { trackItem(it, ctx, name) }, idx, C.TIME_UNSET)
                    else MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
                }
                else -> MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
            }
        }
    }

    /**
     * The player the media session (notification, lock screen, headset, Bluetooth, Android Auto) sees.
     * It mirrors the *shared* server-side state, so the notification with controls and a seek bar is
     * shown whether this phone or another device is the active one; every action becomes a command.
     */
    private inner class SharedPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        private val cmds = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_PREPARE, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
            Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
        ).build()

        private val remoteCommands = cmds.buildUpon().addAll(
            Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        ).build()
        private val remoteInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(100).build()

        override fun handleSetDeviceVolume(volume: Int, flags: Int) = remoteVolume(volume)
        override fun handleIncreaseDeviceVolume(flags: Int) = remoteVolume(null, 5)
        override fun handleDecreaseDeviceVolume(flags: Int) = remoteVolume(null, -5)
        private fun remoteVolume(value: Int?, delta: Int = 0): ListenableFuture<*> {
            app.remoteVolume(value, delta)
            return Futures.immediateVoidFuture()
        }

        fun refresh() = invalidateState()

        override fun getState(): State {
            val b = State.Builder().setAvailableCommands(cmds)
            val s = app.connect.state.value
            if (s != null && app.connect.connected.value && s.active.isNotEmpty() && !app.connect.isActiveHere(s)) {
                b.setAvailableCommands(remoteCommands).setDeviceInfo(remoteInfo).setDeviceVolume(s.volume.coerceIn(0, 100))
                if (s.speakerPreset.isNotBlank()) {
                    val md = MediaMetadata.Builder().setTitle(s.speakerPreset).setArtist(app.connect.activeDevice(s)?.name).build()
                    val item = MediaItem.Builder().setMediaId("station:" + s.active).setMediaMetadata(md).build()
                    val preset = MediaItemData.Builder(item.mediaId).setMediaItem(item).setMediaMetadata(md).build()
                    return b.setPlaylist(listOf(preset)).setCurrentMediaItemIndex(0)
                        .setPlaybackState(Player.STATE_READY).setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                        .build()
                }
            }
            val t = s?.track ?: return b.setPlaybackState(Player.STATE_IDLE).build()
            val md = MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album)
                .setArtworkUri(Uri.parse(app.api.coverUrl("tr_${t.id}", 512))).build()
            val cur = MediaItemData.Builder("tr_${t.id}")
                .setMediaItem(MediaItem.Builder().setMediaId("tr_${t.id}").setMediaMetadata(md).build())
                .setMediaMetadata(md).setDurationUs(t.durationSec * 1_000_000L).setIsSeekable(true).build()
            // Neighbouring placeholders make "next"/"previous" available; the real queue lives on the server.
            val items = listOf(MediaItemData.Builder("prev").build(), cur, MediaItemData.Builder("next").build())
            val pos = app.connect.positionMs(s).coerceAtLeast(0)
            return b.setPlaylist(items).setCurrentMediaItemIndex(1).setPlaybackState(Player.STATE_READY)
                .setPlayWhenReady(s.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setContentPositionMs(if (s.playing) PositionSupplier.getExtrapolating(pos, 1f) else PositionSupplier.getConstant(pos))
                .build()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            val state = app.connect.state.value
            if (state != null && state.speakerPreset.isNotBlank()) {
                if (!playWhenReady) scope.launch { runCatching { app.api.speakerControl(state.active, "stop", 0) } }
            } else if (playWhenReady) app.connect.play() else app.connect.pause()
            return Futures.immediateVoidFuture()
        }
        override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
            val ids = mediaItems.mapNotNull { idOf(it.mediaId) }
            val src = mediaItems.firstOrNull()?.mediaMetadata?.extras?.getString("src").orEmpty()
            // Started from the car / a voice command: this phone is the speaker, so play here.
            if (ids.isNotEmpty()) app.connect.playQueue(ids, startIndex.coerceIn(0, ids.lastIndex), false, src, forceLocal = true, playlist = ids.size > 1)
            return Futures.immediateVoidFuture()
        }
        override fun handleStop(): ListenableFuture<*> = handleSetPlayWhenReady(false)
        override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()
        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            when {
                seekCommand == Player.COMMAND_SEEK_TO_NEXT || seekCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM || mediaItemIndex == 2 -> app.connect.next()
                seekCommand == Player.COMMAND_SEEK_TO_PREVIOUS || seekCommand == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM || mediaItemIndex == 0 -> app.connect.prev()
                else -> app.connect.seek(if (positionMs == C.TIME_UNSET) 0 else positionMs)
            }
            return Futures.immediateVoidFuture()
        }
    }
}
