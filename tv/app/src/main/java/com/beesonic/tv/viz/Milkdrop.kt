package com.beesonic.tv.viz

import android.content.Context
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import com.beesonic.tv.playback.AudioTap
import javax.microedition.khronos.egl.EGLConfig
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
    @JvmStatic external fun nativeAddPcm(handle: Long, pcm: FloatArray, frames: Int)
    @JvmStatic external fun nativeLoad(handle: Long, text: String): Boolean
    /** Song image [name] for presets' sampler_<name>: RGBA rows from the top, in a direct buffer. Keep one size per name. */
    @JvmStatic external fun nativeSetTexture(handle: Long, name: String, width: Int, height: Int, rgba: java.nio.ByteBuffer)
    /** Song values for presets, song1 to song16. */
    @JvmStatic external fun nativeSetVars(handle: Long, values: FloatArray, count: Int)
}

/**
 * The settings that keep a TV box smooth: a 960x540 picture the display hardware scales to the screen for free, the
 * classic 32x24 mesh, 30 frames a second, and cuts instead of blends between presets.
 */
object VizConfig {
    const val LONG_SIDE = 960
    const val MESH_W = 32
    const val MESH_H = 24
    const val FPS = 30
    /** A new preset this often, and at every new song. */
    const val PRESET_SECONDS = 45
    /** How long the sound takes from the tap to the speakers (the output's buffer): the picture waits as long. */
    const val LATENCY_MS = 150
    /** The newest frames handed over at each frame; projectM keeps only its last 576 or so. */
    const val PCM_FRAMES = 1024
    /** Broken presets skipped in a row before giving up for this change. */
    const val TRIES = 20
}

/** The size the engine draws at for a view of [w]x[h]: its shape, with the long side at most [VizConfig.LONG_SIDE]. */
fun renderSize(w: Int, h: Int): Pair<Int, Int> {
    if (w <= 0 || h <= 0) return 0 to 0
    val scale = minOf(1f, VizConfig.LONG_SIDE.toFloat() / maxOf(w, h))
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

/**
 * The preset packs, by the name the settings keep: their folders in the app's assets, taken in turn, and what the
 * settings call them.
 */
enum class PresetPack(val key: String, val folders: List<String>, val label: String) {
    CLASSIC("classic", listOf("milkdrop"), "Classic (124)"),
    FULL("full", listOf("milkdrop-full"), "Full (277)"),
    /** Made from the song playing, like a lyric video: its cover, title and timed lyrics. */
    SONG("song", listOf(SONG_FOLDER), "Lyric videos");

    /** It shows the song's cover, title and lyrics, so they have to be made for it. */
    val usesSong: Boolean get() = SONG_FOLDER in folders

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: CLASSIC
    }
}

/** The .milk files of a folder, read once: names and contents (half a megabyte for the classic pack, 2.8 for the full one). */
object Presets {
    private val loaded = HashMap<String, List<Pair<String, String>>>()

    fun of(context: Context, folder: String): List<Pair<String, String>> = synchronized(this) {
        loaded.getOrPut(folder) {
            runCatching {
                val assets = context.assets
                assets.list(folder).orEmpty().filter { it.endsWith(".milk", ignoreCase = true) }.sorted().map { file ->
                    file.removeSuffix(".milk") to assets.open("$folder/$file").use { String(it.readBytes()) }
                }
            }.getOrElse { Log.w(TAG, "presets: ${it.message}"); emptyList() }
        }
    }
}

/**
 * Which preset comes next when a pack has several folders: the folders in turn, each one's presets from its own
 * [PresetBag]. A folder with nothing in it is passed over.
 */
class PresetRotation(sizes: List<Int>, random: Random = Random.Default) {
    private val bags = sizes.map { PresetBag(it, random) }
    private val usable = sizes.indices.filter { sizes[it] > 0 }
    private var turn = 0
    private val shown = ArrayList<Pair<Int, Int>>()

    /** The folder and the preset in it; null when the pack is empty. */
    fun next(): Pair<Int, Int>? {
        if (usable.isEmpty()) return null
        val folder = usable[turn % usable.size]
        turn++
        return (folder to bags[folder].next()).also { shown.add(it) }
    }

    /** The one shown before the current; the current one when there is none. */
    fun previous(): Pair<Int, Int>? {
        if (shown.size >= 2) {
            shown.removeAt(shown.lastIndex)
            turn = maxOf(0, turn - 1)
        }
        return shown.lastOrNull()
    }
}

