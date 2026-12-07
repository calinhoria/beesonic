package com.beesonic.tv.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.request.ImageRequest

/**
 * The cover of the song that plays, blurred over the whole screen and darkened so that the text reads, as in tv-dlna.
 * A new cover fades in over the old one.
 */
@Composable
fun CoverBackdrop(url: String) {
    val layers = remember { mutableStateListOf(url) }
    LaunchedEffect(url) {
        if (layers.last() != url) {
            layers.remove(url)
            layers.add(url)
        }
    }
    Box(Modifier.fillMaxSize().graphicsLayer { scaleX = 1.4f; scaleY = 1.4f }) {
        layers.toList().forEach { layer ->
            key(layer) {
                // Fully shown: whatever is under it is not needed any more.
                BackdropLayer(layer) { repeat(layers.indexOf(layer).coerceAtLeast(0)) { layers.removeAt(0) } }
            }
        }
    }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.5f), 1f to Color.Black.copy(alpha = 0.75f))))
}

@Composable
private fun BackdropLayer(url: String, onShown: () -> Unit) {
    val context = LocalContext.current
    val alpha = remember { Animatable(0f) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(loaded) {
        if (loaded) {
            alpha.animateTo(1f, tween(700))
            onShown()
        }
    }
    val request = remember(url) {
        ImageRequest.Builder(context).data(url).size(360).transformations(BlurTransformation(radius = 14, sampling = 4)).build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        onSuccess = { loaded = true },
        modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value },
    )
}
