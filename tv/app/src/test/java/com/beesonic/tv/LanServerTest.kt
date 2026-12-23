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
        val asked = mutableListOf<String>()
        val account = AccountSettings("ana", 8, "s_curve", fadeNext = false, youtube = true, autoDownload = true)
        val server = LanServer.start(
            current = { TvSettings("Living <room>", "http://10.0.0.2:5082", account = account) },
            save = { saved = it; null },
            host = "127.0.0.1",
            play = { name -> asked += "play $name" },
            favorite = { name, on -> asked += "star $name $on" },
            playlist = { asked += "viz ${it.vizOrder} ${it.vizCycle} ${it.vizPreset} ${it.vizPack}" },
            presets = listOf("Old <one>", "Crab DJ", "Geiss - Drift"),
            packs = mapOf("classic" to setOf("Geiss - Drift")),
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

            // The page saves each change by itself: no Save button, a short answer for its script.
            assertTrue("<button>Save</button>" !in page && "id=\"leaveBtn\"" in page)
            val auto = post(it.address + "/", "name=Den&server=&auto=1&account=ana", origin = it.address)
            assertTrue(auto.startsWith("HTTP/1.1 200") && auto.endsWith("Saved.") && "<html" !in auto)
            assertEquals("Den", saved!!.name)
            assertTrue(!saved!!.leave)

            // A page made for somebody else changes nothing of this account's.
            post(it.address + "/", "name=x&account=bob&fade=3")
            assertEquals(null, saved!!.account)

            // The visualizer's two boxes.
            assertTrue("name=\"viz\"" in page && "name=\"vizFull\"" in page)
            post(it.address + "/", "name=x&viz=on&vizFull=on", origin = it.address)
            assertTrue(saved!!.viz && saved!!.vizFull)
            post(it.address + "/", "name=x&viz=on", origin = it.address)
            assertTrue(saved!!.viz && !saved!!.vizFull)
            // The packs: BeeSonic's own themes, and projectM's two.
            assertTrue(listOf("themes", "panels", "scenes", "classic", "full").all { "<option value=\"$it\"" in page })
            post(it.address + "/", "name=x&vizFps=on&vizQuality=high", origin = it.address)
            assertTrue(saved!!.vizFps)
            assertEquals("high", saved!!.vizQuality)
            assertTrue("name=\"vizLimit\"" in page && !saved!!.vizLimit)
            post(it.address + "/", "name=x&vizLimit=on", origin = it.address)
            assertTrue(saved!!.vizLimit)
            // Every preset, and the ways to play them.
            assertTrue("Only the chosen preset" in page && "\"Crab DJ\"" in page && "Random from favorites" in page && "\"Old \\u003cone>\"" in page)
            post(it.address + "/", "name=x&vizOrder=order", origin = it.address)
            assertEquals("order", saved!!.vizOrder)

            // The list's buttons: a preset starts, any can be starred, nothing unknown, nothing from elsewhere.
            fun press(path: String, body: String, origin: String = it.address) = Socket(URL(it.address).host, URL(it.address).port).use { s ->
                s.getOutputStream().write("POST $path HTTP/1.1\r\nHost: ${URL(it.address).authority}\r\nOrigin: $origin\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray())
                s.getInputStream().readBytes().decodeToString()
            }
            assertTrue("200 OK" in press("/play", "name=Crab+DJ"))
            assertTrue("200 OK" in press("/favorite", "name=Crab+DJ&on=1"))
            assertTrue("404" in press("/play", "name=Gone"))
            assertTrue("403" in press("/play", "name=Crab+DJ", "http://evil.example"))
            assertTrue("200 OK" in press("/viz", "vizOrder=one&vizCycle=30&vizPreset=Crab+DJ&vizPack=classic"))
            assertEquals(listOf("play Crab DJ", "star Crab DJ true", "viz one 30 Crab DJ classic"), asked)
            assertTrue("200 OK" in press("/viz", "vizPack=everything"))
            // Unknown packs are not taken: the current one stays.
            assertTrue(asked.last().endsWith(" themes"))
            assertTrue("name=\"vizPack\"" in URL(it.address + "/").readText() && "\"classic\":new Set([\"Geiss - Drift\"])" in URL(it.address + "/").readText())
            post(it.address + "/", "name=x&vizPreset=Crab+DJ", origin = it.address)
            assertEquals("Crab DJ", saved!!.vizPreset)
            post(it.address + "/", "name=x&vizPreset=Gone", origin = it.address)
            assertEquals("", saved!!.vizPreset)
        }
    }
}
