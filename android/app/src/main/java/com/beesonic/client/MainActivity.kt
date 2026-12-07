package com.beesonic.client

import android.Manifest
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.beesonic.client.ui.AppRoot
import com.beesonic.client.ui.BeeSonicTheme
import com.beesonic.client.ui.UiState

class MainActivity : ComponentActivity() {
    private val hud = mutableStateOf<Hud?>(null)
    private val ui = UiState()
    private val app get() = application as BeeSonicApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            BeeSonicTheme {
                val ask = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                    app.hud.collect { hud.value = it }
                }
                AppRoot(hud, ui)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (app.prefs.loggedIn) { app.connect.start(); app.bindService() }
    }

    /**
     * Hardware volume keys drive our own HUD. When the audio is playing on a remote device they change the
     * *shared* volume (sent over the WebSocket); otherwise they adjust this phone's media volume.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return super.onKeyDown(keyCode, event)
        val up = keyCode == KeyEvent.KEYCODE_VOLUME_UP
        val c = app.connect
        val s = c.state.value
        if (s != null && s.active.isNotEmpty() && s.active != c.deviceId && c.connected.value) {
            val v = (s.volume + if (up) 5 else -5).coerceIn(0, 100)
            c.setVolume(v)
            val name = c.activeDevice(s)?.name ?: "Other device"
            app.hud.tryEmit(Hud(v, name))
        } else {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            app.hud.tryEmit(Hud(am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max, "This phone"))
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) true else super.onKeyUp(keyCode, event)
}
