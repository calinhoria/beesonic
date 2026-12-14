package com.beesonic.tv.viz

import android.content.Context
import com.beesonic.tv.viz.engine.Aquarium
import com.beesonic.tv.viz.engine.Room
import com.beesonic.tv.viz.engine.Scene
import com.beesonic.tv.viz.engine.Textures
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import com.beesonic.tv.playback.AudioTap
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * The MilkDrop engine, projectM, in libbeesonicviz.so (built by tv/native/build.sh). One engine per [MilkdropView], used
 * only on that view's GL thread.
 */
object Milkdrop {
    /** False where the library cannot load, such as on an x86 box: the TV shows the cover instead. */
    val available: Boolean by lazy {
        runCatching { System.loadLibrary("beesonicviz") }.onFailure { Log.w(TAG, "no visualizer: ${it.message}") }.isSuccess
    }

    @JvmStatic external fun nativeCreate(width: Int, height: Int, meshW: Int, meshH: Int, fps: Int): Long
    @JvmStatic external fun nativeDestroy(handle: Long)
    @JvmStatic external fun nativeResize(handle: Long, width: Int, height: Int)
    @JvmStatic external fun nativeRender(handle: Long)
    @JvmStatic external fun nativeSetPresent(handle: Long, present: Boolean)
    @JvmStatic external fun nativeOutputTexture(handle: Long): Int
    @JvmStatic external fun nativeAddPcm(handle: Long, pcm: FloatArray, frames: Int)
    @JvmStatic external fun nativeLoad(handle: Long, text: String): Boolean
    /** Song image [name] for presets' sampler_<name>: RGBA rows from the top, in a direct buffer. Keep one size per name. */
    @JvmStatic external fun nativeSetTexture(handle: Long, name: String, width: Int, height: Int, rgba: java.nio.ByteBuffer)
    /** Song values for presets, song1 to song16. */
    @JvmStatic external fun nativeSetVars(handle: Long, values: FloatArray, count: Int)
}

/**
 * The settings that keep a TV box smooth: a 960x540 picture the display hardware scales to the screen for free, the
 * classic 32x24 mesh, 30 frames a second (our own scenes more), and cuts instead of blends between presets.
 */
object VizConfig {
    const val LONG_SIDE = 960
    const val MESH_W = 32
    const val MESH_H = 24
    /** MilkDrop presets; the app's own scenes (viz/engine) are drawn at every refresh of the screen. */
    const val FPS = 30
    /** A new preset this often, and at every new song. */
    const val PRESET_SECONDS = 45
    /** How long the sound takes from the tap to the speakers (the output's buffer): the picture waits as long. */
    const val LATENCY_MS = 150
    /** The newest frames handed over at each frame; projectM keeps only its last 576 or so. */
    const val PCM_FRAMES = 1024
    /** Where its values go among the song values (song17 on: the story preset's, free while another preset shows). */
    const val PULSE_AT = 16
    /** Broken presets skipped in a row before giving up for this change. */
    const val TRIES = 20
}

/** The long side of Bee Nation's surface: its sea is drawn smaller, the emblem and rings over it at this. */
const val SUNSET_SURFACE = 1280

/** The long side [preset] is drawn with: less for one the TV cannot keep up with. */
fun longSideFor(preset: String) = if (preset == "BeeSonic - Water" || preset == SUNSET_PRESET) 768 else VizConfig.LONG_SIDE

/**
 * How fine the picture is drawn, by the name the settings keep: [scale] times the sides the presets are set to, never
 * more than the screen's. Finer costs frames.
 */
enum class VizQuality(val key: String, val scale: Float, val label: String) {
    LOW("low", 2f / 3, "Low"),
    NORMAL("normal", 1f, "Normal"),
    HIGH("high", 4f / 3, "High"),
    FULL("full", 2f, "Full");

    fun side(longSide: Int) = (longSide * scale).roundToInt()

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: NORMAL
    }
}

/** The size the engine draws at for a view of [w]x[h]: its shape, with the long side at most [VizConfig.LONG_SIDE]. */
fun renderSize(w: Int, h: Int, longSide: Int = VizConfig.LONG_SIDE): Pair<Int, Int> {
    if (w <= 0 || h <= 0) return 0 to 0
    val scale = minOf(1f, longSide.toFloat() / maxOf(w, h))
    return (w * scale).roundToInt().coerceAtLeast(2) to (h * scale).roundToInt().coerceAtLeast(2)
}

