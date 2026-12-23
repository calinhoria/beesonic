package com.beesonic.tv.viz

import android.content.Context
import android.util.Log
import java.io.File
import kotlin.math.roundToInt
import kotlin.random.Random

object VizConfig {
    /** The long side of the picture at [VizQuality.NORMAL]; the display scales it to the screen for free. */
    const val LONG_SIDE = 960
    /** Left to itself, a new preset this often, and at every new song. */
    const val PRESET_SECONDS = 45
    /** How long the sound takes from the tap to the speakers (the output's buffer): the picture waits as long. */
    const val LATENCY_MS = 150
    /** The newest frames of the sound, handed over for each picture: what the engine analyses. */
    const val PCM_FRAMES = 2048
    /** Presets tried before giving up, when one does not start. */
    const val TRIES = 4
}

/** How fine the picture is drawn, by the name the settings keep: never more than the screen's. Finer costs frames. */
enum class VizQuality(val key: String, private val scale: Float, val label: String) {
    LOW("low", 2f / 3, "Low"),
    NORMAL("normal", 1f, "Normal"),
    HIGH("high", 4f / 3, "High"),
    FULL("full", 2f, "Full");

    val longSide: Int get() = (VizConfig.LONG_SIDE * scale).roundToInt()

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: NORMAL
    }
}

/** The size drawn at for a view of [w]x[h]: its shape, with the long side at most [longSide]. */
fun renderSize(w: Int, h: Int, longSide: Int = VizConfig.LONG_SIDE): Pair<Int, Int> {
    if (w <= 0 || h <= 0) return 0 to 0
    val scale = minOf(1f, longSide.toFloat() / maxOf(w, h))
    return (w * scale).roundToInt().coerceAtLeast(2) to (h * scale).roundToInt().coerceAtLeast(2)
}

/** Which preset comes with a new song, by the name the settings keep. */
enum class PresetOrder(val key: String, val label: String) {
    SEQUENCE("order", "In order"),
    RANDOM("pack", "Random"),
    FAVORITES("favorites", "Random from favorites"),
    ONE("one", "Only the chosen preset");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: RANDOM
    }
}

/**
 * Which presets the visualizer picks from, by the name the settings keep: the app's own themes, the front panels or the high-end
 * scenes, all drawn by BelViz, or a pack of MilkDrop presets, drawn by projectM. [folder] is the pack's place in the app's assets.
 */
enum class VizPack(val key: String, val folder: String, val label: String) {
    THEMES("themes", "belviz", "BeeSonic themes"),
    PANELS("panels", "panels", "Front panels (for a display in an amplifier)"),
    SCENES("scenes", "scenes", "High-end scenes (slow on most TVs)"),
    CLASSIC("classic", "milkdrop", "MilkDrop classic (projectM, 124)"),
    FULL("full", "milkdrop-full", "MilkDrop full (projectM, 277)");

    /** Its presets are MilkDrop's, which projectM draws. */
    val milk get() = this == CLASSIC || this == FULL

    fun has(preset: Preset) = this in preset.packs

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: THEMES
    }
}

/** The cycle time as the settings keep it: seconds, or one of these three. [CYCLE_OFF]: never by itself, not even with a new song. */
const val CYCLE_OFF = -2
const val CYCLE_AUTO = -1
const val CYCLE_SONG = 0

/** After how many seconds a preset gives way to the next, with [cycle] set; 0 when it stays for the song. */
fun secondsFor(cycle: Int): Int = if (cycle == CYCLE_AUTO) VizConfig.PRESET_SECONDS else maxOf(cycle, 0)

/** What the visualizer is to play. */
data class VizPlan(
    val order: PresetOrder = PresetOrder.RANDOM,
    /** The preset kept to when [order] is [PresetOrder.ONE], by name. */
    val preset: String = "",
    /** The starred presets, by name, when [order] is [PresetOrder.FAVORITES]. */
    val favorites: Set<String> = emptySet(),
    /** Which presets it picks from by itself; one asked for by name comes from any. */
    val pack: VizPack = VizPack.THEMES,
)

/**
 * A preset of the app: its [file] without the extension, the [name] people see and the settings keep, and the packs it
 * is in. A MilkDrop preset can be in both of projectM's; its file is then the first pack's.
 */
data class Preset(val file: String, val name: String, val packs: Set<VizPack> = setOf(VizPack.THEMES)) {
    val milk get() = packs.any { it.milk }
    /** Where it is in the app's assets. */
    val asset get() = VizPack.entries.first { it in packs }.let { "${it.folder}/$file.${if (it.milk) "milk" else "belviz"}" }
}

/** Every preset once, in a random order, before any comes again; never the same one twice in a row. */
class PresetBag(private val size: Int, private val random: Random = Random.Default) {
    private val order = ArrayList<Int>()
    private var last = -1

    fun next(): Int {
        if (size <= 0) return -1
        if (order.isEmpty()) {
            order.addAll((0 until size).shuffled(random))
            if (size > 1 && order.last() == last) order.add(0, order.removeAt(order.lastIndex))
        }
        last = order.removeAt(order.lastIndex)
        return last
    }
}

