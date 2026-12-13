package com.beesonic.tv

import com.beesonic.tv.data.AccountSettings
import com.beesonic.tv.data.LanServer
import com.beesonic.tv.data.TvSettings
import java.net.Socket
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanServerTest {
    // By hand: Java's client does not let a test choose the Origin header, as a browser would send it.
    private fun post(url: String, body: String, origin: String? = null, host: String = URL(url).authority) =
        Socket(URL(url).host, URL(url).port).use { s ->
            val from = origin?.let { "Origin: $it\r\n" }.orEmpty()
            s.getOutputStream().write("POST / HTTP/1.1\r\nHost: $host\r\n${from}Content-Length: ${body.length}\r\n\r\n$body".toByteArray())
            s.getInputStream().readBytes().decodeToString()
        }

    @Test
    fun settingsPage() {
        var saved: TvSettings? = null
        val account = AccountSettings("ana", 8, "s_curve", fadeNext = false, youtube = true, autoDownload = true)
        val server = LanServer.start(
            current = { TvSettings("Living <room>", "http://10.0.0.2:5082", account = account) },
            save = { saved = it; null },
            host = "127.0.0.1",
        )!!
        server.use {
            val page = URL(it.address + "/").readText()
            assertTrue("Living &lt;room&gt;" in page)
            assertTrue("password" !in page && "PIN" !in page)
            assertTrue("<option value=\"720\" selected>" in page && "<option value=\"s_curve\" selected>" in page)

            // Another web site cannot post to it.
            assertTrue("403 Forbidden" in post(it.address + "/", "name=x", origin = "http://evil.example"))
            // Nor one whose own name has been pointed at the TV.
            assertTrue("403 Forbidden" in post(it.address + "/", "name=x", origin = "http://evil.example", host = "evil.example"))
            assertEquals(null, saved)

            assertTrue("Saved." in post(it.address + "/", "name=Kitchen+TV&server=&height=1080&full=on&account=ana&fade=0&youtube=on", origin = it.address))
            assertEquals(TvSettings("Kitchen TV", "", videoHeight = 1080, fullVideo = true, cast = false,
                account = account.copy(fade = 0, autoDownload = false)), saved)

            // A page made for somebody else changes nothing of this account's.
            post(it.address + "/", "name=x&account=bob&fade=3")
            assertEquals(null, saved!!.account)

            // The visualizer's two boxes.
            assertTrue("name=\"viz\"" in page && "name=\"vizFull\"" in page)
            post(it.address + "/", "name=x&viz=on&vizFull=on", origin = it.address)
            assertTrue(saved!!.viz && saved!!.vizFull)
            post(it.address + "/", "name=x&viz=on", origin = it.address)
            assertTrue(saved!!.viz && !saved!!.vizFull)
            assertTrue("<option value=\"full\">Full (277)</option>" in page)
            post(it.address + "/", "name=x&vizPack=full&vizFps=on", origin = it.address)
            assertEquals("full", saved!!.vizPack)
            assertTrue(saved!!.vizFps)
            // An unknown pack keeps the one set.
            post(it.address + "/", "name=x&vizPack=nope", origin = it.address)
            assertEquals("classic", saved!!.vizPack)
        }
    }
}
