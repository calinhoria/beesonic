package com.beesonic.tv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

val Bg = Color(0xFF0B0B0E)
val Panel = Color(0xFF18181D)
/** The highlight when nothing plays. */
val IdleAccent = Color(0xFF8B5CF6)

/** The highlight of the whole interface: taken from the cover of the song that plays, as tv-dlna does. */
var Accent by mutableStateOf(IdleAccent)
val Dim = Color.White.copy(alpha = 0.6f)

/**
 * Where the remote was on each screen, so that coming back lands on the same item. A screen that is closed is forgotten,
 * so it opens at its top the next time.
 */
object FocusMemory {
    private val at = HashMap<String, String>()
    fun forget(screen: String) { at.remove(screen) }
    fun set(screen: String, item: String) { at[screen] = item }
    fun wants(screen: String, item: String, first: Boolean) = at[screen]?.let { it == item } ?: first
}

/** Takes the focus when it is the item the remote was last on, or [first] on a screen not visited yet. */
@Composable
fun Modifier.remembered(screen: String, item: String, first: Boolean = false): Modifier {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (FocusMemory.wants(screen, item, first)) runCatching { requester.requestFocus() } }
    return focusRequester(requester).onFocusChanged { if (it.isFocused) FocusMemory.set(screen, item) }
}

/** Anything the remote can land on: it grows a little and gets an outline while it has the focus. */
@Composable
fun Focusable(
    modifier: Modifier = Modifier,
    radius: Dp = 10.dp,
    fill: Color = Color.Transparent,
    scale: Float = 1.05f,
    onClick: () -> Unit,
    content: @Composable (focused: Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val grow by animateFloatAsState(if (focused) scale else 1f, label = "focus")
    val shape = RoundedCornerShape(radius)
    Box(
        modifier
            .graphicsLayer { scaleX = grow; scaleY = grow }
            .clip(shape)
            .background(if (focused) Color.White.copy(alpha = 0.14f) else fill)
            .border(2.dp, if (focused) Accent else Color.Transparent, shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) { content(focused) }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, active: Boolean = false, onClick: () -> Unit) {
    Focusable(modifier, radius = 22.dp, fill = if (active) Accent.copy(alpha = 0.45f) else Panel, onClick = onClick) {
        Row(Modifier.padding(horizontal = 18.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.let {
                Icon(it, null, tint = Color.White, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/**
 * The song that plays, while browsing: its cover, title and artist over a slim progress line, as tv-dlna shows it.
 * OK goes back to the player.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingPill(title: String, artist: String, cover: String, fraction: () -> Float, onClick: () -> Unit) {
    var done by remember { mutableFloatStateOf(fraction()) }
    LaunchedEffect(title, artist) {
        while (true) { done = fraction(); delay(1000) }
    }
    Focusable(Modifier.width(280.dp).height(50.dp), radius = 25.dp, fill = Panel, onClick = onClick) { focused ->
        Row(Modifier.fillMaxSize().padding(start = 6.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Art(cover, Modifier.size(38.dp).clip(CircleShape))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                // A long title scrolls once the remote is on it.
                Text(
                    title, color = Color.White, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = if (focused) Modifier.basicMarquee() else Modifier,
                )
                Text(artist, color = Dim, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(3.dp))
                Box(Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp)).background(Color.White.copy(alpha = 0.2f))) {
                    Box(Modifier.fillMaxWidth(done).fillMaxHeight().background(Accent))
                }
            }
        }
    }
}

/** One switch for the cover with the sound or the picture of the song, as in tv-dlna. OK changes it. */
@Composable
fun AudioVideoToggle(video: Boolean, onToggle: () -> Unit) {
    Focusable(radius = 14.dp, fill = Color.White.copy(alpha = 0.08f), onClick = onToggle) {
        Row(Modifier.padding(3.dp)) {
            for ((label, selected) in listOf("Audio" to !video, "Video" to video)) {
                Text(
                    label, color = if (selected) Color.White else Color.White.copy(alpha = 0.45f), fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (selected) Accent.copy(alpha = 0.55f) else Color.Transparent)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
fun RoundButton(icon: ImageVector, label: String, size: Dp, modifier: Modifier = Modifier, active: Boolean = false, onClick: () -> Unit) {
    Focusable(modifier.size(size), radius = size / 2, fill = if (active) Accent.copy(alpha = 0.6f) else Color.White.copy(alpha = 0.1f), scale = 1.12f, onClick = onClick) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = Color.White, modifier = Modifier.size(size * 0.52f))
        }
    }
}

@Composable
fun Art(url: String, modifier: Modifier) {
    Box(modifier.background(Panel), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.MusicNote, null, tint = Dim)
        if (url.isNotEmpty()) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun Tile(title: String, subtitle: String, cover: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Focusable(modifier.width(136.dp), onClick = onClick) {
        Column(Modifier.padding(6.dp)) {
            Art(cover, Modifier.size(124.dp).clip(RoundedCornerShape(8.dp)))
            Spacer(Modifier.height(6.dp))
            Text(title, color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Dim, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun SongRow(title: String, artist: String, cover: String, modifier: Modifier = Modifier, current: Boolean = false, onClick: () -> Unit) {
    Focusable(modifier.fillMaxWidth(), radius = 8.dp, fill = if (current) Accent.copy(alpha = 0.22f) else Color.Transparent, scale = 1.02f, onClick = onClick) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Art(cover, Modifier.size(42.dp).clip(RoundedCornerShape(6.dp)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(artist, color = Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = modifier.padding(top = 16.dp, bottom = 8.dp, start = 6.dp))
}

fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

/** A person's picture over their letter; the letter stays when they have none. */
@Composable
fun Avatar(url: String, name: String, size: androidx.compose.ui.unit.Dp) {
    var failed by remember(url) { mutableStateOf(false) }
    Box(Modifier.size(size).clip(CircleShape).background(Color(0xFF3F3F46)), contentAlignment = Alignment.Center) {
        Text(name.firstOrNull()?.uppercase() ?: "?", color = Color.White, fontSize = (size.value * 0.45f).sp, fontWeight = FontWeight.SemiBold)
        if (!failed && name.isNotEmpty()) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { failed = true })
    }
}
