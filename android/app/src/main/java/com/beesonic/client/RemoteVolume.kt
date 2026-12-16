package com.beesonic.client

import android.os.SystemClock

internal fun BeeSonicApp.remotePlaying(): Boolean {
    val s = connect.state.value ?: return false
    return connect.connected.value && s.active.isNotEmpty() && !connect.isActiveHere(s) &&
        (s.playing || s.speakerPreset.isNotEmpty())
}

// Hardware key repeats can arrive faster than WebSocket acknowledgements.
private var lastTarget = ""
private var lastAt = 0L
private var lastVolume = 0

internal fun BeeSonicApp.remoteVolume(value: Int?, delta: Int = 0): Boolean {
    val s = connect.state.value ?: return false
    if (!connect.connected.value || s.active.isEmpty() || connect.isActiveHere(s)) return false
    val now = SystemClock.elapsedRealtime()
    val base = if (lastTarget == s.active && now - lastAt < 400) lastVolume else s.volume
    lastVolume = (value ?: (base + delta)).coerceIn(0, 100)
    lastAt = now
    lastTarget = s.active
    connect.setVolume(lastVolume)
    hud.tryEmit(Hud(lastVolume, connect.activeDevice(s)?.name ?: "Remote device"))
    return true
}
