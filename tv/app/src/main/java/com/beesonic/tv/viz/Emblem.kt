package com.beesonic.tv.viz

import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ln

/** The circle against js.nation's (480 to 600 pixels across on a 1080 high screen): bigger, for the emblem to be read. */
const val CIRCLE_SCALE = 1.15f

/**
 * Bee Nation's foreground, drawn at the screen's own size over the preset's sea, which is drawn small for speed:
 * js.nation's particles, its eight rings and the emblem on them. The preset leaves its picture in a texture, which is
 * laid on the screen here first, so nothing is copied twice. GL thread only; a new one for each GL context.
 */
class CircleLayer(private val context: Context) {
    private var emblem = 0
    private var spectrum = 0
    private var sampler = 0
    private var sea: Program? = null
    private var dots: Program? = null
    private var circle: Program? = null
    private var failed = false
    private val corners = floats(8).apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    private val points = floats(SPECKS_COUNT * 4)

    /** Whether it can draw: its shaders and pictures are made on the first call. */
    fun ready(): Boolean {
        if (circle == null && !failed) failed = !make()
        return !failed
    }

    /**
     * Fills the [width]x[height] screen with the preset's [picture], then draws [specks], and the disc of [radius] pixels
     * about ([x], [y]) (y from the top) with [rings] round it, of which a full byte reaches [reach] pixels and the
     * tallest is [tallest].
     */
    fun draw(picture: Int, width: Int, height: Int, specks: Specks, x: Float, y: Float, radius: Float, rings: SongImage, reach: Float, tallest: Int) {
        val sea = sea ?: return
        val dots = dots ?: return
        val circle = circle ?: return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_BLEND)
        // projectM leaves its vertex array, buffer and samplers bound: none of them may be used or changed here.
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        // The sea.
        GLES30.glUseProgram(sea.id)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindSampler(0, sampler)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, picture)
        quad()
        GLES30.glBindSampler(0, 0)

        // Colours from here on are already weighed by how much of the pixel they cover.
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        // The specks, under the circle: once, and once mirrored.
        val n = specks.shown
        points.position(0)
        points.put(specks.points, 0, n * 4)
        points.position(0)
        GLES30.glUseProgram(dots.id)
        GLES30.glUniform2f(dots.at("size"), width.toFloat(), height.toFloat())
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, 0, points)
        for (side in floatArrayOf(1f, -1f)) {
            GLES30.glUniform1f(dots.at("side"), side)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, n)
        }
        GLES30.glDisableVertexAttribArray(0)

        if (radius >= 1f) {
            GLES30.glUseProgram(circle.id)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindSampler(1, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, spectrum)
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, RING_W, RING_H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, rings.pixels)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, emblem)
            // Only as far as the tallest ring and its glow go: the shader's work is per pixel.
            val outer = radius + reach * (tallest / 255f + 2 * 0.0287f) + 1
            GLES30.glUniform2f(circle.at("size"), width.toFloat(), height.toFloat())
            GLES30.glUniform4f(circle.at("place"), x, height - y, radius, reach)
            GLES30.glUniform1f(circle.at("outer"), outer)
            GLES30.glUniform1f(circle.at("lod"), (ln(EMBLEM_SIZE / (2 * radius * 0.94f)) / ln(2f)).coerceAtLeast(0f))
            quad()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glUseProgram(0)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun quad() {
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, corners)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
    }

    private fun make(): Boolean {
        val bitmap = runCatching {
            context.assets.open("emblem/beenation.png").use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false }) }
        }.getOrNull() ?: return false
        emblem = texture(GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        bitmap.recycle()
        spectrum = texture(GLES30.GL_LINEAR)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, RING_W, RING_H, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        // The preset's texture keeps projectM's settings; this sampler reads it smoothly without changing them.
        val ids = IntArray(1)
        GLES30.glGenSamplers(1, ids, 0)
        sampler = ids[0]
        GLES30.glSamplerParameteri(sampler, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glSamplerParameteri(sampler, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glSamplerParameteri(sampler, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glSamplerParameteri(sampler, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        sea = Program.of(SEA_VERTEX, SEA_FRAGMENT) ?: return false
        dots = Program.of(DOT_VERTEX, DOT_FRAGMENT) ?: return false
        circle = Program.of(VERTEX, FRAGMENT) ?: return false
        // Which texture unit each reads never changes.
        circle?.let {
            GLES30.glUseProgram(it.id)
            GLES30.glUniform1i(it.at("picture"), 0)
            GLES30.glUniform1i(it.at("rings"), 1)
            GLES30.glUseProgram(0)
        }
        return true
    }

    private fun texture(shrink: Int): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, shrink)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    /** A linked shader pair and where its uniforms are. */
    private class Program(val id: Int) {
        private val places = HashMap<String, Int>()
        fun at(name: String) = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }

        companion object {
            fun of(vertex: String, fragment: String): Program? {
                val id = GLES30.glCreateProgram()
                for ((type, code) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
                    val shader = GLES30.glCreateShader(type)
                    GLES30.glShaderSource(shader, code)
                    GLES30.glCompileShader(shader)
                    GLES30.glAttachShader(id, shader)
                    GLES30.glDeleteShader(shader)
                }
                GLES30.glLinkProgram(id)
                val ok = IntArray(1)
                GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
                if (ok[0] != 0) return Program(id)
                android.util.Log.w("BeeSonicViz", "shader: Error in Bee Nation's foreground: ${GLES30.glGetProgramInfoLog(id)}")
                return null
            }
        }
    }
}

private const val EMBLEM_SIZE = 1024

private fun floats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

private val SEA_VERTEX = """#version 300 es
layout(location = 0) in vec2 corner;
out vec2 uv;
void main() {
  uv = corner*0.5 + 0.5;
  gl_Position = vec4(corner, 0.0, 1.0);
}
"""

private val SEA_FRAGMENT = """#version 300 es
precision mediump float;
uniform sampler2D picture;
in vec2 uv;
out vec4 colour;
void main() { colour = vec4(texture(picture, uv).rgb, 1.0); }
"""

/** A speck: `speck` is across from the middle and down (screen heights), radius and strength. */
private val DOT_VERTEX = """#version 300 es
layout(location = 0) in vec4 speck;
uniform vec2 size;
uniform float side;
out float strength;
void main() {
  gl_Position = vec4(side*speck.x*size.y/size.x*2.0, 1.0 - speck.y*2.0, 0.0, 1.0);
  gl_PointSize = speck.z*2.0*size.y;
  strength = speck.w;
}
"""

/** js.nation's particle picture: a solid dot with a soft halo. */
private val DOT_FRAGMENT = """#version 300 es
precision mediump float;
in float strength;
out vec4 colour;
const float SPRITE[11] = float[11](1.0, 1.0, 1.0, 0.75, 0.36, 0.22, 0.14, 0.08, 0.04, 0.01, 0.0);
void main() {
  float d = min(length(gl_PointCoord - 0.5)*20.0, 9.999);
  int k = int(d);
  colour = vec4(strength*mix(SPRITE[k], SPRITE[k + 1], d - float(k)));
}
"""

/** A square about the circle; `place` is its middle (pixels, y up), the disc's radius and a full ring's reach. */
private val VERTEX = """#version 300 es
layout(location = 0) in vec2 corner;
uniform vec4 place;
uniform vec2 size;
uniform float outer;
out vec2 at;
void main() {
  at = corner*outer;
  gl_Position = vec4((place.xy + at)/size*2.0 - 1.0, 0.0, 1.0);
}
"""

/** The rings from the outermost (green) to the white, then the emblem, whose disc leaves a white rim. */
private val FRAGMENT = """#version 300 es
precision highp float;
uniform vec4 place;
uniform float outer;
uniform float lod;
uniform sampler2D picture;
uniform sampler2D rings;
in vec2 at;
out vec4 colour;
vec4 over(vec4 under, vec3 tint, float edge, float far) {
  // As js.nation's canvas draws a ring: a shadow of its colour blurred by 25 pixels of 1080 (a spread of 12.5), then
  // the ring itself.
  float blur = place.w*0.0287;
  float glow = 1.0 - smoothstep(-2.0*blur, 2.0*blur, far - edge);
  float a = 1.0 - (1.0 - glow)*(1.0 - clamp(edge - far + 0.5, 0.0, 1.0));
  return vec4(tint, 1.0)*a + under*(1.0 - a);
}
void main() {
  // The cheap tests come first: most of the square is either outside every ring or wholly under the emblem.
  float far = length(at);
  if (far > outer) discard;
  float R = place.z;
  float disc = R*0.94;
  float a = clamp(disc - far + 0.5, 0.0, 1.0);
  vec3 pic = a > 0.0 ? textureLod(picture, vec2(at.x, -at.y)/(2.0*disc) + 0.5, lod).rgb : vec3(0.0);
  if (a >= 1.0) { colour = vec4(pic, 1.0); return; }
  float s = abs(atan(at.x, at.y))*0.31831;
  vec2 where = vec2((s*255.0 + 0.5)/256.0, 0.25);
  vec4 front = textureLod(rings, where, 0.0)*place.w;
  vec4 back = textureLod(rings, where + vec2(0.0, 0.5), 0.0)*place.w;
  vec4 most = max(front, back);
  if (a <= 0.0 && far > R + max(max(most.x, most.y), max(most.z, most.w)) + place.w*0.0574) discard;
  vec4 col = over(vec4(0.0), vec3(0.0, 1.0, 0.0), R + back.w, far);
  col = over(col, vec3(0.2, 0.8, 1.0), R + back.z, far);
  col = over(col, vec3(0.0, 0.0, 1.0), R + back.y, far);
  col = over(col, vec3(0.2, 0.2, 0.6), R + back.x, far);
  col = over(col, vec3(1.0, 0.4, 1.0), R + front.w, far);
  col = over(col, vec3(1.0, 0.0, 0.0), R + front.z, far);
  col = over(col, vec3(1.0, 1.0, 0.0), R + front.y, far);
  col = over(col, vec3(1.0), R + front.x, far);
  colour = vec4(pic, 1.0)*a + col*(1.0 - a);
}
"""
