package com.beesonic.tv.viz

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/*
 * The painted preset's cards as pictures (see Painted.kt for what they hold). Black and white paint are drawn into the
 * red and green of the card; blue is the moment each place is painted, so a stroke comes in from one end. Call these off
 * the main thread.
 */

/** A picture's black paint and white paint, each as coverage. */
private class Paints(val ink: Bitmap, val white: Bitmap)

private fun coverage(source: Bitmap, shift: Int): Bitmap {
    val w = source.width
    val h = source.height
    val argb = IntArray(w * h).also { source.getPixels(it, 0, w, 0, 0, w, h) }
    for (i in argb.indices) argb[i] = (argb[i] shr shift and 0xff) shl 24
    return Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888).extractAlpha()
}

/** The pictures and brush strokes of assets/paint, each read once. */
class PaintArt(private val context: Context) {
    private val icons = HashMap<String, Paints>()
    private val strokes = HashMap<Int, Bitmap>()

    private fun read(name: String): Bitmap = context.assets.open("paint/$name.png").use { BitmapFactory.decodeStream(it)!! }

    private fun icon(name: String) = icons.getOrPut(name) {
        val source = read(name)
        Paints(coverage(source, 16), coverage(source, 8)).also { source.recycle() }
    }

    private fun stroke(n: Int) = strokes.getOrPut(n) {
        val source = read("stroke$n")
        coverage(source, 16).also { source.recycle() }
    }

    fun paper(): SongImage = SongImage(PAINT_PAPER, PAINT_W, PAINT_H, pixels(read("paper").copy(Bitmap.Config.ARGB_8888, true)))

    private fun colour(white: Boolean, order: Float): Int {
        val b = (order.coerceIn(0f, 1f) * 255).toInt()
        return if (white) Color.rgb(0, 255, b) else Color.rgb(255, 0, b)
    }

