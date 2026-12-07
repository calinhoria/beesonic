package com.beesonic.client.data

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

object Offline {
    private fun safeName(artist: String, title: String) = "$artist - $title".replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120) + ".mp3"

    /** Hands the file to the system download manager (shows a notification, ends up in the Downloads folder). */
    fun download(ctx: Context, url: String, t: Track) {
        val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val name = safeName(t.artist, t.title)
        dm.enqueue(DownloadManager.Request(Uri.parse(url)).setTitle(name).setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name))
    }
}