/** Every preset once, in a random order, before any comes again; never the same one twice in a row. */
class PresetBag(private val size: Int, private val random: Random = Random.Default) {
    private val order = ArrayList<Int>()
    private val played = ArrayList<Int>()
    private var last = -1

    fun next(): Int {
        if (size <= 0) return -1
        if (order.isEmpty()) {
            order.addAll((0 until size).shuffled(random))
            if (size > 1 && order.last() == last) order.add(0, order.removeAt(order.lastIndex))
        }
        last = order.removeAt(order.lastIndex)
        played.add(last)
        return last
    }

    /** The one before the current, for going back with the remote; the current one when there is none. */
    fun previous(): Int {
        if (played.size >= 2) {
            val current = played.removeAt(played.lastIndex)
            order.add(current)
            last = played.last()
        }
        return last
    }
}

/** The folder of the presets made from the song playing: its cover, title and lyrics. */
const val SONG_FOLDER = "milkdrop-song"

/** The folder of the "Now playing" presets: the song's cover and details with a classic visualization. */
const val NOW_FOLDER = "milkdrop-now"

/**
 * The preset packs, by the name the settings keep: their folders in the app's assets, taken in turn, and what the
 * settings call them.
 */
enum class PresetPack(val key: String, val folders: List<String>, val label: String) {
    CLASSIC("classic", listOf("milkdrop"), "Classic (124)"),
    FULL("full", listOf("milkdrop-full"), "Full (277)"),
    /** Made from the song playing, like a lyric video: its cover, title and timed lyrics. */
    SONG("song", listOf(SONG_FOLDER), "Lyric videos"),
    NOW("now", listOf(NOW_FOLDER), "Now playing");

    /** It shows the song's cover, title and lyrics, so they have to be made for it. */
    val usesSong: Boolean get() = SONG_FOLDER in folders || NOW_FOLDER in folders

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: CLASSIC
    }
}

/** What a preset is made of: a MilkDrop file, or the name of one of our own engine's scenes (viz/engine). */
private fun isPreset(file: String) = file.endsWith(".milk", ignoreCase = true) || file.endsWith(SCENE_FILE)

/** A scene's file says which it is: "scene:aquarium". */
private const val SCENE_FILE = ".scene"
private const val SCENE_MARK = "scene:"

/** The preset files of a folder, read once: names and contents (half a megabyte for the classic pack, 2.8 for the full one). */
object Presets {
    private val loaded = HashMap<String, List<Pair<String, String>>>()

    fun of(context: Context, folder: String): List<Pair<String, String>> = synchronized(this) {
        loaded.getOrPut(folder) {
            runCatching {
                val assets = context.assets
                assets.list(folder).orEmpty().filter(::isPreset).sorted().map { file ->
                    file.substringBeforeLast('.') to assets.open("$folder/$file").use { String(it.readBytes()) }
                }
            }.getOrElse { Log.w(TAG, "presets: ${it.message}"); emptyList() }
        }
    }
}

/** Which preset comes with a new song, by the name the settings keep. */
enum class PresetOrder(val key: String, val label: String) {
    SEQUENCE("order", "In order"),
    PACK("pack", "Random from the pack"),
    ALL("all", "Random from all packs"),
    FAVORITES("favorites", "Random from favorites"),
    ONE("one", "Only the chosen preset");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: PACK
    }
}

/** The presets made from the song playing: they stay as long as it does, and have its details on the screen. */
fun songPresetNames(context: Context): Set<String> = (presetNames(context, PresetPack.SONG) + presetNames(context, PresetPack.NOW)).toSet()