    /** Paint that comes on from [x0] to [x1], between the moments [from] and [to]. */
    private fun brush(white: Boolean, x0: Float, x1: Float, from: Float, to: Float) =
        Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            shader = LinearGradient(x0, 0f, x1, 0f, colour(white, from), colour(white, to), Shader.TileMode.CLAMP)
        }

    /** A brush stroke over [rect]. */
    private fun Canvas.stroke(n: Int, rect: RectF, from: Float, to: Float, white: Boolean = false) =
        drawBitmap(stroke(n % STROKES), null, rect, brush(white, rect.left, rect.right, from, to))

    /** A brush stroke from one point to another, [thick] across. */
    private fun Canvas.strokeLine(n: Int, x0: Float, y0: Float, x1: Float, y1: Float, thick: Float, from: Float, to: Float) {
        val length = hypot(x1 - x0, y1 - y0)
        save()
        translate(x0, y0)
        rotate(Math.toDegrees(atan2(y1 - y0, x1 - x0).toDouble()).toFloat())
        stroke(n, RectF(0f, -thick / 2, length, thick / 2), from, to)
        restore()
    }

    /** Picture [name] as large as fits in [box], at its bottom or its middle. [solid]: its white parts black too. */
    private fun Canvas.picture(name: String, box: RectF, from: Float, to: Float, bottom: Boolean, solid: Boolean = false): RectF {
        val p = icon(name)
        val scale = minOf(box.width() / p.ink.width, box.height() / p.ink.height)
        val w = p.ink.width * scale
        val h = p.ink.height * scale
        val left = box.centerX() - w / 2
        val top = if (bottom) box.bottom - h else box.centerY() - h / 2
        val rect = RectF(left, top, left + w, top + h)
        drawBitmap(p.ink, null, rect, brush(false, left, rect.right, from, to))
        drawBitmap(p.white, null, rect, brush(solid.not(), left, rect.right, from, to))
        return rect
    }

    private fun blank(width: Int, height: Int): Pair<Bitmap, Canvas> {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)
        return bitmap to canvas
    }

    /** The words of a block, laid out to fit [width] by [height]. */
    private class Block(val words: List<String>, val rows: List<IntRange>, val size: Float) {
        val spacing = size * 1.2f
        val letters = words.sumOf { it.length }
    }

    private fun block(words: List<String>, width: Float, height: Float, maxRows: Int, maxSize: Float, minSize: Float): Block {
        val (rows, size) = layout(Lettering.PAINT, words, width, height / 1.2f, maxRows, maxSize, minSize)
        return Block(words, rows, size)
    }

    /** [block]'s letters centred on ([cx], [cy]). */
    private fun Canvas.words(block: Block, cx: Float, cy: Float, first: Int = 0, total: Int = 0) {
        save()
        translate(cx - PAINT_W / 2f, cy - PAINT_H / 2f)
        drawRows(this, Lettering.PAINT, block.words, block.rows, block.size, PAINT_W, PAINT_H, order = true, spacing = block.spacing, first = first, total = total)
        restore()
    }

    /** A brush stroke under each row of [block], centred on ([cx], [cy]). */
    private fun Canvas.bars(block: Block, cx: Float, cy: Float, seed: Int, from: Float = 0f) {
        val paint = Lettering.PAINT.paint(block.size)
        val top = cy - block.spacing * block.rows.size / 2
        block.rows.forEachIndexed { r, row ->
            val width = paint.measureText(row.joinToString(" ") { block.words[it] })
            val middle = top + block.spacing * (r + 0.5f)
            val pad = block.size * 0.9f
            val rect = RectF(cx - width / 2 - pad, middle - block.size * 0.66f, cx + width / 2 + pad, middle + block.size * 0.66f)
            stroke(seed + r * 3, rect, from + r * 0.14f, from + r * 0.14f + 0.4f)
        }
    }

    /** The card's three pictures for [slot]: what stays still, its letters, and what moves (null when nothing does). */
    fun draw(card: Card, title: String, artist: String, slot: Int): List<SongImage> {
        val (still, c) = blank(PAINT_W, PAINT_H)
        val (line, l) = blank(PAINT_W, PAINT_H)
        val words = Lettering.PAINT.capitals(card.text)
        val seed = card.seed ushr 3
        val w = PAINT_W.toFloat()
        val h = PAINT_H.toFloat()
        val cx = w / 2
        val cy = h / 2
        var mover: String? = card.icon?.name
        var bottom = false
        fun hill(top: Float) {
            c.stroke(seed, RectF(-60f, top - 14f, w + 60f, top + 90f), 0f, 0.55f)
            val body = Path().apply { addRect(-10f, top + 40f, w + 10f, h + 10f, Path.Direction.CW) }
            c.drawPath(body, brush(false, 0f, w, 0f, 0.55f))
        }
        when (card.layout) {
            Layout.TITLE -> {
                val big = Lettering.PAINT.capitals(title)
                val small = Lettering.PAINT.capitals(artist)
                val total = big.sumOf { it.length } + small.sumOf { it.length }
                if (big.isNotEmpty()) {
                    val b = block(big, 760f, 260f, 2, 104f, 64f)
                    c.bars(b, cx, cy - 46f, seed)
                    l.words(b, cx, cy - 46f, total = total)
                }
                if (small.isNotEmpty()) {
                    val b = block(small, 600f, 66f, 1, 50f, 0f)
                    c.bars(b, cx, cy + 124f, seed + 5, from = 0.3f)
                    l.words(b, cx, cy + 124f, first = big.sumOf { it.length }, total = total)
                }
                mover = null
            }
            Layout.BARS -> {
                if (card.number != null) {
                    val paint = Lettering.PAINT.paint(520f).apply { color = colour(true, 0.15f); textAlign = Paint.Align.CENTER }
                    c.drawText(card.number, cx, cy + 180f, paint)
                }
                if (words.isNotEmpty()) {
                    val low = card.icon != null
                    val b = block(words, 780f, if (low) 210f else 320f, 3, 82f, 60f)
                    val y = if (low) h * 0.72f else cy
                    c.bars(b, cx, y, seed)
                    l.words(b, cx, y)
                }
            }
            Layout.GROUND -> {
                bottom = true
                val top = GROUND_Y * h
                val icon = card.icon
                if (icon?.behind != null) {
                    // It stays put, painted with the card; what is behind it rises.
                    val x = if (card.seed % 2 == 0) 0.28f * w else 0.72f * w
                    c.picture(icon.name, RectF(x - 250f, top - 250f, x + 250f, top + 6f), 0.1f, 0.6f, bottom = true)
                    mover = icon.behind
                    bottom = false
                }
                hill(top)
                if (words.isNotEmpty()) {
                    val b = block(words, 880f, 160f, 2, 70f, 54f)
                    l.words(b, cx, (top + h) / 2 + 12f)
                }
            }
            Layout.ROAD -> {
                bottom = true
                val top = ROAD_Y * h
                c.stroke(seed, RectF(-50f, top, w + 50f, top + 170f), 0f, 0.6f)
                if (words.isNotEmpty()) {
                    val b = block(words, 800f, 140f, 2, 68f, 52f)
                    l.words(b, cx, top + 85f)
                }
            }
            Layout.BLOCK -> {
                c.stroke(seed, RectF(232f, 92f, 792f, 484f), 0f, 0.6f)
                if (words.isNotEmpty()) l.words(block(words, 420f, 300f, 4, 78f, 54f), cx, cy)
                mover = null
            }
            Layout.INSIDE -> {
                val icon = card.icon!!
                val r = c.picture(icon.name, RectF(212f, 18f, 812f, 558f), 0f, 0.6f, bottom = false, solid = true)
                val (ix, iy, iw, ih) = icon.inside.ifEmpty { listOf(0.15f, 0.3f, 0.7f, 0.5f) }
                if (words.isNotEmpty()) {
                    val b = block(words, r.width() * iw * 0.92f, r.height() * ih * 0.85f, 3, 64f, 40f)
                    l.words(b, r.left + r.width() * (ix + iw / 2), r.top + r.height() * (iy + ih / 2))
                }
                mover = null
            }
            Layout.BURST -> {
                val left = card.seed % 2 == 0
                if (words.isNotEmpty()) {
                    val x = if (left) 0.66f * w else 0.34f * w
                    val b = block(words, 500f, 340f, 3, 112f, 70f)
                    c.bars(b, x, cy, seed)
                    l.words(b, x, cy)
                }
                mover = RAYS
            }
            Layout.SLOPE -> {
                bottom = true
                val down = card.seed % 2 == 0
                val y0 = PaintPlan.slopeY(0f, down) * h
                val y1 = PaintPlan.slopeY(1f, down) * h
                c.strokeLine(seed, -60f, y0 + 26f - (y1 - y0) * 0.06f, w + 60f, y1 + 26f + (y1 - y0) * 0.06f, 80f, 0f, 0.55f)
                val body = Path().apply { moveTo(-10f, y0 + 40f); lineTo(w + 10f, y1 + 40f); lineTo(w + 10f, h + 10f); lineTo(-10f, h + 10f); close() }
                c.drawPath(body, brush(false, 0f, w, 0f, 0.55f))
                if (words.isNotEmpty()) {
                    val b = block(words, 760f, 140f, 2, 64f, 48f)
                    l.save()
                    l.translate(cx, (y0 + y1) / 2 + 108f)
                    l.rotate(Math.toDegrees(atan2((y1 - y0).toDouble(), w.toDouble())).toFloat())
                    l.translate(-cx, -cy)
                    l.words(b, cx, cy)
                    l.restore()
                }
            }
        }
        val out = mutableListOf(
            SongImage(PAINT_CARDS[slot], PAINT_W, PAINT_H, pixels(still)),
            SongImage(PAINT_LINES[slot], PAINT_W, PAINT_H, pixels(line)),
        )
        mover?.let { out += sprite(it, slot, bottom, seed) }
        return out
    }

    /** The picture that moves: in a square, at its bottom (to stand on the ground) or its middle. */
    private fun sprite(name: String, slot: Int, bottom: Boolean, seed: Int): SongImage {
        val (bitmap, canvas) = blank(MOVER_SIZE, MOVER_SIZE)
        val middle = MOVER_SIZE / 2f
        if (name == RAYS) {
            for (i in 0 until 9) {
                val a = i * 2 * Math.PI / 9
                val c = cos(a).toFloat()
                val s = sin(a).toFloat()
                canvas.strokeLine(seed + i, middle + c * 40f, middle + s * 40f, middle + c * 254f, middle + s * 254f, 70f, 0f, 0f)
            }
        } else {
            canvas.picture(name, RectF(4f, 4f, MOVER_SIZE - 4f, MOVER_SIZE - 4f), 0f, 0f, bottom)
        }
        return SongImage(PAINT_MOVERS[slot], MOVER_SIZE, MOVER_SIZE, pixels(bitmap))
    }

    companion object {
        private const val STROKES = 8
        private const val RAYS = "rays"
    }
}