/**
 * The visualizer's surface. It draws at [renderSize] and the display scales it up; frames are asked for at
 * [VizConfig.FPS] by the display's clock, not drawn continuously. Every new GL context gets a new engine: the old one's
 * GL objects went with the old context.
 */
/** Whether [pack]'s preset changes every [VizConfig.PRESET_SECONDS] too, not only with the song. */
fun switchesOnTimer(pack: PresetPack) = !pack.usesSong

class MilkdropView(
    context: Context,
    /** The sound being heard; read on the GL thread. */
    private val tap: () -> AudioTap,
    pack: PresetPack,
    /** The preset now showing, by name, on the main thread. */
    private val onPreset: (String) -> Unit,
    /** Each second, on the main thread: frames drawn in it, and milliseconds of work for each. */
    private val onStats: (fps: Float, ms: Float) -> Unit = { _, _ -> },
) : GLSurfaceView(context) {
    /** Set from the main thread (the player can only be asked there). False while paused: projectM then hears silence. */
    @Volatile var playing = false
    /** The song as presets see it (song1 to song16), set on the main thread; null until there is one. */
    @Volatile var clock: SongClock? = null
    /** Lyric videos change only with the song; the others also every [VizConfig.PRESET_SECONDS]. */
    private val onTimer = switchesOnTimer(pack)
    private val folders = pack.folders.map { Presets.of(context, it) }
    private val rotation = PresetRotation(folders.map { it.size })
    /** The song images the engine has, by name; sent again to each new engine. */
    private val images = java.util.concurrent.ConcurrentHashMap<String, SongImage>()
    private val renderer = Renderer()
    private var running = false
    private var lastFrame = 0L

    private val ticker = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!running) return
            if (now - lastFrame >= FRAME_NS) {
                lastFrame = now
                requestRender()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val (rw, rh) = renderSize(w, h)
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
        private var shownAt = 0L
        private val vars = FloatArray(SONG_VARS)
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
            engine = Milkdrop.nativeCreate(maxOf(width, 2), maxOf(height, 2), VizConfig.MESH_W, VizConfig.MESH_H, VizConfig.FPS)
            if (engine == 0L) Log.w(TAG, "the engine did not start")
            // Before any preset: a preset finds its images when it loads, and keeps what it found.
            images.values.forEach(::upload)
            lyricNow = images[LYRIC]
            show(rotation.next())
        }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
            width = w
            height = h
            if (engine != 0L) Milkdrop.nativeResize(engine, w, h)
        }

        override fun onDrawFrame(gl: GL10?) {
            if (engine == 0L) return
            val began = System.nanoTime()
            if (onTimer && SystemClock.elapsedRealtime() - shownAt > VizConfig.PRESET_SECONDS * 1000L) show(rotation.next())
            clock?.let {
                songVars(it, SystemClock.elapsedRealtime(), vars, lyricFade, smooth)
                Milkdrop.nativeSetVars(engine, vars, vars.size)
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
                Log.i(TAG, "%.1f fps, %.1f ms a frame, sound in %d%% of frames, %dx%d, %s".format(
                    frames * 1000f / (now - since), busyNs / 1e6f / frames.coerceAtLeast(1), fed * 100 / frames.coerceAtLeast(1), width, height, showing))
                frames = 0; fed = 0; busyNs = 0; since = now
            }
        }

        /** Shows the preset [at] (folder, index), or the next working one when it is broken. */
        fun show(at: Pair<Int, Int>?) {
            if (engine == 0L) return
            var pick = at
            repeat(VizConfig.TRIES) {
                val (folder, index) = pick ?: return
                val (name, text) = folders[folder][index]
                showing = name
                if (Milkdrop.nativeLoad(engine, text)) {
                    shownAt = SystemClock.elapsedRealtime()
                    post { onPreset(name) }
                    return
                }
                pick = rotation.next()
            }
            shownAt = SystemClock.elapsedRealtime()
        }

        /** The line image showing now; when a new one comes, it becomes the old one, fading out as the new fades in. */
        private var lyricNow: SongImage? = null
        /** The preset's name, for the log. */
        private var showing = ""
        private var lyricFade = LyricFade.NONE

        fun change(image: SongImage) {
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

        fun upload(image: SongImage) {
            if (engine != 0L) Milkdrop.nativeSetTexture(engine, image.name, image.width, image.height, image.pixels)
        }

        fun destroy() {
            if (engine != 0L) Milkdrop.nativeDestroy(engine)
            engine = 0
        }
    }

    companion object {
        private const val FRAME_NS = 1_000_000_000L / VizConfig.FPS - 2_000_000L
    }
}

private const val TAG = "BeeSonicViz"
