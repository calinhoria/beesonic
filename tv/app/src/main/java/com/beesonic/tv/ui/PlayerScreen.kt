package com.beesonic.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import coil.compose.AsyncImage
import com.beesonic.tv.data.Connect
import com.beesonic.tv.data.Device
import com.beesonic.tv.playback.Player
import com.beesonic.tv.playback.Queue
import com.beesonic.tv.playback.Video
import com.beesonic.tv.playback.VideoSurface
import com.beesonic.tv.viz.Belviz
import com.beesonic.tv.viz.BelvizView
import com.beesonic.tv.viz.Milkdrop
import com.beesonic.tv.viz.MilkdropView
import com.beesonic.tv.viz.VizView
import com.beesonic.tv.viz.CYCLE_AUTO
import com.beesonic.tv.viz.PresetOrder
import com.beesonic.tv.viz.VizPlan
import com.beesonic.tv.viz.VizPack
import com.beesonic.tv.viz.VizQuality
import com.beesonic.tv.viz.VizSong
import coil.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.viewinterop.AndroidView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private const val FULL_INFO_MS = 6000L
private const val PRESET_NAME_MS = 3000L

/**
 * The full player, laid out like tv-dlna's YouTube mode: colours of the cover behind, the cover (or the video), title
 * and controls on the left, the queue on the right. The video switch plays the song's picture from YouTube, also for a
 * library MP3 that came from there; full screen is for parties.
 */
