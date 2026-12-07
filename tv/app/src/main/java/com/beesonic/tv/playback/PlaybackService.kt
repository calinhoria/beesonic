package com.beesonic.tv.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import coil.imageLoader
import coil.request.ImageRequest
import com.beesonic.tv.BeeSonicApp
import com.beesonic.tv.MainActivity
import com.beesonic.tv.R
import com.beesonic.tv.data.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the TV playing, and one of the user's devices, when the app is not on the screen. Its media session is what puts
 * the song, with its cover and controls, on Android TV's home screen and gives it the remote's media keys.
 */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as BeeSonicApp
    private lateinit var session: MediaSession
    private var artFor: String? = null
    private var art: Bitmap? = null
    private var loadingArt: Job? = null

    /** A TV put to standby stops its music. */
    private val standby = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val q = app.player.queue.value
            if (q.here && q.playing) app.player.pause()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW))
        session = MediaSession(this, "BeeSonic TV").apply {
            @Suppress("DEPRECATION")
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setSessionActivity(open())
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = app.player.resume()
                override fun onPause() = app.player.pause()
                override fun onStop() = app.player.pause()
                override fun onSkipToNext() = app.player.next()
                override fun onSkipToPrevious() = app.player.previous()
                override fun onSeekTo(pos: Long) { app.connect.command("seek") { put("pos", pos) } }
                override fun onFastForward() = app.player.seekBy(10_000)
                override fun onRewind() = app.player.seekBy(-10_000)
            })
        }
        startForeground(ID, notification(null))
        registerReceiver(standby, IntentFilter(Intent.ACTION_SCREEN_OFF))
        // A seek changes the server's state but not the queue, so both are followed.
        scope.launch { combine(app.player.queue, app.connect.state) { q, _ -> q }.collect(::show) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Also how it comes back after a restart of the TV, or after the system closed it.
        if (app.account.server.isNotEmpty()) app.online() else stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(standby)
        scope.cancel()
        session.release()
        super.onDestroy()
    }

    private fun open(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_PLAYING, true),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** The session and the notification say what this TV is playing; nothing while another device plays. */
    private fun show(queue: Queue) {
        val song = queue.current?.takeIf { queue.here }
        if (song == null) {
            session.isActive = false
            notify(notification(null))
            return
        }
        if (song.cover != artFor) loadArt(song.cover)
        val duration = app.player.duration()
        session.setMetadata(MediaMetadata.Builder().apply {
            putString(MediaMetadata.METADATA_KEY_TITLE, song.title)
            putString(MediaMetadata.METADATA_KEY_ARTIST, song.artist)
            putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, song.title)
            putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, song.artist)
            if (duration > 0) putLong(MediaMetadata.METADATA_KEY_DURATION, duration)
            art?.let {
                putBitmap(MediaMetadata.METADATA_KEY_ART, it)
                putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
            }
        }.build())
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or
                        PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND,
                )
                .setState(if (queue.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, app.player.position(), if (queue.playing) 1f else 0f)
                .build(),
        )
        session.isActive = true
        notify(notification(song))
    }

    private fun loadArt(url: String) {
        artFor = url
        art = null
        loadingArt?.cancel()
        if (url.isEmpty()) return
        loadingArt = scope.launch {
            val request = ImageRequest.Builder(this@PlaybackService).data(url).size(512).allowHardware(false).build()
            art = (imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap
            if (art != null) show(app.player.queue.value)
        }
    }

    private fun notify(notification: Notification) = getSystemService(NotificationManager::class.java).notify(ID, notification)

    private fun notification(song: Song?): Notification {
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(song?.title ?: "BeeSonic TV")
            .setContentText(song?.artist ?: "Ready to play")
            .setContentIntent(open())
            .setOngoing(true)
        if (song != null) {
            art?.let(builder::setLargeIcon)
            builder.setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken))
                .setCategory(Notification.CATEGORY_TRANSPORT)
        }
        return builder.build()
    }

    private companion object {
        const val CHANNEL = "playback"
        const val ID = 1
    }
}
