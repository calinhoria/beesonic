package com.beesonic.tv.viz.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.util.Log
import com.beesonic.tv.viz.PLAQUE
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val COVER = "songcover"
/** Bytes a vertex: position, normal, texture coordinates and baked light: 3 + 3 + 2 + 4 floats. */
private const val STRIDE = 48
/** The shader's kinds (room.frag), in its order. */
private val KINDS = listOf("lit", "leaf", "bulb", "glow", "night", "cover", "fire", "coals", "soot", "halo", "candle",
    "shiny", "wax", "coal", "needles", "snow")
/** Surfaces that are only their picture and their light: half precision is enough for them. */
private val PLAIN = setOf("lit", "leaf", "shiny", "wax", "needles")
/** Drawn last, over what is behind them. */
private val SEEN_THROUGH = setOf("fire", "coals", "halo", "candle")

/**
 * The Christmas room, all of it solid (tools/room_pack.py), with its light worked out ahead (tools/room_bake.cpp), seen
 * by a camera that goes round it (RoomPath.kt). The fire, the snow outside and the bulbs move in the shaders; the
 * song's cover is in the frame and its title on the brass plate. The bulbs follow the music (RoomBeat.kt): [heard]
 * gives the stereo frames being heard, none when nothing plays, and [rate] how many make a second.
 */
