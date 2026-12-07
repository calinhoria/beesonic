package com.beesonic.client.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beesonic.client.data.DlItem
import com.beesonic.client.data.DlTrack
import com.beesonic.client.data.YtProg
import com.beesonic.client.ui.C
import com.beesonic.client.ui.LocalUi
import com.beesonic.client.ui.components.Cover
import com.beesonic.client.ui.components.RemoteCover
import com.beesonic.client.ui.components.SectionTitle
import com.beesonic.client.ui.components.app
import kotlinx.coroutines.launch

private const val PAGE = 50
private val Red = Color(0xFFFB7185)
private val Green = Color(0xFF34D399)

/** The server's download queue: items in progress (live) and finished ones, paged. Admins can pause / resume / cancel. */
@Composable
fun DownloadsList(state: LazyListState) {
    val a = app(); val ui = LocalUi.current
    val scope = rememberCoroutineScope()
    val tick by a.connect.dl.collectAsStateWithLifecycle()
    val live by a.connect.dlLive.collectAsStateWithLifecycle()
    val songLive by a.connect.yt.collectAsStateWithLifecycle()
    var active by remember { mutableStateOf<List<DlItem>?>(null) }
    var done by remember { mutableStateOf<List<DlItem>>(emptyList()) }
    var total by remember { mutableStateOf(0) }
    var parallel by remember { mutableStateOf(1) }
    var admin by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    val open = remember { mutableStateMapOf<Long, Boolean>() }
    val tracks = remember { mutableStateMapOf<Long, List<DlTrack>>() } // finished batches, loaded when expanded
    LaunchedEffect(tick) { // any queue change: reload both lists
        kotlinx.coroutines.delay(250)
        runCatching {
            val act = a.api.ytDownloads(true, 0, 200)
            val first = a.api.ytDownloads(false, 0, maxOf(PAGE, done.size))
            active = act.items; done = first.items; total = first.total; parallel = act.parallel; admin = act.admin
        }.onFailure { ui.message = it.message }
    }
    val nearEnd by remember { derivedStateOf { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= state.layoutInfo.totalItemsCount - 5 } == true } }
    LaunchedEffect(nearEnd, done.size, total) {
        if (nearEnd && !loadingMore && done.size < total) {
            loadingMore = true
            runCatching { a.api.ytDownloads(false, done.size, PAGE) }.onSuccess { p -> done = (done + p.items).distinctBy { it.id }; total = p.total }
            loadingMore = false
        }
    }
    val ctl = { action: String, id: Long? -> scope.launch { runCatching { a.api.ytDownloadCtl(action, id) }.onFailure { ui.message = it.message } }; Unit }
    val toggle = { d: DlItem ->
        val now = open[d.id] != true
        open[d.id] = now
        if (now && d.tracks.isEmpty() && tracks[d.id] == null) scope.launch { runCatching { tracks[d.id] = a.api.ytDownloadTracks(d.id) } }
        Unit
    }
    LazyColumn(state = state, contentPadding = PaddingValues(bottom = 24.dp)) {
        if (admin) item {
            var menu by remember { mutableStateOf(false) }
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column {
                        AssistChip(onClick = { menu = true }, label = { Text("$parallel at a time") }, shape = CircleShape, border = null,
                            colors = AssistChipDefaults.assistChipColors(containerColor = C.surface2, labelColor = C.text))
                        DropdownMenu(menu, { menu = false }) {
                            (1..4).forEach { n -> DropdownMenuItem(text = { Text("$n at a time") }, onClick = {
                                menu = false; parallel = n
                                scope.launch { runCatching { a.api.ytDownloadCtl("parallel", n = n) }.onFailure { ui.message = it.message } }
                            }) }
                        }
                    }
                }
                item { CtlChip("Pause all", Icons.Filled.Pause) { ctl("pause", null) } }
                item { CtlChip("Resume all", Icons.Filled.PlayArrow) { ctl("resume", null) } }
                item { CtlChip("Cancel all", Icons.Filled.Close, Red) { ctl("cancel", null) } }
            }
        }
        item { SectionTitle(if (active.isNullOrEmpty()) "In progress" else "In progress · ${active!!.size}") }
        val act = active
        if (act == null) item { Note("Loading…") }
        else if (act.isEmpty()) item { Note("Nothing downloading. Swipe a YouTube search result, or add a YouTube playlist.") }
        else items(act, key = { "a" + it.id }) { d ->
            Column {
                ItemRow(d, live[d.id], admin, open[d.id] == true, { toggle(d) }, ctl, null)
                if (open[d.id] == true) d.tracks.forEach { TrackLine(it, songLive[it.ytId]) }
            }
        }
        item { SectionTitle(if (total > 0) "Downloaded · $total" else "Downloaded") }
        if (active != null && done.isEmpty()) item { Note("No downloads yet.") }
        items(done, key = { "d" + it.id }) { d ->
            Column {
                ItemRow(d, null, false, open[d.id] == true, { toggle(d) }, ctl,
                    if (d.kind == "single" && d.state == "done" && d.song > 0) ({ a.connect.playQueue(listOf(d.song), 0, false, d.title) }) else null)
                if (open[d.id] == true) (tracks[d.id] ?: emptyList()).forEach { TrackLine(it, null) }
            }
        }
    }
}

