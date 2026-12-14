package com.beesonic.tv.viz.engine

import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import com.beesonic.tv.viz.SongImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** A linked shader pair and where its uniforms are. */
internal class Program(val id: Int) {
    private val places = HashMap<String, Int>()
    fun at(name: String) = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

    fun set(name: String, a: Float) = GLES30.glUniform1f(at(name), a)
    fun set(name: String, a: Float, b: Float) = GLES30.glUniform2f(at(name), a, b)
    fun set(name: String, a: Float, b: Float, c: Float) = GLES30.glUniform3f(at(name), a, b, c)

    companion object {
        fun of(vertex: String, fragment: String): Program? {
            val id = GLES30.glCreateProgram()
            for ((type, code) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
                val shader = GLES30.glCreateShader(type)
                GLES30.glShaderSource(shader, code)
                GLES30.glCompileShader(shader)
                val ok = IntArray(1)
                GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) Log.w("BeeSonicViz", "shader: ${GLES30.glGetShaderInfoLog(shader)}")
                GLES30.glAttachShader(id, shader)
                GLES30.glDeleteShader(shader)
            }
            GLES30.glLinkProgram(id)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
            if (ok[0] != 0) return Program(id)
            Log.w("BeeSonicViz", "shader: ${GLES30.glGetProgramInfoLog(id)}")
            return null
        }

        /** The shaders in assets/engine; [define] is set for both, after their first line (the version). */
        fun of(context: Context, vertex: String, fragment: String, define: String? = null): Program? {
            fun code(name: String): String {
                val text = context.assets.open("engine/$name").bufferedReader().use { it.readText() }
                return if (define == null) text else text.replaceFirst("\n", "\n#define $define\n")
            }
            return of(code(vertex), code(fragment))
        }
    }
}

internal fun floats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

private fun newTexture(shrink: Int): Int {
    val ids = IntArray(1)
    GLES30.glGenTextures(1, ids, 0)
    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, shrink)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
    GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    return ids[0]
}

/** A picture in assets, as it is decoded; any thread. */
internal fun assetBitmap(context: Context, path: String): android.graphics.Bitmap =
    context.assets.open(path).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false }) }
        ?: throw IllegalArgumentException("$path is not a picture")

/** A picture in assets, with its smaller copies, for a model's skin. [repeat]: it tiles. */
internal fun assetTexture(context: Context, path: String, repeat: Boolean = false): Int = bitmapTexture(assetBitmap(context, path), repeat)

/** [bitmap] as a texture with its smaller copies; the bitmap is recycled. [repeat]: it tiles. */
internal fun bitmapTexture(bitmap: android.graphics.Bitmap, repeat: Boolean = false): Int {
    val id = newTexture(GLES30.GL_LINEAR_MIPMAP_LINEAR)
    if (repeat) {
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
    }
    GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
    GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
    bitmap.recycle()
    return id
}

/** The view's song images as textures: each is sent again only when it has been given anew. */
internal class Textures(private val images: Map<String, SongImage>) {
    private class Held(val id: Int, var image: SongImage? = null)
    private val held = HashMap<String, Held>()

    /** Whether [name] is there with something on it. */
    fun ready(name: String) = images[name]?.blank == false

    /** Binds [name] to the first texture unit; false when there is no such image yet. */
    fun bind(name: String): Boolean {
        val image = images[name] ?: return false
        val h = held.getOrPut(name) { Held(newTexture(GLES30.GL_LINEAR)) }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, h.id)
        if (h.image !== image) {
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, image.width, image.height, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, image.pixels.duplicate())
            h.image = image
        }
        return true
    }
}

/**
 * An off-screen picture with depth and [SAMPLES] samples a pixel, resolved onto the screen when done. Where the driver
 * will not have that, one sample a pixel, still with depth: the screen itself has none.
 */
internal class Smooth {
    private val ids = IntArray(3)
    private var width = 0
    private var height = 0
    private var samples = SAMPLES
    /** Neither kind would copy to the screen: drawn there directly from then on, without depth. */
    private var refused = false
    /** Frames left in which the copy is checked: glGetError makes the processor wait for the drawing, so not always. */
    private var checks = 0

    /** Draws go into it from here. False when the driver will not have it: they go to the screen, rough-edged. */
    fun begin(w: Int, h: Int): Boolean {
        if (!refused && (w != width || h != height)) make(w, h)
        val ok = ids[0] != 0
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        GLES30.glViewport(0, 0, w, h)
        return ok
    }

    fun end() {
        if (ids[0] == 0) return
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, ids[0])
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
        if (checks > 0) while (GLES30.glGetError() != GLES30.GL_NO_ERROR) Unit
        GLES30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
        val error = if (checks > 0) GLES30.glGetError().also { checks-- } else GLES30.GL_NO_ERROR
        GLES30.glInvalidateFramebuffer(GLES30.GL_READ_FRAMEBUFFER, 2, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_DEPTH_ATTACHMENT), 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (error != GLES30.GL_NO_ERROR) {
            Log.w("BeeSonicViz", "engine: a picture of $samples samples cannot be copied to the screen (error $error)")
            fallBack()
        }
    }

    /** One sample a pixel after many; nothing off-screen after that. */
    private fun fallBack() {
        free()
        if (samples > 0) {
            samples = 0
            make(width, height)
        } else refused = true
    }

    fun free() {
        if (ids[0] == 0) return
        GLES30.glDeleteFramebuffers(1, ids, 0)
        GLES30.glDeleteRenderbuffers(2, ids, 1)
        ids.fill(0)
    }

    private fun make(w: Int, h: Int) {
        free()
        width = w
        height = h
        checks = 3
        GLES30.glGenFramebuffers(1, ids, 0)
        GLES30.glGenRenderbuffers(2, ids, 1)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
        for ((buffer, format, point) in listOf(
            // The screen's own format (no alpha): a smoothed picture is only copied between like formats.
            Triple(ids[1], GLES30.GL_RGB8, GLES30.GL_COLOR_ATTACHMENT0),
            Triple(ids[2], GLES30.GL_DEPTH_COMPONENT24, GLES30.GL_DEPTH_ATTACHMENT),
        )) {
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, buffer)
            if (samples > 0) GLES30.glRenderbufferStorageMultisample(GLES30.GL_RENDERBUFFER, samples, format, w, h)
            else GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, format, w, h)
            GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, point, GLES30.GL_RENDERBUFFER, buffer)
        }
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)
        val complete = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (!complete) {
            Log.w("BeeSonicViz", "engine: no picture of $samples samples at ${w}x$h")
            fallBack()
        }
    }

    private companion object { const val SAMPLES = 4 }
}
