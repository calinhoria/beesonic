package com.beesonic.tv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The highlight when a cover has no colour of its own, such as a black and white one. */
val DefaultAccent = Color(0xFF3D9BFF)

/** The colours taken from a cover, each moving smoothly from one song's colour to the next. */
class CoverColors(val accent: State<Color>, val deep: State<Color>, val dark: State<Color>)

private class Picked(val accent: Color, val deep: Color, val dark: Color)

private val DefaultPicked = Picked(DefaultAccent, Color(0xFF1B2A3A), Color(0xFF12161C))

@Composable
fun rememberCoverColors(url: String?): CoverColors {
    val context = LocalContext.current
    var target by remember { mutableStateOf(DefaultPicked) }
    LaunchedEffect(url) { target = pickColors(context, url) ?: DefaultPicked }
    return CoverColors(
        animateColorAsState(target.accent, tween(600), label = "cover accent"),
        animateColorAsState(target.deep, tween(900), label = "cover deep"),
        animateColorAsState(target.dark, tween(900), label = "cover dark")
    )
}

/** The highlight colour of a cover alone. */
@Composable
fun rememberCoverAccent(url: String?): State<Color> = rememberCoverColors(url).accent

/** A cover's accent and deep colours as ARGB, for the visualizer; null when it has no colour of its own. */
fun coverColors(bitmap: Bitmap): Pair<Int, Int>? = pick(bitmap)?.let { it.accent.toArgb() to it.deep.toArgb() }

/**
 * The cover's main colours, most used first, made bright enough to glow on a dark picture: for the lyric videos' wave.
 * Empty when the cover has no colour to speak of.
 */
fun coverSwatches(bitmap: Bitmap): List<Palette.Swatch> {
    val palette = Palette.from(bitmap).generate()
    return listOfNotNull(palette.vibrantSwatch, palette.lightVibrantSwatch, palette.mutedSwatch, palette.darkVibrantSwatch, palette.dominantSwatch)
        .distinctBy { it.rgb }
        .sortedByDescending { it.population }
}

fun coverPalette(swatches: List<Palette.Swatch>): List<Int> =
    swatches.take(4).map { shade(it.hsl, 0.45f, 1f, 0.55f, 0.68f).toArgb() }

/** The picture comes through the image loader, so a cover that is on screen is not downloaded again. */
private suspend fun pickColors(context: Context, url: String?): Picked? {
    if (url.isNullOrBlank()) return null
    val request = ImageRequest.Builder(context).data(url).size(128).allowHardware(false).build()
    val bitmap = (context.imageLoader.execute(request).drawable as? BitmapDrawable)?.bitmap ?: return null
    return withContext(Dispatchers.Default) { pick(bitmap) }
}

private fun pick(bitmap: Bitmap): Picked? {
    // Covers often come as a wide picture with the square art in the middle: the bars beside it are not its colour.
    val side = minOf(bitmap.width, bitmap.height)
    val left = (bitmap.width - side) / 2
    val top = (bitmap.height - side) / 2
    val palette = Palette.from(bitmap)
        .setRegion(left, top, left + side, top + side)
        .generate()
    val main = palette.vibrantSwatch ?: palette.lightVibrantSwatch ?: palette.darkVibrantSwatch
        ?: palette.mutedSwatch ?: return null
    if (main.hsl[1] < MIN_COLOURFUL) return null
    // Same hue, made bright enough to show on the dark screens whatever the cover is like.
    val accent = shade(main.hsl, 0.55f, 1f, 0.58f, 0.70f)
    // The background: dark enough for white text to read on it. A second colour of the cover if it has one.
    val second = palette.darkMutedSwatch ?: palette.mutedSwatch ?: palette.darkVibrantSwatch ?: main
    return Picked(accent, shade(main.hsl, 0.35f, 0.7f, 0.20f, 0.26f), shade(second.hsl, 0.25f, 0.6f, 0.08f, 0.12f))
}

private fun shade(hsl: FloatArray, minS: Float, maxS: Float, minL: Float, maxL: Float): Color {
    val out = hsl.copyOf()
    out[1] = out[1].coerceIn(minS, maxS)
    out[2] = out[2].coerceIn(minL, maxL)
    return Color(ColorUtils.HSLToColor(out))
}

/** Under this saturation a colour reads as grey. */
private const val MIN_COLOURFUL = 0.2f
