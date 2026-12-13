package com.beesonic.tv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beesonic.tv.data.Song
import kotlin.math.abs

/** How long the next song is announced: as long as the crossfade, or 5 seconds without one. */
fun nextUpWindow(fadeSec: Int): Long = if (fadeSec > 0) fadeSec * 1000L else 5_000L

/** How long until the next song begins, when that is near enough to announce it; null otherwise. */
fun nextUpIn(position: Long, duration: Long, fadeSec: Int): Long? {
    if (duration <= 0 || position <= 0) return null
    // With a crossfade the next song begins that much before this one ends (a short song is not faded).
    val lead = if (fadeSec > 0 && duration >= fadeSec * 2000L) fadeSec * 1000L else 0L
    val left = duration - position
    if (left < 0 || left > lead + nextUpWindow(fadeSec)) return null
    return maxOf(left - lead, 0L)
}

/** The card of the next song, counting down to it, as in tv-dlna. [left] is null while it is not due. */
@Composable
fun NextUp(next: Song?, left: Long?, fadeSec: Int, label: String, modifier: Modifier = Modifier) {
    val window = nextUpWindow(fadeSec)
    // Kept while the card fades out, when the queue has already moved on.
    val last = remember { mutableStateOf<Pair<Song, Long>?>(null) }
    val now = if (next != null && left != null) next to left else null
    if (now != null) last.value = now
    AnimatedVisibility(visible = now != null, enter = fadeIn(tween(400)), exit = fadeOut(tween(400)), modifier = modifier) {
        val (song, ms) = now ?: last.value ?: return@AnimatedVisibility
        // The bar is timed by the screen's frames, from where it is to full in the time that is left. Not an animation:
        // a box with its animations shortened would run each one early, and the bar would move in steps.
        val due = (1f - ms.toFloat() / window).coerceIn(0f, 1f)
        var bar by remember { mutableFloatStateOf(due) }
        LaunchedEffect(ms, window) {
            // Far off: another song's card, or a seek.
            val from = if (abs(bar - due) > 0.15f) due else bar
            val began = withFrameMillis { it }
            do {
                val done = ((withFrameMillis { it } - began).toFloat() / ms.coerceAtLeast(1)).coerceIn(0f, 1f)
                bar = from + (1f - from) * done
            } while (done < 1f)
        }
        Column(Modifier.width(300.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.75f))) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Art(song.cover, Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("$label · ${(ms / 1000 + 1).coerceAtMost(window / 1000)}", color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Text(song.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.artist, color = Dim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.fillMaxWidth().height(2.dp).background(Color.White.copy(alpha = 0.15f)).drawBehind {
                drawRect(Accent, size = Size(size.width * bar, size.height))
            })
        }
    }
}
