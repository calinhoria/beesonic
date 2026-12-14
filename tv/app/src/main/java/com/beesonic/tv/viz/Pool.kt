package com.beesonic.tv.viz

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import kotlin.random.Random

/*
 * The water preset: a sunny pool seen from above. The shader draws the water, the cover as a mosaic on the floor, the
 * stone edge and the floats drifting; this file gives it the two pictures:
 *   poolitems   the floats, 16 in a 4 x 4 sheet with alpha (tools/pool_pack.py)
 *   poolgarden  the plants round the pool, arranged for the song, the screen's shape with alpha
 */

const val POOL_ITEMS = "poolitems"
const val POOL_GARDEN = "poolgarden"
const val POOL_ITEMS_SIZE = 1024
const val GARDEN_W = 1024
const val GARDEN_H = 576

/** A plant: which of the sheet's 16, its middle and width in the garden's pixels, and its turn in degrees. */
class Plant(val picture: Int, val x: Float, val y: Float, val size: Float, val turn: Float)

/** The plants round the pool for [seed]: thick in the corners, a few along the sides, none where the words float. */
fun plants(seed: Float): List<Plant> {
    val random = Random((seed * 1_000_000).toInt() + 11)
    val bag = ArrayDeque<Int>()
    fun picture(): Int {
        if (bag.isEmpty()) bag.addAll((0 until 16).shuffled(random))
        return bag.removeFirst()
    }
    fun plant(x: Float, y: Float, size: Float) = Plant(
        picture(), x + random.nextFloat() * 36 - 18, y + random.nextFloat() * 30 - 15,
        size * (0.85f + random.nextFloat() * 0.3f), random.nextFloat() * 360,
    )
    val out = ArrayList<Plant>()
    for ((cx, cy) in listOf(0f to 0f, GARDEN_W.toFloat() to 0f, 0f to GARDEN_H.toFloat(), GARDEN_W.toFloat() to GARDEN_H.toFloat())) {
        val dx = if (cx == 0f) 1 else -1
        val dy = if (cy == 0f) 1 else -1
        out += plant(cx + dx * 20f, cy + dy * 20f, 250f)
        out += plant(cx + dx * 150f, cy + dy * 5f, 150f)
        out += plant(cx + dx * 5f, cy + dy * 135f, 140f)
    }
    out += plant(GARDEN_W * 0.36f, -4f, 120f)
    out += plant(GARDEN_W * 0.62f, -8f, 130f)
    out += plant(-6f, GARDEN_H * 0.52f, 125f)
    out += plant(GARDEN_W + 6f, GARDEN_H * 0.48f, 125f)
    return out
}

private fun asset(context: Context, path: String): Bitmap? =
    runCatching { context.assets.open(path).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inScaled = false }) } }.getOrNull()

/** The floats, premultiplied by their alpha, as the shader lays them over the water. */
fun poolItems(context: Context): SongImage =
    asset(context, "pool/items.png")?.let { SongImage(POOL_ITEMS, it.width, it.height, pixels(it)) }
        ?: blankImage(POOL_ITEMS, POOL_ITEMS_SIZE, POOL_ITEMS_SIZE)

/** The garden for [seed]. */
fun gardenImage(context: Context, seed: Float): SongImage {
    val sheet = asset(context, "pool/plants.png") ?: return blankImage(POOL_GARDEN, GARDEN_W, GARDEN_H)
    val out = Bitmap.createBitmap(GARDEN_W, GARDEN_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val cell = sheet.width / 4
    for (p in plants(seed)) {
        val from = Rect(p.picture % 4 * cell, p.picture / 4 * cell, (p.picture % 4 + 1) * cell, (p.picture / 4 + 1) * cell)
        canvas.save()
        canvas.rotate(p.turn, p.x, p.y)
        canvas.drawBitmap(sheet, from, RectF(p.x - p.size / 2, p.y - p.size / 2, p.x + p.size / 2, p.y + p.size / 2), paint)
        canvas.restore()
    }
    sheet.recycle()
    return SongImage(POOL_GARDEN, GARDEN_W, GARDEN_H, pixels(out))
}
