package com.beesonic.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts the playback service when the TV starts or the app is updated, so the TV can be played to at once. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            (context.applicationContext as BeeSonicApp).connectNow()
        }
    }
}
