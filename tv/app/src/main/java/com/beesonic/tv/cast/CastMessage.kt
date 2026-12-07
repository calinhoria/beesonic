package com.beesonic.tv.cast

import org.json.JSONArray
import org.json.JSONObject

/** A message from a sender app, as the remote service delivers it: a number, a name and a payload. */
data class InMessage(val aid: Long, val name: String, val payload: Any?) {
    fun payloadObject(): JSONObject? = payload as? JSONObject
    fun field(key: String): String? = payloadObject()?.takeIf { it.has(key) }?.optString(key)
}

/** A message to the sender apps. The number answers an incoming message, or is null if unprompted. */
class OutMessage(val aid: Long?, val name: String, val payload: Map<String, Any?> = emptyMap())

object CastMessages {
    private val PATTERN = Regex("""\[(\d+),\["(.+?)"(?:,(.*?))?\]\]""")

    /** Reads the messages in a piece of the remote service's reply. */
    fun parseIncoming(data: String): List<InMessage> {
        val cleaned = data.replace("\n", "").replace("\r", "")
        val result = ArrayList<InMessage>()
        for (match in PATTERN.findAll(cleaned)) {
            val aid = match.groupValues[1].toLongOrNull() ?: continue
            val name = match.groupValues[2]
            val raw = match.groups[3]?.value
            var payload: Any? = null
            if (raw != null) {
                try {
                    val array = JSONArray("[$raw]")
                    payload = if (array.length() == 1) array.get(0) else array
                } catch (_: Exception) {
                    // a payload that does not parse is left out, and the message is still delivered
                }
            }
            result.add(InMessage(aid, name, payload))
        }
        return result
    }

    // The messages a receiver sends, with the fields the sender apps expect.

    fun nowPlaying(aid: Long?, state: CastState?): OutMessage {
        val payload = LinkedHashMap<String, Any?>()
        val current = state?.videoId
        if (state != null && current != null) {
            payload["currentTime"] = state.positionSeconds
            payload["duration"] = state.durationSeconds
            payload["cpn"] = state.cpn
            payload["loadedTime"] = 0
            payload["videoId"] = current
            payload["state"] = state.status
            payload["seekableStartTime"] = 0
            payload["seekableEndTime"] = state.durationSeconds
            state.listId?.let { payload["listId"] = it }
            payload["currentIndex"] = state.index
            state.ctt?.let { payload["ctt"] = it }
            state.params?.let { payload["params"] = it }
        }
        if (state != null && state.status in setOf(Status.PLAYING, Status.PAUSED, Status.LOADING)) {
            payload["loadedTime"] = state.durationSeconds
        }
        return OutMessage(aid, "nowPlaying", payload)
    }

    fun onStateChange(aid: Long?, state: CastState): OutMessage {
        val loaded = if (state.status in setOf(Status.PLAYING, Status.PAUSED, Status.LOADING)) state.durationSeconds else 0
        return OutMessage(
            aid, "onStateChange", linkedMapOf(
                "state" to state.status,
                "currentTime" to state.positionSeconds,
                "duration" to state.durationSeconds,
                "loadedTime" to loaded,
                "seekableStartTime" to 0,
                "seekableEndTime" to state.durationSeconds,
                "cpn" to state.cpn
            )
        )
    }

    fun onVolumeChanged(aid: Long?, level: Int, muted: Boolean) =
        OutMessage(aid, "onVolumeChanged", linkedMapOf("volume" to level, "muted" to muted))

    /** This receiver plays the list it is given and nothing after it, so autoplay is not on offer. */
    fun onAutoplayModeChanged(aid: Long?) =
        OutMessage(aid, "onAutoplayModeChanged", linkedMapOf("autoplayMode" to "UNSUPPORTED"))

    fun onHasPreviousNextChanged(aid: Long?, hasPrevious: Boolean, hasNext: Boolean) =
        OutMessage(aid, "onHasPreviousNextChanged", linkedMapOf("hasPrevious" to hasPrevious, "hasNext" to hasNext))

    fun autoplayUpNext(aid: Long?) = OutMessage(aid, "autoplayUpNext")

    fun loungeScreenDisconnected() = OutMessage(null, "loungeScreenDisconnected")
}

/** What the sender apps are told about the player. The codes are the ones of YouTube's remote protocol. */
object Status {
    const val IDLE = -1
    const val PLAYING = 1
    const val PAUSED = 2
    const val LOADING = 3
    const val STOPPED = 4
}

data class CastState(
    val status: Int,
    val videoId: String?,
    val positionSeconds: Double,
    val durationSeconds: Double,
    val listId: String?,
    val index: Int,
    val ctt: String?,
    val params: String?,
    val cpn: String
)