@Composable
fun PlayerScreen(
    player: Player, connect: Connect, videoOn: Boolean, onVideoOn: (Boolean) -> Unit,
    /** The picture over the whole screen is wanted; it shows once there is a video to show it. */
    full: Boolean, onFull: (Boolean) -> Unit,
    /** The visualizer is on: in audio mode it takes the cover's place while this TV plays. */
    viz: Boolean = false,
    /** The visualizer's frame rate in a corner, to see how the TV copes. */
    vizFps: Boolean = false,
    vizLimit: Boolean = false,
    vizQuality: VizQuality = VizQuality.NORMAL,
    vizPreset: String = "",
    vizOrder: PresetOrder = PresetOrder.RANDOM,
    vizFavorites: Set<String> = emptySet(),
    vizCycle: Int = CYCLE_AUTO,
    vizPack: VizPack = VizPack.THEMES,
    /** A preset asked for from the settings page, and word of which one is showing. */
    vizAsked: String? = null,
    onVizShown: (String) -> Unit = {},
) {
    val queue by player.queue.collectAsState()
    val devices by connect.devices.collectAsState()
    val connected by connect.connected.collectAsState()
    var showDevices by remember { mutableStateOf(false) }
    BackHandler(enabled = showDevices) { showDevices = false }
    val song = queue.current ?: run {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("The queue is empty", color = Dim) }
        return
    }
    val elsewhere = devices.firstOrNull { it.id == queue.active && !queue.here }?.name
    val context = LocalContext.current
    val colors = rememberCoverColors(song.cover)
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            position = player.position()
            duration = player.duration()
            delay(500)
        }
    }

    // No picture is decoded for a screen nobody sees.
    val owner = LocalLifecycleOwner.current
    var visible by remember { mutableStateOf(true) }
    DisposableEffect(owner) {
        val watch = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) visible = true else if (event == Lifecycle.Event.ON_STOP) visible = false
        }
        owner.lifecycle.addObserver(watch)
        onDispose { owner.lifecycle.removeObserver(watch) }
    }
    // The picture follows the TV's own sound, so there is none while another device plays.
    val withVideo = videoOn && queue.here && visible
    val video = remember(withVideo) { if (withVideo) Video(context) { player.audio } else null }
    DisposableEffect(video) { onDispose { video?.release() } }
    LaunchedEffect(video, queue.index, song.videoId) { video?.load(song.videoId) }
    LaunchedEffect(video) { video?.follow() }
    val coverAlpha by animateFloatAsState(if (video?.moving == true) 0f else 1f, tween(Video.COVER_FADE_MS), label = "cover over video")

    // The visualizer hears only this TV's own sound.
    val withViz = viz && !videoOn && queue.here && visible && (if (vizPack.milk) Milkdrop.available else Belviz.available)
    val plan = VizPlan(
        vizOrder, if (vizOrder == PresetOrder.ONE) vizPreset else "",
        if (vizOrder == PresetOrder.FAVORITES) vizFavorites else emptySet(),
        vizPack,
    )
    val vizControl = remember(plan, vizFps) { VizControl(plan, vizFps) }
    vizControl.asked = vizAsked
    vizControl.cycle = vizCycle
    vizControl.quality = vizQuality
    vizControl.limited = vizLimit
    vizControl.onShown = onVizShown
    LaunchedEffect(vizAsked) { vizAsked?.let { vizControl.view?.run { if (it != shown) play(it) else onVizShown(it) } } }
    val fullShown = full && ((video != null && !song.radio) || withViz)
    BackHandler(enabled = fullShown) { onFull(false) }
    val playFocus = remember { FocusRequester() }
    val fullFocus = remember { FocusRequester() }
    LaunchedEffect(fullShown) {
        delay(120)
        runCatching { if (fullShown) fullFocus.requestFocus() else playFocus.requestFocus() }
    }

    if (video != null && fullShown) {
        FullVideo(player, video, queue, position, duration, coverAlpha, fullFocus)
        return
    }
    if (withViz && fullShown) {
        FullVisualizer(player, queue, position, duration, fullFocus, vizControl)
        return
    }

    Box(
        // The blurred cover is behind the whole window; the colours are for a song that has no picture.
        Modifier.fillMaxSize().drawBehind {
            if (song.cover.isEmpty()) drawRect(Brush.linearGradient(0f to colors.deep.value, 0.55f to colors.dark.value, 1f to Color(0xFF08080A), start = Offset.Zero, end = Offset(size.width, size.height)))
        }
    ) {
        Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp)) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    AudioVideoToggle(videoOn) { onVideoOn(!videoOn) }
                    if (video?.moving == true || withViz) Pill("Full screen", icon = Icons.Filled.Fullscreen) { onFull(true) }
                    Spacer(Modifier.weight(1f))
                    if (!queue.here) Pill("Play here", icon = Icons.Filled.Tv) { player.playHere() }
                    Pill("Devices", icon = Icons.Filled.Devices, active = showDevices) { showDevices = !showDevices }
                }
                Spacer(Modifier.height(10.dp))
                Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.08f))) {
                    StillCover(song.cover, Modifier.fillMaxSize())
                    video?.let { VideoSurface(it, Modifier.fillMaxSize()) }
                    if (withViz) Visualizer(player, queue, vizControl, Modifier.fillMaxSize())
                    // The picture's surface is not drawn by this window, so the cover that fades away over it is in a window of
                    // its own. It is there, with its image loaded, before the surface appears: made at that moment it
                    // would still be empty, and the picture would cut in instead of fading.
                    if (video != null && !video.unavailable && coverAlpha > 0f) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val w = maxWidth
                            val h = maxHeight
                            Popup(alignment = Alignment.TopStart, properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false, clippingEnabled = false)) {
                                StillCover(song.cover, Modifier.size(w, h).clip(RoundedCornerShape(8.dp)).graphicsLayer { alpha = coverAlpha })
                            }
                        }
                    }
                    if (video?.unavailable == true) Text(
                        "No video for this song", color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.BottomStart).padding(10.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(song.title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val status = when {
                    !connected -> "Reconnecting to the server…"
                    queue.error != null -> queue.error!!
                    queue.loading -> "Loading…"
                    elsewhere != null -> "${song.artist} · playing on $elsewhere"
                    else -> song.artist
                }
                Text(status, color = Dim, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(8.dp))
                SeekBar(position, duration, live = song.radio) { player.seekBy(it) }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp)) {
                    RoundButton(Icons.Filled.SkipPrevious, "Previous", 44.dp) { player.previous() }
                    RoundButton(if (queue.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Play or pause", 56.dp, Modifier.focusRequester(playFocus)) { player.toggle() }
                    RoundButton(Icons.Filled.SkipNext, "Next", 44.dp) { player.next() }
                    Spacer(Modifier.weight(1f))
                    RoundButton(Icons.Filled.Shuffle, "Shuffle", 44.dp, active = queue.shuffled) { player.toggleShuffle() }
                    RoundButton(if (queue.repeat == "one") Icons.Filled.RepeatOne else Icons.Filled.Repeat, "Repeat", 44.dp, active = queue.repeat != "off") { player.cycleRepeat() }
                    RoundButton(Icons.Filled.AllInclusive, "Radio mode", 44.dp, active = queue.endless) { player.toggleEndless() }
                }
            }
            Spacer(Modifier.width(32.dp))
            Column(Modifier.weight(1f).fillMaxHeight()) {
                // The time and the temperature have their own line, level with the buttons on the left.
                Box(Modifier.fillMaxWidth().height(42.dp), contentAlignment = Alignment.CenterEnd) { Clock(20) }
                Spacer(Modifier.height(10.dp))
                val panel = Modifier.weight(1f).fillMaxWidth()
                if (showDevices) DevicePanel(connect, devices, queue.active, panel) { player.transfer(it); showDevices = false }
                else QueuePanel(player, queue, panel)
            }
        }
        UpNext(queue, position, duration, Modifier.align(Alignment.BottomEnd).padding(end = 56.dp, bottom = 40.dp))
    }
}