/** What the visualizer is to play. */
data class VizPlan(
    val pack: PresetPack = PresetPack.CLASSIC,
    val order: PresetOrder = PresetOrder.PACK,
    /** The preset kept to when [order] is [PresetOrder.ONE], by name. */
    val preset: String = "",
    /** The starred presets, by name, when [order] is [PresetOrder.FAVORITES]. */
    val favorites: Set<String> = emptySet(),
) {
    /** The folders it may play from. */
    val folders: List<String>
        get() = if (order == PresetOrder.ALL || order == PresetOrder.FAVORITES) PresetPack.entries.flatMap { it.folders }.distinct() else pack.folders

    /** It may show a lyric video ([songPresets]), so the song's images have to be made. */
    fun usesSong(songPresets: Collection<String>): Boolean =
        pack.usesSong || order == PresetOrder.ALL || order == PresetOrder.FAVORITES && favorites.any { it in songPresets }

    /**
     * The groups the next preset is picked from, of [all] the presets by folder: the folders in turn; in order, the
     * pack as one list; of favorites, those there are (with none, the pack's).
     */
    fun <T> groups(all: (String) -> List<T>, name: (T) -> String): List<List<T>> {
        val starred = if (order == PresetOrder.FAVORITES) folders.flatMap(all).filter { name(it) in favorites }.distinctBy(name) else emptyList()
        return when {
            starred.isNotEmpty() -> listOf(starred)
            order == PresetOrder.FAVORITES -> pack.folders.map(all)
            order == PresetOrder.SEQUENCE -> listOf(pack.folders.flatMap(all))
            else -> folders.map(all)
        }
    }
}

/** The names of [pack]'s presets, without reading them. */
fun presetNames(context: Context, pack: PresetPack): List<String> = pack.folders.flatMap { folder ->
    runCatching { context.assets.list(folder).orEmpty().filter(::isPreset).sorted() }
        .getOrDefault(emptyList()).map { it.substringBeforeLast('.') }
}

/**
 * Which preset comes next when a pack has several folders: the folders in turn, each one's presets from its own
 * [PresetBag]. A folder with nothing in it is passed over.
 */
class PresetRotation(private val sizes: List<Int>, random: Random = Random.Default, private val inOrder: Boolean = false) {
    private val bags = sizes.map { PresetBag(it, random) }
    private val usable = sizes.indices.filter { sizes[it] > 0 }
    private var turn = 0
    private val shown = ArrayList<Pair<Int, Int>>()

    /** The folder and the preset in it; null when the pack is empty. */
    fun next(): Pair<Int, Int>? {
        if (usable.isEmpty()) return null
        if (inOrder) return step(1)
        val folder = usable[turn % usable.size]
        turn++
        return (folder to bags[folder].next()).also { shown.add(it) }
    }

    /** The one shown before the current; the current one when there is none. */
    fun previous(): Pair<Int, Int>? {
        if (inOrder) return step(-1)
        if (shown.size >= 2) {
            shown.removeAt(shown.lastIndex)
            turn = maxOf(0, turn - 1)
        }
        return shown.lastOrNull()
    }

    /** [at] was asked for by name: it counts as the one showing, and in order goes on from it. */
    fun jump(at: Pair<Int, Int>) { shown.add(at) }

    /** The next or the one before in the first folder that has any, round at the ends. */
    private fun step(by: Int): Pair<Int, Int>? {
        val folder = usable.firstOrNull() ?: return null
        val last = shown.lastOrNull()?.second
        val index = if (last == null) { if (by > 0) 0 else sizes[folder] - 1 } else Math.floorMod(last + by, sizes[folder])
        return (folder to index).also { shown.clear(); shown.add(it) }
    }
}

/**
 * The visualizer's surface. It draws at [renderSize] and the display scales it up; frames are asked for at
 * [VizConfig.FPS] by the display's clock, or at every refresh for one of our own scenes, not drawn continuously. Every new GL context gets a new engine: the old one's
 * GL objects went with the old context.
 */
/** The cycle time as the settings keep it: seconds, or one of these three. [CYCLE_OFF]: never by itself, not even with a new song. */
const val CYCLE_OFF = -2
const val CYCLE_AUTO = -1
const val CYCLE_SONG = 0

/**
 * After how many seconds [preset] gives way to the next, with [cycle] set; 0 when it stays for the song. Left to itself
 * ([CYCLE_AUTO]) a lyric video stays and the others change every [VizConfig.PRESET_SECONDS].
 */
