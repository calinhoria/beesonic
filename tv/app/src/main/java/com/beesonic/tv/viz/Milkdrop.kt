package com.beesonic.tv.viz

import android.content.Context
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import com.beesonic.tv.playback.AudioTap
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10

/**
 * The MilkDrop engine, projectM, in libbeesonicviz.so (built by tv/native/build-projectm.sh). One engine per
 * [MilkdropView], used only on that view's GL thread.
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

/** What keeps a TV box smooth: the classic 32x24 mesh, 30 frames a second, and cuts instead of blends between presets. */
private const val MESH_W = 32
private const val MESH_H = 24
private const val FPS = 30
private const val FRAME_NS = 1_000_000_000L / FPS - 2_000_000L
/** The newest frames handed over at each frame; projectM keeps only its last 576 or so. */
private const val PCM_FRAMES = 1024
/** Broken presets skipped in a row before giving up for this change. */
private const val TRIES = 20
private const val TAG = "BeeSonicViz"

/** projectM's surface. It draws at [renderSize] and the display scales it up; frames are asked for at [FPS]. */
class MilkdropView(
    context: Context,
    /** The sound being heard; read on the GL thread. */
    private val tap: () -> AudioTap,
    plan: VizPlan,
    /** A preset to begin with, by name; else the next by [plan]. */
    private var start: String? = null,
) : GLSurfaceView(context), VizView {
    override var onPreset: (String) -> Unit = {}
    override var onStats: (fps: Float, ms: Float) -> Unit = { _, _ -> }
    @Volatile override var playing = false
    /** projectM shows nothing of the song. */
    override var position = 0
    @Volatile override var cycle = CYCLE_AUTO
    override var quality = VizQuality.NORMAL
        set(value) {
            if (field == value) return
            field = value
            fit()
        }
    /** It never draws more than [FPS]. */
    override var limited = false
    override var shown = ""
        private set
    override var plan = plan
        private set

    private val appContext = context.applicationContext
    private val presets = Presets.all(appContext)
    // The GL thread's: what the next preset is picked from.
    private var picker = PresetPicker(presets, plan)
    private var current: Preset? = null
    private val renderer = Drawing()
    private var running = false
    private var lastFrame = 0L
    private var destroyed = false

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
        setEGLConfigChooser(::chooseConfig)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    /** The surface at the size that is drawn; the screen stretches it. */
    private fun fit() {
        val (w, h) = renderSize(width, height, quality.longSide)
        if (w > 0) holder.setFixedSize(w, h)
    }

    /** Starts drawing. */
    fun start() {
        if (running) return
        onResume()
        running = true
        lastFrame = 0
        Choreographer.getInstance().postFrameCallback(ticker)
    }

    /** For good. The engine is freed on the GL thread while its context is still there: queued before the pause. */
    fun release() {
        destroyAndWait()
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(ticker)
        onPause()
    }

    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(ticker)
        // Before the GL thread is told to exit: one that is exiting drops what is queued.
        destroyAndWait()
        super.onDetachedFromWindow()
    }

    /** Once only: after a detach the GL thread is gone, and a second wait would only stall the screen. */
    private fun destroyAndWait() {
        if (destroyed) return
        destroyed = true
        val done = java.util.concurrent.CountDownLatch(1)
        queueEvent { renderer.destroy(); done.countDown() }
        done.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    override fun nextPreset() = queueEvent { renderer.show(picker.next()) }
    override fun previousPreset() = queueEvent { renderer.show(picker.previous()) }
    override fun songChanged() = queueEvent { renderer.songChanged() }

    override fun play(name: String) = queueEvent { picker.find(name)?.let { picker.jump(it); renderer.show(it) } }

    override fun change(next: VizPlan, first: String?) {
        plan = next
        queueEvent {
            picker = PresetPicker(presets, next)
            start = first
            current = null
            renderer.begin()
        }
    }

    private inner class Drawing : GLSurfaceView.Renderer {
        private var engine = 0L
        private val pcm = FloatArray(PCM_FRAMES * 2)
        private var width = 0
        private var height = 0
        private var shownAt = 0L
        private var showing = ""
        private var frames = 0
        private var busyNs = 0L
        private var second = 0L
        // For the log, every ten seconds.
        private var tenFrames = 0
        private var tenSince = 0L

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            // A new context has no objects yet, so freeing the old engine here deletes nothing of the new one.
            destroy()
            engine = Milkdrop.nativeCreate(maxOf(width, 2), maxOf(height, 2), MESH_W, MESH_H, FPS)
            if (engine == 0L) Log.w(TAG, "the engine did not start")
            begin()
        }

        override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
            width = w
            height = h
            if (engine != 0L) Milkdrop.nativeResize(engine, w, h)
        }

        override fun onDrawFrame(gl: GL10?) {
            if (engine == 0L) return
            val began = System.nanoTime()
            val every = secondsFor(cycle)
            if (picker.kept == null && every > 0 && SystemClock.elapsedRealtime() - shownAt > every * 1000L) show(picker.next())
            var count = if (playing) tap().latest(pcm, PCM_FRAMES, VizConfig.LATENCY_MS) else 0
            // Silence, so a paused song does not keep the picture dancing.
            if (count == 0) { count = 64; pcm.fill(0f, 0, 2 * count) }
            Milkdrop.nativeAddPcm(engine, pcm, count)
            Milkdrop.nativeRender(engine)
            counted(System.nanoTime() - began)
        }

        private fun counted(spent: Long) {
            val now = SystemClock.elapsedRealtime()
            frames++
            tenFrames++
            busyNs += spent
            if (second == 0L) { second = now; tenSince = now }
            if (now - second >= 1000) {
                val fps = frames * 1000f / (now - second)
                val ms = busyNs / 1e6f / frames
                post { onStats(fps, ms) }
                frames = 0; busyNs = 0; second = now
            }
            if (now - tenSince >= 10_000) {
                Log.i(TAG, "%.1f fps, %dx%d, %s".format(tenFrames * 1000f / (now - tenSince), width, height, showing))
                tenFrames = 0; tenSince = now
            }
        }

        /** A new preset for a new song; the one kept to is left running. */
        fun songChanged() {
            if (cycle == CYCLE_OFF && current != null) return
            val kept = picker.kept ?: return show(picker.next())
            if (kept != current) show(kept)
        }

        /** The first preset of what is to be played. */
        fun begin() {
            val first = start?.let(picker::find)?.also(picker::jump)
            start = null
            show(first ?: current ?: picker.kept ?: picker.next())
        }

        /** Shows [preset], or the next working one when it is broken. */
        fun show(preset: Preset?) {
            if (engine == 0L) return
            var pick = preset
            repeat(TRIES) {
                val next = pick ?: return
                if (load(next)) return
                pick = picker.next()
            }
            shownAt = SystemClock.elapsedRealtime()
        }

        private fun load(preset: Preset): Boolean {
            val text = runCatching { appContext.assets.open(preset.asset).use { String(it.readBytes()) } }.getOrNull() ?: return false
            if (!Milkdrop.nativeLoad(engine, text)) return false
            current = preset
            showing = preset.name
            shownAt = SystemClock.elapsedRealtime()
            post { shown = preset.name; onPreset(preset.name) }
            return true
        }

        fun destroy() {
            if (engine != 0L) Milkdrop.nativeDestroy(engine)
            engine = 0
        }
    }
}

/**
 * The screen's format: 8 bits a colour and no alpha, as projectM wants; with depth and 4 samples a pixel where the TV
 * has them, else less.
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