/** The next song's card: counting down to it, and staying through the fade into it, by when it is the current one. */
@Composable
private fun UpNext(queue: Queue, position: Long, duration: Long, modifier: Modifier) {
    val fading = queue.fadeEnds > 0
    val left = when {
        fading -> (queue.fadeEnds - System.currentTimeMillis()).coerceAtLeast(0)
        queue.playing && !queue.loading -> nextUpIn(position, duration, queue.fade)
        else -> null
    }
    NextUp(if (fading) queue.current else queue.next, left, queue.fade, if (fading) "FADING IN" else "UP NEXT", modifier)
}

/** Where the music can go: every device signed in as this user. */
@Composable
private fun DevicePanel(connect: Connect, devices: List<Device>, active: String, modifier: Modifier, onPick: (String) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { first.requestFocus() } }
    Column(modifier.clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 14.dp)) {
        Text("Play on", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
            itemsIndexed(devices, key = { _, d -> d.id }) { i, d ->
                val name = if (d.id == connect.deviceId) "${d.name} (this TV)" else d.name
                Pill(name, (if (i == 0) Modifier.focusRequester(first) else Modifier).fillMaxWidth().padding(vertical = 4.dp), active = d.id == active) { onPick(d.id) }
            }
        }
    }
}

@Composable
private fun QueuePanel(player: Player, queue: Queue, modifier: Modifier) {
    val state = rememberLazyListState(queue.index)
    LaunchedEffect(queue.index, queue.songs.size) { state.scrollToItem(queue.index) }
    Column(modifier.clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 14.dp)) {
        Text(queue.name.ifEmpty { "Queue" }, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp))
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(8.dp)) {
            itemsIndexed(queue.songs, key = { i, s -> "$i:${s.songId}:${s.videoId}" }) { i, s ->
                SongRow(s.title, s.artist, s.cover, current = i == queue.index) { player.select(i) }
            }
        }
    }
}

/** Left and right on the bar go back and forward ten seconds. */
@Composable
private fun SeekBar(position: Long, duration: Long, live: Boolean, onSeek: (Long) -> Unit) {
    Focusable(
        Modifier.fillMaxWidth().onPreviewKeyEvent {
            val step = when (it.key) {
                Key.DirectionLeft -> -10_000L
                Key.DirectionRight -> 10_000L
                else -> return@onPreviewKeyEvent false
            }
            if (it.type == KeyEventType.KeyDown) onSeek(step)
            true
        },
        radius = 6.dp, scale = 1f, onClick = {},
    ) { focused ->
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Line(position, duration, Modifier.weight(1f).height(if (focused) 6.dp else 3.dp))
            Spacer(Modifier.width(12.dp))
            Text(if (live) "LIVE" else "${clock(position)} / ${clock(duration)}", color = Dim, fontSize = 12.sp)
        }
    }
}

