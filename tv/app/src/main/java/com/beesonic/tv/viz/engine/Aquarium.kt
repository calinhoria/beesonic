package com.beesonic.tv.viz.engine

import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLES30
import android.util.Log
import com.beesonic.tv.viz.SIGN
import com.beesonic.tv.viz.TETRA
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private const val COVER = "songcover"
private const val COVER_X = 0.976f
private const val COVER_Y = 0.348f
private const val COVER_HALF = 0.214f

/** A scene of the engine: drawn in place of a MilkDrop preset. GL thread only; a new one for each GL context. */
interface Scene {
    /** Fills the [width]x[height] screen as things are [time] seconds in. */
    fun draw(width: Int, height: Int, time: Float)

    /** Gives back what it holds; its GL objects too, unless [lost] (they went with the context). */
    fun release(lost: Boolean)
}

/**
 * The planted tank, all of it solid (tools/tank_pack.py): the gravel bed, rocks, driftwood and swaying plants with the
 * lamp's shadows and the waves' light on them, the water's surface and the shafts of light, five fish
 * (tools/model_pack.py) swimming their rounds (Swim.kt) with their shadows on the bed, a little school of tetras, and
 * the cover with the song under it in the middle. Nothing here follows the sound.
 *
 * The camera never moves, so the still tank is drawn once (bake), far things blurred. Each frame is then one pass over
 * the whole screen (sea.frag), the fish, and the cover: the TV's chip can afford little more.
 */
internal class Aquarium(private val context: Context, private val textures: Textures) : Scene {
    private class Mesh(val buffers: IntArray, val skin: Int, val count: Int)
    /** A part of the tank: [sway] 1 for plants, [leaf] 1 for leaves, [cut] for leaves shaped by their picture's mask. */
    private class Part(val mesh: Mesh, val sway: Float = 0f, val leaf: Float = 0f, val cut: Boolean = false)
    /** A part read from its file, not yet given to GL; [skin] names its picture. */
    private class Piece(val model: Model, val skin: String, val sway: Float, val leaf: Float, val cut: Boolean)
    /** The whole tank read, its pictures decoded. */
    private class Read(val pieces: List<Piece>, val pictures: Map<String, Bitmap>) {
        fun recycle() = pictures.values.forEach(Bitmap::recycle)
    }

    private val corners = floats(8).apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    private val sea = Program.of(context, "sea.vert", "sea.frag")
    private val scene = Program.of(context, "scene.vert", "scene.frag")
    private val leaves = Program.of(context, "scene.vert", "scene.frag", "CUT")
    private val finish = Program.of(context, "backdrop.vert", "finish.frag")
    private val shade = Program.of(context, "shadow.vert", "shadow.frag")
    private val shadeLeaves = Program.of(context, "shadow.vert", "shadow.frag", "CUT")
    private val fish = Program.of(context, "fish.vert", "fish.frag")
    private val school = Program.of(context, "quad.vert", "sprite.frag", "HIDDEN")
    private val sprite = Program.of(context, "quad.vert", "sprite.frag")
    private val cover = Program.of(context, "quad.vert", "cover.frag")
    private val programs = listOf(sea, scene, leaves, finish, shade, shadeLeaves, fish, school, sprite, cover)
    private val meshes = AQUARIUM_FISH.map { mesh(it.model, assetTexture(context, "aqua/${it.model}.jpg")) }
    private val ripples = assetTexture(context, "aqua/tank/ripples.jpg", repeat = true)
    private val noise = noiseTexture()
    private val seaGrid = seaGrid()
    /** Until the tank is there: nothing in it, and all of it far. */
    private val empty = pixel(0)
    private val far = pixel(255)
    /** The still tank, drawn once: its picture (colour, cover), depth, and how much each pixel sways. */
    private var baked = intArrayOf()
    private val tankPicture get() = baked.getOrElse(0) { empty }
    private val tankDepth get() = baked.getOrElse(1) { far }
    private val tankBends get() = baked.getOrElse(2) { empty }
    /** Where each fish is this frame. */
    private val poses = List(AQUARIUM_FISH.size) { Pose() }
    private val shadowPlaces = FloatArray(AQUARIUM_FISH.size * 4)
    private val shadowWays = FloatArray(AQUARIUM_FISH.size * 2)
    private val shadowReaches = FloatArray(AQUARIUM_FISH.size * 4)
    /** Null until the first frame: whether the screen itself has depth and smooth edges, so nothing goes off-screen. */
    private var direct: Boolean? = null

