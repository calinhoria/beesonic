package com.beesonic.tv.data

import java.io.Closeable
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the settings page can change. */
data class TvSettings(val name: String, val server: String, val city: String = "")

private const val PORT = 8585
private const val MAX_BODY = 16 * 1024
private const val MAX_WRONG_PINS = 5

/**
 * The TV's small web server, on the home network only while the app is open: the settings page (the TV's name, its city
 * and its server), protected by the PIN on the TV's screen.
 */
class LanServer private constructor(
    private val socket: ServerSocket,
    private val host: String,
    private val current: () -> TvSettings,
    /** Returns null when it worked, otherwise why not. */
    private val save: suspend (TvSettings) -> String?,
    private val onPin: (String) -> Unit,
) : Closeable {
    private val random = SecureRandom()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val one = Mutex()
    private var wrong = 0

    val address = "http://$host:${socket.localPort}"
    @Volatile var pin = newPin()
        private set

    private fun newPin() = "%06d".format(random.nextInt(1_000_000))

    private fun serve() {
        scope.launch {
            while (true) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch { client.use { runCatching { handle(it) } } }
            }
        }
    }

    private suspend fun handle(client: Socket) {
        client.soTimeout = 10_000
        val input = client.getInputStream()
        val request = readLine(input).split(' ')
        var length = 0
        for (i in 0 until 100) {
            val header = readLine(input)
            if (header.isEmpty()) break
            if (header.startsWith("content-length:", ignoreCase = true)) length = header.substringAfter(':').trim().toIntOrNull() ?: 0
        }
        if (request.size < 2 || length !in 0..MAX_BODY) return
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) return
            read += n
        }
        val text = String(body)
        when {
            request[0] == "POST" && request[1] == "/" -> one.withLock {
                val form = text.split('&').filter { '=' in it }.associate {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
                }
                val wanted = TvSettings(form["name"].orEmpty().trim().take(64), form["server"].orEmpty().trim(), form["city"].orEmpty().trim().take(64))
                if (form["pin"]?.trim() != pin) {
                    // A new PIN after a few wrong ones, so it cannot be guessed by trying them all.
                    if (++wrong >= MAX_WRONG_PINS) {
                        wrong = 0
                        pin = newPin()
                        onPin(pin)
                    }
                    reply(client, "text/html", page(wanted, "Wrong PIN. It is on the TV, under Settings.", false))
                } else {
                    wrong = 0
                    val problem = save(wanted)
                    reply(client, "text/html", page(if (problem == null) current() else wanted, problem ?: "Saved.", problem == null))
                }
            }
            request[0] == "GET" && request[1].substringBefore('?') == "/" -> reply(client, "text/html", page(current(), "", true))
            else -> reply(client, "text/plain", "not found", "404 Not Found")
        }
    }

    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (line.length < 4096) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) line.append(c.toChar())
        }
        return line.toString()
    }

    private fun reply(client: Socket, type: String, body: String, status: String = "200 OK") {
        val bytes = body.toByteArray()
        client.getOutputStream().apply {
            write("HTTP/1.1 $status\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes)
            flush()
        }
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun field(label: String, name: String, value: String, extra: String = "") =
        "<label>$label<input name=\"$name\" value=\"${escape(value)}\" autocapitalize=\"off\" autocorrect=\"off\" $extra></label>"

    private fun page(s: TvSettings, message: String, good: Boolean) = """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>BeeSonic TV settings</title><style>
body{font:16px system-ui,sans-serif;background:#0b0b0e;color:#f4f4f5;margin:0;padding:24px}
form{max-width:420px;margin:auto}h1{font-size:22px}h2{font-size:14px;color:#a1a1aa;margin:28px 0 0}
label{display:block;margin-top:14px;font-size:14px;color:#a1a1aa}
input{display:block;box-sizing:border-box;width:100%;margin-top:6px;padding:12px;font-size:16px;border-radius:8px;border:1px solid #3f3f46;background:#18181d;color:#fff}
button{margin-top:24px;width:100%;padding:13px;font-size:16px;border:0;border-radius:8px;background:#8b5cf6;color:#fff}
p{padding:10px 12px;border-radius:8px;background:#18181d}.ok{color:#86efac}.bad{color:#fca5a5}</style></head><body>
<form method="post" action="/"><h1>BeeSonic TV settings</h1>
${if (message.isEmpty()) "" else "<p class=\"${if (good) "ok" else "bad"}\">${escape(message)}</p>"}
<h2>THIS TV</h2>${field("Device name", "name", s.name, "maxlength=\"64\"")}
${field("City for the temperature", "city", s.city, "maxlength=\"64\" placeholder=\"empty: found from your internet address\"")}
<h2>CONNECTION</h2>${field("Server address", "server", s.server, "placeholder=\"http://192.168.1.10:4533\"")}
${field("PIN shown on the TV", "pin", "", "inputmode=\"numeric\" required")}
<button>Save</button></form></body></html>"""

    override fun close() {
        scope.cancel()
        socket.close()
    }

    companion object {
        /** Null when the TV is not on a home network. */
        fun start(
            current: () -> TvSettings,
            save: suspend (TvSettings) -> String?,
            onPin: (String) -> Unit = {},
            host: String? = lanIp(),
        ): LanServer? = runCatching {
            if (host == null) return null
            // The same port each time, so the address can be bookmarked.
            val socket = runCatching { ServerSocket(PORT) }.getOrElse { ServerSocket(0) }
            LanServer(socket, host, current, save, onPin).also { it.serve() }
        }.getOrNull()

        private fun lanIp(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                // The cable or Wi-Fi before anything else, such as a VPN.
                .sortedBy { if (it.name.startsWith("eth") || it.name.startsWith("wlan")) 0 else 1 }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()
    }
}