/** Picks the preset to show next of [all], by [plan]. */
class PresetPicker(private val all: List<Preset>, private val plan: VizPlan, random: Random = Random.Default) {
    private val pool = all.filter(plan.pack::has).ifEmpty { all }.let { pack ->
        pack.filter { plan.order == PresetOrder.FAVORITES && it.name in plan.favorites }.ifEmpty { pack }
    }
    private val bag = PresetBag(pool.size, random)
    private val shown = ArrayList<Preset>()
    /** The one preset kept to, if so planned. */
    val kept: Preset? = if (plan.order == PresetOrder.ONE) find(plan.preset) else null

    /** Among those the pack's engine can draw. */
    fun find(name: String): Preset? = all.firstOrNull { it.name == name && it.milk == plan.pack.milk }

    fun next(): Preset? = when {
        pool.isEmpty() -> null
        plan.order == PresetOrder.RANDOM || plan.order == PresetOrder.FAVORITES -> pool[bag.next()].also { shown.add(it) }
        else -> step(1)
    }

    /** The one shown before; the current one when there is none. */
    fun previous(): Preset? {
        if (plan.order == PresetOrder.SEQUENCE || plan.order == PresetOrder.ONE) return step(-1)
        if (shown.size >= 2) shown.removeAt(shown.lastIndex)
        return shown.lastOrNull()
    }

    /** [preset] shows because it was asked for: what comes before and after counts from it. */
    fun jump(preset: Preset) { shown.add(preset) }

    /** The next or the one before in the list, round at the ends. */
    private fun step(by: Int): Preset? {
        if (pool.isEmpty()) return null
        val at = pool.indexOf(shown.lastOrNull())
        val index = if (at < 0) { if (by > 0) 0 else pool.lastIndex } else Math.floorMod(at + by, pool.size)
        return pool[index].also { shown.clear(); shown.add(it) }
    }
}

/** The presets in the app's assets, and their copy as files, which the engine reads. */
object Presets {
    private const val FOLDER = "belviz"
    private val NAME = Regex("""^name\s*=\s*"(.+)"\s*$""")
    private var all: List<Preset>? = null
    /** Its own lock: listing the presets on the main thread must never wait for the copy, which takes seconds. */
    private val copying = Any()

    /** In the order of their names. */
    fun all(context: Context): List<Preset> = synchronized(this) {
        all ?: runCatching {
            val themes = VizPack.entries.filter { !it.milk }.flatMap { pack ->
                context.assets.list(pack.folder).orEmpty().filter { it.endsWith(".belviz") }.map { file ->
                    val stem = file.removeSuffix(".belviz")
                    Preset(stem, context.assets.open("${pack.folder}/$file").bufferedReader().use(::nameIn) ?: stem, setOf(pack))
                }
            }
            // A MilkDrop preset is known by its file's name.
            val milk = VizPack.entries.filter { it.milk }.flatMap { pack ->
                context.assets.list(pack.folder).orEmpty().filter { it.endsWith(".milk", ignoreCase = true) }.map { it.substringBeforeLast('.') to pack }
            }.groupBy({ it.first }, { it.second }).map { (name, packs) -> Preset(name, name, packs.toSet()) }
            (themes + milk).sortedBy { it.name.lowercase() }
        }.getOrElse { Log.w("BeeSonicViz", "presets: ${it.message}"); emptyList() }.also { all = it }
    }

    /** The preset's own name, from the first lines of its file. */
    fun nameIn(text: java.io.BufferedReader): String? =
        text.lineSequence().take(20).firstNotNullOfOrNull { NAME.find(it)?.groupValues?.get(1) }

    /** The folder of their files, all of BelViz together so the engine can go from one to the other, made again when the app has changed. Takes a moment the first time: not for the main thread. */
    fun files(context: Context): File = synchronized(copying) {
        val app = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val base = File(context.filesDir, FOLDER)
        val folder = File(base, app.toString())
        if (!folder.isDirectory) {
            base.deleteRecursively()
            // Under another name until it is whole: a copy cut short is never used.
            val making = File(base, "making")
            VizPack.entries.filter { !it.milk }.forEach { copy(context, it.folder, making) }
            check(making.renameTo(folder)) { "the presets could not be put in place" }
        }
        folder
    }

    private fun copy(context: Context, from: String, to: File) {
        val inside = context.assets.list(from).orEmpty()
        if (inside.isEmpty()) context.assets.open(from).use { source -> to.outputStream().use { source.copyTo(it) } }
        else { to.mkdirs(); inside.forEach { copy(context, "$from/$it", File(to, it)) } }
    }
}

/**
 * Nanoseconds from one frame to the next when at most 30 a second are wanted, on a screen of [hz]; 0: every refresh.
 * Always whole refreshes of the screen, so each frame stays as long as the others: 30 at 60 Hz, 25 at 50 Hz.
 */
fun frameGapNs(limited: Boolean, hz: Float): Long {
    if (!limited || hz <= 30.5f) return 0
    return (kotlin.math.ceil(hz / 30f - 0.02f) * 1e9 / hz).toLong()
}