@Composable
private fun Line(position: Long, duration: Long, modifier: Modifier) {
    val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Box(modifier.drawBehind {
        drawRect(Color.White.copy(alpha = 0.3f))
        drawRect(Accent, size = Size(size.width * fraction, size.height))
    })
}

@Composable
private fun StillCover(url: String, modifier: Modifier) {
    key(url) {
        Box(modifier) {
            // The small one is at hand already and stays if there is no large one.
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            val large = largeCover(url)
            if (large != url) AsyncImage(model = large, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun Clock(size: Int, shadow: Shadow? = null) {
    val time by produceState("") {
        val format = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) { value = format.format(Date()); delay(1000) }
    }
    val temperature = LocalTemperature.current
    val text = if (temperature == null) time else "$temperature°C  ·  $time"
    Text(text, fontSize = size.sp, fontWeight = FontWeight.Medium, style = TextStyle(color = Color.White, shadow = shadow))
}

/** The temperature outside, shown beside every clock; null while it is not known. */
val LocalTemperature = compositionLocalOf<Int?> { null }

/** The video over the whole screen. OK plays and pauses, left and right change the song, Back returns. */
@Composable
private fun FullVideo(player: Player, video: Video, queue: Queue, position: Long, duration: Long, coverAlpha: Float, focus: FocusRequester) {
    val song = queue.current ?: return
    FullScreen(player, queue, position, duration, focus, coverAlpha) {
        StillCover(song.cover, Modifier.fillMaxSize())
        VideoSurface(video, Modifier.fillMaxSize())
    }
}

/** The visualizer over the whole screen, with the full-screen video's controls; up and down change the preset. */
@Composable
private fun FullVisualizer(player: Player, queue: Queue, position: Long, duration: Long, focus: FocusRequester, control: VizControl) {
    var asked by remember { mutableLongStateOf(0L) }
    // The preset's name for a moment after the remote changed it.
    var named by remember { mutableStateOf(false) }
    LaunchedEffect(asked) {
        if (asked == 0L) return@LaunchedEffect
        named = true
        delay(PRESET_NAME_MS)
        named = false
    }
    FullScreen(
        player, queue, position, duration, focus, coverAlpha = 0f, note = control.preset.takeIf { named },
        // The presets show the song themselves.
        bare = !named,
        keys = { key ->
            when (key) {
                Key.DirectionUp -> { control.next(); asked = System.currentTimeMillis(); true }
                Key.DirectionDown -> { control.previous(); asked = System.currentTimeMillis(); true }
                else -> false
            }
        },
    ) {
        Visualizer(player, queue, control, Modifier.fillMaxSize())
    }
}

/**
 * A picture over the whole screen, with the song's details over it that hide after a while: the clock, the next song,
 * title, artist and progress. OK plays and pauses, left and right change the song, [keys] has the other keys first.
 */
@Composable
private fun FullScreen(
    player: Player, queue: Queue, position: Long, duration: Long, focus: FocusRequester,
    /** The cover over the picture, until the picture moves. */
    coverAlpha: Float,
    /** A line shown at the top for a moment, such as the preset's name. */
    note: String? = null,
    /** No faint artist and title at the bottom once the details hide. */
    quiet: Boolean = false,
    /** Only the picture: it has the song's details itself. */
    bare: Boolean = false,
    keys: (Key) -> Boolean = { false },
    picture: @Composable () -> Unit,
) {
    val song = queue.current ?: return
    var lastKey by remember { mutableLongStateOf(0L) }
    var infoShown by remember { mutableStateOf(true) }
    LaunchedEffect(lastKey, queue.index, queue.playing) {
        infoShown = true
        delay(FULL_INFO_MS)
        if (queue.playing) infoShown = false
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .focusRequester(focus)
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown) lastKey = System.currentTimeMillis()
                when (it.key) {
                    Key.DirectionLeft -> { if (it.type == KeyEventType.KeyDown) player.previous(); true }
                    Key.DirectionRight -> { if (it.type == KeyEventType.KeyDown) player.next(); true }
                    else -> if (it.type == KeyEventType.KeyDown) keys(it.key) else false
                }
            }
            .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }) { player.toggle() },
    ) { picture() }
    val alpha by animateFloatAsState(if (infoShown) 1f else 0f, tween(400), label = "full info")
    val shadow = Shadow(Color.Black.copy(alpha = 0.8f), Offset(0f, 2f), blurRadius = 8f)
    if (!bare) ScreenOverlay {
        Box(Modifier.fillMaxSize()) {
            // The cover until the next song's picture moves.
            if (coverAlpha > 0f) StillCover(song.cover, Modifier.fillMaxSize().graphicsLayer { this.alpha = coverAlpha })
            Box(Modifier.align(Alignment.TopEnd).padding(top = 28.dp, end = 48.dp)) { Clock(22, shadow) }
            if (note != null) Text(
                note, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = Color.White, shadow = shadow),
                modifier = Modifier.align(Alignment.TopStart).fillMaxWidth(0.6f).padding(start = 48.dp, top = 32.dp),
            )
            // With the rest hidden, only who and what is playing stays, quietly.
            if (!quiet) Text(
                listOf(song.artist, song.title).filter { it.isNotBlank() }.joinToString("  ·  "), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = Color.White.copy(alpha = 0.6f), shadow = shadow),
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(0.6f).padding(start = 48.dp, bottom = 24.dp).graphicsLayer { this.alpha = 1f - alpha },
            )
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 48.dp, end = 48.dp, bottom = 32.dp)) {
                // The next song's card shows when it is due, whether or not the rest is hidden.
                UpNext(queue, position, duration, Modifier.align(Alignment.End).padding(bottom = 12.dp))
                Column(Modifier.graphicsLayer { this.alpha = alpha }) {
                    Text(song.title, fontSize = 20.sp, fontWeight = FontWeight.Bold, style = TextStyle(color = Color.White, shadow = shadow), maxLines = 1)
                    Text(song.artist, fontSize = 14.sp, style = TextStyle(color = Color.White.copy(alpha = 0.85f), shadow = shadow), maxLines = 1)
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Line(position, duration, Modifier.weight(1f).height(2.dp))
                        Spacer(Modifier.width(14.dp))
                        Text(if (song.radio) "LIVE" else "${clock(position)} / ${clock(duration)}", fontSize = 12.sp, style = TextStyle(color = Color.White, shadow = shadow))
                    }
                }
            }
        }
    }
}

