package com.beesonic.client.ui.components

import androidx.compose.material.icons.filled.Delete
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.zIndex
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.layout.layout
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.beesonic.client.Hud
import com.beesonic.client.data.Track
import com.beesonic.client.ui.C
import com.beesonic.client.ui.LocalUi
import com.beesonic.client.ui.fmtMs
import com.beesonic.client.ui.rememberPositionMs
import kotlinx.coroutines.delay
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.positionChange
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Dominant colour of the current cover, used to tint the mini player and the full-screen player. */
@Composable
fun rememberCoverColor(albumId: Long?): State<Color> {
    val raw by rememberRawCoverColor(albumId)
    // Cross-fade between covers' colours instead of snapping, so track changes do not flicker.
    return androidx.compose.animation.animateColorAsState(raw, androidx.compose.animation.core.tween(800), label = "coverTint")
}

@Composable
private fun rememberRawCoverColor(albumId: Long?): State<Color> {
    val a = app(); val ctx = LocalContext.current
    return produceState(C.surface2, albumId) {
        if (albumId == null) { value = C.surface2; return@produceState }
        val req = ImageRequest.Builder(ctx).data(a.api.coverUrl("tr_$albumId", 96)).allowHardware(false).build()
        val r = ctx.imageLoader.execute(req) // the app's shared loader: its memory and disk caches
        val bmp = (r as? SuccessResult)?.drawable?.let { (it as? android.graphics.drawable.BitmapDrawable)?.bitmap }
        if (bmp != null) {
            val p = Palette.from(bmp).maximumColorCount(12).generate()
            val sw = p.darkVibrantSwatch ?: p.darkMutedSwatch ?: p.dominantSwatch
            if (sw != null) value = Color(sw.rgb)
        }
    }
}

@Composable
private fun likedState(t: Track?): Boolean {
    val ui = LocalUi.current
    return t != null && (ui.likes[t.id] ?: t.starred)
}

private fun toggleLike(a: com.beesonic.client.BeeSonicApp, ui: com.beesonic.client.ui.UiState, t: Track, scope: kotlinx.coroutines.CoroutineScope) {
    val now = !(ui.likes[t.id] ?: t.starred)
    ui.likes[t.id] = now
    scope.launch { runCatching { a.api.star(t.id, now) }.onFailure { ui.likes[t.id] = !now } }
}

