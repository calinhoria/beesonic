package com.beesonic.client.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.beesonic.client.BeeSonicApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import java.text.NumberFormat

/** Keeps the process alive (with a notification) while songs are being saved for offline use. */
class OfflineService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitoring = false

    private fun note(text: String, done: Int = 0, total: Int = 0, title: String = "Saving music for offline"): Notification = NotificationCompat.Builder(this, "offline")
        .setSmallIcon(com.beesonic.client.R.drawable.ic_stat).setContentTitle(title).setContentText(text)
        .setProgress(total, done, total == 0).setOngoing(true).setOnlyAlertOnce(true).setPriority(NotificationCompat.PRIORITY_LOW).build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (monitoring) return START_NOT_STICKY
        monitoring = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("offline", "Offline downloads", NotificationManager.IMPORTANCE_LOW))
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(7, note("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(7, note("Starting…"))
        val store = (application as BeeSonicApp).offline
        scope.launch { store.busy.collect { b -> if (!b) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() } } }
        scope.launch {
            val counts = combine(store.saved, store.target) { d, t -> d to t }
                .filter { (_, t) -> t > 0 }
                .distinctUntilChanged { a, b -> a.first / 5 == b.first / 5 && a.second == b.second }
            val format = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
            val speeds = flow {
                var previousBytes = store.totalReceivedBytes
                var previousTime = SystemClock.elapsedRealtime()
                emit("0 KB/s")
                while (true) {
                    delay(1_000)
                    val now = SystemClock.elapsedRealtime()
                    val bytes = store.totalReceivedBytes
                    val rate = (bytes - previousBytes) * 1_000.0 / (now - previousTime).coerceAtLeast(1)
                    previousBytes = bytes
                    previousTime = now
                    emit(if (rate >= 1_000_000) "${format.format(rate / 1_000_000)} MB/s"
                    else "${format.format(rate / 1_000)} KB/s")
                }
            }.distinctUntilChanged()
            combine(counts, speeds, store.pending) { (done, total), speed, waiting ->
                // Going through songs that are already here downloads nothing, and must not read as if it did.
                if (waiting == 0) note("$done of $total found on this phone", done, total, "Checking your offline songs")
                else note("$done / $total on this phone · $speed", done, total, "Downloading $waiting missing songs")
            }.collect { nm.notify(7, it) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null
}