/** What the screen asks of the visualizer: other presets. The preset showing is [preset]. */
class VizControl(val plan: VizPlan, val showFps: Boolean) {
    internal var asked: String? = null
    internal var cycle = CYCLE_AUTO
    internal var quality = VizQuality.NORMAL
    internal var limited = false
    internal var onShown: (String) -> Unit = {}
    internal var view: VizView? = null
    var preset by mutableStateOf("")
        internal set
    /** Frames in the last second and milliseconds of work for each; shown when [showFps]. */
    var stats by mutableStateOf<Pair<Float, Float>?>(null)
        internal set
    fun next() { view?.nextPreset() }
    fun songChanged() { view?.songChanged() }
    fun previous() { view?.previousPreset() }
}

/**
 * The frame rate over the visualizer: frames a second, the real time from one frame to the next (the graphics chip's
 * drawing included), and how much of that the app's code took to give the drawing orders. The surface is not drawn by this window, so the badge is in a window of its own,
 * in the bottom right corner of the screen.
 */
@Composable
private fun FpsBadge(fps: Float, ms: Float) {
    ScreenOverlay {
        Box(Modifier.fillMaxSize()) {
            Text(
                "%.0f fps · %.1f ms a frame · code %.1f ms".format(fps, 1000f / fps.coerceAtLeast(0.1f), ms), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 6.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

/** The visualizer on the sound this TV makes; a new preset with each new song. */
@Composable
private fun Visualizer(player: Player, queue: Queue, control: VizControl, modifier: Modifier) {
    // One view for each engine, whatever it plays: it is told what changes.
    val milk = control.plan.pack.milk
    key(milk) { AndroidView(
        factory = { context ->
            if (milk) MilkdropView(context, { player.tap }, control.plan, control.asked).also { it.start() }
            else BelvizView(context, { player.tap }, control.plan, control.asked)
        },
        update = { shownView ->
            val view = shownView as VizView
            control.view = view
            view.onPreset = { control.preset = it; control.onShown(it) }
            view.onStats = { fps, ms -> if (control.showFps) control.stats = fps to ms }
            view.playing = queue.playing
            view.cycle = control.cycle
            view.quality = control.quality
            view.limited = control.limited
            if (view.plan != control.plan) view.change(control.plan, control.asked)
            // A new control for what is already playing: nothing will say which preset that is.
            else if (control.preset.isEmpty()) control.preset = view.shown
        },
        onRelease = { view ->
            (view as? MilkdropView)?.release()
            if (control.view === view) control.view = null
        },
        modifier = modifier,
    ) }
    if (control.showFps) control.stats?.let { (fps, ms) -> FpsBadge(fps, ms) }
    var seen by remember { mutableStateOf(queue.index) }
    LaunchedEffect(queue.index) { if (queue.index != seen) { seen = queue.index; control.songChanged() } }
    val song = queue.current ?: return
    val context = LocalContext.current
    LaunchedEffect(control, song.songId, song.videoId, song.title, song.artist) {
        fun tell(cover: ByteArray?) = control.view?.setSong(VizSong(song.title, song.artist, song.album, song.durationSec, cover))
        // The words at once; the cover when it is here.
        tell(null)
        if (song.cover.isBlank()) return@LaunchedEffect
        val cover = runCatching {
            val request = coil.request.ImageRequest.Builder(context).data(largeCover(song.cover)).size(VIZ_COVER).allowHardware(false).build()
            (context.imageLoader.execute(request).drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        }.getOrNull() ?: return@LaunchedEffect
        tell(withContext(Dispatchers.Default) {
            java.io.ByteArrayOutputStream().also { cover.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        })
    }
    LaunchedEffect(control) {
        while (true) {
            control.view?.position = (player.position() / 1000).toInt()
            delay(500)
        }
    }
}

/** The side of the cover presets get. */
private const val VIZ_COVER = 720

/**
 * Content in a window of its own over the whole screen, above the video's surface, which the main window cannot draw
 * over. It takes no focus, so the remote goes on working the screen below it. Taken from tv-dlna.
 */
@Suppress("DEPRECATION")
@Composable
private fun ScreenOverlay(content: @Composable () -> Unit) {
    val view = LocalView.current
    val parent = rememberCompositionContext()
    val current by rememberUpdatedState(content)
    DisposableEffect(view) {
        val overlay = ComposeView(view.context).apply {
            setViewTreeLifecycleOwner(view.findViewTreeLifecycleOwner())
            setViewTreeSavedStateRegistryOwner(view.findViewTreeSavedStateRegistryOwner())
            setParentCompositionContext(parent)
            setContent { current() }
        }
        val metrics = android.util.DisplayMetrics()
        view.display.getRealMetrics(metrics)
        val window = android.widget.PopupWindow(overlay, metrics.widthPixels, metrics.heightPixels, false).apply {
            isClippingEnabled = false
            isTouchable = false
        }
        window.showAtLocation(view, android.view.Gravity.TOP or android.view.Gravity.START, 0, 0)
        onDispose {
            window.dismiss()
            overlay.disposeComposition()
        }
    }
}
