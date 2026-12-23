package com.beesonic.tv.viz

import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.beesonic.tv.playback.AudioTap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The BelViz engine, in libbeesonicbelviz.so (built by tv/native/build.sh). It makes no sound: it gets samples of what
 * the player plays. One engine for each surface, used only on that surface's drawing thread.
 */
object Belviz {
    /** False where the library cannot load, such as on an x86 box: the TV shows the cover instead. */
    val available: Boolean by lazy {
        runCatching { System.loadLibrary("beesonicbelviz") }.onFailure { Log.w(TAG, "no visualizer: ${it.message}") }.isSuccess
    }

    /** Starts with the preset file [preset]; the others of its folder can be shown after it. 0 when it does not work. */
    @JvmStatic external fun nativeCreate(surface: Surface, preset: String, width: Int, height: Int, gles: Boolean): Long
    @JvmStatic external fun nativeDestroy(handle: Long)
    /** Leaves its surface but keeps the preset loaded, for [nativeAttach] on the next surface. */
    @JvmStatic external fun nativeDetach(handle: Long): Boolean
    @JvmStatic external fun nativeAttach(handle: Long, surface: Surface, width: Int, height: Int): Boolean
    @JvmStatic external fun nativeResize(handle: Long, width: Int, height: Int)
    /** Draws a picture of the newest [frames] of the sound (LRLR, 0: silence) and waits for the screen; [playing] is for presets that show it. */
    @JvmStatic external fun nativeRender(handle: Long, pcm: FloatArray, frames: Int, rate: Int, seconds: Int, playing: Boolean): Boolean
    /** Changes to the preset with this file name; it shows once it is loaded. */
    @JvmStatic external fun nativeShow(handle: Long, file: String): Boolean
    /** The file name of the preset on the screen. */
    @JvmStatic external fun nativeShowing(handle: Long): String?
    /** The song, for presets that show it; [cover] is a JPEG. */
    @JvmStatic external fun nativeSong(handle: Long, title: String, artist: String, album: String, seconds: Int, cover: ByteArray?)
}

/** The engine of a surface that went away, for the next one: full screen then does not load the preset again. */
private object KeptEngine {
    /** Closed after this long without a surface: it holds the preset's pictures. */
    private const val KEEP_MS = 60_000L
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val close = Runnable { take().let { if (it != 0L) Thread { Belviz.nativeDestroy(it) }.start() } }
    private var engine = 0L

    @Synchronized fun put(handle: Long) {
        val old = take()
        if (old != 0L) Belviz.nativeDestroy(old)
        engine = handle
        main.postDelayed(close, KEEP_MS)
    }

    /** The engine, which is the caller's from now on; 0 when there is none. */
    @Synchronized fun take(): Long {
        main.removeCallbacks(close)
        return engine.also { engine = 0 }
    }
}

/** The song as presets show it. */
class VizSong(val title: String, val artist: String, val album: String, val seconds: Int, val cover: ByteArray?)

/** The visualizer's surface, whichever engine draws it. */
interface VizView {
    var onPreset: (String) -> Unit
    var onStats: (fps: Float, ms: Float) -> Unit
    /** False while paused: the engine then hears silence. */
    var playing: Boolean
    /** Seconds played of the song. */
    var position: Int
    /** How long a preset stays: see [secondsFor]. */
    var cycle: Int
    var quality: VizQuality
    /** At most 30 frames a second: evener on a box that cannot keep up with the screen, and cooler. */
    var limited: Boolean
    /** The preset showing, on the main thread. */
    val shown: String
    /** What it was last told to play, on the main thread. */
    val plan: VizPlan
    fun nextPreset()
    fun previousPreset()
    fun songChanged()
    fun play(name: String)
    fun setSong(song: VizSong) {}
    /** Plays by [next] from now on, beginning with [first] when it names one. Its pack is drawn by the same engine. */
    fun change(next: VizPlan, first: String? = null)
}

/**
 * The visualizer's surface. It is drawn at [VizQuality]'s size, at every refresh of the screen, by a thread of its own
 * that lives as long as the surface.
 */
