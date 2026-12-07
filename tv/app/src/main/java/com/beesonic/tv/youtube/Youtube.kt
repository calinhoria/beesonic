package com.beesonic.tv.youtube

import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo

/** Where the sound and the picture of a video are. */
data class YtStream(
    val audioUrl: String,
    /** Video only, no taller than [Youtube.maxHeight]; null when there is none. */
    val videoUrl: String?,
    /** The "video" is only the cover as a still picture (the auto-generated Topic videos). */
    val staticVideo: Boolean,
    val durationSec: Long,
    val expiresAtMs: Long,
    val title: String = "",
    val artist: String = "",
)

/**
 * Turns a YouTube video id into stream addresses on the TV itself with NewPipeExtractor, as tv-dlna does: nothing is
 * downloaded, on the TV or on the server. Blocking: call it off the main thread.
 */
object Youtube {
    /** The resolutions the TV's settings offer. */
    val HEIGHTS = listOf(480, 720, 1080)
    private const val MARGIN_MS = 30 * 60 * 1000L
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    /** Addresses stay good for hours; kept in memory only, so the next song can be asked for ahead of time. */
    private val known = ConcurrentHashMap<String, YtStream>()
    @Volatile private var initialized = false

    /** The tallest picture asked for. */
    @Volatile var maxHeight = 720
        set(value) {
            if (field != value) known.clear()
            field = value
        }

    private class Net : Downloader() {
        override fun execute(request: Request): Response {
            val builder = okhttp3.Request.Builder().url(request.url())
            for ((name, values) in request.headers()) {
                builder.removeHeader(name)
                for (value in values) builder.addHeader(name, value)
            }
            val data = request.dataToSend()
            val method = request.httpMethod()
            val body = when {
                data != null -> data.toRequestBody()
                method == "POST" || method == "PUT" -> ByteArray(0).toRequestBody()
                else -> null
            }
            builder.method(method, body)
            http.newCall(builder.build()).execute().use { r ->
                if (r.code == 429) throw ReCaptchaException("rate limited", request.url())
                return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string() ?: "", r.request.url.toString())
            }
        }
    }

    @Synchronized
    private fun ensureInitialized() {
        if (initialized) return
        NewPipe.init(Net(), Localization("en", "US"))
        initialized = true
    }

    /** Forgets a video's addresses, after one of them failed to play. */
    fun forget(videoId: String) { known.remove(videoId) }

    fun resolve(videoId: String): YtStream {
        known[videoId]?.takeIf { it.expiresAtMs - System.currentTimeMillis() > MARGIN_MS }?.let { return it }
        ensureInitialized()
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
        val audio = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .sortedByDescending { it.averageBitrate }
        // AAC in MP4 first, since the player handles it for certain, then the best of the rest.
        val best = audio.firstOrNull { it.format?.mimeType == "audio/mp4" } ?: audio.firstOrNull()
            ?: throw IllegalStateException("No playable audio for this video")
        val video = info.videoOnlyStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height <= maxHeight }
            // H.264 in MP4 first because TVs decode it in hardware.
            .let { all -> all.filter { it.format?.mimeType == "video/mp4" }.maxByOrNull { it.height } ?: all.maxByOrNull { it.height } }
        val expires = URI(best.content).rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("expire=") }
            ?.substringAfter('=')?.toLongOrNull()?.times(1000) ?: (System.currentTimeMillis() + 3 * 3600 * 1000L)
        return YtStream(
            audioUrl = best.content,
            videoUrl = video?.content,
            staticVideo = (info.uploaderName ?: "").endsWith(" - Topic") ||
                (info.description?.content ?: "").contains("Provided to YouTube by"),
            durationSec = info.duration,
            expiresAtMs = expires,
            title = info.name.orEmpty(),
            artist = (info.uploaderName ?: "").removeSuffix(" - Topic"),
        ).also { known[videoId] = it }
    }
}