fun secondsFor(preset: String, cycle: Int, songPresets: Collection<String>): Int =
    if (cycle == CYCLE_OFF) 0 else if (cycle != CYCLE_AUTO) cycle else if (preset in songPresets) 0 else VizConfig.PRESET_SECONDS

/** Where the scrolling words' values go among the song values (song17 on), for a "Now playing" preset. */
private const val SCROLL_AT = 16

class MilkdropView(
    context: Context,
    /** The sound being heard; read on the GL thread. */
    private val tap: () -> AudioTap,
    plan: VizPlan,
    /** The preset now showing, by name, on the main thread. */
    /** Set again when what the view plays is changed. */
    var onPreset: (String) -> Unit,
    /** Each second, on the main thread: frames drawn in it, and milliseconds of work for each. */
    var onStats: (fps: Float, ms: Float) -> Unit = { _, _ -> },
    /** A preset to begin with, by name; else the next by [plan]. */
    start: String? = null,
) : GLSurfaceView(context) {
    /** Set from the main thread (the player can only be asked there). False while paused: projectM then hears silence. */
    @Volatile var playing = false
    /** The song as presets see it (song1 to song16), set on the main thread; null until there is one. */
    @Volatile var clock: SongClock? = null
    /** The lyric videos, which change only with the song. */
    private val songPresets = songPresetNames(context)
    private val nowPresets = presetNames(context, PresetPack.NOW).toSet()
    private val appContext = context.applicationContext
    /** How fine it draws; set on the main thread. */
    @Volatile var quality = VizQuality.NORMAL
        set(value) {
            if (field == value) return
            field = value
            fit()
            // The surface may keep its size (a small view) while what the engine draws at does not.
            queueEvent { renderer.resize() }
        }
    /** How long a preset stays: see [secondsFor]. */
    @Volatile var cycle = CYCLE_AUTO
    /** The preset showing, on the main thread. */
    var shown = ""
        private set
    /** What it was last told to play, on the main thread. */
    var plan: VizPlan = plan
        private set
    // The rest of this is the GL thread's: what the next preset is picked from, and where the one kept to is in it.
    private var picking: VizPlan = plan
    private var start: String? = start
    private var folders = plan.groups({ Presets.of(appContext, it) }, { it.first })
    private var rotation = PresetRotation(folders.map { it.size }, inOrder = plan.order == PresetOrder.SEQUENCE)
    private var kept: Pair<Int, Int>? = keptIn(plan)

    private fun keptIn(plan: VizPlan) = plan.preset.takeIf { plan.order == PresetOrder.ONE }?.let(::find)

    /**
     * Plays by [next] from now on, beginning with [first] when it names one. The view stays as it is: a new surface put
     * where the old one was is never made by the system, and the screen stays black.
     */
    fun change(next: VizPlan, first: String? = null) {
        plan = next
        queueEvent {
            picking = next
            start = first
            folders = next.groups({ Presets.of(appContext, it) }, { it.first })
            rotation = PresetRotation(folders.map { it.size }, inOrder = next.order == PresetOrder.SEQUENCE)
            kept = keptIn(next)
            renderer.begin()
        }
    }

    /** Where the preset [name] is among those picked from. */
    private fun find(name: String): Pair<Int, Int>? = folders.withIndex().firstNotNullOfOrNull { (folder, presets) ->
        presets.indexOfFirst { it.first == name }.takeIf { it >= 0 }?.let { folder to it }
    }

    /** Shows the preset [name] now, from any pack. */
    fun play(name: String) = queueEvent { renderer.play(name) }
    /** The song images the engine has, by name; sent again to each new engine. */
    private val images = java.util.concurrent.ConcurrentHashMap<String, SongImage>()
    private val renderer = Renderer()
    private var running = false
    private var lastFrame = 0L
    /** One of our own scenes is showing: set on the GL thread. */
    @Volatile private var everyFrame = false

    private val ticker = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!running) return
            if (everyFrame || now - lastFrame >= FRAME_NS) {
                lastFrame = now
                requestRender()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(::chooseConfig)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    /** The surface at the size the preset showing is drawn at; the screen stretches it. The same surface, resized. */
    private fun fit() {
        // Bee Nation's surface is bigger than its sea: the emblem and rings are drawn sharp over it (Emblem.kt).
        val (rw, rh) = renderSize(width, height, quality.side(if (shown == SUNSET_PRESET) SUNSET_SURFACE else longSideFor(shown)))
        if (rw > 0) holder.setFixedSize(rw, rh)
    }

    /** Starts drawing; the view's owner calls it when the screen shows. */
    fun start() {
        if (running) return
        onResume()
        running = true
        lastFrame = 0
        Choreographer.getInstance().postFrameCallback(ticker)
    }

    fun stop() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(ticker)
        onPause()
    }

    fun nextPreset() = queueEvent { renderer.show(rotation.next()) }

    fun previousPreset() = queueEvent { renderer.show(rotation.previous()) }

    fun songChanged() = queueEvent { renderer.songChanged() }

    /** Whether the image [name] has been given, and not as a blank. */
    fun hasImage(name: String) = images[name]?.blank == false

    /** Gives presets a new song image (sampler_<name>); a loaded preset shows it from the next frame. */
    fun setImage(image: SongImage) {
        // The line before must be there when a preset loads, or the preset gets projectM's placeholder in its place,
        // which shows as a box while a line fades: a blank one until there is a line before.
        if (image.name == LYRIC && !images.containsKey(LYRIC_OLD)) {
            val blank = java.nio.ByteBuffer.allocateDirect(image.width * image.height * 4).order(java.nio.ByteOrder.nativeOrder())
            SongImage(LYRIC_OLD, image.width, image.height, blank, blank = true).let { images[it.name] = it; queueEvent { renderer.upload(it) } }
        }
        images[image.name] = image
        queueEvent { renderer.change(image) }
    }

    /**
     * For good. The engine is freed on the GL thread while its context is still there: queued before the pause, which
     * GLSurfaceView runs first.
     */
    fun release() {
        destroyAndWait()
        stop()
    }

    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(ticker)
        // Before the GL thread is told to exit: one that is exiting drops what is queued.
        destroyAndWait()
        super.onDetachedFromWindow()
    }

    /** Once only: after a detach the GL thread is gone, and a second wait would only stall the screen. */
    private var destroyed = false

    private fun destroyAndWait() {
        if (destroyed) return
        destroyed = true
        val done = java.util.concurrent.CountDownLatch(1)
        queueEvent { renderer.destroy(); done.countDown() }
        done.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private inner class Renderer : GLSurfaceView.Renderer {
        private var engine = 0L
        private val pcm = FloatArray(VizConfig.PCM_FRAMES * 2)
        private var width = 0
        private var height = 0
        /** What the engine draws at: the surface's size, or less for Bee Nation. */
        private var drawnW = 0
        private var drawnH = 0
        private var circle = CircleLayer(appContext)
        /** Whether [circle] draws the screen, from the preset's texture. */
        private var foreground = false
        private var shownAt = 0L
        private val vars = FloatArray(SONG_VARS)
        // Bee Nation's circle: a longer stretch of the sound, and what it makes of it.
        private val pulse = Pulse()
        private val specks = Specks()
        private val window = FloatArray(PULSE_FRAMES * 2)
        // The "Now playing" presets' picture of the sound, made and given at each frame.
        private val sound = NowSound()
        private val heardWindow = FloatArray(SOUND_FRAMES * 2)
        private val soundPixels = java.nio.ByteBuffer.allocateDirect(SOUND_W * SOUND_H * 4).order(java.nio.ByteOrder.nativeOrder())
        private val smooth = SmoothPosition()
        // Health: on the screen each second when asked for, in the log every ten.
        private var frames = 0
        private var fed = 0
        private var busyNs = 0L
        private var since = 0L
        private var secondFrames = 0
        private var secondNs = 0L
        private var second = 0L

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            // A new context has no objects yet, so freeing the old engine here deletes nothing of the new one.
            destroy()
            drawnW = maxOf(width, 2)
            drawnH = maxOf(height, 2)
            circle = CircleLayer(appContext)
            // The context's textures and shaders went with it: the scenes are made again.
            textures = Textures(images)
            scene?.release(lost = true)
            scene = null
            sceneKind = null
            engine = Milkdrop.nativeCreate(drawnW, drawnH, VizConfig.MESH_W, VizConfig.MESH_H, VizConfig.FPS)
            if (engine == 0L) Log.w(TAG, "the engine did not start")
            // Before any preset: a preset finds its images when it loads, and keeps what it found.
            images.values.forEach(::upload)
            lyricNow = images[LYRIC]
            begin()
        }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
            width = w
            height = h
            resize()
        }

        fun resize() {
            val (w, h) = if (showing == SUNSET_PRESET) renderSize(width, height, quality.side(longSideFor(showing))) else width to height
            if (engine == 0L || w <= 0 || h <= 0 || (w == drawnW && h == drawnH)) return
            drawnW = w
            drawnH = h
            Milkdrop.nativeResize(engine, w, h)
        }

        /** Bee Nation's sea with everything that goes over it, on the screen. */
        private fun drawCircle() {
            // js.nation's size (480 to 600 of 1080), times CIRCLE_SCALE.
            val grow = (vars[11] / 1.4f).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
            val at = VizConfig.PULSE_AT
            val radius = (0.2222f + 0.0556f * vars[at]) * grow * CIRCLE_SCALE
            circle.draw(Milkdrop.nativeOutputTexture(engine), width, height, specks,
                width / 2f + vars[at + 1] * height, (SPECKS_Y + vars[at + 2]) * height, radius * height,
                pulse.image, RING_REACH * grow * CIRCLE_SCALE * height, pulse.tallest)
        }

        override fun onDrawFrame(gl: GL10?) {
            if (engine == 0L) return
            val began = System.nanoTime()
            val every = secondsFor(showing, cycle, songPresets)
            if (kept == null && every > 0 && SystemClock.elapsedRealtime() - shownAt > every * 1000L) show(rotation.next())
            scene?.let {
                // Seconds in a float lose their fine steps after hours: the clock starts again now and then.
                val now = System.nanoTime()
                if (now - sceneSince > SCENE_CLOCK_NS) sceneSince = now
                it.draw(width, height, (now - sceneSince) / 1e9f)
                return counted(began)
            }
            clock?.let {
                songVars(it, SystemClock.elapsedRealtime(), vars, lyricFade, smooth)
                if (showing in nowPresets) {
                    val since = SystemClock.elapsedRealtime() - scrollFrom
                    for (row in periods.indices) {
                        vars[SCROLL_AT + row] = scrollOffset(since, periods[row])
                        vars[SCROLL_AT + periods.size + row] = periods[row]
                    }
                }
                if (showing == SUNSET_PRESET) {
                    // The newest sound there is: the analyser's long window then has its middle close to what is heard.
                    val heard = if (playing) tap().latest(window, PULSE_FRAMES, 0) else 0
                    pulse.update(window, heard, SystemClock.elapsedRealtime(), vars, VizConfig.PULSE_AT)
                    specks.update(vars[VizConfig.PULSE_AT], SystemClock.elapsedRealtime())
                }
                Milkdrop.nativeSetVars(engine, vars, vars.size)
            }
            if (showing in nowPresets && listens) {
                // The middle of the window is about what is being heard.
                val heard = if (playing) tap().latest(heardWindow, SOUND_FRAMES, VizConfig.LATENCY_MS - 20) else 0
                sound.update(heardWindow, heard, tap().sampleRate, SystemClock.elapsedRealtime())
                soundPixels.clear()
                soundPixels.put(sound.bytes).rewind()
                Milkdrop.nativeSetTexture(engine, SOUND, SOUND_W, SOUND_H, soundPixels)
            }
            val count = if (playing) tap().latest(pcm, VizConfig.PCM_FRAMES, VizConfig.LATENCY_MS) else 0
            if (count > 0) {
                Milkdrop.nativeAddPcm(engine, pcm, count)
                fed++
            } else {
                // Silence, so a paused song does not keep the picture dancing.
                pcm.fill(0f, 0, 2 * 64)
                Milkdrop.nativeAddPcm(engine, pcm, 64)
            }
            Milkdrop.nativeRender(engine)
            if (foreground) drawCircle()
            counted(began)
        }

        /** Keeps the frame rate's counts. */
        private fun counted(began: Long) {
            val spent = System.nanoTime() - began
            frames++
            busyNs += spent
            secondFrames++
            secondNs += spent
            val now = SystemClock.elapsedRealtime()
            if (since == 0L) since = now
            if (second == 0L) second = now
            if (now - second >= 1000) {
                val fps = secondFrames * 1000f / (now - second)
                val ms = secondNs / 1e6f / secondFrames
                post { onStats(fps, ms) }
                secondFrames = 0; secondNs = 0; second = now
            }
            if (now - since >= 10_000) {
                Log.i(TAG, "%.1f fps, %.1f ms a frame, code %.1f ms of it, sound in %d%% of frames, %dx%d, %s".format(
                    frames * 1000f / (now - since), (now - since).toFloat() / frames.coerceAtLeast(1), busyNs / 1e6f / frames.coerceAtLeast(1), fed * 100 / frames.coerceAtLeast(1), drawnW, drawnH, showing))
                frames = 0; fed = 0; busyNs = 0; since = now
            }
        }

        /** A new preset for a new song; the one kept to is left running. */
        fun songChanged() {
            // A long-kept scene's clock starts again with a new song, where a jump is not seen.
            if (scene != null && System.nanoTime() - sceneSince > SCENE_CLOCK_NS / 8) sceneSince = System.nanoTime()
            if (cycle == CYCLE_OFF && showing.isNotEmpty()) return
            val keep = kept ?: return show(rotation.next())
            if (folders[keep.first][keep.second].first != showing) show(keep)
        }

        /** The first preset of what is to be played. */
        fun begin() {
            val first = start?.takeIf { picking.order != PresetOrder.ONE }
            if (first != null) play(first) else show(kept ?: rotation.next())
        }

        fun play(name: String) {
            if (engine == 0L) return
            val at = find(name)
            if (at != null) { rotation.jump(at); show(at); return }
            val preset = PresetPack.entries.flatMap { it.folders }.asSequence()
                .flatMap { Presets.of(appContext, it).asSequence() }.firstOrNull { it.first == name } ?: return
            load(preset.first, preset.second)
        }

        private fun load(name: String, text: String): Boolean {
            showing = name
            val lettering = letteringFor(name)
            listens = lettering.readsSound
            // Before the load: a preset finds its images then, and keeps what it found.
            sceneArt(lettering)
            // A preset coming up shows the start of the words first.
            scrollFrom = SystemClock.elapsedRealtime()
            val kind = if (text.startsWith(SCENE_MARK)) text.removePrefix(SCENE_MARK).trim() else null
            // A scene gives back its pictures and buffers when anything else comes.
            if (sceneKind != null && sceneKind != kind) {
                scene?.release(lost = false)
                scene = null
                sceneKind = null
            }
            everyFrame = false
            val own = kind?.let { sceneNamed(it) ?: return false }
            scene = own
            everyFrame = own != null
            resize()
            // Without its foreground (a shader refused), Bee Nation is still shown: projectM's own way.
            foreground = name == SUNSET_PRESET && circle.ready()
            if (own == null) {
                Milkdrop.nativeSetPresent(engine, !foreground)
                if (!Milkdrop.nativeLoad(engine, text)) return false
            } else sceneSince = System.nanoTime()
            shownAt = SystemClock.elapsedRealtime()
            post { shown = name; fit(); onPreset(name) }
            return true
        }

        private lateinit var textures: Textures
        /** The scene showing in place of a MilkDrop preset, which kind, and since when (System.nanoTime). */
        private var scene: Scene? = null
        private var sceneKind: String? = null
        private var sceneSince = 0L

        private fun sceneNamed(kind: String): Scene? {
            if (kind == sceneKind) scene?.let { return it }
            return runCatching {
                when (kind) {
                    "aquarium" -> Aquarium(appContext, textures)
                    "room" -> Room(appContext, textures,
                        { out, frames -> if (playing) tap().latest(out, frames, VizConfig.LATENCY_MS - 20) else 0 }, { tap().sampleRate })
                    else -> null
                }
            }.onFailure { Log.w(TAG, "scene $kind: ${it.message}") }.getOrNull()?.also { sceneKind = kind }
        }

        /** Shows the preset [at] (folder, index), or the next working one when it is broken. */
        fun show(at: Pair<Int, Int>?) {
            if (engine == 0L) return
            var pick = at
            repeat(VizConfig.TRIES) {
                val (folder, index) = pick ?: return
                val (name, text) = folders[folder][index]
                if (load(name, text)) return
                pick = rotation.next()
            }
            shownAt = SystemClock.elapsedRealtime()
        }

        /** The line image showing now; when a new one comes, it becomes the old one, fading out as the new fades in. */
        private var lyricNow: SongImage? = null
        /** The preset's name, for the log. */
        private var showing = ""
        /** Whether the preset showing reads songsound. */
        private var listens = true
        private var lyricFade = LyricFade.NONE
        // The "Now playing" words that scroll: the loops of the title and the artist, and since when.
        private val periods = FloatArray(2)
        private var scrollFrom = 0L

        fun change(image: SongImage) {
            image.periods?.let {
                it.copyInto(periods)
                scrollFrom = SystemClock.elapsedRealtime()
            }
            if (image.name == LYRIC) {
                val before = lyricNow
                if (before != null) {
                    val old = SongImage(LYRIC_OLD, before.width, before.height, before.pixels, before.blank)
                    images[LYRIC_OLD] = old
                    upload(old)
                }
                lyricNow = image
                lyricFade = LyricFade(SystemClock.elapsedRealtime(), !image.blank, before != null && !before.blank)
            }
            upload(image)
        }

        /** A painted preset's pictures: large, so made only once it is wanted, and off the screen's thread. */
        private fun sceneArt(lettering: Lettering) {
            val backdrop = backdropOf(lettering) ?: return
            if (images.containsKey(backdrop)) return
            sceneImages(appContext, lettering)
                // The song's plaque or slate may already be there: it stays.
                .forEach { if (images.putIfAbsent(it.name, it) == null) upload(it) }
        }

        fun upload(image: SongImage) {
            if (engine != 0L) Milkdrop.nativeSetTexture(engine, image.name, image.width, image.height, image.pixels)
        }

        fun destroy() {
            if (engine != 0L) Milkdrop.nativeDestroy(engine)
            engine = 0
        }
    }

}

