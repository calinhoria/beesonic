package com.beesonic.tv.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Makes the TV show up in the cast list of the YouTube apps, as a device they can launch the YouTube
 * app on (DIAL). Two parts: replies to the apps' search on the network (SSDP), and a small web
 * server that describes the device and takes the launch request.
 */
class DialServer(
    private val context: Context,
    private val friendlyName: () -> String,
    private val uuid: String,
    private val port: Int,
    private val appPid: () -> String?,
    /** Called with the body of a launch request. Returns the id of the app, or null if it could not start. */
    private val onLaunch: (String) -> String?
) {
    companion object {
        private const val TAG = "YtCast"
        private const val PREFIX = "/ytcr"
        private const val SSDP_GROUP = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val APP_NAME = "YouTube"
        private const val MANUFACTURER = "BeeSonic"
        private const val MODEL_NAME = "YouTube cast"
    }

    @Volatile private var running = false
    private var multicastLock: WifiManager.MulticastLock? = null
    private var httpSocket: ServerSocket? = null
    private var ssdpSocket: MulticastSocket? = null

    private val serviceTypes = listOf(
        "urn:dial-multiscreen-org:service:dial:1",
        "urn:dial-multiscreen-org:device:dial:1",
        "upnp:rootdevice",
        "ssdp:all",
        "uuid:$uuid"
    )
    private val server = "Android/${Build.VERSION.RELEASE} UPnP/1.1 beesonic/1.0"

    fun start() {
        if (running) return
        running = true
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        multicastLock = wifi?.createMulticastLock("beesonic-ytcast")?.apply {
            setReferenceCounted(false)
            acquire()
        }
        thread(name = "ytcast-http", isDaemon = true) { httpLoop() }
        thread(name = "ytcast-ssdp", isDaemon = true) { ssdpLoop() }
        thread(name = "ytcast-alive", isDaemon = true) { aliveLoop() }
        Log.i(TAG, "DIAL server listening on port $port")
    }

    fun stop() {
        if (!running) return
        running = false
        try {
            sendNotify("ssdp:byebye")
        } catch (_: Exception) {
        }
        try { httpSocket?.close() } catch (_: Exception) {}
        try { ssdpSocket?.close() } catch (_: Exception) {}
        multicastLock?.let { if (it.isHeld) it.release() }
        multicastLock = null
    }

    /** The address of this device on the local network. */
    private fun localAddress(): Inet4Address? {
        for (iface in NetworkInterface.getNetworkInterfaces()) {
            if (!iface.isUp || iface.isLoopback || !iface.supportsMulticast()) continue
            for (address in iface.inetAddresses) {
                if (address is Inet4Address && !address.isLoopbackAddress) return address
            }
        }
        return null
    }

    private fun location(address: InetAddress) = "http://${address.hostAddress}:$port$PREFIX/ssdp/device-desc.xml"

    // Discovery.

    private fun ssdpLoop() {
        while (running) {
            try {
                val address = localAddress()
                if (address == null) {
                    Thread.sleep(3000)
                    continue
                }
                val socket = MulticastSocket(null)
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(SSDP_PORT))
                socket.joinGroup(
                    InetSocketAddress(InetAddress.getByName(SSDP_GROUP), SSDP_PORT),
                    NetworkInterface.getByInetAddress(address)
                )
                ssdpSocket = socket
                val buffer = ByteArray(4096)
                while (running) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    answerSearch(socket, packet, address)
                }
            } catch (e: Exception) {
                if (running) {
                    Log.w(TAG, "SSDP socket error, trying again", e)
                    try { Thread.sleep(3000) } catch (_: InterruptedException) {}
                }
            }
        }
    }

    private fun answerSearch(socket: MulticastSocket, packet: DatagramPacket, address: Inet4Address) {
        val text = String(packet.data, 0, packet.length, Charsets.ISO_8859_1)
        if (!text.startsWith("M-SEARCH")) return
        val search = Regex("(?im)^ST:\\s*(.+?)\\s*$").find(text)?.groupValues?.get(1) ?: return
        if (search !in serviceTypes) return
        val reply = "HTTP/1.1 200 OK\r\n" +
            "CACHE-CONTROL: max-age=1800\r\n" +
            "EXT:\r\n" +
            "LOCATION: ${location(address)}\r\n" +
            "SERVER: $server\r\n" +
            "ST: $search\r\n" +
            "USN: uuid:$uuid::$search\r\n" +
            "BOOTID.UPNP.ORG: 7337\r\n" +
            "CONFIGID.UPNP.ORG: 7337\r\n\r\n"
        val bytes = reply.toByteArray(Charsets.ISO_8859_1)
        socket.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
    }

    /** Tells the network now and then that the device is there. */
    private fun aliveLoop() {
        try { Thread.sleep(2000) } catch (_: InterruptedException) { return }
        while (running) {
            try {
                sendNotify("ssdp:alive")
            } catch (e: Exception) {
                Log.d(TAG, "could not announce the device: ${e.message}")
            }
            try { Thread.sleep(60_000) } catch (_: InterruptedException) { return }
        }
    }

    private fun sendNotify(subtype: String) {
        val address = localAddress() ?: return
        val socket = ssdpSocket ?: return
        val group = InetAddress.getByName(SSDP_GROUP)
        for (type in serviceTypes) {
            val text = "NOTIFY * HTTP/1.1\r\n" +
                "HOST: $SSDP_GROUP:$SSDP_PORT\r\n" +
                "CACHE-CONTROL: max-age=1800\r\n" +
                "LOCATION: ${location(address)}\r\n" +
                "NT: $type\r\n" +
                "NTS: $subtype\r\n" +
                "SERVER: $server\r\n" +
                "USN: uuid:$uuid::$type\r\n\r\n"
            val bytes = text.toByteArray(Charsets.ISO_8859_1)
            socket.send(DatagramPacket(bytes, bytes.size, group, SSDP_PORT))
        }
    }

    // The device description and the app.

    private fun httpLoop() {
        try {
            val socket = ServerSocket(port)
            httpSocket = socket
            while (running) {
                val client = socket.accept()
                thread(name = "ytcast-http-client", isDaemon = true) {
                    // A client that connects and says nothing times out: that is no reason to bring the app down.
                    try {
                        handle(client)
                    } catch (e: Exception) {
                        Log.d(TAG, "DIAL client ended: ${e.javaClass.simpleName}")
                    }
                }
            }
        } catch (e: Exception) {
            if (running) Log.e(TAG, "DIAL web server failed", e)
        }
    }

    private fun handle(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 30_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val path = parts[1].substringBefore("?")

            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            var body = ""
            if (contentLength in 1..65536) {
                val chars = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = reader.read(chars, read, contentLength - read)
                    if (n < 0) break
                    read += n
                }
                body = String(chars, 0, read)
            }

            val address = socket.localAddress
            val base = "http://${address.hostAddress}:$port$PREFIX"
            val out = socket.getOutputStream()
            Log.d(TAG, "DIAL $method $path")
            when {
                method == "GET" && path == "$PREFIX/ssdp/device-desc.xml" -> respond(
                    out, 200, "application/xml", deviceDescription(base),
                    mapOf("Application-URL" to "$base/apps")
                )
                method == "GET" && path == "$PREFIX/apps" -> respond(out, 204)
                method == "GET" && path == "$PREFIX/apps/$APP_NAME" -> respond(out, 200, "application/xml", appDescription())
                method == "POST" && path == "$PREFIX/apps/$APP_NAME" -> {
                    val pid = try {
                        onLaunch(body)
                    } catch (e: Exception) {
                        Log.e(TAG, "launch failed", e)
                        null
                    }
                    if (pid == null) respond(out, 503)
                    else respond(out, 200, headers = mapOf("LOCATION" to "$base/apps/$APP_NAME/$pid"))
                }
                method == "POST" && path == "$PREFIX/apps/$APP_NAME/dial_data" -> respond(out, 501)
                method == "DELETE" && path.startsWith("$PREFIX/apps/$APP_NAME/") -> respond(out, 405)
                path == "$PREFIX/ssdp/notfound" -> respond(out, 404)
                else -> respond(out, 404)
            }
        }
    }

    private fun respond(
        out: java.io.OutputStream,
        status: Int,
        type: String? = null,
        body: String = "",
        headers: Map<String, String> = emptyMap()
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) { 200 -> "OK"; 204 -> "No Content"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 501 -> "Not Implemented"; 503 -> "Service Unavailable"; else -> "OK" }
        val head = StringBuilder("HTTP/1.1 $status $reason\r\n")
        if (type != null) head.append("Content-Type: $type\r\n")
        headers.forEach { (name, value) -> head.append("$name: $value\r\n") }
        head.append("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun deviceDescription(base: String) = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <URLBase>$base</URLBase>
  <device>
    <deviceType>urn:dial-multiscreen-org:device:dial:1</deviceType>
    <friendlyName>${escape(friendlyName())}</friendlyName>
    <manufacturer>$MANUFACTURER</manufacturer>
    <modelName>$MODEL_NAME</modelName>
    <UDN>uuid:$uuid</UDN>
    <serviceList>
      <service>
        <serviceType>urn:dial-multiscreen-org:service:dial:1</serviceType>
        <serviceId>urn:dial-multiscreen-org:serviceId:dial</serviceId>
        <controlURL>/ssdp/notfound</controlURL>
        <eventSubURL>/ssdp/notfound</eventSubURL>
        <SCPDURL>/ssdp/notfound</SCPDURL>
      </service>
    </serviceList>
  </device>
</root>"""

    private fun appDescription(): String {
        val pid = appPid()
        val link = if (pid != null) """<link rel="run" href="$pid"/>""" else ""
        return """<?xml version="1.0" encoding="UTF-8"?>
<service xmlns="urn:dial-multiscreen-org:schemas:dial" dialVer="1.7">
  <name>$APP_NAME</name>
  <options allowStop="false"/>
  <state>${if (pid != null) "running" else "stopped"}</state>
  $link
</service>"""
    }
}