@Composable
private fun deviceLabel(): Pair<String, Boolean> {
    val a = app()
    val st by a.connect.state.collectAsStateWithLifecycle()
    val devices by a.connect.devices.collectAsStateWithLifecycle()
    val s = st
    return when {
        s == null || s.active.isEmpty() || s.active == a.prefs.deviceId -> "This phone" to false
        else -> (devices.firstOrNull { it.id == s.active }?.name ?: "Other device") to true
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MiniPlayer(modifier: Modifier = Modifier) {
    val a = app(); val ui = LocalUi.current; val scope = rememberCoroutineScope()
    val st by a.connect.state.collectAsStateWithLifecycle()
    val s = st ?: return
    val t = s.track ?: return
    val tint by rememberCoverColor(t.id)
    val pos by rememberPositionMs(a)
    val (dev, remote) = deviceLabel()
    val dl = a.connect.ytSong.collectAsStateWithLifecycle().value[t.id]
    val dx = remember { androidx.compose.animation.core.Animatable(0f) }
    val swipe = Modifier.pointerInput(Unit) {
        val threshold = 48.dp.toPx()
        val maxOffset = 12.dp.toPx()
        val swipeSlop = maxOf(viewConfiguration.touchSlop, 20.dp.toPx())
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var swiping = false
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed) break
                val displacement = change.position - down.position
                if (!change.pressed) {
                    if (swiping) {
                        change.consume()
                        when {
                            displacement.x <= -threshold -> a.connect.next()
                            displacement.x >= threshold -> {
                                val cur = a.connect.state.value
                                if (cur != null && cur.index > 0) a.connect.playIndex(cur.index - 1) else a.connect.prev()
                            }
                        }
                    }
                    break
                }
                if (!swiping && (abs(displacement.x) < swipeSlop || abs(displacement.x) <= abs(displacement.y))) continue
                swiping = true
                change.consume()
                val offset = (displacement.x * 0.25f).coerceIn(-maxOffset, maxOffset)
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { dx.snapTo(offset) }
            }
            if (swiping) scope.launch { dx.animateTo(0f, androidx.compose.animation.core.tween(140)) }
        }
    }
    Box(modifier.padding(horizontal = 8.dp, vertical = 4.dp).clickable { ui.nowPlaying = true }.then(swipe)
        .offset { androidx.compose.ui.unit.IntOffset(dx.value.roundToInt(), 0) }
        .clip(RoundedCornerShape(10.dp)).background(lerp(C.surface2, tint, .55f))) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover("tr_${t.id}", 96, Modifier.size(42.dp), RoundedCornerShape(5.dp))
            Spacer(Modifier.width(10.dp))
            val marquee = Modifier.basicMarquee(
                iterations = Int.MAX_VALUE,
                repeatDelayMillis = 5_000,
                initialDelayMillis = 5_000,
                spacing = MarqueeSpacing(24.dp),
                velocity = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 36.dp else (-36).dp,
            )
            Column(Modifier.weight(1f).padding(end = 4.dp)) {
                key(t.id) {
                    Text(t.title, modifier = marquee, color = C.text, style = MaterialTheme.typography.titleMedium, fontSize = 15.sp, maxLines = 1, softWrap = false)
                }
                if (dl != null) Text(ytLabel(dl), color = C.accentLight, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                else if (remote) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Computer, null, tint = C.accentLight, modifier = Modifier.size(13.dp)); Spacer(Modifier.width(4.dp))
                    Text(dev, color = C.accentLight, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                } else key(t.id, t.artist) {
                    Text(t.artist, modifier = marquee, color = Color.White.copy(.88f), style = MaterialTheme.typography.bodyMedium, fontSize = 13.sp, maxLines = 1, softWrap = false)
                }
            }
            val controlSize = Modifier.size(width = 44.dp, height = 48.dp)
            IconButton({ ui.devices = true }, controlSize) { Icon(if (remote) Icons.Filled.Computer else Icons.Filled.PhoneAndroid, "Devices", tint = if (remote) C.accentLight else Color.White.copy(.8f)) }
            IconButton({ toggleLike(a, ui, t, scope) }, controlSize) {
                val liked = likedState(t)
                Icon(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "Like", tint = if (liked) C.accentLight else Color.White.copy(.8f))
            }
            IconButton({ a.connect.toggle() }, controlSize) { Icon(if (s.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (s.playing) "Pause" else "Play", tint = Color.White, modifier = Modifier.size(30.dp)) }
        }
        val d = (t.durationSec * 1000L).coerceAtLeast(1)
        Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp).fillMaxWidth().height(2.dp).background(Color.White.copy(.2f))) {
            if (dl != null) Box(Modifier.fillMaxWidth(if (dl.st == "converting") 1f else (dl.pct / 100f).coerceIn(0.02f, 1f)).fillMaxSize().background(C.accentLight))
            else Box(Modifier.fillMaxWidth((pos.toFloat() / d).coerceIn(0f, 1f)).fillMaxSize().background(Color.White))
        }
    }
}

@Composable
fun NowPlaying() {
    val ui = LocalUi.current
    val a = app()
    val st by a.connect.state.collectAsStateWithLifecycle()
    val sig = st?.let { "${it.queue.size}:${it.queue.firstOrNull()}:${it.queue.lastOrNull()}" }
    var meta by remember { mutableStateOf<Map<Long, Track>>(emptyMap()) }
    val off by a.connect.offline.collectAsStateWithLifecycle()
    val saved by a.offline.entries.collectAsStateWithLifecycle()
    LaunchedEffect(sig, ui.nowPlaying, off, if (off) saved.size else 0) {
        // Offline the names come from what is saved on the phone; the server cannot be asked.
        if (off) meta = st?.queue.orEmpty().mapNotNull { id -> saved[id]?.track }.associateBy { it.id }
        else if (ui.nowPlaying || ui.queue) runCatching { meta = a.api.playQueueEntries().associateBy { it.id } }
    }
    val scope = rememberCoroutineScope()
    val H = with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp.toPx() }
    // qy = how far the queue sheet is pushed down from fully open (0 = open, H = hidden). Drags write it directly so the sheet follows the thumb.
    val qy = remember { androidx.compose.animation.core.Animatable(H) }
    val settleSpec = androidx.compose.animation.core.tween<Float>(240, easing = androidx.compose.animation.core.FastOutSlowInEasing)
    LaunchedEffect(ui.queue) { qy.animateTo(if (ui.queue) 0f else H, settleSpec) }
    val settle: (Boolean) -> Unit = { open -> ui.queue = open; scope.launch { qy.animateTo(if (open) 0f else H, settleSpec) } }
    // Drop the full-screen touch layer on close so the mini-player can be tapped again immediately.
    AnimatedVisibility(ui.nowPlaying, enter = slideInVertically { it } + fadeIn(), exit = ExitTransition.None) { NowPlayingContent(qy, H, settle) }
    if (qy.value < H - 0.5f) androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().offset { androidx.compose.ui.unit.IntOffset(0, qy.value.roundToInt()) }) { QueueScreen(meta, qy, H, settle) }
}

