package com.beesonic.tv

import com.beesonic.tv.data.LanServer
import com.beesonic.tv.data.TvSettings
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanServerTest {
    private fun post(url: String, body: String) = (URL(url).openConnection() as HttpURLConnection).run {
        doOutput = true
        outputStream.write(body.toByteArray())
        inputStream.readBytes().decodeToString()
    }

    @Test
    fun settingsPage() {
        var saved: TvSettings? = null
        val server = LanServer.start(
            current = { TvSettings("Living <room>", "http://10.0.0.2:5082") },
            save = { saved = it; null },
            host = "127.0.0.1",
        )!!
        server.use {
            val page = URL(it.address + "/").readText()
            assertTrue("Living &lt;room&gt;" in page)
            assertTrue("password" !in page)

            // The PIN guards the page, and changes after a few wrong tries.
            val first = it.pin
            val wrong = if (first == "000000") "111111" else "000000"
            repeat(5) { _ -> assertTrue("Wrong PIN" in post(it.address + "/", "name=x&pin=$wrong")) }
            assertEquals(null, saved)
            assertNotEquals(first, it.pin)
            assertTrue("Saved." in post(it.address + "/", "name=Kitchen+TV&server=&pin=${it.pin}"))
            assertEquals("Kitchen TV", saved!!.name)
        }
    }
}
