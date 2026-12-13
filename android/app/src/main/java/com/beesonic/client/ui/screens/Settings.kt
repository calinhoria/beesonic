package com.beesonic.client.ui.screens

import kotlinx.coroutines.flow.sample
import androidx.compose.runtime.remember
import kotlinx.coroutines.FlowPreview
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.beesonic.client.ui.C
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.launch
import com.beesonic.client.ui.components.app

@Composable
fun SettingsScreen(back: () -> Unit, signedOut: () -> Unit) {
    val a = app()
    val connected by a.connect.connected.collectAsStateWithLifecycle()
    val devices by a.connect.devices.collectAsStateWithLifecycle()
    val localAddress by a.prefs.localAddresses.collectAsStateWithLifecycle()
    val localConnection by a.api.localConnection.collectAsStateWithLifecycle()
    var localAddressDraft by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var deviceName by remember { androidx.compose.runtime.mutableStateOf(a.prefs.deviceName) }
    var deviceNameDraft by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = C.text) }
            Text("Settings", style = MaterialTheme.typography.headlineMedium, color = C.text)
        }
        Column(Modifier.padding(top = 16.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()).navigationBarsPadding().padding(bottom = 90.dp)) {
            Info("Server", a.prefs.server)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val address = localAddress.ifEmpty { "Not set" }
                    Info("Local address", if (connected && localConnection == localAddress) "$address · In use" else address)
                }
                androidx.compose.material3.TextButton({ localAddressDraft = localAddress }) { Text("Edit") }
            }
            Info("Signed in as", a.prefs.user)
            Info("Sync", if (connected) "Connected · ${devices.size} device${if (devices.size == 1) "" else "s"} online" else "Reconnecting…")
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Info("This device", "$deviceName (${a.prefs.deviceId})") }
                androidx.compose.material3.TextButton({ deviceNameDraft = deviceName }) { Text("Edit name") }
            }
            CrossfadeSettings()
            YoutubeSettings()
            OfflineSettings()
            Button(
                onClick = { a.connect.stop(); a.unbindService(); a.prefs.signOut(); signedOut() },
                modifier = Modifier.fillMaxWidth().padding(top = 28.dp).height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = C.surface2, contentColor = Color(0xFFF87171)),
            ) { Text("Sign out") }
        }
    }
    localAddressDraft?.let { draft ->
        val normalized = com.beesonic.client.data.LocalServer.normalize(draft)
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { localAddressDraft = null },
            title = { Text("Local address") },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = draft, onValueChange = { localAddressDraft = it },
                    label = { Text("Address") }, placeholder = { Text("192.168.1.10:4533") }, singleLine = true,
                    isError = normalized == null,
                    supportingText = {
                        Text(if (normalized == null) "Enter a private IPv4 address and optional port"
                        else "Used on the same Wi-Fi subnet. Leave blank to disable.")
                    },
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(enabled = normalized != null, onClick = {
                    a.prefs.localAddress = normalized.orEmpty()
                    localAddressDraft = null
                }) { Text("Save") }
            },
            dismissButton = { androidx.compose.material3.TextButton({ localAddressDraft = null }) { Text("Cancel") } },
        )
    }
    deviceNameDraft?.let { draft ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deviceNameDraft = null },
            title = { Text("Device name") },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = draft, onValueChange = { deviceNameDraft = it.take(64) },
                    label = { Text("Name") }, placeholder = { Text(a.prefs.defaultDeviceName) }, singleLine = true,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton({
                    a.prefs.deviceName = draft
                    deviceName = a.prefs.deviceName
                    deviceNameDraft = null
                }) { Text("Save") }
            },
            dismissButton = { androidx.compose.material3.TextButton({ deviceNameDraft = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Info(label: String, value: String) {
    Column(Modifier.padding(vertical = 10.dp)) {
        Text(label, color = C.muted, style = MaterialTheme.typography.bodySmall)
        Text(value, color = C.text, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Crossfade is the server's, the same for every device: the web's Settings has the same choices. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CrossfadeSettings() {
    val a = app()
    val connected by a.connect.connected.collectAsStateWithLifecycle()
    val state by a.connect.state.collectAsStateWithLifecycle()
    val ready = connected && state != null
    val seconds = state?.fade ?: 0
    // The length to go back to when it is switched on again.
    var last by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(5) }
    if (seconds > 0) last = seconds
    Text("Crossfade", color = C.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 22.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Fade one song into the next", color = C.text, modifier = Modifier.weight(1f))
        androidx.compose.material3.Switch(seconds > 0, { on -> a.connect.cmd("fade") { put("sec", if (on) last else 0) } }, enabled = ready)
    }
    if (seconds == 0) return
    Text("Length (seconds)", color = C.muted, style = MaterialTheme.typography.bodySmall)
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
        for (n in 3..12) androidx.compose.material3.FilterChip(seconds == n, { a.connect.cmd("fade") { put("sec", n) } }, { Text("$n") }, enabled = ready)
    }
    Text("Curve", color = C.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
        for ((key, label) in listOf("equal_power" to "Equal power", "linear" to "Linear", "logarithmic" to "Logarithmic", "exponential" to "Exponential", "s_curve" to "S-curve"))
            androidx.compose.material3.FilterChip(state?.fadeCurve == key, { a.connect.cmd("fade") { put("mode", key) } }, { Text(label) }, enabled = ready)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Also fade when skipping", color = C.text, modifier = Modifier.weight(1f))
        androidx.compose.material3.Switch(state?.fadeNext == true, { on -> a.connect.cmd("fade") { put("on", on) } }, enabled = ready)
    }
}

/** The account's YouTube settings, kept by the server for every device. */
@Composable
private fun YoutubeSettings() {
    val a = app()
    val connected by a.connect.connected.collectAsStateWithLifecycle()
    val state by a.connect.state.collectAsStateWithLifecycle()
    val ready = connected && state != null
    val on = state?.noYoutube != true
    Text("YouTube", color = C.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 22.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Use YouTube", color = C.text, modifier = Modifier.weight(1f))
        androidx.compose.material3.Switch(on, { v -> a.connect.cmd("youtube") { put("on", v) } }, enabled = ready)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Save played songs to the library", color = C.text, modifier = Modifier.weight(1f))
        androidx.compose.material3.Switch(state?.noAutoDownload != true, { v -> a.connect.cmd("autodownload") { put("on", v) } }, enabled = ready && on)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, FlowPreview::class)
@androidx.compose.runtime.Composable
private fun OfflineSettings() {
    val a = androidx.compose.ui.platform.LocalContext.current.applicationContext as com.beesonic.client.BeeSonicApp
    val off by a.connect.offline.collectAsState()
    val entries by remember { a.offline.entries.sample(1500) }.collectAsState(a.offline.entries.value)
    val busy by a.offline.busy.collectAsState(false)
    val saved by remember { a.offline.saved.sample(1000) }.collectAsState(a.offline.saved.value)
    val waiting by a.offline.pending.collectAsState()
    val target by remember { a.offline.target.sample(1000) }.collectAsState(0)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var auto by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(a.prefs.offlineAuto) }
    var wifi by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(a.prefs.offlineWifiOnly) }
    var budget by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(a.prefs.offlineBudget) }
    var confirm by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val folder by a.offline.folder.collectAsState()
    val note by a.offline.note.collectAsState()
    val catalog by a.api.catalog.collectAsState()
    val catalogProgress by a.api.catalogProgress.collectAsState()
    var catalogError by remember { androidx.compose.runtime.mutableStateOf(false) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) a.offline.setFolder(uri) }
    val def = a.offline.defaultBudget()
    val gb = entries.values.sumOf { it.size } / 1e9
    Text("Offline", color = C.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 22.dp))
    Text("${entries.size} songs · ${"%.1f".format(gb)} GB on this phone" + if (busy && target > 0) (if (waiting > 0) " · downloading $waiting missing" else " · checking, $saved of $target found") else "", color = C.muted, style = MaterialTheme.typography.bodySmall)
    Text("Offline folder", color = C.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
    Text(if (folder.isEmpty()) "Not set — choose where songs are saved" else a.offline.folderName(), color = C.text, style = MaterialTheme.typography.bodyLarge)
    Row {
        androidx.compose.material3.OutlinedButton({ picker.launch(null) }, Modifier.padding(top = 6.dp)) { Text(if (folder.isEmpty()) "Choose folder" else "Change folder") }
        if (folder.isNotEmpty()) androidx.compose.material3.TextButton({ a.offline.setFolder(null) }, Modifier.padding(top = 6.dp)) { Text("Clear", color = C.muted) }
    }
    @androidx.compose.runtime.Composable
    fun Sw(label: String, v: Boolean, f: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = C.text, modifier = Modifier.weight(1f)); androidx.compose.material3.Switch(v, f)
    }
    if (note.isNotEmpty()) Text(note, color = androidx.compose.ui.graphics.Color(0xFFFBBF24), style = MaterialTheme.typography.bodySmall)
    Sw("Offline mode (no server)", off) { a.connect.setOffline(it) }
    Sw("Auto-cache what I play", auto) { auto = it; a.prefs.offlineAuto = it }
    Sw("Download on Wi-Fi only", wifi) { wifi = it; a.prefs.offlineWifiOnly = it }
    Text(if (budget < 0) "Space budget: everything, until the phone is nearly full" else "Space budget (songs)", color = C.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
        for (n in listOf(0, 100, 250, 500, 1000, 2000, -1)) androidx.compose.material3.FilterChip(budget == n, { budget = n; a.prefs.offlineBudget = n; a.offline.applyBudget() }, { Text(if (n == 0) "Auto ($def)" else if (n < 0) "All songs" else "$n") })
    }
    if (budget < 0) {
        Text("Offline catalog", color = C.text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        val status = catalog?.let {
            val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                .format(java.util.Date(it.syncedAt))
            "Ready · ${it.songCount} songs · Last synced $date"
        } ?: "Waiting for the first sync with your server"
        Text(status, color = C.muted, style = MaterialTheme.typography.bodySmall)
        catalogProgress?.let { Text(it, color = C.muted, style = MaterialTheme.typography.bodySmall) }
        if (catalogError) Text("Couldn’t sync. Check that the server is reachable.", color = C.muted, style = MaterialTheme.typography.bodySmall)
        androidx.compose.material3.TextButton(
            enabled = catalogProgress == null,
            onClick = {
                catalogError = false
                scope.launch {
                    try {
                        a.api.refreshCatalog()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        catalogError = true
                    }
                }
            },
        ) { Text("Sync catalog now") }
    }
    // A folder the user chose holds the user's files: the app does not wipe it.
    Row(Modifier.padding(top = 6.dp)) {
        androidx.compose.material3.TextButton({ confirm = true }, enabled = folder.isEmpty()) { Text("Clear cache") }
    }
    if (folder.isNotEmpty()) Text("Clear cache is off for a folder you chose. Remove songs one by one, or delete the files yourself.",
        color = C.muted, style = MaterialTheme.typography.bodySmall)
    if (confirm) androidx.compose.material3.AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Clear offline cache?") }, text = { Text("Removes every song saved on this phone, including pinned playlists.") },
        confirmButton = { androidx.compose.material3.TextButton({ a.offline.clearAll(); confirm = false }) { Text("Clear") } },
        dismissButton = { androidx.compose.material3.TextButton({ confirm = false }) { Text("Cancel") } })
}