@Composable
private fun NowPlayingContent(qy: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>, H: Float, settle: (Boolean) -> Unit) {
    val a = app(); val ui = LocalUi.current; val scope = rememberCoroutineScope()
    val st by a.connect.state.collectAsStateWithLifecycle()
    val s = st
    val t = s?.track
    BackHandler { ui.nowPlaying = false }
    val tint by rememberCoverColor(t?.id)
    val pos by rememberPositionMs(a)
    var drag by remember { mutableStateOf<Float?>(null) }
    val d = (t?.durationSec ?: 0) * 1000L
    val (dev, remote) = deviceLabel()
    // ny = how far the whole player is pulled down (it follows the thumb, then closes or springs back on release).
    val ny = remember { androidx.compose.animation.core.Animatable(0f) }
    val vt = remember { androidx.compose.ui.input.pointer.util.VelocityTracker() }
    // A flick (fast, even if short) decides on its own; otherwise a modest drag distance is enough.
    val release: () -> Unit = {
        val v = runCatching { vt.calculateVelocity().y }.getOrDefault(0f)
        vt.resetTracking()
        when {
            ny.value > 0f -> if (v > -150f && (ny.value > 24f || v > 150f)) scope.launch { ny.animateTo(H, androidx.compose.animation.core.tween(160)); ui.nowPlaying = false } else scope.launch { ny.animateTo(0f, androidx.compose.animation.core.tween(200)) }
            qy.value < H -> settle(if (qy.value > H - 24f) v < -150f else v < 150f)
        }
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        detectVerticalDragGestures(onDragStart = { vt.resetTracking() }, onDragEnd = { release() }, onDragCancel = { release() }) { change, amount ->
            vt.addPosition(change.uptimeMillis, change.position)
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                if (ny.value > 0f || (amount > 0f && qy.value >= H)) ny.snapTo((ny.value + amount).coerceAtLeast(0f))
                else qy.snapTo((qy.value + amount).coerceIn(0f, H))
            }
        }
    }.offset { androidx.compose.ui.unit.IntOffset(0, ny.value.roundToInt()) }.background(Brush.verticalGradient(listOf(tint, C.bg), endY = 2200f))) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ ui.nowPlaying = false }) { Icon(Icons.Filled.KeyboardArrowDown, "Close", tint = C.text, modifier = Modifier.size(32.dp)) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("PLAYING FROM", color = Color.White.copy(.7f), style = MaterialTheme.typography.bodySmall, letterSpacing = androidx.compose.ui.unit.TextUnit(1.2f, androidx.compose.ui.unit.TextUnitType.Sp))
                    Text(s?.src?.takeIf { it.isNotBlank() } ?: t?.album ?: "BeeSonic", color = C.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton({ if (t != null) ui.menuTrack = t }) { Icon(Icons.Filled.MoreVert, "More", tint = C.text) }
            }
            Spacer(Modifier.weight(.5f))
            val q = s?.queue ?: emptyList(); val idx = s?.index ?: 0
            // Swipe the cover: a row of three covers (previous, current, next) that follows the finger. Nothing waits for
            // the server: on release the row moves to the new song at once (offset shifted by one cover, then eased to 0)
            // and next/prev is sent; another swipe can start immediately, even while the row is still easing.
            var vi by remember { mutableStateOf(idx) }                 // queue index the covers show
            var expect by remember { mutableStateOf<Int?>(null) }      // index the swipes sent so far will lead to
            var lastSwipe by remember { mutableStateOf(0L) }
            LaunchedEffect(idx, q) {
                val e = expect
                if (e != null) {
                    if (idx == e) expect = null
                    else if (System.currentTimeMillis() - lastSwipe < 2500) return@LaunchedEffect   // answers still coming in
                    else expect = null
                }
                vi = idx
            }
            val shown = Triple(q.getOrNull(vi - 1), q.getOrNull(vi) ?: t?.id, q.getOrNull(vi + 1))
            val off = remember { androidx.compose.animation.core.Animatable(0f) }
            val swipeScope = rememberCoroutineScope()
            val qNow by rememberUpdatedState(q)   // the gesture handler outlives compositions: read the queue through this
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                val side = maxWidth
                val gap = 24.dp
                Box(
                    Modifier.fillMaxWidth().height(side)
                        .pointerInput(Unit) {
                            val vt = androidx.compose.ui.input.pointer.util.VelocityTracker()
                            val step = size.width + gap.toPx()
                            fun settle(v: Float) {
                                val o = off.value
                                val hasNext = qNow.getOrNull(vi + 1) != null; val hasPrev = vi > 0 && qNow.getOrNull(vi - 1) != null
                                val toNext = hasNext && (o < -step * .3f || (v < -1000f && o < 0f))
                                val toPrev = hasPrev && (o > step * .3f || (v > 1000f && o > 0f))
                                swipeScope.launch {
                                    when {
                                        toNext -> {
                                            vi += 1; expect = vi; lastSwipe = System.currentTimeMillis()
                                            a.connect.next()
                                            off.snapTo(o + step); off.animateTo(0f, androidx.compose.animation.core.tween(180))
                                        }
                                        toPrev -> {
                                            vi -= 1; expect = vi; lastSwipe = System.currentTimeMillis()
                                            a.connect.seek(0); a.connect.prev()
                                            off.snapTo(o - step); off.animateTo(0f, androidx.compose.animation.core.tween(180))
                                        }
                                        else -> off.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = .8f, stiffness = 600f))
                                    }
                                }
                            }
                            detectHorizontalDragGestures(
                                onDragStart = { vt.resetTracking() },
                                onDragEnd = { settle(vt.calculateVelocity().x) },
                                onDragCancel = { settle(0f) },
                            ) { change, dx ->
                                change.consume()
                                vt.addPosition(change.uptimeMillis, change.position)
                                // nothing on that side: the cover only gives a little
                                val free = (off.value + dx < 0 && qNow.getOrNull(vi + 1) != null) || (off.value + dx > 0 && vi > 0 && qNow.getOrNull(vi - 1) != null)
                                val nx = (off.value + if (free) dx else dx * .3f).coerceIn(-step, step)
                                swipeScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { off.snapTo(if (free) nx else nx.coerceIn(-step * .15f, step * .15f)) }
                            }
                        },
                ) {
                    val sh = shown
                    // keyed by song: the cover that slid in is the same image when it becomes the current one (no reload)
                    listOf(-1 to sh.first, 0 to sh.second, 1 to sh.third).forEach { (slot, id) ->
                        if (id == null) return@forEach
                        androidx.compose.runtime.key(id) {
                            Box(
                                Modifier.size(side)
                                    .graphicsLayer { translationX = slot * (side + gap).toPx() + off.value }
                                    .shadow(24.dp, RoundedCornerShape(10.dp)),
                            ) { Cover("tr_$id", 900, Modifier.fillMaxSize(), RoundedCornerShape(10.dp)) }
                        }
                    }
                    if (sh.second == null) Box(Modifier.size(side).background(C.surface2, RoundedCornerShape(10.dp)))
                }
            }
            Spacer(Modifier.weight(.5f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t?.title ?: "Nothing playing", style = MaterialTheme.typography.headlineMedium, color = C.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(t?.artist ?: "Pick something to play", color = Color.White.copy(.7f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton({ if (t != null) toggleLike(a, ui, t, scope) }) {
                    val liked = likedState(t)
                    Icon(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "Like", tint = if (liked) C.accentLight else C.text, modifier = Modifier.size(28.dp))
                }
            }
            val value = drag ?: if (d > 0) (pos.toFloat() / d).coerceIn(0f, 1f) else 0f
            val dl = t?.let { a.connect.ytSong.collectAsStateWithLifecycle().value[it.id] }
            if (dl != null) Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                androidx.compose.material3.LinearProgressIndicator(progress = { if (dl.st == "converting") 1f else (dl.pct / 100f).coerceIn(0.02f, 1f) }, modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)), color = C.accentLight, trackColor = Color.White.copy(.2f))
                Text(ytLabel(dl), color = C.accentLight, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            }
            Slider(
                value = value, onValueChange = { drag = it },
                onValueChangeFinished = { drag?.let { f -> if (d > 0) a.connect.seek((f * d).toLong()) }; drag = null },
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White, inactiveTrackColor = Color.White.copy(.25f)),
                modifier = Modifier.fillMaxWidth().height(28.dp),
            )
            Row(Modifier.fillMaxWidth()) {
                Text(fmtMs(if (drag != null) (drag!! * d).toLong() else pos), color = Color.White.copy(.7f), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.weight(1f))
                Text(fmtMs(d), color = Color.White.copy(.7f), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                IconButton({ a.connect.setShuffle(s?.shuffle != true) }) { Icon(Icons.Filled.Shuffle, "Shuffle", tint = if (s?.shuffle == true) C.accentLight else C.text, modifier = Modifier.size(26.dp)) }
                IconButton({ a.connect.prev() }, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipPrevious, "Previous", tint = C.text, modifier = Modifier.size(40.dp)) }
                Box(Modifier.size(72.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
                    IconButton({ a.connect.toggle() }, Modifier.fillMaxSize()) { Icon(if (s?.playing == true) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (s?.playing == true) "Pause" else "Play", tint = Color.Black, modifier = Modifier.size(42.dp)) }
                }
                IconButton({ a.connect.next() }, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipNext, "Next", tint = C.text, modifier = Modifier.size(40.dp)) }
                IconButton({ a.connect.cycleRepeat() }) { Icon(if (s?.repeat == "one") Icons.Filled.RepeatOne else Icons.Filled.Repeat, "Repeat", tint = if (s?.repeat != "off" && s != null) C.accentLight else C.text, modifier = Modifier.size(26.dp)) }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(RoundedCornerShape(20.dp)).clickable { ui.devices = true }.padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (remote) Icons.Filled.Computer else Icons.Filled.PhoneAndroid, null, tint = if (remote) C.accentLight else C.text, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(dev, color = if (remote) C.accentLight else C.text, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.weight(1f))
                // The server picks the songs, so there is no radio mode offline.
                if (s != null && s.active != "offline") IconButton({ a.connect.setEndless(!s.endless) }) { Icon(Icons.Filled.AllInclusive, if (s.endless) "Radio mode on" else "Radio mode off", tint = if (s.endless) C.accentLight else C.text, modifier = Modifier.size(26.dp)) }
                IconButton({ ui.queue = true }) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Queue", tint = C.text, modifier = Modifier.size(26.dp)) }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun QueueScreen(meta: Map<Long, Track>, qy: androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>, H: Float, settle: (Boolean) -> Unit) {
    val a = app(); val ui = LocalUi.current
    BackHandler { ui.queue = false }
    val st by a.connect.state.collectAsStateWithLifecycle()
    val s = st
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Reordering: a long-pressed row is lifted and follows the finger while the others slide out of its way.
    // During the drag the list shows a local order; the move is sent to the server when the finger lifts.
    val reordering = remember { mutableStateOf(false) }
    var local by remember { mutableStateOf<List<QEntry>?>(null) }
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragFrom by remember { mutableStateOf(-1) }
    var dragBase by remember { mutableStateOf(0f) }   // the dragged row's top (in the list) when it was picked up
    var dragDy by remember { mutableStateOf(0f) }     // how far the finger moved since
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Column(Modifier.fillMaxSize().background(C.bg).statusBarsPadding().navigationBarsPadding().pointerInput(Unit) {
        // Observes every drag (without consuming it): once the list is at its top (or the drag started on the header),
        // pulling down moves the whole sheet with the finger; on release it closes past a threshold or springs back.
        val headerPx = 120.dp.toPx()
        awaitPointerEventScope {
            while (true) {
                val down = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                if (down.changes.none { it.pressed }) continue
                val inHeader = (down.changes.firstOrNull()?.position?.y ?: Float.MAX_VALUE) < headerPx
                var pulled = 0f
                val vt = androidx.compose.ui.input.pointer.util.VelocityTracker()
                var lastY = (down.changes.firstOrNull()?.position?.y ?: 0f) + qy.value
                down.changes.firstOrNull()?.let { vt.addPosition(it.uptimeMillis, androidx.compose.ui.geometry.Offset(0f, lastY)) }
                do {
                    val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    // positions are local to the sheet, which moves with the finger: add its offset to get stable screen coordinates
                    val y = (ev.changes.firstOrNull()?.position?.y ?: 0f) + qy.value
                    ev.changes.firstOrNull()?.let { vt.addPosition(it.uptimeMillis, androidx.compose.ui.geometry.Offset(0f, y)) }
                    val dy = y - lastY; lastY = y
                    val atTop = !reordering.value && (inHeader || (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0))
                    val np = if (atTop) maxOf(0f, pulled + dy) else 0f
                    if (np != pulled) { pulled = np; scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { qy.snapTo(pulled) } }
                } while (ev.changes.any { it.pressed })
                if (pulled > 0f) {
                    val v = runCatching { vt.calculateVelocity().y }.getOrDefault(0f)
                    // close on a small pull or any downward flick; a fast upward flick keeps it open
                    settle(!(v > -150f && (pulled > 24f || v > 150f)))
                }
            }
        }
    }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ ui.queue = false }) { Icon(Icons.Filled.KeyboardArrowDown, "Close", tint = C.text, modifier = Modifier.size(30.dp)) }
            Text("Queue", style = MaterialTheme.typography.titleLarge, color = C.text, modifier = Modifier.weight(1f))
            // In somebody else's session nothing is cleared or taken out.
            val joinedNow by a.connect.joined.collectAsStateWithLifecycle()
            if (joinedNow?.guest != false) TextButton({ a.connect.clearQueue() }) { Text("Clear", color = C.muted) }
        }
        if (s == null || s.queue.isEmpty()) {
            Text("The queue is empty.", color = C.muted, modifier = Modifier.padding(24.dp))
        } else {
            val entries = remember(s.queue) { queueEntries(s.queue) }
            // the server's new order arrived: drop the local one
            LaunchedEffect(s.queue) { if (dragKey == null) local = null }
            val shown = local ?: entries
            val cur = s.index.coerceIn(0, shown.lastIndex)
            val curKey = entries.getOrNull(s.index)?.key
            val curPos = shown.indexOfFirst { it.key == curKey }.coerceAtLeast(0)
            LaunchedEffect(Unit) { listState.scrollToItem(cur) }

            // which section a row is in: played (before the current song) or up next (after it); rows only move within it
            fun section(key: Any?): Int { val i = shown.indexOfFirst { it.key == key }; return if (i < 0 || i == curPos) 0 else if (i < curPos) 1 else 2 }
            fun onDrag(dy: Float) {
                val k = dragKey ?: return
                dragDy += dy
                val items = listState.layoutInfo.visibleItemsInfo
                val me = items.firstOrNull { it.key == k } ?: return
                val mid = dragBase + dragDy + me.size / 2f
                val target = items.firstOrNull { it.key != k && it.key is String && (it.key as String).startsWith("q:") && section(it.key) == section(k) && mid > it.offset && mid < it.offset + it.size } ?: return
                val list = (local ?: entries).toMutableList()
                val from = list.indexOfFirst { it.key == k }; val to = list.indexOfFirst { it.key == target.key }
                if (from < 0 || to < 0) return
                // moving the first visible row would make the list jump: keep the scroll position pinned
                if (listState.firstVisibleItemIndex == me.index || listState.firstVisibleItemIndex == target.index)
                    scope.launch { listState.scrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) }
                list.add(to, list.removeAt(from)); local = list
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
            }
            fun endDrag() {
                val k = dragKey
                val to = (local ?: entries).indexOfFirst { it.key == k }
                val from = dragFrom
                dragKey = null; dragDy = 0f; reordering.value = false
                if (k != null && from >= 0 && to >= 0 && to != from) a.connect.move(from, to) else local = null
            }
            // scroll while a lifted row is held near the top or bottom edge
            LaunchedEffect(dragKey) {
                while (dragKey != null) {
                    val info = listState.layoutInfo
                    val me = info.visibleItemsInfo.firstOrNull { it.key == dragKey }
                    val top = dragBase + dragDy
                    val edge = 72f
                    val d = when {
                        me == null -> 0f
                        top < info.viewportStartOffset + edge -> -14f
                        top + me.size > info.viewportEndOffset - edge -> 14f
                        else -> 0f
                    }
                    if (d != 0f) { listState.scrollBy(d); onDrag(0f) }
                    kotlinx.coroutines.delay(16)
                }
            }

            @Composable
            fun Row(e: QEntry, mod: Modifier) {
                val t = meta[e.id]
                if (t == null) { Spacer(mod.height(64.dp)); return }
                val dragging = dragKey == e.key
                val lift by animateFloatAsState(if (dragging) 1f else 0f, label = "lift")
                QueueRow(t,
                    onPlay = { a.connect.playIndex(e.idx) },
                    onMore = { ui.menuQueue = t.id to e.idx; ui.menuTrack = t },
                    onRemove = { a.connect.removeAt(e.idx) },
                    onPlayNext = {
                        // server's move: take out [from], insert at [to]; taking out an entry before the current one shifts it up by one
                        val from = e.idx; val curI = s.index
                        val to = if (from > curI) curI + 1 else curI
                        if (from != curI && from != to) a.connect.move(from, to)
                        ui.message = "Playing next"
                    },
                    onLongPress = { offsetInRow ->
                        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == e.key } ?: return@QueueRow
                        dragKey = e.key; dragFrom = (local ?: entries).indexOfFirst { it.key == e.key }
                        dragBase = info.offset.toFloat(); dragDy = 0f; reordering.value = true
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                    },
                    onDrag = { dy -> onDrag(dy) }, onDragEnd = { endDrag() },
                    locked = a.connect.limitedSession,
                    modifier = mod
                        .zIndex(if (dragging) 2f else 0f)
                        .graphicsLayer {
                            if (dragging) {
                                val me = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == e.key }
                                translationY = if (me != null) dragBase + dragDy - me.offset else 0f
                            }
                            val sc = 1f + .03f * lift; scaleX = sc; scaleY = sc
                            shadowElevation = 24f * lift
                            shape = RoundedCornerShape(10.dp); clip = lift > 0f
                        }
                        .background(androidx.compose.ui.graphics.lerp(C.bg, C.surface2, lift)),
                )
            }
            LazyColumn(Modifier.weight(1f), state = listState) {
                items(shown.take(curPos), key = { it.key }) { e ->
                    Row(e, if (dragKey == e.key) Modifier else Modifier.animateItem())
                }
                stickyHeader(key = "cur") {
                    Column(Modifier.fillMaxWidth().background(C.bg)) {
                        meta[s.queue.getOrNull(s.index)]?.let { t -> TrackRow(t, true, s.playing, { a.connect.toggle() }, { ui.menuQueue = t.id to s.index; ui.menuTrack = t }) } ?: Spacer(Modifier.height(64.dp))
                        androidx.compose.material3.HorizontalDivider(color = Color.White.copy(.06f))
                    }
                }
                item(key = "upnext") {
                    Text("UP NEXT", style = MaterialTheme.typography.labelMedium, color = C.muted, letterSpacing = androidx.compose.ui.unit.TextUnit(1.2f, androidx.compose.ui.unit.TextUnitType.Sp), modifier = Modifier.padding(16.dp, 14.dp, 16.dp, 6.dp))
                }
                items(shown.drop(curPos + 1), key = { it.key }) { e ->
                    Row(e, if (dragKey == e.key) Modifier else Modifier.animateItem())
                }
            }
        }
    }
}

