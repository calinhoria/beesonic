package com.beesonic.tv.data

import java.io.Closeable
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the settings page can change: every setting the TV has. */
data class TvSettings(
    val name: String, val server: String, val city: String = "",
    val videoHeight: Int = 720, val fullVideo: Boolean = false, val cast: Boolean = true,
    /** The visualizer in audio mode, and whether each song starts it over the whole screen. */
    val viz: Boolean = false, val vizFull: Boolean = false,
    /** Whether the visualizer shows its frame rate. */
    val vizFps: Boolean = false,
    /** Whether it draws at most 30 frames a second. */
    val vizLimit: Boolean = false,
    /** The preset chosen from the list; kept to when [vizOrder] is "one". */
    val vizPreset: String = "",
    /** Which preset comes with a new song (viz.PresetOrder). */
    val vizOrder: String = "pack",
    /** Which presets it picks from (viz.VizPack). */
    val vizPack: String = "themes",
    /** The starred presets, and the one showing: the page changes these on its own, not with Save. */
    val vizFavorites: Set<String> = emptySet(), val vizNow: String = "",
    /** Seconds a preset stays; -1 left to the app, 0 the whole song (viz.secondsFor). */
    val vizCycle: Int = -1,
    /** How fine the visualizer draws (viz.VizQuality). */
    val vizQuality: String = "normal",
    /** The settings of the account the TV plays for; null for a guest, or while the server has not said. */
    val account: AccountSettings? = null,
    /** Asked for: the account leaves this TV. */
    val leave: Boolean = false,
)

/** The server keeps these for the account, so they are the same on all its devices. */
data class AccountSettings(val user: String, val fade: Int, val curve: String, val fadeNext: Boolean, val youtube: Boolean, val autoDownload: Boolean)

private const val PORT = 8585
/** The form itself, and the preset list's two buttons. */
private val POSTS = listOf("/", "/play", "/favorite", "/viz")
private val VIZ_CYCLES = listOf(-1 to "Auto (45 seconds)", -2 to "Disabled", 0 to "With the song only", 15 to "15 seconds", 30 to "30 seconds",
    45 to "45 seconds", 60 to "1 minute", 120 to "2 minutes", 300 to "5 minutes")
private const val MAX_BODY = 16 * 1024
private val HEIGHTS = listOf(480, 720, 1080)
private val VIZ_ORDERS = com.beesonic.tv.viz.PresetOrder.entries.map { it.key to it.label }
private val VIZ_PACKS = com.beesonic.tv.viz.VizPack.entries.map { it.key to it.label }
private val VIZ_QUALITIES = com.beesonic.tv.viz.VizQuality.entries.map { it.key to "${it.label} (${it.longSide}×${it.longSide * 9 / 16})" }
private val CURVES = listOf("equal_power" to "Equal power", "linear" to "Linear", "logarithmic" to "Logarithmic", "exponential" to "Exponential", "s_curve" to "S-curve")
/** An address or a name on the home network: a page on the internet reaching this TV through its own name is refused. */
private val HOME_NAME = Regex("(\\d{1,3}(\\.\\d{1,3}){3}|[A-Za-z0-9-]+(\\.local|\\.lan|\\.home)?)(:\\d+)?")

/**
 * The TV's small web server, on the home network while the app runs: the settings page. Anyone on the network
 * can use it; other web sites open in their browser cannot.
 */
