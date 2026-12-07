package com.beesonic.tv.data

import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The temperature outside, from Open-Meteo, as tv-dlna gets it: for the city given in the settings, or else for where
 * the TV's internet address is.
 */
object Weather {
    /** Degrees Celsius; null when it could not be asked. */
    suspend fun temperature(city: String): Int? = withContext(Dispatchers.IO) {
        runCatching {
            val (lat, lon) = (if (city.isBlank()) null else place(city.trim())) ?: here() ?: return@runCatching null
            get("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current_weather=true")
                .getJSONObject("current_weather").getDouble("temperature").roundToInt()
        }.onFailure { Log.w("BeeSonicTV", "weather: ${it.message}") }.getOrNull()
    }

    private fun place(city: String): Pair<Double, Double>? =
        get("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + URLEncoder.encode(city, "UTF-8"))
            .optJSONArray("results")?.optJSONObject(0)?.let { it.getDouble("latitude") to it.getDouble("longitude") }

    private fun here(): Pair<Double, Double>? =
        get("https://ipwho.is/").takeIf { it.optBoolean("success") }?.let { it.getDouble("latitude") to it.getDouble("longitude") }

    private fun get(address: String): JSONObject {
        val connection = URL(address).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }
}
