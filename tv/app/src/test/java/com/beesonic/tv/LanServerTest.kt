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
            play = { pack, name -> asked += "play $pack $name" },
            favorite = { name, on -> asked += "star $name $on" },
            playlist = { asked += "viz ${it.vizPack} ${it.vizOrder} ${it.vizCycle} ${it.vizPreset}" },
            presets = mapOf("classic" to listOf("Old <one>"), "song" to listOf("BeeSonic - Tiled Floor")),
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
            assertTrue("<option value=\"full\">Full (277)</option>" in page)
            post(it.address + "/", "name=x&vizPack=full&vizFps=on&vizQuality=high", origin = it.address)
            assertEquals("full", saved!!.vizPack)
            assertTrue(saved!!.vizFps)
            assertEquals("high", saved!!.vizQuality)
            // An unknown pack keeps the one set.
            post(it.address + "/", "name=x&vizPack=nope", origin = it.address)
            assertEquals("classic", saved!!.vizPack)

            // One preset of the chosen pack, or any: never one of another pack.
            assertTrue("Random from the pack" in page && "Random from favorites" in page && "\"Old \\u003cone>\"" in page)
            post(it.address + "/", "name=x&vizOrder=all", origin = it.address)
            assertEquals("all", saved!!.vizOrder)

            // The list's buttons: a preset of the pack starts, any can be starred, nothing unknown, nothing from elsewhere.
            fun press(path: String, body: String, origin: String = it.address) = Socket(URL(it.address).host, URL(it.address).port).use { s ->
                s.getOutputStream().write("POST $path HTTP/1.1\r\nHost: ${URL(it.address).authority}\r\nOrigin: $origin\r\nContent-Length: ${body.length}\r\n\r\n$body".toByteArray())
                s.getInputStream().readBytes().decodeToString()
            }
            assertTrue("200 OK" in press("/play", "pack=song&name=BeeSonic+-+Tiled+Floor"))
            assertTrue("200 OK" in press("/favorite", "name=BeeSonic+-+Tiled+Floor&on=1"))
            assertTrue("404" in press("/play", "pack=classic&name=BeeSonic+-+Tiled+Floor"))
            assertTrue("403" in press("/play", "pack=song&name=BeeSonic+-+Tiled+Floor", "http://evil.example"))
            assertTrue("200 OK" in press("/viz", "vizPack=song&vizOrder=one&vizCycle=30&vizPreset=BeeSonic+-+Tiled+Floor"))
            assertEquals(listOf("play song BeeSonic - Tiled Floor", "star BeeSonic - Tiled Floor true", "viz song one 30 BeeSonic - Tiled Floor"), asked)
            post(it.address + "/", "name=x&vizPack=song&vizPreset=BeeSonic+-+Tiled+Floor", origin = it.address)
            assertEquals("BeeSonic - Tiled Floor", saved!!.vizPreset)
            post(it.address + "/", "name=x&vizPack=classic&vizPreset=BeeSonic+-+Tiled+Floor", origin = it.address)
            assertEquals("", saved!!.vizPreset)
        }
    }
}