class BelvizView(
    context: Context,
    /** The sound being heard; read on the drawing thread. */
    private val tap: () -> AudioTap,
    plan: VizPlan,
    /** A preset to begin with, by name; else the next by [plan]. */
    private var start: String? = null,
) : SurfaceView(context), SurfaceHolder.Callback, VizView {
    /** The preset now showing, by name, on the main thread. */
    override var onPreset: (String) -> Unit = {}
    /** Each second, on the main thread: frames drawn in it, and milliseconds of the app's work for each. */
    override var onStats: (fps: Float, ms: Float) -> Unit = { _, _ -> }
    @Volatile override var playing = false
    @Volatile override var position = 0
    @Volatile override var cycle = CYCLE_AUTO
    override var quality = VizQuality.NORMAL
        set(value) {
            if (field == value) return
            field = value
            fit()
        }
    @Volatile override var limited = false
    @Volatile private var screenHz = 60f
    override var shown = ""
        private set
    override var plan = plan
        private set

    private val appContext = context.applicationContext
    private val presets = Presets.all(appContext)
    @Volatile private var song: VizSong? = null
    /** Kept when the surface goes and comes back, so the same preset does. Used only by [Drawing] and before it starts. */
    private var picker = PresetPicker(presets, plan)
    private var current: Preset? = null
    private val asked = ConcurrentLinkedQueue<(Drawing) -> Unit>()
    private var drawing: Drawing? = null

    init {
        holder.addCallback(this)
    }

    private fun ask(what: (Drawing) -> Unit) { if (drawing != null) asked.add(what) }

    override fun nextPreset() = ask { it.show(picker.next()) }
    override fun previousPreset() = ask { it.show(picker.previous()) }
    override fun songChanged() = ask { it.songChanged() }
    /** Shows the preset [name] now. */
    override fun play(name: String) {
        if (drawing == null) start = name else ask { on -> picker.find(name)?.let { picker.jump(it); on.await(it) } }
    }

    override fun setSong(song: VizSong) {
        this.song = song
        ask { it.tellSong() }
    }

    override fun change(next: VizPlan, first: String?) {
        plan = next
        val picker = PresetPicker(presets, next)
        if (drawing == null) { this.picker = picker; start = first; return }
        ask { on ->
            this.picker = picker
            val begin = first?.let(picker::find)
            if (begin != null) picker.jump(begin)
            if (begin != null) on.await(begin) else on.show(picker.kept ?: picker.next())
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fit()
    }

    /** The surface at the size that is drawn; the screen stretches it. */
    private fun fit() {
        display?.refreshRate?.takeIf { it > 1 }?.let { screenHz = it }
        val (w, h) = renderSize(width, height, quality.longSide)
        if (w > 0) holder.setFixedSize(w, h)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {}

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val now = drawing
        if (now == null) drawing = Drawing(holder.surface, width, height).also { it.start() }
        else asked.add { it.resize(width, height) }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val old = drawing ?: return
        drawing = null
        old.active = false
        // The engine holds the surface itself, so one still loading a preset may finish after this.
        old.join(1000)
        asked.clear()
    }

    private inner class Drawing(private val surface: Surface, private var w: Int, private var h: Int) : Thread("belviz") {
        @Volatile var active = true
        private var engine = 0L
        private val pcm = FloatArray(VizConfig.PCM_FRAMES * 2)
        private var showing = ""
        private var shownAt = 0L
        /** Asked for by someone and still loading: nothing else takes its place until it shows. */
        private var awaited: Preset? = null
        private var frames = 0
        private var workNs = 0L
        private var second = 0L
        // For the log, every ten seconds.
        private var longest = 0L
        private var tenFrames = 0
        private var tenSince = 0L
        /** When the next frame is due, while [limited]. */
        private var due = 0L

        override fun run() {
            priority = MAX_PRIORITY - 2
            runCatching {
                begin()
                while (active && engine != 0L) draw()
            }.onFailure { Log.w(TAG, "visualizer: $it") }
            val done = engine
            engine = 0
            if (done != 0L) { if (Belviz.nativeDetach(done)) KeptEngine.put(done) else Belviz.nativeDestroy(done) }
        }

        private fun begin() {
            val first = start?.let(picker::find)?.also(picker::jump)
            start = null
            if (goOn(first)) return
            val folder = Presets.files(appContext)
            var wanted = first ?: current ?: picker.kept ?: picker.next()
            repeat(VizConfig.TRIES) {
                if (!active) return
                val preset = wanted ?: return
                engine = Belviz.nativeCreate(surface, "$folder/${preset.file}.belviz", w, h, false)
                if (engine != 0L) return tellSong()
                wanted = picker.next()
            }
        }

        /** Takes over the engine of the surface before this one, with the preset it shows. */
        private fun goOn(first: Preset?): Boolean {
            val kept = KeptEngine.take()
            if (kept == 0L) return false
            if (!Belviz.nativeAttach(kept, surface, w, h)) {
                Belviz.nativeDestroy(kept)
                return false
            }
            engine = kept
            tellSong()
            val file = Belviz.nativeShowing(engine)
            val wanted = first ?: current ?: picker.kept
            if (wanted != null && wanted.file != file) await(wanted)
            else if (first == null) presets.firstOrNull { !it.milk && it.file == file }?.let(picker::jump)
            return true
        }

        /** Waits for the next frame's turn; the sound is read after it, so it is never old. */
        private fun pace() {
            val gap = frameGapNs(limited, screenHz)
            if (gap == 0L) { due = 0; return }
            val now = System.nanoTime()
            val wait = due - now
            // The first one, or too late for its turn: the count begins again from here.
            if (due == 0L || wait < -gap) { due = now + gap; return }
            if (wait > 0) sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
            due += gap
        }

        private fun draw() {
            pace()
            while (true) (asked.poll() ?: break)(this)
            val every = secondsFor(cycle)
            if (picker.kept == null && every > 0 && awaited == null && shownAt > 0 && SystemClock.elapsedRealtime() - shownAt > every * 1000L) show(picker.next())
            val began = System.nanoTime()
            val sound = tap()
            val count = if (playing) sound.latest(pcm, VizConfig.PCM_FRAMES, VizConfig.LATENCY_MS) else 0
            if (!Belviz.nativeRender(engine, pcm, count, sound.sampleRate, position, playing)) sleep(20)
            counted(System.nanoTime() - began)
        }

        private fun counted(spent: Long) {
            val now = SystemClock.elapsedRealtime()
            frames++
            tenFrames++
            workNs += spent
            longest = maxOf(longest, spent)
            if (frames % 10 == 1) noticeChange(now)
            if (second == 0L) { second = now; tenSince = now }
            if (now - second >= 1000) {
                val fps = frames * 1000f / (now - second)
                val ms = workNs / 1e6f / frames
                post { onStats(fps, ms) }
                frames = 0; workNs = 0; second = now
            }
            if (now - tenSince >= 10_000) {
                Log.i(TAG, "%.1f fps, longest frame %.0f ms, %dx%d, %s".format(tenFrames * 1000f / (now - tenSince), longest / 1e6f, w, h, showing))
                tenFrames = 0; longest = 0; tenSince = now
            }
        }

        /** The preset on the screen is another: it comes a while after it was asked for, or not when it is broken. */
        private fun noticeChange(now: Long) {
            val file = Belviz.nativeShowing(engine) ?: return
            if (file == showing) return
            showing = file
            awaited = null
            shownAt = now
            val preset = presets.firstOrNull { !it.milk && it.file == file } ?: return
            current = preset
            post { shown = preset.name; onPreset(preset.name) }
        }

        /** Shows what someone asked for. */
        fun await(preset: Preset) {
            show(preset)
            awaited = preset.takeIf { it.file != showing }
        }

        fun show(preset: Preset?) {
            preset ?: return
            awaited = null
            // The time until it is loaded does not count for the next change.
            shownAt = SystemClock.elapsedRealtime()
            if (engine != 0L) Belviz.nativeShow(engine, preset.file)
        }

        /** A new preset for a new song; the one kept to is left on. */
        fun songChanged() {
            if (cycle != CYCLE_OFF && awaited == null) show(picker.kept ?: picker.next())
        }

        fun tellSong() {
            val now = song ?: return
            if (engine != 0L) Belviz.nativeSong(engine, now.title, now.artist, now.album, now.seconds, now.cover)
        }

        fun resize(width: Int, height: Int) {
            w = width
            h = height
            if (engine != 0L) Belviz.nativeResize(engine, w, h)
        }
    }
}

private const val TAG = "BeeSonicViz"