private const val TAG = "BeeSonicViz"

/**
 * The screen's format: 8 bits a colour and no alpha, as projectM wants; with depth and 4 samples a pixel where the TV
 * has them, which the app's own scenes draw into directly (a tiled chip smooths edges at little cost), else less.
 */
private fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
    fun value(config: EGLConfig, what: Int) = IntArray(1).also { egl.eglGetConfigAttrib(display, config, what, it) }[0]
    fun pick(depth: Int, samples: Int, es: Int): EGLConfig? {
        val wanted = mutableListOf(
            EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8,
            EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_DEPTH_SIZE, depth,
            EGL10.EGL_RENDERABLE_TYPE, es,
        )
        if (samples > 0) wanted += listOf(EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, samples)
        wanted += EGL10.EGL_NONE
        val count = IntArray(1)
        if (!egl.eglChooseConfig(display, wanted.toIntArray(), null, 0, count) || count[0] == 0) return null
        val configs = arrayOfNulls<EGLConfig>(count[0])
        egl.eglChooseConfig(display, wanted.toIntArray(), configs, count[0], count)
        return configs.filterNotNull().firstOrNull {
            value(it, EGL10.EGL_ALPHA_SIZE) == 0 && value(it, EGL10.EGL_RED_SIZE) == 8 &&
                value(it, EGL10.EGL_GREEN_SIZE) == 8 && value(it, EGL10.EGL_BLUE_SIZE) == 8
        }
    }
    // OpenGL ES 3, and 2 (whose formats an ES 3 context also takes on some drivers).
    for (es in intArrayOf(0x40, 4)) {
        (pick(16, 4, es) ?: pick(16, 0, es) ?: pick(0, 0, es))?.let { return it }
    }
    throw IllegalArgumentException("no 8-bit screen format")
}
private const val FRAME_NS = 1_000_000_000L / VizConfig.FPS - 2_000_000L
/** Four hours: a float of seconds still has steps under a millisecond. */
private const val SCENE_CLOCK_NS = 4 * 3600 * 1_000_000_000L
