package com.beesonic.tv.cast

import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import java.io.IOException
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** The two kinds of sender app. The theme is what the apps call them when they pair. */
data class CastClient(val key: String, val theme: String, val name: String) {
    companion object {
        val YOUTUBE = CastClient("YT", "cl", "YouTube")
        val YOUTUBE_MUSIC = CastClient("YTMUSIC", "m", "YouTube Music")
    }
}

private const val TAG = "YtCast"
private const val BASE_URL = "https://www.youtube.com"
private const val GENERATE_SCREEN_ID_URL = "$BASE_URL/api/lounge/pairing/generate_screen_id"
private const val GET_LOUNGE_TOKEN_URL = "$BASE_URL/api/lounge/pairing/get_lounge_token_batch"
private const val REGISTER_PAIRING_CODE_URL = "$BASE_URL/api/lounge/pairing/register_pairing_code"
private const val BIND_URL = "$BASE_URL/api/lounge/bc/bind"

/** What a lounge token comes with, and how long it is good for. */
private data class LoungeToken(val token: String, val refreshMs: Long)

/** The parameters of the requests to the remote service. */
class BindParams(
    val theme: String,
    deviceId: String,
    private val screenName: String,
    private val screenApp: String,
    brand: String,
    model: String
) {
    var id: String = deviceId
    var loungeIdToken: String? = null
    var sid: String? = null
    var gsessionid: String? = null
    var rid: Long = randomRid()
    var aid: Long = 3

    private val deviceInfo = JSONObject().apply {
        put("year", 0)
        put("os", "Windows")
        put("osVersion", "10.0")
        put("chipset", "")
        put("clientName", "TVHTML5")
        put("dialAdditionalDataSupportLevel", "unsupported")
        put("mdxDialServerType", "MDX_DIAL_SERVER_TYPE_UNKNOWN")
        put("brand", brand)
        put("model", model)
    }

    fun reset() {
        sid = null
        loungeIdToken = null
        gsessionid = null
        rid = randomRid()
        aid = 3
    }

    fun updateWithMessage(message: InMessage) {
        when (message.name) {
            "c" -> (message.payload as? org.json.JSONArray)?.let { sid = it.optString(0) }
            "S" -> gsessionid = message.payload as? String
        }
        if (message.aid > 0) aid = maxOf(aid, message.aid)
    }

    /** The query string of a request. The type is initSession, sendMessage or rpc. */
    fun query(type: String, messageAid: Long? = null): String {
        check(loungeIdToken != null) { "no lounge token yet" }
        if (type == "sendMessage" || type == "rpc") {
            check(sid != null && gsessionid != null) { "no session yet" }
        }
        val p = TreeMap<String, String>()
        p["device"] = "LOUNGE_SCREEN"
        p["id"] = id
        p["obfuscatedGaiaId"] = ""
        p["name"] = screenName
        p["app"] = screenApp
        p["theme"] = theme
        p["capabilities"] = "dsp,mic,dpa,ntb"
        p["cst"] = "m"
        p["mdxVersion"] = "2"
        p["loungeIdToken"] = loungeIdToken!!
        p["VER"] = "8"
        p["v"] = "2"
        p["zx"] = UUID.randomUUID().toString().replace("-", "").substring(0, 12)
        p["t"] = "1"
        when (type) {
            "initSession" -> {
                p["deviceInfo"] = deviceInfo.toString()
                p["RID"] = rid.toString()
                p["CVER"] = "1"
                rid++
            }
            "sendMessage" -> {
                val given = messageAid?.takeIf { it > 0 }
                aid = if (given != null && aid > 0) maxOf(given, aid) else (given ?: aid)
                p["deviceInfo"] = deviceInfo.toString()
                p["SID"] = sid!!
                p["RID"] = rid.toString()
                p["AID"] = aid.toString()
                p["gsessionid"] = gsessionid!!
                if (given == null) aid++
                rid++
            }
            "rpc" -> {
                p["RID"] = "rpc"
                p["SID"] = sid!!
                p["CI"] = "0"
                p["AID"] = aid.toString()
                p["gsessionid"] = gsessionid!!
                p["TYPE"] = "xmlhttp"
            }
        }
        return p.entries.joinToString("&") { "${it.key}=${Uri.encode(it.value)}" }
    }

    private fun randomRid(): Long = (41000..49999).random().toLong()
}

