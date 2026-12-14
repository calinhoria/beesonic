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
import com.beesonic.tv.viz.Milkdrop
import com.beesonic.tv.viz.MilkdropView
import com.beesonic.tv.viz.songPresetNames
import com.beesonic.tv.viz.timesImage
import com.beesonic.tv.viz.infoImage
import com.beesonic.tv.viz.plaqueImage
import com.beesonic.tv.viz.signImage
import com.beesonic.tv.viz.TIMES_W
import com.beesonic.tv.viz.TIMES_H
import com.beesonic.tv.viz.TIMES
import com.beesonic.tv.viz.SOUND_W
import com.beesonic.tv.viz.SOUND_H
import com.beesonic.tv.viz.SOUND
import com.beesonic.tv.viz.INFO_W
import com.beesonic.tv.viz.INFO_H
import com.beesonic.tv.viz.INFO
import com.beesonic.tv.viz.VizQuality
import com.beesonic.tv.viz.PresetPack
import com.beesonic.tv.viz.COVER_SIZE
import com.beesonic.tv.viz.SongClock
import com.beesonic.tv.viz.coverImage
import com.beesonic.tv.viz.blurImage
import com.beesonic.tv.viz.coverLight
import com.beesonic.tv.viz.softImage
import com.beesonic.tv.viz.loadLettering
import com.beesonic.tv.viz.letteringFor
import com.beesonic.tv.viz.Lettering
import com.beesonic.tv.viz.Align
import com.beesonic.tv.viz.StoryBook
import com.beesonic.tv.viz.StoryPlan
import com.beesonic.tv.viz.STORY_A
import com.beesonic.tv.viz.STORY_B
import com.beesonic.tv.viz.STORY_ACTORS
import com.beesonic.tv.viz.STORY_LINES
import com.beesonic.tv.viz.LYRIC_W
import com.beesonic.tv.viz.LYRIC_H
import com.beesonic.tv.viz.blankImage
import com.beesonic.tv.viz.sceneImage
import com.beesonic.tv.viz.actorsImage
import com.beesonic.tv.viz.storyTones
import com.beesonic.tv.viz.paletteImage
import com.beesonic.tv.viz.MOVER_SIZE
import com.beesonic.tv.viz.LiquidPlan
import com.beesonic.tv.viz.chorusStarts
import com.beesonic.tv.viz.phrases
import com.beesonic.tv.viz.GARDEN_H
import com.beesonic.tv.viz.GARDEN_W
import com.beesonic.tv.viz.POOL_GARDEN
import com.beesonic.tv.viz.gardenImage
import com.beesonic.tv.viz.poolItems
import com.beesonic.tv.viz.CYCLE_AUTO
import com.beesonic.tv.viz.presetNames
import com.beesonic.tv.viz.VizPlan
import com.beesonic.tv.viz.PresetOrder
import com.beesonic.tv.viz.tileArt
import com.beesonic.tv.viz.tileImage
import com.beesonic.tv.viz.TilePlan
import com.beesonic.tv.viz.TilePalette
import com.beesonic.tv.viz.TILE_MAP_NAME
import com.beesonic.tv.viz.TILE_MAP
import com.beesonic.tv.viz.TILE_LINES
import com.beesonic.tv.viz.TILE_ITEMS_NAME
import com.beesonic.tv.viz.TILE_ART_SIZE
import com.beesonic.tv.viz.TILE_ART
import com.beesonic.tv.viz.KINETIC_WORDS
import com.beesonic.tv.viz.KINETIC_CHUNKS
import com.beesonic.tv.viz.STRIP_W
import com.beesonic.tv.viz.STRIP_H
import com.beesonic.tv.viz.KineticLine
import com.beesonic.tv.viz.KineticPlan
import com.beesonic.tv.viz.kineticImage
import com.beesonic.tv.viz.kineticTones
import com.beesonic.tv.viz.PAINT_CARDS
import com.beesonic.tv.viz.PAINT_H
import com.beesonic.tv.viz.PAINT_LINES
import com.beesonic.tv.viz.PAINT_MOVERS
import com.beesonic.tv.viz.PAINT_W
import com.beesonic.tv.viz.PREPARE_MS
import com.beesonic.tv.viz.PaintArt
import com.beesonic.tv.viz.PaintBook
import com.beesonic.tv.viz.PaintPlan
import com.beesonic.tv.viz.paintTones
import com.beesonic.tv.viz.lyricImage
import com.beesonic.tv.viz.lyricIndex
import com.beesonic.tv.viz.songSeed
import com.beesonic.tv.viz.titleImage
import com.beesonic.tv.viz.words
import android.os.SystemClock
import androidx.compose.ui.graphics.toArgb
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
    /** The MilkDrop visualizer is on: in audio mode it takes the cover's place while this TV plays. */
    viz: Boolean = false,
    vizPack: PresetPack = PresetPack.CLASSIC,
    /** The visualizer's frame rate in a corner, to see how the TV copes. */
    vizFps: Boolean = false,
    vizQuality: VizQuality = VizQuality.NORMAL,
    vizPreset: String = "",
    vizOrder: PresetOrder = PresetOrder.PACK,
    vizFavorites: Set<String> = emptySet(),
    vizCycle: Int = CYCLE_AUTO,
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
    val withViz = viz && !videoOn && queue.here && visible && Milkdrop.available
    val plan = VizPlan(
        vizPack, vizOrder, if (vizOrder == PresetOrder.ONE) vizPreset else "",
        if (vizOrder == PresetOrder.FAVORITES) vizFavorites else emptySet(),
    )
    val vizContext = LocalContext.current
    val vizControl = remember(plan, vizFps) {
        val songPresets = songPresetNames(vizContext)
        VizControl(plan, vizFps, usesSong = plan.usesSong(songPresets), songPresets = songPresets, ownScreen = presetNames(vizContext, PresetPack.NOW).toSet())
    }
    vizControl.asked = vizAsked
    vizControl.cycle = vizCycle
    vizControl.quality = vizQuality
    vizControl.onShown = onVizShown
    LaunchedEffect(vizAsked) { vizAsked?.let { vizControl.view?.run { if (it != shown) play(it) } } }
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
                    if (withViz) MilkdropVisualizer(player, queue, vizControl, Modifier.fillMaxSize())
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
        // Lyric videos have the song on screen already.
        quiet = control.preset in control.songPresets,
        bare = control.preset in control.ownScreen,
        keys = { key ->
            when (key) {
                Key.DirectionUp -> { control.next(); asked = System.currentTimeMillis(); true }
                Key.DirectionDown -> { control.previous(); asked = System.currentTimeMillis(); true }
                else -> false
            }
        },
    ) {
        MilkdropVisualizer(player, queue, control, Modifier.fillMaxSize())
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
class VizControl(
    val plan: VizPlan, val showFps: Boolean, val lyrics: Boolean = true,
    /** The song's images have to be made for it. */
    val usesSong: Boolean = false,
    val songPresets: Set<String> = emptySet(),
    /** Presets that show the title and progress themselves: nothing of the app's goes over them in full screen. */
    val ownScreen: Set<String> = emptySet(),
) {
    internal var asked: String? = null
    internal var cycle = CYCLE_AUTO
    internal var quality = VizQuality.NORMAL
    internal var onShown: (String) -> Unit = {}
    internal var view: MilkdropView? = null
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

/** Blank images of the sizes lyric videos read, and those of theirs that never change. */
private fun prepareSongImages(context: android.content.Context, view: MilkdropView) {
    loadLettering(context)
    view.setImage(coverImage(null, android.graphics.Color.DKGRAY, android.graphics.Color.BLACK))
    view.setImage(blurImage(null, android.graphics.Color.DKGRAY, android.graphics.Color.BLACK))
    view.setImage(softImage(null, android.graphics.Color.DKGRAY, android.graphics.Color.BLACK))
    view.setImage(paletteImage(emptyList()))
    view.setImage(titleImage("", ""))
    view.setImage(lyricImage(""))
    // The "Now playing" presets' words and sound.
    view.setImage(blankImage(INFO, INFO_W, INFO_H))
    view.setImage(blankImage(TIMES, TIMES_W, TIMES_H))
    view.setImage(blankImage(SOUND, SOUND_W, SOUND_H))
    // The story's scenes and actors are large: blank ones of their size, filled when the story shows.
    StoryBook.of(context)?.let { book ->
        view.setImage(blankImage(STORY_A, book.sceneWidth, book.sceneHeight))
        view.setImage(blankImage(STORY_B, book.sceneWidth, book.sceneHeight))
        view.setImage(blankImage(STORY_ACTORS, book.atlas, book.atlas))
        STORY_LINES.forEach { view.setImage(blankImage(it, LYRIC_W, LYRIC_H)) }
    }
    // The painted preset's cards, and its paper, which never changes.
    PaintBook.of(context)?.let {
        view.setImage(PaintArt(context).paper())
        (PAINT_CARDS + PAINT_LINES).forEach { view.setImage(blankImage(it, PAINT_W, PAINT_H)) }
        PAINT_MOVERS.forEach { view.setImage(blankImage(it, MOVER_SIZE, MOVER_SIZE)) }
    }
    view.setImage(blankImage(KINETIC_WORDS, STRIP_W, STRIP_H * KINETIC_CHUNKS))
    // The tiled floor: its things never change; the floor round the camera and the words do.
    view.setImage(tileArt(context))
    view.setImage(blankImage(TILE_MAP_NAME, TILE_MAP, TILE_MAP))
    view.setImage(blankImage(TILE_ITEMS_NAME, TILE_MAP, TILE_MAP))
    TILE_LINES.forEach { view.setImage(blankImage(it, LYRIC_W, LYRIC_H)) }
    // The pool: its floats never change; the garden round it is arranged for each song.
    view.setImage(poolItems(context))
    view.setImage(blankImage(POOL_GARDEN, GARDEN_W, GARDEN_H))
}

/** The MilkDrop visualizer on the sound this TV makes; a new preset with each new song. */
@Composable
private fun MilkdropVisualizer(player: Player, queue: Queue, control: VizControl, modifier: Modifier) {
    val context = LocalContext.current
    // One view whatever is played: a second surface in the same place is never made, so it is told what changes.
    val prepared = remember { booleanArrayOf(false) }
    AndroidView(
        factory = { context -> MilkdropView(context, { player.tap }, control.plan, {}, start = control.asked).also { it.start() } },
        update = { view ->
            control.view = view
            view.onPreset = { control.preset = it; control.onShown(it) }
            view.onStats = { fps, ms -> if (control.showFps) control.stats = fps to ms }
            view.playing = queue.playing
            // Before any lyric video loads: it finds its images then, so blank ones until the song's are made.
            if (control.usesSong && !prepared[0]) {
                prepared[0] = true
                prepareSongImages(context, view)
            }
            view.cycle = control.cycle
            view.quality = control.quality
            if (view.plan != control.plan) view.change(control.plan, control.asked)
            // A new control for what is already playing: nothing will say which preset that is.
            else if (control.preset.isEmpty()) control.preset = view.shown
        },
        onRelease = { view ->
            view.release()
            if (control.view === view) control.view = null
        },
        modifier = modifier,
    )
    if (control.showFps) control.stats?.let { (fps, ms) -> FpsBadge(fps, ms) }
    var seen by remember { mutableStateOf(queue.index) }
    LaunchedEffect(queue.index) { if (queue.index != seen) { seen = queue.index; control.songChanged() } }
    if (control.usesSong) SongFeed(context, player, queue, control)
}

/**
 * What lyric videos show of the song playing: its cover, title and colours when it starts, then the line being sung,
 * and ten times a second where the song is, which the visualizer moves on by itself between two of them.
 */
@Composable
private fun SongFeed(context: android.content.Context, player: Player, queue: Queue, control: VizControl) {
    val song = queue.current ?: return
    val playing by rememberUpdatedState(queue.playing)
    // A "Now playing" preset shows no lyrics: nothing of them is made for it. Keyed on, so that a lyric video coming
    // up gets them.
    val card = letteringFor(control.preset).nowPlaying
    LaunchedEffect(control, queue.index, song.songId, song.videoId, song.title, card) {
        val view = control.view ?: return@LaunchedEffect
        val cover = if (song.cover.isBlank()) null else runCatching {
            val request = coil.request.ImageRequest.Builder(context).data(largeCover(song.cover)).size(COVER_SIZE).allowHardware(false).build()
            (context.imageLoader.execute(request).drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        }.getOrNull()
        val (accent, deep) = withContext(Dispatchers.Default) { cover?.let(::coverColors) } ?: (DefaultAccent.toArgb() to 0xFF1B2A3A.toInt())
        val seed = songSeed(song.title, song.artist)
        val swatches = withContext(Dispatchers.Default) { cover?.let(::coverSwatches).orEmpty() }
        val palette = coverPalette(swatches)
        withContext(Dispatchers.Default) {
            view.setImage(coverImage(cover, accent, deep))
            view.setImage(blurImage(cover, accent, deep))
            view.setImage(softImage(cover, accent, deep))
            view.setImage(paletteImage(palette, coverLight(cover)))
            if (!card) {
                view.setImage(lyricImage(""))
                view.setImage(gardenImage(context, seed))
            }
        }
        val lines = if (control.lyrics && !card) player.lyrics(song) else emptyList()
        val book = if (card) null else StoryBook.of(context)
        val plan = book?.let { StoryPlan(it, seed, lines, player.duration()) }
        // The scene each of storya and storyb holds, by its index in the book.
        val held = intArrayOf(-1, -1)
        // The story paints in the cover's main and second colour; it gets them where the others get accent and deep.
        val tones = storyTones(palette)
        // The line each of the story's line textures holds; for the painted preset, the card in each of its two slots.
        val ring = IntArray(STORY_LINES.size) { -1 }
        val art = PaintArt(context)
        val paintPlan = if (card) null else PaintBook.of(context)?.let { PaintPlan(it, seed, lines, player.duration(), song.title, song.artist) }
        val paint = paintTones(swatches.map { it.rgb })
        val posters = kineticTones(palette)
        val kineticPlan = KineticPlan(lines, seed)
        var words: KineticLine? = null
        val liquidPlan = LiquidPlan(chorusStarts(lines))
        // The liquid preset shows long lines a phrase at a time.
        val phrased = phrases(lines)
        // The tiled floor, laid out for this song, and the stop the camera's floor pictures were made round.
        // The player is read here, on the main thread; only the laying out goes off it.
        val length = player.duration()
        val tilePlan = if (card) null else withContext(Dispatchers.Default) {
            TilePlan(TilePalette.from(swatches.map { it.rgb }, seed), seed, phrased, length, song.title, song.artist)
        }
        var floorAt = -1
        var second = -1L
        var lettering: Lettering? = null
        var shown = -2
        while (true) {
            val position = player.position()
            // The preset says how its words are written; it changes a moment after the song does.
            val now = letteringFor(control.preset)
            val floorPlan = if (now == Lettering.TILE) tilePlan else null
            val sheet = if (now == Lettering.LIQUID || floorPlan != null) phrased else lines
            val found = lyricIndex(sheet, position)
            // The last line goes after a while, as the song's own end would take it.
            val index = if (found == sheet.lastIndex && found >= 0 && position > sheet[found].startMs + LAST_LINE_MS) sheet.size else found
            val line = sheet.getOrNull(index)?.takeIf { it.text.isNotBlank() }
            val story = if (now == Lettering.STORY) plan else null
            val painted = if (now == Lettering.PAINT) paintPlan else null
            if (now != lettering) {
                lettering = now
                shown = -2
                ring.fill(-1)
                words = null
                floorAt = -1
                second = -1
                view.setImage(withContext(Dispatchers.Default) { titleImage(song.title, song.artist, now) })
                if (now.nowPlaying) view.setImage(withContext(Dispatchers.Default) {
                    // The Christmas room has the song on its plaque, the planted tank under its cover.
                    when (now) {
                        Lettering.XMAS -> plaqueImage(context, song.title, song.artist)
                        Lettering.PLANTED -> signImage(song.title, song.artist)
                        else -> infoImage(song.title, song.artist, now)
                    }
                })
            }
            if (now.timed && position / 1000 != second) {
                second = position / 1000
                val total = player.duration()
                view.setImage(withContext(Dispatchers.Default) { timesImage(position, total, song.radio, now) })
            }
            if (index != shown) {
                shown = index
                if (!now.nowPlaying && story == null && painted == null && now != Lettering.KINETIC && floorPlan == null) view.setImage(withContext(Dispatchers.Default) { lyricImage(line?.text.orEmpty(), now) })
            }
            fun clock() = SongClock(
                position, SystemClock.elapsedRealtime(), player.duration(), playing,
                lineStartMs = line?.startMs ?: -1,
                lineEndMs = if (line == null) -1 else sheet.getOrNull(index + 1)?.startMs ?: (line.startMs + LAST_LINE_MS),
                words = line?.let { words(it.text).size } ?: 0,
                accent = when { story != null -> tones[0]; painted != null -> paint[0]; now == Lettering.KINETIC -> posters[0]; else -> accent },
                deep = when { story != null -> tones[1]; painted != null -> paint[1]; now == Lettering.KINETIC -> posters[1]; else -> deep },
                seed = seed,
                ring = ring.copyOf(),
                story = story,
                painted = painted,
                kinetic = if (now == Lettering.KINETIC) kineticPlan else null,
                kineticLine = words,
                liquid = if (now == Lettering.LIQUID) liquidPlan else null,
                tiles = floorPlan,
            )
            if (story != null && book != null) {
                // Each line in its own texture, kept while it may still be on the screen.
                val slot = if (line != null) story.slotOf(index) else -1
                if (slot >= 0 && ring[slot] != index) {
                    val image = withContext(Dispatchers.Default) { lyricImage(line!!.text, now, story.align(index), STORY_LINES[slot]) }
                    // The line that was in this texture goes first: else for a moment the new words show in its place.
                    ring[slot] = -1
                    view.clock = clock()
                    view.setImage(image)
                    ring[slot] = index
                }
                if (!view.hasImage(STORY_ACTORS)) view.setImage(withContext(Dispatchers.Default) { actorsImage(context, book) })
                val wanted = story.slots(position)
                for (slot in 0..1) {
                    val scene = wanted[slot]
                    if (scene >= 0 && scene != held[slot]) {
                        held[slot] = scene
                        view.setImage(withContext(Dispatchers.Default) { sceneImage(context, book, scene, if (slot == 0) STORY_A else STORY_B) })
                    }
                }
            }
            if (now == Lettering.KINETIC) {
                val on = kineticPlan.lineAt(position)
                if (on >= 0 && ring[0] != on) {
                    val (image, halves) = withContext(Dispatchers.Default) { kineticImage(lines[on].text) }
                    // The words before go first: else for a moment the new ones show in their places.
                    ring[0] = -1
                    view.clock = clock()
                    view.setImage(image)
                    words = kineticPlan.line(on, halves)
                    ring[0] = on
                }
            }
            if (floorPlan != null) {
                val on = floorPlan.stopAt(position)
                // The floor round this stop reaches well past the next one.
                if (on != floorAt) {
                    val stop = floorPlan.stops[on]
                    val images = withContext(Dispatchers.Default) { floorPlan.maps(stop.tile.cx, stop.tile.cy) }
                    view.clock = clock()
                    images.forEach(view::setImage)
                    floorAt = on
                }
                // The words here; once the camera is there, the next stop's, so they are on its tile as it comes in.
                val next = on + 1 < floorPlan.stops.size && floorPlan.arrived(on, position)
                for (k in if (next) listOf(on, on + 1) else listOf(on)) {
                    val slot = k % TILE_LINES.size
                    if (ring[slot] == k) continue
                    val image = withContext(Dispatchers.Default) { tileImage(floorPlan.stops[k], now, TILE_LINES[slot]) }
                    ring[slot] = -1
                    view.clock = clock()
                    view.setImage(image)
                    ring[slot] = k
                }
            }
            if (painted != null) {
                // The card on now; then, once it has painted in, the next one into the slot the wipe has left, so it is
                // there the moment its line starts.
                val on = painted.cardAt(position)
                val next = on + 1 < painted.cards.size && position - painted.cards[on].startMs > PREPARE_MS
                for (k in if (next) listOf(on, on + 1) else listOf(on)) {
                    val slot = k % 2
                    if (ring[slot] == k) continue
                    val images = withContext(Dispatchers.Default) { art.draw(painted.cards[k], song.title, song.artist, slot) }
                    ring[slot] = -1
                    view.clock = clock()
                    images.forEach(view::setImage)
                    ring[slot] = k
                }
            }
            view.clock = clock()
            delay(100)
        }
    }
}

/** How long the last lyric line counts as being sung. */
private const val LAST_LINE_MS = 5000L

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