class LanServer private constructor(
    private val socket: ServerSocket,
    private val host: String,
    private val current: () -> TvSettings,
    /** Returns null when it worked, otherwise why not. */
    private val save: suspend (TvSettings) -> String?,
    /** The visualizer's presets, by name. */
    private val presets: List<String>,
    /** Those of [presets] in each pack, by its key. */
    private val packs: Map<String, Set<String>>,
    /** Show a preset now. */
    private val play: suspend (name: String) -> Unit,
    private val favorite: suspend (name: String, on: Boolean) -> Unit,
    /** Apply the visualizer's preset, order and cycle time. */
    private val playlist: suspend (TvSettings) -> Unit,
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val one = Mutex()

    val address = "http://$host:${socket.localPort}"

    /** The TV's address changed (another network, a new lease): the server has to start again. */
    fun moved() = lanIp() != host

    private fun serve() {
        scope.launch {
            while (true) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch { client.use { runCatching { handle(it) } } }
            }
        }
    }

    private suspend fun handle(client: Socket) {
        client.soTimeout = 10_000
        val input = client.getInputStream()
        val request = readLine(input).split(' ')
        var length = 0
        var asked = ""
        var origin: String? = null
        for (i in 0 until 100) {
            val header = readLine(input)
            if (header.isEmpty()) break
            if (header.startsWith("content-length:", ignoreCase = true)) length = header.substringAfter(':').trim().toIntOrNull() ?: 0
            if (header.startsWith("host:", ignoreCase = true)) asked = header.substringAfter(':').trim()
            if (header.startsWith("origin:", ignoreCase = true)) origin = header.substringAfter(':').trim()
        }
        if (request.size < 2 || length !in 0..MAX_BODY) return
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) return
            read += n
        }
        val text = String(body)
        when {
            request[0] == "POST" && request[1] in POSTS && (!HOME_NAME.matches(asked) || (origin != null && origin != "http://$asked")) ->
                reply(client, "text/plain", "only from this page", "403 Forbidden")
            request[0] == "POST" && request[1] in POSTS -> one.withLock {
                val form = text.split('&').filter { '=' in it }.associate {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
                }
                if (request[1] == "/viz") {
                    playlist(read(form, current()))
                    reply(client, "text/plain", "ok")
                    return@withLock
                }
                if (request[1] != "/") {
                    val name = form["name"].orEmpty()
                    if (name !in presets) reply(client, "text/plain", "no such preset", "404 Not Found")
                    else {
                        if (request[1] == "/play") play(name) else favorite(name, form["on"] == "1")
                        reply(client, "text/plain", "ok")
                    }
                    return@withLock
                }
                val wanted = read(form, current())
                val problem = save(wanted)
                // The page saves each change by itself, and only needs to hear how it went.
                if (form["auto"] == "1") {
                    reply(client, "text/plain", problem ?: "Saved.", if (problem == null) "200 OK" else "400 Bad Request")
                    return@withLock
                }
                // What was just chosen for the account: the server's echo may not be here yet.
                val shown = if (problem == null) current().let { it.copy(account = if (wanted.leave) it.account else wanted.account ?: it.account) } else wanted
                reply(client, "text/html", page(shown, problem ?: "Saved.", problem == null))
            }
            request[0] == "GET" && request[1].substringBefore('?') == "/" -> reply(client, "text/html", page(current(), "", true))
            else -> reply(client, "text/plain", "not found", "404 Not Found")
        }
    }

    /** The form's values over what is set now. A box that is not ticked is not sent at all. */
    private fun read(form: Map<String, String>, now: TvSettings) = TvSettings(
        form["name"].orEmpty().trim().take(64), form["server"].orEmpty().trim(), form["city"].orEmpty().trim().take(64),
        videoHeight = form["height"]?.toIntOrNull()?.takeIf { it in HEIGHTS } ?: now.videoHeight,
        fullVideo = "full" in form,
        cast = "cast" in form,
        viz = "viz" in form,
        vizFull = "vizFull" in form,
        vizFps = "vizFps" in form,
        vizLimit = "vizLimit" in form,
        // A page that did not ask keeps the one set.
        vizPreset = (form["vizPreset"] ?: now.vizPreset).takeIf { it in presets }.orEmpty(),
        vizOrder = form["vizOrder"]?.takeIf { o -> VIZ_ORDERS.any { it.first == o } } ?: now.vizOrder,
        vizPack = form["vizPack"]?.takeIf { p -> VIZ_PACKS.any { it.first == p } } ?: now.vizPack,
        vizFavorites = now.vizFavorites, vizNow = now.vizNow,
        vizCycle = form["vizCycle"]?.toIntOrNull()?.takeIf { c -> VIZ_CYCLES.any { it.first == c } } ?: now.vizCycle,
        vizQuality = form["vizQuality"]?.takeIf { q -> VIZ_QUALITIES.any { it.first == q } } ?: now.vizQuality,
        // Only for the account the page was made for: another may have taken the TV since.
        account = now.account?.takeIf { it.user == form["account"] }?.let { a ->
            a.copy(
                fade = form["fade"]?.toIntOrNull()?.takeIf { it == 0 || it in 3..12 } ?: a.fade,
                curve = form["curve"]?.takeIf { c -> CURVES.any { it.first == c } } ?: a.curve,
                fadeNext = "fadeNext" in form, youtube = "youtube" in form, autoDownload = "autoDownload" in form,
            )
        },
        leave = "leave" in form,
    )

    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (line.length < 4096) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) line.append(c.toChar())
        }
        return line.toString()
    }

    private fun reply(client: Socket, type: String, body: String, status: String = "200 OK") {
        val bytes = body.toByteArray()
        client.getOutputStream().apply {
            write("HTTP/1.1 $status\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes)
            flush()
        }
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun field(label: String, name: String, value: String, extra: String = "") =
        "<label>$label<input name=\"$name\" value=\"${escape(value)}\" autocapitalize=\"off\" autocorrect=\"off\" $extra></label>"

    private fun check(label: String, name: String, on: Boolean) =
        "<label class=\"check\"><input type=\"checkbox\" name=\"$name\"${if (on) " checked" else ""}>$label</label>"

    private fun <T> choice(label: String, name: String, value: T, options: List<Pair<T, String>>) =
        "<label>$label<select name=\"$name\">" +
            options.joinToString("") { (v, text) -> "<option value=\"$v\"${if (v == value) " selected" else ""}>$text</option>" } +
            "</select></label>"

    /** [s] as a script's string; "<" too, so no name can end the script. */
    private fun quoted(s: String) = "\"" + s.map { c ->
        if (c == '"' || c == '\\') "\\$c" else if (c < ' ' || c == '<') "\\u%04x".format(c.code) else c.toString()
    }.joinToString("") + "\""

    /** The presets: a tap starts one on the TV, the star keeps it as a favorite. */
    private fun presetList(s: TvSettings): String {
        val names = presets.joinToString(",", "[", "]", transform = ::quoted)
        val stars = s.vizFavorites.joinToString(",", "[", "]", transform = ::quoted)
        val sets = packs.entries.joinToString(",", "{", "}") { (key, of) -> quoted(key) + ":new Set(" + of.joinToString(",", "[", "]", transform = ::quoted) + ")" }
        return """<label>Preset (tap to start it)<input id="find" type="search" placeholder="search" autocomplete="off"></label>
<input type="hidden" name="vizPreset" id="preset" value="${escape(s.vizPreset)}"><div id="list"></div>
<script>(function(){var all=$names,packs=$sets,names=all,stars=new Set($stars),now=${quoted(s.vizNow.ifEmpty { s.vizPreset })};
var list=document.getElementById('list'),find=document.getElementById('find'),chosen=document.getElementById('preset');
function send(url,data){return fetch(url,{method:'POST',body:new URLSearchParams(data)}).then(function(r){if(!r.ok)throw 0})}
function button(cls,text,tap){var b=document.createElement('button');b.type='button';b.className=cls;b.textContent=text;b.onclick=tap;return b}
function inPack(){var p=pack?pack.value:${quoted(s.vizPack)};names=all.filter(function(n){return !packs[p]||packs[p].has(n)})}
function draw(){inPack();var q=find.value.toLowerCase();list.textContent='';names.forEach(function(n){
if(n.toLowerCase().indexOf(q)<0)return;var row=document.createElement('div');row.className=n===now?'row on':'row';
var star=button('star',stars.has(n)?'\u2605':'\u2606',function(){var on=!stars.has(n);send('/favorite',{name:n,on:on?1:0}).then(function(){on?stars.add(n):stars.delete(n);draw()})});
star.setAttribute('aria-label','Favorite');
row.append(button('name',n,function(){send('/play',{name:n}).then(function(){now=n;chosen.value=n;document.querySelector('[name=viz]').checked=true;draw()})}),star);
list.append(row)})}
var pack=document.querySelector('[name=vizPack]'),order=document.querySelector('[name=vizOrder]'),cycle=document.querySelector('[name=vizCycle]'),quality=document.querySelector('[name=vizQuality]'),said=document.getElementById('said');
function apply(){if(order.value==='one'&&names.indexOf(chosen.value)<0){chosen.value=names.indexOf(now)>=0?now:names[0]||'';now=chosen.value;draw()}
send('/viz',{vizPreset:chosen.value,vizOrder:order.value,vizPack:pack.value,vizCycle:cycle.value,vizQuality:quality.value}).then(function(){said.textContent='Applied.'},function(){said.textContent='The TV did not answer.'})}
document.addEventListener('DOMContentLoaded',function(){pack=document.querySelector('[name=vizPack]');pack.onchange=function(){draw();apply()};order=document.querySelector('[name=vizOrder]');cycle=document.querySelector('[name=vizCycle]');quality=document.querySelector('[name=vizQuality]');said=document.getElementById('said');order.onchange=cycle.onchange=quality.onchange=apply});
find.oninput=draw;
find.onkeydown=function(e){if(e.key==='Enter')e.preventDefault()};draw();var on=list.querySelector('.on');if(on)list.scrollTop=on.offsetTop-list.offsetTop})()</script>"""
    }

    private fun accountFields(a: AccountSettings?) = if (a == null) "" else """<h2>ACCOUNT: ${escape(a.user)} (all devices)</h2>
<input type="hidden" name="account" value="${escape(a.user)}">
${choice("Crossfade", "fade", a.fade, listOf(0 to "Off") + (3..12).map { it to "$it seconds" })}
${choice("Fade curve", "curve", a.curve, CURVES)}
${check("Also fade when skipping", "fadeNext", a.fadeNext)}
${check("Use YouTube", "youtube", a.youtube)}
${check("Save played YouTube songs to the library", "autoDownload", a.autoDownload)}"""

    private fun page(s: TvSettings, message: String, good: Boolean) = """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>BeeSonic TV settings</title><style>
body{font:16px system-ui,sans-serif;background:#0b0b0e;color:#f4f4f5;margin:0;padding:24px}
form{max-width:420px;margin:auto}h1{font-size:22px}h2{font-size:14px;color:#a1a1aa;margin:28px 0 0}
label{display:block;margin-top:14px;font-size:14px;color:#a1a1aa}small{display:block;margin-top:6px;color:#a1a1aa}
input,select{display:block;box-sizing:border-box;width:100%;margin-top:6px;padding:12px;font-size:16px;border-radius:8px;border:1px solid #3f3f46;background:#18181d;color:#fff}
.check{display:flex;align-items:center;gap:10px;color:#f4f4f5}.check input{width:20px;height:20px;margin:0;accent-color:#8b5cf6}
button.quiet{background:#27272a;margin-top:18px}
#list{max-height:300px;overflow-y:auto;margin-top:6px;border:1px solid #3f3f46;border-radius:8px;background:#18181d}
.row{display:flex;border-bottom:1px solid #27272a}.row.on{background:#3b2a66}
#list button{margin:0;background:none;border-radius:0;padding:11px 12px;font-size:14px}#list .name{flex:1;text-align:left;overflow-wrap:anywhere}#list .star{width:48px;font-size:20px;color:#facc15}
button{margin-top:24px;width:100%;padding:13px;font-size:16px;border:0;border-radius:8px;background:#8b5cf6;color:#fff}
p{padding:10px 12px;border-radius:8px;background:#18181d}.ok{color:#86efac}.bad{color:#fca5a5}</style></head><body>
<form method="post" action="/"><h1>BeeSonic TV settings</h1>
${if (message.isEmpty()) "" else "<p class=\"${if (good) "ok" else "bad"}\">${escape(message)}</p>"}
<h2>THIS TV</h2>${field("Device name", "name", s.name, "maxlength=\"64\"")}
${field("City for the temperature", "city", s.city, "maxlength=\"64\" placeholder=\"empty: found from your internet address\"")}
<h2>CONNECTION</h2>${field("Server address", "server", s.server, "placeholder=\"http://192.168.1.10:4533\"")}
<h2>VIDEO AND CASTING</h2>${choice("YouTube video, at most", "height", s.videoHeight, HEIGHTS.map { it to "${it}p" })}
${check("Full-screen video when a song starts or changes", "full", s.fullVideo)}
${check("Show this TV in the YouTube cast list", "cast", s.cast)}
<h2>VISUALIZER</h2>${check("Visualizer in audio mode (BelViz)", "viz", s.viz)}
${check("Full-screen visualizer when a song starts or changes", "vizFull", s.vizFull)}
${choice("Pack", "vizPack", s.vizPack, VIZ_PACKS)}
${presetList(s)}
${choice("Play", "vizOrder", s.vizOrder, VIZ_ORDERS)}
${choice("Change preset", "vizCycle", s.vizCycle, VIZ_CYCLES)}
${choice("Quality (finer may move less smoothly)", "vizQuality", s.vizQuality, VIZ_QUALITIES)}
<small id="said">These apply as you change them.</small>
${check("At most 30 frames a second (evener on a slow box)", "vizLimit", s.vizLimit)}
${check("Show the frame rate", "vizFps", s.vizFps)}
${accountFields(s.account)}
<p id="autosaid" class="ok" hidden></p>
${s.account?.let { "<input type=\"hidden\" name=\"leave\" value=\"1\" id=\"leave\" disabled><button type=\"button\" class=\"quiet\" id=\"leaveBtn\" data-user=\"${escape(it.user)}\">Disconnect ${escape(it.user)} from this TV</button>" }.orEmpty()}</form>
$AUTOSAVE</body></html>"""

    /** Each change saves itself: a box or a list at once, a text field when it is left or Enter is pressed. The
     *  visualizer's lists have their own (/viz). There is no Save button, so Enter cannot set off Disconnect. */
    private val AUTOSAVE = """<script>(function(){var f=document.querySelector('form'),said=document.getElementById('autosaid'),t,own=['vizOrder','vizPack','vizCycle','vizQuality'];
function tell(text,good){said.hidden=false;said.textContent=text;said.className=good?'ok':'bad'}
function save(){var d=new URLSearchParams(new FormData(f));d.set('auto','1');tell('Saving\u2026',true);
fetch('/',{method:'POST',body:d}).then(function(r){return r.text().then(function(x){tell(x,r.ok)})},function(){tell('The TV did not answer.',false)})}
f.addEventListener('change',function(e){var n=e.target.name;if(!n||e.target.id==='find'||own.indexOf(n)>=0)return;clearTimeout(t);t=setTimeout(save,150)});
f.addEventListener('keydown',function(e){if(e.key==='Enter'&&e.target.tagName==='INPUT'&&e.target.id!=='find'){e.preventDefault();e.target.blur()}});
f.addEventListener('submit',function(e){e.preventDefault()});
var leave=document.getElementById('leaveBtn');if(leave)leave.onclick=function(){if(!confirm('Disconnect '+leave.dataset.user+' from this TV?'))return;document.getElementById('leave').disabled=false;f.submit()}})()</script>"""

    override fun close() {
        scope.cancel()
        socket.close()
    }

    companion object {
        /** Null when the TV is not on a home network. */
        fun start(
            current: () -> TvSettings,
            save: suspend (TvSettings) -> String?,
            host: String? = lanIp(),
            presets: List<String> = emptyList(),
            packs: Map<String, Set<String>> = emptyMap(),
            play: suspend (String) -> Unit = {},
            favorite: suspend (String, Boolean) -> Unit = { _, _ -> },
            playlist: suspend (TvSettings) -> Unit = {},
        ): LanServer? = runCatching {
            if (host == null) return null
            // The same port each time, so the address can be bookmarked.
            val socket = runCatching { ServerSocket(PORT) }.getOrElse { ServerSocket(0) }
            LanServer(socket, host, current, save, presets, packs, play, favorite, playlist).also { it.serve() }
        }.getOrNull()

        private fun lanIp(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                // The cable or Wi-Fi before anything else, such as a VPN.
                .sortedBy { if (it.name.startsWith("eth") || it.name.startsWith("wlan")) 0 else 1 }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
        }.getOrNull()
    }
}
