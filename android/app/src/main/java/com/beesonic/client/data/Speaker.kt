package com.beesonic.client.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject

internal data class SpeakerState(
    val volume: Int,
    val mute: Boolean,
    val eq: Int,
    val preset: Int,
    val loading: Boolean,
    val names: List<String>?
)

internal suspend fun Api.speakerControl(id: String, action: String, value: Int, source: String = "", sourceId: Long = 0, expected: String = ""): SpeakerState =
    withContext(Dispatchers.IO) {
        val form = FormBody.Builder().add("device", id).add("action", action)
            .add("value", value.toString()).add("source", source).add("sourceId", sourceId.toString())
            .add("expected", expected).add("replace", expected.isNotBlank().toString()).build()
        val request = Request.Builder().url(url("speakerControl")).post(form).apply {
            lanProof?.let { header("X-BeeSonic-LAN", it) }
        }.build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ApiException("Speaker unavailable")
            val s = JSONObject(response.body!!.string()).optJSONObject("speaker")
                ?: throw ApiException("Check the speaker connection and server version.")
            if (s.has("error")) throw ApiException(s.getString("error"))
            val names = s.optJSONArray("presets")?.let { a -> List(a.length()) { a.getString(it) } }
            SpeakerState(s.optInt("volume"), s.getBoolean("mute"), s.getInt("eq"), s.getInt("preset"), s.optBoolean("loading"), names)
        }
    }