@Composable private fun Note(t: String) =
    Text(t, color = C.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

@Composable
private fun CtlChip(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color = C.text, onClick: () -> Unit) =
    AssistChip(onClick = onClick, label = { Text(label) }, leadingIcon = { Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp)) }, shape = CircleShape,
        border = null, colors = AssistChipDefaults.assistChipColors(containerColor = C.surface2, labelColor = tint))

@Composable
private fun ItemRow(d: DlItem, live: YtProg?, admin: Boolean, expanded: Boolean, onToggle: () -> Unit, ctl: (String, Long?) -> Unit, onPlay: (() -> Unit)?) {
    val openState = d.state == "queued" || d.state == "running" || d.state == "paused"
    val stage = live?.st ?: d.stage
    val pct = live?.pct ?: d.pct
    val batch = d.kind == "batch"
    val click = onPlay ?: if (batch) onToggle else null
    Row(Modifier.fillMaxWidth().let { if (click != null) it.clickable(onClick = click) else it }.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (!batch && d.state == "done" && d.song > 0) Cover("tr_${d.song}", 96, Modifier.size(48.dp)) else RemoteCover(d.cover, Modifier.size(48.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (batch) { Icon(Icons.Filled.QueueMusic, null, tint = C.muted, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)) }
                Text(d.title, color = C.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val from = when (d.source) { "search" -> "Search"; "playlist" -> "Added"; "play" -> "Played"; else -> "" }
            val what = if (batch) "Playlist · ${d.done} / ${d.total}" + (if (d.failed > 0) " · ${d.failed} failed" else "") else d.artist
            Text(listOf(what, from, d.user, ago(if (d.finished > 0) d.finished else d.created)).filter { it.isNotEmpty() }.joinToString(" · "),
                color = C.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (d.state == "error" && d.error.isNotEmpty()) Text(d.error, color = Red, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (openState) LinearProgressIndicator(
                progress = { if (stage == "converting") 1f else (pct / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                color = if (d.state == "paused") C.muted else C.accentLight, trackColor = Color.White.copy(.12f),
            )
        }
        Spacer(Modifier.width(8.dp))
        when {
            d.state == "done" -> Icon(Icons.Filled.Check, "Downloaded", tint = Green, modifier = Modifier.size(18.dp))
            d.state == "error" -> Text("Failed", color = Red, style = MaterialTheme.typography.labelSmall)
            d.state == "canceled" -> Text("Cancelled", color = C.muted, style = MaterialTheme.typography.labelSmall)
            d.state == "paused" -> Text("Paused", color = C.muted, style = MaterialTheme.typography.labelSmall)
            d.state == "queued" -> Text("Waiting", color = C.muted, style = MaterialTheme.typography.labelSmall)
            stage == "converting" -> Text("Finishing", color = C.muted, style = MaterialTheme.typography.labelSmall)
            else -> Text("${pct.toInt()}%", color = C.muted, style = MaterialTheme.typography.labelSmall)
        }
        if (batch) Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, "Songs", tint = C.muted, modifier = Modifier.padding(start = 4.dp).size(20.dp))
        if (admin && openState) {
            IconButton(onClick = { ctl(if (d.state == "paused") "resume" else "pause", d.id) }) {
                Icon(if (d.state == "paused") Icons.Filled.PlayArrow else Icons.Filled.Pause, if (d.state == "paused") "Resume" else "Pause", tint = C.text)
            }
            IconButton(onClick = { ctl("cancel", d.id) }) { Icon(Icons.Filled.Close, "Cancel", tint = C.muted) }
        } else Spacer(Modifier.width(12.dp))
    }
}

@Composable
private fun TrackLine(t: DlTrack, live: YtProg?) {
    val st = if (t.state == "running" && live != null && live.st != "done" && live.st != "error") live.st else t.state
    Row(Modifier.fillMaxWidth().padding(start = 76.dp, end = 16.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${t.idx + 1}", color = C.muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(24.dp))
        Text(listOf(t.title, t.artist).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            color = when (t.state) { "done" -> C.text; "error" -> Red; else -> C.muted })
        Text(when { t.state == "done" -> "✓"; t.state == "error" -> "Failed"; t.state == "canceled" -> "–"
            st == "converting" -> "…"; t.state == "running" -> "${(live?.pct ?: t.pct).toInt()}%"; else -> "" },
            color = if (t.state == "done") Green else if (t.state == "error") Red else C.muted, style = MaterialTheme.typography.labelSmall)
    }
}

private fun ago(sec: Long): String {
    val d = System.currentTimeMillis() / 1000 - sec
    return when {
        d < 60 -> "just now"
        d < 3600 -> "${d / 60} min ago"
        d < 86400 -> "${d / 3600} h ago"
        d < 7 * 86400 -> "${d / 86400} d ago"
        else -> java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(sec * 1000))
    }
}