/**
 * One connection to YouTube's remote service, for one kind of sender app. The TV registers there as a
 * "screen". A sender app that is paired with it sends its commands through the service, which the
 * TV receives on a long-lived request, and what the TV does is reported back the same way.
 */
class LoungeSession(
    val client: CastClient,
    private val prefs: SharedPreferences,
    private val screenName: String,
    private val screenApp: String,
    private val brand: String,
    private val model: String,
    private val scope: CoroutineScope,
    private val onMessages: (LoungeSession, List<InMessage>) -> Unit
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // The long-lived request waits for the next command, so it has no read timeout.
    private val streamHttp = http.newBuilder().readTimeout(0, TimeUnit.MILLISECONDS).build()

    private val bind = BindParams(
        theme = client.theme,
        deviceId = prefs.getString(key("deviceId"), null) ?: UUID.randomUUID().toString(),
        screenName = screenName,
        screenApp = screenApp,
        brand = brand,
        model = model
    )

    private var screenId: String? = prefs.getString(key("screenId"), null)
    private var ofs = 0
    private var rpcJob: Job? = null
    private var refreshJob: Job? = null
    private var senderJob: Job? = null
    @Volatile private var rpcCall: Call? = null
    @Volatile private var running = false
    private val lifecycle = Mutex()
    private val outbox = Channel<List<OutMessage>>(Channel.UNLIMITED)

    private fun key(name: String) = "mdx.${client.theme}.$name"

    suspend fun begin(): Unit = lifecycle.withLock { doBegin() }

    suspend fun end(): Unit = lifecycle.withLock { doEnd(announce = true) }

    private suspend fun restart(): Unit = lifecycle.withLock {
        Log.d(TAG, "(${client.name}) restarting the session")
        doEnd(announce = false)
        doBegin()
    }

    private suspend fun doBegin(): Unit = withContext(Dispatchers.IO) {
        bind.reset()
        ofs = 0

        val fromStore = screenId != null
        if (screenId == null) screenId = generateScreenId()
        val token = try {
            getLoungeToken()
        } catch (e: Exception) {
            if (!fromStore) throw e
            Log.w(TAG, "(${client.name}) the stored screen is no longer good, making a new one", e)
            screenId = generateScreenId()
            getLoungeToken()
        }
        bind.loungeIdToken = token.token
        refreshJob?.cancel()
        refreshJob = scope.launch {
            delay(token.refreshMs)
            try {
                restart()
            } catch (e: Exception) {
                Log.e(TAG, "(${client.name}) could not renew the session", e)
            }
        }

        for (message in initSession()) {
            when (message.name) {
                "c", "S" -> bind.updateWithMessage(message)
                "loungeStatus" -> {
                    bind.updateWithMessage(message)
                    onMessages(this@LoungeSession, listOf(message))
                }
            }
        }
        bind.query("rpc") // fails now, and not later, if the session lacks what it needs

        prefs.edit().putString(key("screenId"), screenId).putString(key("deviceId"), bind.id).apply()
        running = true
        rpcJob = scope.launch(Dispatchers.IO) { rpcLoop() }
        if (senderJob?.isActive != true) senderJob = scope.launch(Dispatchers.IO) { sendLoop() }
        Log.i(TAG, "(${client.name}) session established")
    }

    private suspend fun doEnd(announce: Boolean) {
        if (!running && senderJob == null) return
        if (announce && running) {
            try {
                withContext(Dispatchers.IO) { post(listOf(CastMessages.loungeScreenDisconnected())) }
            } catch (_: Exception) {
            }
        }
        running = false
        refreshJob?.cancel()
        rpcCall?.cancel()
        rpcJob?.cancel()
        if (announce) {
            senderJob?.cancel()
            senderJob = null
        }
    }

    /** Sends messages to the sender apps, in the order they were given. */
    fun send(vararg messages: OutMessage) {
        if (messages.isNotEmpty()) outbox.trySend(messages.toList())
    }

    suspend fun registerPairingCode(code: String) = withContext(Dispatchers.IO) {
        val id = screenId ?: throw IllegalStateException("no screen yet")
        val body = FormBody.Builder()
            .add("access_type", "permanent")
            .add("app", screenApp)
            .add("pairing_code", code)
            .add("screen_id", id)
            .add("screen_name", screenName)
            .add("device_id", bind.id)
            .build()
        http.newCall(Request.Builder().url(REGISTER_PAIRING_CODE_URL).post(body).build()).execute().use {
            if (!it.isSuccessful) throw IOException("registering the pairing code failed: HTTP ${it.code}")
        }
        Log.d(TAG, "(${client.name}) pairing code registered")
    }

    // The requests.

    private fun generateScreenId(): String {
        http.newCall(Request.Builder().url(GENERATE_SCREEN_ID_URL).build()).execute().use {
            if (!it.isSuccessful) throw IOException("generating a screen id failed: HTTP ${it.code}")
            return it.body!!.string().trim()
        }
    }

    private fun getLoungeToken(): LoungeToken {
        val id = screenId ?: throw IllegalStateException("no screen yet")
        val body = FormBody.Builder().add("screen_ids", id).build()
        http.newCall(Request.Builder().url(GET_LOUNGE_TOKEN_URL).post(body).build()).execute().use {
            if (!it.isSuccessful) throw IOException("getting a lounge token failed: HTTP ${it.code}")
            val screen = JSONObject(it.body!!.string()).getJSONArray("screens").getJSONObject(0)
            return LoungeToken(
                screen.getString("loungeToken"),
                screen.optLong("refreshIntervalInMillis", 1123200000L).takeIf { ms -> ms > 0 } ?: 1123200000L
            )
        }
    }

    private fun initSession(): List<InMessage> {
        val body = FormBody.Builder().add("count", "0").build()
        val url = "$BIND_URL?${bind.query("initSession")}"
        http.newCall(Request.Builder().url(url).post(body).build()).execute().use {
            if (!it.isSuccessful) throw IOException("starting the session failed: HTTP ${it.code}")
            return CastMessages.parseIncoming(it.body!!.string())
        }
    }

    /** One long-lived request after another, each reading the commands as they arrive. */
    private suspend fun rpcLoop() {
        var failures = 0
        while (running) {
            try {
                val url = "$BIND_URL?${bind.query("rpc")}"
                val call = streamHttp.newCall(Request.Builder().url(url).build())
                rpcCall = call
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("the command stream answered HTTP ${response.code}")
                    failures = 0
                    val source = response.body!!.source()
                    while (running) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        val messages = CastMessages.parseIncoming(line)
                        if (messages.isNotEmpty()) {
                            messages.forEach { bind.updateWithMessage(it) }
                            onMessages(this, messages)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!running) break
                failures++
                Log.w(TAG, "(${client.name}) command stream error ($failures)", e)
            }
            if (!running) break
            if (failures > 3) {
                scope.launch { runCatching { restart() }.onFailure { Log.e(TAG, "(${client.name}) restart failed", it) } }
                return
            }
            delay(if (failures == 0) 300 else 2000)
        }
    }

    private suspend fun sendLoop() {
        for (batch in outbox) {
            try {
                post(batch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "(${client.name}) sending failed, renewing the session", e)
                try {
                    restart()
                    post(batch)
                } catch (e2: Exception) {
                    Log.e(TAG, "(${client.name}) sending failed again, the message is dropped", e2)
                }
            }
        }
    }

    private fun post(messages: List<OutMessage>) {
        val url = "$BIND_URL?${bind.query("sendMessage", messages.first().aid)}"
        val form = FormBody.Builder()
            .add("count", messages.size.toString())
            .add("ofs", ofs.toString())
        messages.forEachIndexed { index, message ->
            val prefix = "req${index}_"
            form.add("${prefix}_sc", message.name)
            message.payload.forEach { (name, value) -> if (value != null) form.add(prefix + name, value.toString()) }
        }
        ofs += messages.size
        Log.d(TAG, "(${client.name}) sending ${messages.joinToString(" + ") { it.name }}")
        http.newCall(Request.Builder().url(url).post(form.build()).build()).execute().use {
            if (!it.isSuccessful) throw IOException("sending ${messages.first().name} failed: HTTP ${it.code}")
        }
    }
}
