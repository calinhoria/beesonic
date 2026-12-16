package com.beesonic.client.ui.components

import com.beesonic.client.ui.LocalUi
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Download
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.beesonic.client.BeeSonicApp
import com.beesonic.client.data.AlbumItem
import com.beesonic.client.data.ArtistItem
import com.beesonic.client.data.PlaylistItem
import com.beesonic.client.data.Track
import com.beesonic.client.ui.C

@Composable
fun app(): BeeSonicApp = LocalContext.current.applicationContext as BeeSonicApp

/** A person's picture over their letter: the letter stays when they have no picture (or offline). */
@Composable
fun Avatar(name: String, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    val a = app()
    val ver by a.api.avatarVer.collectAsStateWithLifecycle()
    var failed by androidx.compose.runtime.remember(name, ver) { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.foundation.layout.Box(modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape).background(androidx.compose.ui.graphics.Color(0xFF3F3F46)), contentAlignment = androidx.compose.ui.Alignment.Center) {
        Text(name.firstOrNull()?.uppercase() ?: "?", color = C.text, fontSize = (size.value * 0.45f).sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        if (!failed && name.isNotEmpty()) AsyncImage(model = a.api.avatarUrl(name, ver), contentDescription = null, contentScale = ContentScale.Crop, onError = { failed = true }, modifier = Modifier.fillMaxSize())
    }
}

/** Cover art from the server. [id] is a prefixed id such as al_3, ar_2 or pl_9. */
@Composable
fun Cover(id: String, size: Int, modifier: Modifier = Modifier, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(6.dp)) {
    val a = app()
    Box(modifier.clip(shape).background(C.surface2)) {
        // Read, not collected: one collector per cover made long lists stutter while scrolling (switching offline mode changes screens anyway).
        val off = a.connect.offline.value
        val sid = if (off && id.startsWith("tr_")) id.removePrefix("tr_").toLongOrNull() else null
        val art by androidx.compose.runtime.produceState<ByteArray?>(null, sid) { value = sid?.let { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { a.offline.embeddedCover(it) } } }
        AsyncImage(model = if (sid != null) art else a.api.coverUrl(id, size), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

/** Cover loaded from an absolute URL (YouTube thumbnails). */
@Composable
fun RemoteCover(url: String, modifier: Modifier = Modifier, shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(6.dp)) {
    Box(modifier.clip(shape).background(C.surface2)) {
        if (url.isNotEmpty()) AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleLarge, color = C.text, modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

@Composable
fun EqBars(modifier: Modifier = Modifier, animate: Boolean = true, color: Color = C.accentLight) {
    val t = rememberInfiniteTransition(label = "eq")
    val hs = listOf(700, 520, 900).map { d ->
        t.animateFloat(0.25f, 1f, infiniteRepeatable(tween(d, easing = LinearEasing), RepeatMode.Reverse), label = "b$d")
    }
    Row(modifier.height(14.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        hs.forEach { h -> Box(Modifier.width(3.dp).fillMaxHeight(if (animate) h.value else 0.6f).background(color, RoundedCornerShape(1.dp))) }
    }
}

@Composable
fun TrackRow(
    t: Track, current: Boolean, playing: Boolean, onClick: () -> Unit, onMore: () -> Unit,
    modifier: Modifier = Modifier, number: Int? = null, showCover: Boolean = true,
) {
    val a = app(); val ui = LocalUi.current
    val offline by a.connect.offline.collectAsStateWithLifecycle()
    val unavailable = offline && !a.offline.has(t.id)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val off = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    val threshold = with(androidx.compose.ui.platform.LocalDensity.current) { 88.dp.toPx() }
    var armed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val settle = { scope.launch { off.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 500f)) }; Unit }
    Box(modifier.fillMaxWidth().then(if (unavailable) Modifier.alpha(0.55f) else Modifier)) {
        // What the swipe will do, revealed behind the row and growing with the finger.
        val prog = (-off.value / threshold).coerceIn(0f, 1f)
        if (off.value < -1f) Row(
            Modifier.matchParentSize().background(androidx.compose.ui.graphics.lerp(C.surface2, C.accent, prog)).padding(end = 24.dp),
            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Play next", color = Color.White.copy(alpha = prog), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(10.dp))
            Icon(Icons.Filled.SkipNext, null, tint = Color.White.copy(alpha = .4f + .6f * prog), modifier = Modifier.size((20 + 8 * prog).dp))
        }
        Row(
            Modifier.fillMaxWidth().offset { androidx.compose.ui.unit.IntOffset(off.value.toInt(), 0) }.background(C.bg)
                .pointerInput(t.id, unavailable) {
                    if (unavailable) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (off.value <= -threshold) { a.connect.addToQueue(listOf(t.id), true); ui.message = "Playing next" }
                            armed = false; settle()
                        },
                        onDragCancel = { armed = false; settle() },
                    ) { change, dx ->
                        change.consume()
                        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            off.snapTo((off.value + dx).coerceIn(-threshold * 1.6f, 0f))
                            val now = off.value <= -threshold
                            if (now != armed) { armed = now; if (now) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) }
                        }
                    }
                }
                .clickable { if (unavailable) ui.message = "This song isn’t saved on this phone" else onClick() }
                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showCover) {
                Box(Modifier.size(48.dp)) {
                    Cover("tr_${t.id}", 96, Modifier.fillMaxSize())
                    if (current) Box(Modifier.fillMaxSize().background(Color.Black.copy(.55f)).clip(RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) { EqBars(animate = playing) }
                }
                Spacer(Modifier.width(12.dp))
            } else if (number != null) {
                Box(Modifier.width(32.dp), contentAlignment = Alignment.CenterStart) {
                    if (current) EqBars(animate = playing) else Text("$number", color = C.muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(t.title, color = if (current) C.accentLight else C.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (unavailable) "${t.artist} · Needs connection" else t.artist, color = C.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onMore) { Icon(Icons.Filled.MoreVert, "More", tint = C.muted) }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun SquareCard(coverId: String, title: String, subtitle: String, onClick: () -> Unit, width: Dp = 150.dp, round: Boolean = false, onLongClick: (() -> Unit)? = null) {
    Column(Modifier.width(width).clip(RoundedCornerShape(8.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(bottom = 4.dp), horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start) {
        Cover(coverId, 400, Modifier.size(width), if (round) CircleShape else RoundedCornerShape(8.dp))
        Spacer(Modifier.height(8.dp))
        Text(title, color = C.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (subtitle.isNotEmpty()) Text(subtitle, color = C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable fun AlbumCard(a: AlbumItem, onClick: () -> Unit, width: Dp = 150.dp, onLongClick: (() -> Unit)? = null) =
    SquareCard("al_${a.id}", a.name, listOfNotNull(a.year.takeIf { it > 0 }?.toString(), a.artist).joinToString(" · "), onClick, width, onLongClick = onLongClick)
@Composable fun PlaylistCard(p: PlaylistItem, onClick: () -> Unit, width: Dp = 150.dp, onLongClick: (() -> Unit)? = null) =
    SquareCard("pl_${p.id}", p.name, "${p.songCount} songs · ${p.owner}", onClick, width, onLongClick = onLongClick)
@Composable fun ArtistCard(a: ArtistItem, onClick: () -> Unit, width: Dp = 130.dp, onLongClick: (() -> Unit)? = null) =
    SquareCard("ar_${a.id}", a.name, "Artist", onClick, width, round = true, onLongClick = onLongClick)

/** Simple async loader: runs [load] when [key] changes and exposes the result (null while loading). */
@Composable
fun <T> rememberLoad(key: Any?, load: suspend () -> T): Pair<T?, Throwable?> {
    var value by remember(key) { mutableStateOf<T?>(null) }
    var err by remember(key) { mutableStateOf<Throwable?>(null) }
    LaunchedEffect(key) { try { value = load() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { err = e } }
    return value to err
}

/** A YouTube search/playlist result: remote thumbnail, tap to play. With [onSwipeNext] / [onSwipeDownload] the row
 *  swipes like a library row: left = download and play next, right = download only. */
@Composable
fun YtTrackRow(
    t: com.beesonic.client.data.YtTrack, onClick: () -> Unit, modifier: Modifier = Modifier, prog: com.beesonic.client.data.YtProg? = null, pending: Boolean = false,
    onSwipeNext: (() -> Unit)? = null, onSwipeDownload: (() -> Unit)? = null, onMore: (() -> Unit)? = null,
) {
    if (onSwipeNext == null && onSwipeDownload == null) { YtTrackRowBody(t, onClick, modifier, prog, pending, onMore); return }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val off = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    val threshold = with(androidx.compose.ui.platform.LocalDensity.current) { 88.dp.toPx() }
    var armed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
    val nextNow by androidx.compose.runtime.rememberUpdatedState(onSwipeNext)
    val dlNow by androidx.compose.runtime.rememberUpdatedState(onSwipeDownload)
    val settle = { scope.launch { off.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 500f)) }; Unit }
    Box(modifier.fillMaxWidth()) {
        val p = (kotlin.math.abs(off.value) / threshold).coerceIn(0f, 1f)
        if (off.value < -1f) Row( // swiping left: download and play next
            Modifier.matchParentSize().background(androidx.compose.ui.graphics.lerp(C.surface2, C.accent, p)).padding(end = 24.dp),
            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Download & play next", color = Color.White.copy(alpha = p), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(10.dp))
            Icon(Icons.Filled.SkipNext, null, tint = Color.White.copy(alpha = .4f + .6f * p), modifier = Modifier.size((20 + 8 * p).dp))
        } else if (off.value > 1f) Row( // swiping right: download only
            Modifier.matchParentSize().background(androidx.compose.ui.graphics.lerp(C.surface2, Color(0xFF059669), p)).padding(start = 24.dp),
            horizontalArrangement = Arrangement.Start, verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Download, null, tint = Color.White.copy(alpha = .4f + .6f * p), modifier = Modifier.size((20 + 8 * p).dp))
            Spacer(Modifier.width(10.dp))
            Text("Download", color = Color.White.copy(alpha = p), style = MaterialTheme.typography.labelLarge)
        }
        YtTrackRowBody(t, onClick, Modifier.offset { androidx.compose.ui.unit.IntOffset(off.value.toInt(), 0) }.background(C.bg)
            .pointerInput(t.id) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (off.value <= -threshold) nextNow?.invoke() else if (off.value >= threshold) dlNow?.invoke()
                        armed = 0; settle()
                    },
                    onDragCancel = { armed = 0; settle() },
                ) { change, dx ->
                    change.consume()
                    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                        val lo = if (nextNow != null) -threshold * 1.6f else 0f
                        val hi = if (dlNow != null) threshold * 1.6f else 0f
                        off.snapTo((off.value + dx).coerceIn(lo, hi))
                        val now = if (off.value <= -threshold) -1 else if (off.value >= threshold) 1 else 0
                        if (now != armed) { armed = now; if (now != 0) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) }
                    }
                }
            }, prog, pending, onMore)
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun YtTrackRowBody(t: com.beesonic.client.data.YtTrack, onClick: () -> Unit, modifier: Modifier, prog: com.beesonic.client.data.YtProg?, pending: Boolean, onMore: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onMore).padding(start = 16.dp, end = if (onMore != null) 4.dp else 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RemoteCover(t.cover, Modifier.size(48.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, color = C.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.artist + if (t.inLibrary) " · In library" else "", color = C.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        YtStatus(t, prog, pending)
        if (t.durationSec > 0) Text("%d:%02d".format(t.durationSec / 60, t.durationSec % 60), color = C.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 8.dp))
        if (onMore != null) IconButton(onClick = onMore) { Icon(Icons.Filled.MoreVert, "More", tint = C.muted) }
    }
}

/** Per-song YouTube status: check when in the library, a bar while downloading, a small spinner while waiting. */
@Composable
fun YtStatus(t: com.beesonic.client.data.YtTrack, live: com.beesonic.client.data.YtProg?, pending: Boolean) {
    val st = live?.st ?: t.state
    val pct = live?.pct ?: t.pct
    when {
        st == "downloading" || st == "converting" -> Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { if (st == "converting") 1f else (pct / 100f).coerceIn(0.02f, 1f) },
                modifier = Modifier.width(44.dp).height(3.dp).clip(RoundedCornerShape(2.dp)), color = C.accentLight, trackColor = Color.White.copy(.12f),
            )
            Text(if (st == "converting") "…" else "${pct.toInt()}%", color = C.muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(32.dp).padding(start = 4.dp))
        }
        st == "queued" || (pending && !t.inLibrary && st != "done") -> androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = C.muted)
        t.inLibrary || st == "done" -> Icon(Icons.Filled.Check, "In library", tint = C.accentLight, modifier = Modifier.size(18.dp))
    }
}