    // The tank's files are read and decoded away from the GL thread, which meanwhile draws the water and the fish.
    private val lock = Any()
    private var read: Read? = null
    private var closed = false
    /** Something of the tank would not load: the water and fish go on without it. */
    private var failed = false
    /** Given to GL so far, a few a frame; and the pictures given, by name. */
    private val parts = ArrayList<Part>()
    private val skins = HashMap<String, Int>()

    init {
        Thread({
            val done = runCatching { readTank() }.onFailure { Log.w(TAG, "aquarium: the tank did not load: $it") }.getOrNull()
            synchronized(lock) {
                if (done == null) failed = true
                else if (closed) done.recycle()
                else read = done
            }
        }, "aquarium").start()
    }
    private val smooth = Smooth()
    private var fitX = 1f
    private var fitY = 2f

    /** A 1x1 texture of [value] in every channel. */
    private fun pixel(value: Int): Int {
        val id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        val bytes = java.nio.ByteBuffer.allocateDirect(4).put(ByteArray(4) { value.toByte() }).apply { rewind() }
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return id
    }

    /**
     * The grid the sea pass is drawn with (sea.vert): [GRID_W]x[GRID_H] squares over the screen, as a vertex and an
     * index buffer.
     */
    private fun seaGrid(): IntArray {
        val corners = floats((GRID_W + 1) * (GRID_H + 1) * 2)
        for (row in 0..GRID_H) for (col in 0..GRID_W) corners.put(col * 2f / GRID_W - 1).put(row * 2f / GRID_H - 1)
        corners.position(0)
        val order = java.nio.ByteBuffer.allocateDirect(GRID_W * GRID_H * 12).order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
        for (row in 0 until GRID_H) for (col in 0 until GRID_W) {
            val a = row * (GRID_W + 1) + col
            val b = a + GRID_W + 1
            for (i in intArrayOf(a, a + 1, b, a + 1, b + 1, b)) order.put(i.toShort())
        }
        order.position(0)
        val ids = IntArray(2)
        GLES30.glGenBuffers(2, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, corners.capacity() * 4, corners, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, order.capacity() * 2, order, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        return ids
    }

    /** 64 random values in a row that repeats, read smoothly between: the light shafts' pattern (sea.frag). */
    private fun noiseTexture(): Int {
        val random = java.util.Random(7)
        val values = java.nio.ByteBuffer.allocateDirect(64).put(ByteArray(64) { random.nextInt(256).toByte() }).apply { rewind() }
        val id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, 64, 1, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, values)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        for ((name, value) in listOf(
            GLES30.GL_TEXTURE_MIN_FILTER to GLES30.GL_LINEAR, GLES30.GL_TEXTURE_MAG_FILTER to GLES30.GL_LINEAR,
            GLES30.GL_TEXTURE_WRAP_S to GLES30.GL_REPEAT, GLES30.GL_TEXTURE_WRAP_T to GLES30.GL_CLAMP_TO_EDGE,
        )) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, name, value)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return id
    }

    private fun mesh(name: String, skin: Int): Mesh =
        mesh(context.assets.open("aqua/$name.bsm").use { Model.read(it.readBytes()) }, skin)

    private fun mesh(model: Model, skin: Int): Mesh {
        val ids = IntArray(2)
        GLES30.glGenBuffers(2, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, model.vertexCount * Model.STRIDE, model.vertices, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, model.indexCount * 2, model.indices, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        return Mesh(ids, skin, model.indexCount)
    }

    /**
     * The tank's files, on the loading thread. Its meshes by their names: cut_<sort><n> are scanned plants with the
     * picture <sort>.png, plants<n> and moss are built leaves, the rest stand still with a picture each.
     */
    private fun readTank(): Read {
        val names = context.assets.list("aqua/tank").orEmpty().filter { it.endsWith(".bsm") }.map { it.removeSuffix(".bsm") }
        val pieces = names.map { name ->
            val cut = name.startsWith("cut_")
            val built = name == "moss" || name.startsWith("plants")
            val skin = if (cut) "${name.removePrefix("cut_").trimEnd { it.isDigit() }}.png" else if (built) "leaves.jpg" else "$name.jpg"
            val model = context.assets.open("aqua/tank/$name.bsm").use { Model.read(it.readBytes()) }
            Piece(model, skin, sway = if (cut || name.startsWith("plants")) 1f else 0f, leaf = if (cut || built) 1f else 0f, cut = cut)
        }
        val pictures = HashMap<String, Bitmap>()
        try {
            for (skin in pieces.map { it.skin }.distinct()) {
                if (synchronized(lock) { closed }) break
                pictures[skin] = assetBitmap(context, "aqua/tank/$skin")
            }
        } catch (e: Throwable) {
            pictures.values.forEach(Bitmap::recycle)
            throw e
        }
        return Read(pieces, pictures)
    }

    /** On the GL thread, each frame until the tank is there: a few parts given to GL, then, with all of them, the bake. */
    private fun prepare() {
        val tank = read ?: return
        try {
            val upto = minOf(parts.size + PARTS_A_FRAME, tank.pieces.size)
            for (piece in tank.pieces.subList(parts.size, upto)) {
                val skin = skins.getOrPut(piece.skin) { bitmapTexture(tank.pictures.getValue(piece.skin), repeat = true) }
                parts += Part(mesh(piece.model, skin), piece.sway, piece.leaf, piece.cut)
            }
            if (parts.size < tank.pieces.size) return
            read = null
            baked = bake()
        } catch (e: Throwable) {
            Log.w(TAG, "aquarium: the tank could not be drawn: $e")
            failed = true
            read = null
            tank.recycle()
            freeParts()
        }
    }

    private fun freeParts() {
        for (part in parts) GLES30.glDeleteBuffers(2, part.mesh.buffers, 0)
        parts.clear()
        val ids = skins.values.toIntArray()
        GLES30.glDeleteTextures(ids.size, ids, 0)
        skins.clear()
    }

    override fun release(lost: Boolean) {
        synchronized(lock) {
            closed = true
            read?.recycle()
            read = null
        }
        if (lost) return
        freeParts()
        val textures = (meshes.map { it.skin } + listOf(ripples, noise, empty, far) + baked.toList()).toIntArray()
        GLES30.glDeleteTextures(textures.size, textures, 0)
        for (mesh in meshes) GLES30.glDeleteBuffers(2, mesh.buffers, 0)
        GLES30.glDeleteBuffers(2, seaGrid, 0)
        programs.forEach { it?.let { p -> GLES30.glDeleteProgram(p.id) } }
        smooth.free()
    }

    private fun elements(mesh: Mesh) {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, mesh.buffers[0])
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.buffers[1])
        for ((at, size, offset) in ATTRIBUTES) {
            GLES30.glEnableVertexAttribArray(at)
            GLES30.glVertexAttribPointer(at, size, GLES30.GL_FLOAT, false, Model.STRIDE, offset)
        }
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.count, GLES30.GL_UNSIGNED_SHORT, 0)
    }

    private fun unbindElements() {
        for ((at) in ATTRIBUTES) GLES30.glDisableVertexAttribArray(at)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun newTexture(format: Int, width: Int, height: Int, filter: Int, compare: Boolean = false): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, width, height)
        for ((name, value) in listOf(
            GLES30.GL_TEXTURE_MIN_FILTER to filter, GLES30.GL_TEXTURE_MAG_FILTER to filter,
            GLES30.GL_TEXTURE_WRAP_S to GLES30.GL_CLAMP_TO_EDGE, GLES30.GL_TEXTURE_WRAP_T to GLES30.GL_CLAMP_TO_EDGE,
        )) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, name, value)
        if (compare) GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    /**
     * The still tank, once: the lamp's shadows, then the tank as the eye sees it at [BAKE_W]x[BAKE_H], then far things
     * blurred and edges smoothed (finish.frag). The camera never moves, so the picture stands for all its triangles
     * from then on. Its picture, depth and sway textures.
     */
    private fun bake(): IntArray {
        // Whatever the last preset left.
        GLES30.glColorMask(true, true, true, true)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        val frames = IntArray(2)
        GLES30.glGenFramebuffers(2, frames, 0)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(true)

        val shadows = newTexture(GLES30.GL_DEPTH_COMPONENT24, SHADOW, SHADOW, GLES30.GL_LINEAR, compare = true)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frames[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, shadows, 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glViewport(0, 0, SHADOW, SHADOW)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        for (part in parts) {
            val p = (if (part.cut) shadeLeaves else shade) ?: continue
            GLES30.glUseProgram(p.id)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, part.mesh.skin)
            elements(part.mesh)
        }

        val raw = newTexture(GLES30.GL_RGBA8, BAKE_W, BAKE_H, GLES30.GL_NEAREST)
        val depth = newTexture(GLES30.GL_DEPTH_COMPONENT24, BAKE_W, BAKE_H, GLES30.GL_NEAREST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frames[1])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, raw, 0)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, depth, 0)
        GLES30.glViewport(0, 0, BAKE_W, BAKE_H)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        texture(2, shadows)
        for (part in parts) {
            val p = (if (part.cut) leaves else scene) ?: continue
            GLES30.glUseProgram(p.id)
            // The whole design, whatever shape the screen is.
            p.set("fit", 2 / 1.7778f, 2f)
            p.set("sway", part.sway)
            p.set("leaf", part.leaf)
            GLES30.glUniform1i(p.at("skin"), 0)
            GLES30.glUniform1i(p.at("shadows"), 2)
            texture(0, part.mesh.skin)
            elements(part.mesh)
        }
        unbindElements()
        texture(2, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)

        val picture = newTexture(GLES30.GL_RGBA8, BAKE_W, BAKE_H, GLES30.GL_LINEAR)
        val bends = newTexture(GLES30.GL_R8, BAKE_W, BAKE_H, GLES30.GL_LINEAR)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, frames[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, 0, 0)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, picture, 0)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT1, GLES30.GL_TEXTURE_2D, bends, 0)
        GLES30.glDrawBuffers(2, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1), 0)
        finish?.let { p ->
            GLES30.glUseProgram(p.id)
            p.set("fit", 2 / 1.7778f, 2f)
            p.set("texel", 1f / BAKE_W, 1f / BAKE_H)
            GLES30.glUniform1i(p.at("raw"), 0)
            GLES30.glUniform1i(p.at("rawDepth"), 1)
            texture(0, raw)
            texture(1, depth)
            quad()
            texture(1, 0)
            texture(0, 0)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glDeleteFramebuffers(2, frames, 0)
        GLES30.glDeleteTextures(2, intArrayOf(shadows, raw), 0)
        // The picture stands for them from now on.
        freeParts()
        return intArrayOf(picture, depth, bends)
    }

    /** Everything behind the fish, in one pass (sea.frag). */
    private fun drawSea(time: Float) {
        val p = sea ?: return
        GLES30.glUseProgram(p.id)
        p.set("fit", fitX, fitY)
        p.set("time", time)
        for ((i, swimmer) in AQUARIUM_FISH.withIndex()) {
            val pose = poses[i]
            val far = (EYE + pose.z) / EYE
            shadowPlaces[i * 4] = (pose.x - MIDDLE) * far
            shadowPlaces[i * 4 + 1] = (0.5f - pose.y) * far
            shadowPlaces[i * 4 + 2] = pose.z
            shadowPlaces[i * 4 + 3] = swimmer.length * (0.35f + 0.65f * kotlin.math.abs(cos(pose.yaw)))
            shadowWays[i * 2] = cos(pose.yaw)
            shadowWays[i * 2 + 1] = sin(pose.yaw)
            reach(i)
        }
        GLES30.glUniform4fv(p.at("swimmers"), AQUARIUM_FISH.size, shadowPlaces, 0)
        GLES30.glUniform2fv(p.at("headings"), AQUARIUM_FISH.size, shadowWays, 0)
        GLES30.glUniform4fv(p.at("reaches"), AQUARIUM_FISH.size, shadowReaches, 0)
        for ((unit, name, id) in listOf(Triple(0, "picture", tankPicture), Triple(1, "bends", tankBends),
            Triple(2, "depths", tankDepth), Triple(3, "ripples", ripples), Triple(4, "noise", noise))) {
            GLES30.glUniform1i(p.at(name), unit)
            texture(unit, id)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, seaGrid[0])
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, seaGrid[1])
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, GRID_W * GRID_H * 6, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
        for (unit in 4 downTo 0) texture(unit, 0)
    }

    /**
     * The part of the screen fish [i]'s shadow can fall on (sea.frag): on anything from the bed to the height shadows are
     * drawn up to, as far round its middle as the shadow fades to nothing. Left, top, right, bottom in design units.
     */
    private fun reach(i: Int) {
        val x = shadowPlaces[i * 4]
        val y = shadowPlaces[i * 4 + 1]
        val z = shadowPlaces[i * 4 + 2]
        val length = shadowPlaces[i * 4 + 3]
        var left = Float.MAX_VALUE
        var top = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (low in floatArrayOf(SHADOW_LOWEST, SHADOW_HIGHEST)) {
            val h = y - low
            if (h <= 0f) continue
            // exp(-1.6 r²) is gone by r = 2: twice the longer of the shadow's two sizes.
            val reach = 2f * (length * 0.42f + h * 0.10f)
            val cx = x - LAMP_X * h / LAMP_Y
            val cz = z - LAMP_Z * h / LAMP_Y
            for (dx in floatArrayOf(-reach, reach)) for (dz in floatArrayOf(-reach, reach)) {
                val w = EYE + (cz + dz).coerceAtLeast(-2.5f)
                val sx = MIDDLE + (cx + dx) * EYE / w
                val sy = 0.5f - low * EYE / w
                left = min(left, sx); right = maxOf(right, sx); top = min(top, sy); bottom = maxOf(bottom, sy)
            }
        }
        if (left > right) { left = 9f; right = 9f; top = 9f; bottom = 9f }
        shadowReaches[i * 4] = left
        shadowReaches[i * 4 + 1] = top
        shadowReaches[i * 4 + 2] = right
        shadowReaches[i * 4 + 3] = bottom
    }

    /** What lets [p] hide behind the still tank (the seen() of fish.frag and sprite.frag): from texture unit 2 on. */
    private fun hiding(p: Program, width: Int, height: Int, time: Float) {
        p.set("fit", fitX, fitY)
        p.set("time", time)
        p.set("screen", width.toFloat(), height.toFloat())
        GLES30.glUniform1i(p.at("depths"), 2)
        GLES30.glUniform1i(p.at("bends"), 3)
        texture(2, tankDepth)
        texture(3, tankBends)
    }

    override fun draw(width: Int, height: Int, time: Float) {
        // A narrower view gets the same layout made smaller, in its middle.
        val ratio = width.toFloat() / height
        val s = min(1f, ratio / 1.7778f)
        fitX = s * 2 / ratio
        fitY = s * 2

        // projectM may have left anything bound or switched on.
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        for (unit in 0 until 4) GLES30.glBindSampler(unit, 0)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_SAMPLE_ALPHA_TO_COVERAGE)
        GLES30.glColorMask(true, true, true, true)
        GLES30.glDepthMask(true)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        if (baked.isEmpty() && !failed) prepare()
        if (direct == null) {
            // Whether the screen has smooth edges and depth of its own (Milkdrop.kt asks for them): then nothing is
            // drawn off-screen and copied over, which costs a whole pass.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            val got = IntArray(2)
            GLES30.glGetIntegerv(GLES30.GL_SAMPLES, got, 0)
            GLES30.glGetIntegerv(GLES30.GL_DEPTH_BITS, got, 1)
            direct = got[0] >= 2 && got[1] >= 16
            Log.i(TAG, "aquarium: the screen has ${got[0]} samples a pixel and ${got[1]} bits of depth")
        }
        if (direct == true) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, width, height)
        } else smooth.begin(width, height)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        for ((i, swimmer) in AQUARIUM_FISH.withIndex()) pose(swimmer, time, poses[i])
        drawSea(time)
        // Colours of what goes over it are already weighed by how much they cover.
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        drawFish(width, height, time)
        // Hidden by the plants in front, but not by each other's empty corners.
        GLES30.glDepthMask(false)
        drawSchool(width, height, time)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        drawCover(time)

        if (direct != true) smooth.end()
        // Nothing of this frame is needed again: a tiled chip need not write it out.
        if (direct == true) GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, intArrayOf(GLES30.GL_DEPTH), 0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glUseProgram(0)
    }

    private fun quad() {
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, corners)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
    }

    private fun texture(unit: Int, id: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
    }

    private fun drawFish(width: Int, height: Int, time: Float) {
        val p = fish ?: return
        GLES30.glUseProgram(p.id)
        hiding(p, width, height, time)
        GLES30.glUniform1i(p.at("skin"), 0)
        GLES30.glUniform1i(p.at("ripples"), 1)
        texture(1, ripples)
        for ((i, swimmer) in AQUARIUM_FISH.withIndex()) {
            val mesh = meshes[i]
            val pose = poses[i]
            // Its place on the screen holds whatever its depth.
            val far = (EYE + pose.z) / EYE
            p.set("place", (pose.x - MIDDLE) * far, (0.5f - pose.y) * far, pose.z)
            p.set("size", swimmer.length)
            p.set("yaw", cos(pose.yaw), sin(pose.yaw))
            p.set("pitch", cos(pose.pitch), sin(pose.pitch))
            p.set("wave", swimmer.sway, 6.5f, (time * swimmer.beat + swimmer.phase) % 6.2832f)
            texture(0, mesh.skin)
            elements(mesh)
        }
        unbindElements()
        for (unit in 3 downTo 1) texture(unit, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun place(p: Program, x: Float, y: Float, halfW: Float, halfH: Float) {
        p.set("fit", fitX, fitY)
        p.set("centre", x, y)
        p.set("extent", halfW, halfH)
        p.set("turn", 1f, 0f)
        p.set("deep", 0f)
    }

    /** Nine tetras, each about its own place as the whole school drifts to and fro. */
    private fun drawSchool(width: Int, height: Int, time: Float) {
        val p = school ?: return
        GLES30.glUseProgram(p.id)
        hiding(p, width, height, time)
        if (!textures.bind(TETRA)) return
        val a = time * 0.085f
        val groupX = 1.50f + 0.07f * sin(a)
        val groupY = 0.42f + 0.022f * sin(a * 2.6f)
        var face = (-cos(a) * 5).coerceIn(-1f, 1f)
        face = if (face < 0) min(face, -0.25f) else maxOf(face, 0.25f)
        for (i in 0 until 9) {
            val own = (i * 0.618034f) % 1f
            val other = (i * 0.414214f + 0.3f) % 1f
            val x = groupX + (i % 3 - 1) * 0.070f + (own - 0.5f) * 0.045f + 0.008f * sin(time * 0.9f + i * 2.1f)
            val y = groupY + (i / 3 - 1) * 0.040f + (other - 0.5f) * 0.026f + 0.008f * cos(time * 1.2f + i * 1.3f)
            val w = 0.048f * (0.85f + 0.3f * other)
            place(p, x, y, w / 2, w * 0.354f / 2)
            p.set("deep", SCHOOL_DEPTH)
            p.set("mirror", face)
            p.set("wiggle", (time * 10 + i) % 6.2832f + 0.01f)
            quad()
        }
        texture(3, 0)
        texture(2, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun drawCover(time: Float) {
        val lift = 0.006f * sin(time * 0.5f)
        cover?.let { p ->
            if (textures.bind(COVER)) {
                GLES30.glUseProgram(p.id)
                // Wider than the frame, for its shadow.
                place(p, COVER_X, COVER_Y + lift, COVER_HALF + 0.08f, COVER_HALF + 0.08f)
                p.set("half_", COVER_HALF)
                quad()
            }
        }
        sprite?.let { p ->
            if (textures.bind(SIGN)) {
                GLES30.glUseProgram(p.id)
                place(p, 0.976f, 0.575f + 0.2125f / 2 + lift, 0.34f, 0.2125f / 2)
                p.set("mirror", 1f)
                p.set("wiggle", 0f)
                quad()
            }
        }
    }

    private companion object {
        const val TAG = "BeeSonicViz"
        /** Parts of the tank given to GL in one frame while it loads. */
        const val PARTS_A_FRAME = 3
        /** Towards the lamp, as in sea.frag and scene.vert. */
        const val LAMP_X = -0.2967f
        const val LAMP_Y = 0.8900f
        const val LAMP_Z = -0.3461f
        /** Shadows fall on what lies between these heights: the bed's lowest, and the top sea.frag draws them to. */
        const val SHADOW_LOWEST = -0.47f
        const val SHADOW_HIGHEST = -0.12f
        /** The sea pass's grid (sea.vert): squares of about 15 screen pixels at 960x540. */
        const val GRID_W = 64
        const val GRID_H = 36
        const val SHADOW = 2048
        /** The still tank is drawn this fine: twice what a box draws each frame, so its edges are smooth. */
        const val BAKE_W = 1920
        const val BAKE_H = 1080
        /** The tetras' depth, 0.7 behind the screen: plants in front of that hide them. */
        const val SCHOOL_DEPTH = 0.568f
        /** Position, normal and texture coordinates: place, size and offset in a vertex. */
        val ATTRIBUTES = listOf(Triple(0, 3, 0), Triple(1, 3, 12), Triple(2, 2, 24))
    }
}