internal class Room(private val context: Context, private val textures: Textures,
    private val heard: (FloatArray, Int) -> Int, private val rate: () -> Int) : Scene {
    /** A run of triangles with one picture, and the box it is all inside. */
    private class Draw(val picture: String, val kind: Int, val first: Int, val count: Int,
        val low: FloatArray, val high: FloatArray, val through: Boolean, val grow: Float, val shell: Boolean) {
        /** The shader that draws it: see [shader]. */
        var shader = 0
        /** How far its middle is from the eye, squared, this frame. */
        var far = 0f
    }
    /** The room read, its pictures decoded. */
    private class Read(val vertices: ByteBuffer, val indices: ByteBuffer, val draws: List<Draw>,
        val pictures: ArrayList<Pair<String, Bitmap>>, val light: Bitmap, val holed: Set<String>) {
        fun recycle() {
            pictures.forEach { it.second.recycle() }
            light.recycle()
        }
    }

    /** room.frag as built for each sort of surface drawn, by [shader]; null where it did not build. */
    private val programs = HashMap<Int, Program?>()
    private val solid = ArrayList<Draw>()
    private val through = ArrayList<Draw>()
    private val smooth = Smooth()
    private val camera = Camera()
    private val beat = RoomBeat()
    private val window = FloatArray(HEARD_FRAMES * 2)
    /** Null until the first frame: whether the screen itself has depth and smooth edges. */
    private var direct: Boolean? = null

    // The files are read and decoded away from the GL thread.
    private val lock = Any()
    private var read: Read? = null
    private var closed = false

    // What GL has.
    private val buffers = IntArray(2)
    private val skins = HashMap<String, Int>()
    private var light = 0
    private var draws = emptyList<Draw>()
    private var pixels: ByteBuffer? = null

    init {
        Thread({
            val done = runCatching { readRoom() }.onFailure { Log.w(TAG, "room: it did not load: $it") }.getOrNull()
            synchronized(lock) {
                if (closed) done?.recycle() else read = done
            }
        }, "room").start()
    }

    private fun picture(path: String): Bitmap {
        val options = BitmapFactory.Options().apply {
            inScaled = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
            // Cut-out leaves keep their colour at the edges, and the light map's fourth number is not a cover.
            inPremultiplied = false
        }
        return context.assets.open(path).use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalArgumentException("$path is not a picture")
    }

    private fun readRoom(): Read {
        val json = JSONObject(context.assets.open("room/room.json").use { String(it.readBytes()) })
        val data = context.assets.open("room/room.bin").use { it.readBytes() }
        val split = json.getInt("vertices") * STRIDE
        fun direct(from: Int, size: Int) = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()).apply {
            put(data, from, size)
            position(0)
        }
        val list = json.getJSONArray("draws")
        val draws = (0 until list.length()).map { i ->
            val d = list.getJSONObject(i)
            fun corner(name: String) = d.getJSONArray(name).let { a -> FloatArray(3) { a.getDouble(it).toFloat() } }
            val kind = d.getString("kind")
            // Halos and flames open out in the shader: their box is a point's.
            Draw(d.getString("picture"), KINDS.indexOf(kind), d.getInt("first"), d.getInt("count"), corner("low"), corner("high"),
                kind in SEEN_THROUGH, if (kind == "halo" || kind == "candle") 0.25f else 0f,
                d.getString("group") == "shell")
        }
        val pictures = ArrayList<Pair<String, Bitmap>>()
        val names = json.getJSONObject("pictures")
        try {
            for (name in names.keys()) {
                if (synchronized(lock) { closed }) break
                pictures += name to picture("room/" + names.getJSONObject(name).getString("file"))
            }
            val holed = pictures.filter { it.second.hasAlpha() }.mapTo(HashSet()) { it.first }
            return Read(direct(0, split), direct(split, data.size - split), draws, pictures, picture("room/light.png"), holed)
        } catch (e: Throwable) {
            pictures.forEach { it.second.recycle() }
            throw e
        }
    }

    /** [bitmap]'s bytes as they are, to a new texture; the bitmap is recycled. */
    private fun upload(bitmap: Bitmap, mipmaps: Boolean): Int {
        val room = pixels?.takeIf { it.capacity() >= bitmap.byteCount }
            ?: ByteBuffer.allocateDirect(bitmap.byteCount).order(ByteOrder.nativeOrder()).also { pixels = it }
        room.clear()
        bitmap.copyPixelsToBuffer(room)
        room.flip()
        val id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, bitmap.width, bitmap.height, 0, GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE, room)
        val wrap = if (mipmaps) GLES30.GL_REPEAT else GLES30.GL_CLAMP_TO_EDGE
        for ((name, value) in listOf(
            GLES30.GL_TEXTURE_MIN_FILTER to if (mipmaps) GLES30.GL_LINEAR_MIPMAP_NEAREST else GLES30.GL_LINEAR,
            GLES30.GL_TEXTURE_MAG_FILTER to GLES30.GL_LINEAR, GLES30.GL_TEXTURE_WRAP_S to wrap, GLES30.GL_TEXTURE_WRAP_T to wrap,
        )) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, name, value)
        if (mipmaps) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        bitmap.recycle()
        return id
    }

    /** On the GL thread, each frame until the room is there: a few pictures given to GL, then its triangles. */
    private fun prepare() {
        val room = synchronized(lock) { read } ?: return
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        try {
            repeat(minOf(PICTURES_A_FRAME, room.pictures.size)) {
                val (name, bitmap) = room.pictures.removeAt(room.pictures.lastIndex)
                skins[name] = upload(bitmap, mipmaps = true)
            }
            if (room.pictures.isNotEmpty()) return
            light = upload(room.light, mipmaps = false)
            GLES30.glGenBuffers(2, buffers, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, room.vertices.capacity(), room.vertices, GLES30.GL_STATIC_DRAW)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, buffers[1])
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, room.indices.capacity(), room.indices, GLES30.GL_STATIC_DRAW)
            for (d in room.draws) {
                // The frame and the plate are given other pictures while a song plays, which may have holes.
                val cut = d.picture in room.holed || d.picture == "cover" || d.picture == "plaque"
                d.shader = shader(d.kind, cut, d.high[1] < 0.002f)
                programs.getOrPut(d.shader) { build(d.shader) }
            }
            draws = room.draws
            Log.i(TAG, "room: ready, ${draws.sumOf { it.count } / 3} triangles")
        } catch (e: Throwable) {
            Log.w(TAG, "room: it could not be drawn: $e")
            room.recycle()
        }
        pixels = null
        synchronized(lock) { read = null }
    }

    override fun draw(width: Int, height: Int, time: Float) {
        // projectM may have left anything bound or switched on.
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        for (unit in 0 until 4) GLES30.glBindSampler(unit, 0)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_SAMPLE_ALPHA_TO_COVERAGE)
        GLES30.glColorMask(true, true, true, true)
        GLES30.glDepthMask(true)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        if (draws.isEmpty()) prepare()
        if (direct == null) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            val got = IntArray(2)
            GLES30.glGetIntegerv(GLES30.GL_SAMPLES, got, 0)
            GLES30.glGetIntegerv(GLES30.GL_DEPTH_BITS, got, 1)
            direct = got[0] >= 2 && got[1] >= 16
            Log.i(TAG, "room: the screen has ${got[0]} samples a pixel and ${got[1]} bits of depth")
        }
        if (direct == true) GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0) else smooth.begin(width, height)
        GLES30.glClearColor(0.05f, 0.03f, 0.03f, 1f)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        // The room is laid out for 16:9: a screen of another shape gets it in its middle.
        val w = minOf(width, height * 16 / 9)
        val h = minOf(height, width * 9 / 16)
        GLES30.glViewport((width - w) / 2, (height - h) / 2, w, h)
        if (draws.isNotEmpty()) paint(time)
        if (direct == true) GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, intArrayOf(GLES30.GL_DEPTH), 0)
        else smooth.end()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glUseProgram(0)
    }

    private fun shader(kind: Int, cut: Boolean, floor: Boolean) = kind * 4 + (if (cut) 2 else 0) + (if (floor) 1 else 0)

    private fun build(shader: Int): Program? {
        val kind = shader / 4
        val floor = shader and 1 != 0
        val define = buildString {
            append("KIND $kind")
            if (shader and 2 == 0) append("\n#define SOLID")
            if (!floor) append("\n#define NOFLOOR")
            if (!floor && KINDS[kind] in PLAIN) append("\n#define LITE")
        }
        return Program.of(context, "room.vert", "room.frag", define)
    }

    private fun paint(time: Float) {
        camera.at(time)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        beat.update(window, heard(window, HEARD_FRAMES), rate(), time)
        for ((shader, p) in programs) {
            if (p == null) continue
            GLES30.glUseProgram(p.id)
            GLES30.glUniformMatrix4fv(p.at("view"), 1, false, camera.view, 0)
            p.set("eye", camera.eye[0], camera.eye[1], camera.eye[2])
            p.set("spread", 1 / ROOM_TAN, 16f / 9f / ROOM_TAN)
            p.set("time", time)
            GLES30.glUniform4f(p.at("beat"), beat.steps.toFloat(), beat.pattern.toFloat(), beat.flash, beat.sweep)
            GLES30.glUniform1i(p.at("picture"), 0)
            GLES30.glUniform1i(p.at("noise"), 1)
            GLES30.glUniform1i(p.at("lightmap"), 2)
            // The vertex shader opens out halos and flames by it.
            GLES30.glUniform1i(p.at("kind"), shader / 4)
        }
        texture(2, light)
        texture(1, skins["noise"] ?: 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0])
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, buffers[1])
        for ((at, size, offset) in ATTRIBUTES) {
            GLES30.glEnableVertexAttribArray(at)
            GLES30.glVertexAttribPointer(at, size, GLES30.GL_FLOAT, false, STRIDE, offset)
        }
        // Near things first, so that what they hide is not shaded; those with holes after the solid ones, and the walls,
        // floor and ceiling last of all.
        solid.clear()
        through.clear()
        for (d in draws) {
            if (!camera.sees(d.low, d.high, d.grow)) continue
            if (d.through) { through += d; continue }
            var far = 0f
            for (i in 0 until 3) {
                val away = (d.low[i] + d.high[i]) / 2 - camera.eye[i]
                far += away * away
            }
            d.far = far + (if (d.shader and 2 != 0) 1000f else 0f) + (if (d.shell) 2000f else 0f)
            solid += d
        }
        solid.sortBy { it.far }
        for (d in solid) triangles(d)
        // Flames, charcoal and halos over what is behind them, their colours already weighed by how much they cover.
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        for (d in through) triangles(d)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        for ((at) in ATTRIBUTES) GLES30.glDisableVertexAttribArray(at)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        texture(2, 0)
        texture(1, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun triangles(d: Draw) {
        GLES30.glUseProgram(programs[d.shader]?.id ?: return)
        // The frame holds the song's cover, the plate its title as it is engraved (viz/NowCard.kt); until they are
        // there, the plain ones of the room.
        val song = when (d.picture) {
            "cover" -> COVER
            "plaque" -> PLAQUE
            else -> null
        }
        if (song == null || !textures.ready(song) || !textures.bind(song)) GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, skins[d.picture] ?: 0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, d.count, GLES30.GL_UNSIGNED_INT, d.first * 4)
    }

    private fun texture(unit: Int, id: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
    }

    override fun release(lost: Boolean) {
        synchronized(lock) {
            closed = true
            read?.recycle()
            read = null
        }
        if (lost) return
        val ids = (skins.values + light).toIntArray()
        GLES30.glDeleteTextures(ids.size, ids, 0)
        GLES30.glDeleteBuffers(2, buffers, 0)
        programs.values.forEach { p -> p?.let { GLES30.glDeleteProgram(it.id) } }
        smooth.free()
    }

    private companion object {
        const val TAG = "BeeSonicViz"
        /** Pictures given to GL in one frame while the room loads. */
        const val PICTURES_A_FRAME = 8
        /** Sound looked at each frame: a fiftieth of a second. */
        const val HEARD_FRAMES = 1024
        val ATTRIBUTES = listOf(Triple(0, 3, 0), Triple(1, 3, 12), Triple(2, 2, 24), Triple(3, 4, 32))
    }
}
