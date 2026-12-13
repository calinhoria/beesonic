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

/** The preset packs, by the name the settings keep: their folder in the app's assets, and what the settings call them. */
enum class PresetPack(val key: String, val folder: String, val label: String) {
    CLASSIC("classic", "milkdrop", "Classic (124)"),
    FULL("full", "milkdrop-full", "Full (277)");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: CLASSIC
    }
}

/** The .milk files of a pack, read once: names and contents (half a megabyte for the classic pack, 2.8 for the full one). */
object Presets {
    private val loaded = HashMap<PresetPack, List<Pair<String, String>>>()

    fun of(context: Context, pack: PresetPack): List<Pair<String, String>> = synchronized(this) {
        loaded.getOrPut(pack) {
            runCatching {
                val assets = context.assets
                assets.list(pack.folder).orEmpty().filter { it.endsWith(".milk", ignoreCase = true) }.sorted().map { file ->
                    file.removeSuffix(".milk") to assets.open("${pack.folder}/$file").use { String(it.readBytes()) }
                }
            }.getOrElse { Log.w(TAG, "presets: ${it.message}"); emptyList() }
        }
    }
}

/**
 * The visualizer's surface. It draws at [renderSize] and the display scales it up; frames are asked for at
 * [VizConfig.FPS] by the display's clock, not drawn continuously. Every new GL context gets a new engine: the old one's
 * GL objects went with the old context.
 */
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
    private val presets = Presets.of(context, pack)
    private val bag = PresetBag(presets.size)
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

    fun nextPreset() = queueEvent { renderer.show(bag.next(), forward = true) }

    fun previousPreset() = queueEvent { renderer.show(bag.previous(), forward = false) }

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
            show(bag.next(), forward = true)
        }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
            width = w
            height = h
            if (engine != 0L) Milkdrop.nativeResize(engine, w, h)
        }

        override fun onDrawFrame(gl: GL10?) {
            if (engine == 0L) return
            val began = System.nanoTime()
            if (SystemClock.elapsedRealtime() - shownAt > VizConfig.PRESET_SECONDS * 1000L) show(bag.next(), forward = true)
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
                Log.i(TAG, "%.1f fps, %.1f ms a frame, sound in %d%% of frames, %dx%d".format(
                    frames * 1000f / (now - since), busyNs / 1e6f / frames.coerceAtLeast(1), fed * 100 / frames.coerceAtLeast(1), width, height))
                frames = 0; fed = 0; busyNs = 0; since = now
            }
        }

        /** Shows the preset at [index], or the next working one that way when it is broken. */
        fun show(index: Int, forward: Boolean) {
            if (engine == 0L || index < 0) return
            var at = index
            repeat(VizConfig.TRIES) {
                val (name, text) = presets[at]
                if (Milkdrop.nativeLoad(engine, text)) {
                    shownAt = SystemClock.elapsedRealtime()
                    post { onPreset(name) }
                    return
                }
                at = if (forward) bag.next() else (at - 1 + presets.size) % presets.size
            }
            shownAt = SystemClock.elapsedRealtime()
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