/** One queue entry: its position in the server's queue, the song, and a key that stays the same while it moves. */
data class QEntry(val idx: Int, val id: Long, val key: String)

fun queueEntries(q: List<Long>): List<QEntry> {
    val seen = HashMap<Long, Int>()
    return q.mapIndexed { i, id -> val n = seen.merge(id, 1, Int::plus)!!; QEntry(i, id, "q:$id:$n") }
}

/**
 * A queue row: tap plays it, swipe right removes it from the queue, long-press lifts it to drag it to another place.
 * The ⋮ button opens the song menu (which also has "Remove from queue").
 */
@Composable
fun QueueRow(
    t: Track, onPlay: () -> Unit, onMore: () -> Unit, onRemove: () -> Unit, onPlayNext: () -> Unit,
    onLongPress: (Float) -> Unit, onDrag: (Float) -> Unit, onDragEnd: () -> Unit, modifier: Modifier = Modifier,
    /** No swiping and no dragging: in somebody else's session nothing is removed or moved. */
    locked: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    // the gesture handlers live as long as the row; these make them call the latest callbacks (positions change on reorder)
    val removeNow by androidx.compose.runtime.rememberUpdatedState(onRemove)
    val playNextNow by androidx.compose.runtime.rememberUpdatedState(onPlayNext)
    val longPressNow by androidx.compose.runtime.rememberUpdatedState(onLongPress)
    val dragNow by androidx.compose.runtime.rememberUpdatedState(onDrag)
    val dragEndNow by androidx.compose.runtime.rememberUpdatedState(onDragEnd)
    val off = remember { androidx.compose.animation.core.Animatable(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val threshold = with(density) { 96.dp.toPx() }
    var armed by remember { mutableStateOf(false) }
    var width by remember { mutableStateOf(1000f) }
    Box(modifier.fillMaxWidth().onSizeChanged { width = it.width.toFloat() }) {
        // swipe left: "Play next" — moves this entry to right after the playing song (no copy)
        val nprog = (-off.value / threshold).coerceIn(0f, 1f)
        if (off.value < -1f) Row(
            Modifier.matchParentSize().background(androidx.compose.ui.graphics.lerp(C.surface2, C.accent, nprog)).padding(end = 24.dp),
            horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Play next", color = Color.White.copy(alpha = nprog), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(10.dp))
            Icon(Icons.Filled.SkipNext, null, tint = Color.White.copy(alpha = .4f + .6f * nprog), modifier = Modifier.size((20 + 8 * nprog).dp))
        }
        // swipe right: "Remove" is revealed behind the row, turning red once letting go would remove it
        val prog = (off.value / threshold).coerceIn(0f, 1f)
        if (off.value > 1f) Row(
            Modifier.matchParentSize().background(androidx.compose.ui.graphics.lerp(C.surface2, Color(0xFFDC2626), prog)).padding(start = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Delete, null, tint = Color.White.copy(alpha = .4f + .6f * prog), modifier = Modifier.size((20 + 6 * prog).dp))
            Spacer(Modifier.width(10.dp))
            Text("Remove", color = Color.White.copy(alpha = prog), style = MaterialTheme.typography.labelLarge)
        }
        Row(
            Modifier.fillMaxWidth().offset { androidx.compose.ui.unit.IntOffset(off.value.toInt(), 0) }.background(C.bg)
                .pointerInput(t.id, locked) {
                    if (locked) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (off.value >= threshold) scope.launch { off.animateTo(width, androidx.compose.animation.core.tween(160)); removeNow() }
                            else {
                                if (off.value <= -threshold) playNextNow()
                                scope.launch { off.animateTo(0f, androidx.compose.animation.core.spring(dampingRatio = .7f, stiffness = 500f)) }
                            }
                            armed = false
                        },
                        onDragCancel = { armed = false; scope.launch { off.animateTo(0f) } },
                    ) { change, dx ->
                        change.consume()
                        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            off.snapTo((off.value + dx).coerceIn(-threshold * 1.6f, width))
                            val now = off.value >= threshold || off.value <= -threshold
                            if (now != armed) { armed = now; if (now) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress) }
                        }
                    }
                }
                .pointerInput(t.id, locked) {
                    if (locked) return@pointerInput
                    detectDragGesturesAfterLongPress(
                        onDragStart = { longPressNow(it.y) },
                        onDrag = { change, d -> change.consume(); dragNow(d.y) },
                        onDragEnd = { dragEndNow() }, onDragCancel = { dragEndNow() },
                    )
                }
                .clickable(onClick = onPlay).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover("tr_${t.id}", 96, Modifier.size(48.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.title, color = C.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(t.artist, color = C.muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            IconButton(onClick = onMore) { Icon(Icons.Filled.MoreVert, "More", tint = C.muted) }
        }
    }
}

/** Spotify-style transient volume HUD, shown on hardware volume keys. */
@Composable
fun VolumeHud(hud: androidx.compose.runtime.MutableState<Hud?>) {
    val h = hud.value
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(h) { if (h != null) { visible = true; delay(1600); visible = false } }
    AnimatedVisibility(visible && h != null, enter = fadeIn() + slideInVertically { -it }, exit = fadeOut() + slideOutVertically { -it }) {
        if (h == null) return@AnimatedVisibility
        Box(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 12.dp), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.shadow(16.dp, RoundedCornerShape(28.dp)).background(Color(0xF2202024), RoundedCornerShape(28.dp)).padding(horizontal = 20.dp, vertical = 14.dp).width(260.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (h.percent == 0) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp, null, tint = C.text, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(12.dp))
                    val f by animateFloatAsState(h.percent / 100f, label = "vol")
                    Box(Modifier.weight(1f).height(8.dp).clip(CircleShape).background(Color.White.copy(.2f))) { Box(Modifier.fillMaxWidth(f).fillMaxSize().background(C.accentLight, CircleShape)) }
                    Spacer(Modifier.width(12.dp))
                    Text("${h.percent}", color = C.text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(30.dp))
                }
                Text(h.label, color = C.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp), maxLines = 1)
            }
        }
    }
}

/** Human label for a YouTube download in progress. */
fun ytLabel(p: com.beesonic.client.data.YtProg) = when (p.st) {
    "queued" -> "Waiting to download…"
    "converting" -> "Finishing download…"
    else -> "Downloading ${p.pct.toInt()}%"
}
