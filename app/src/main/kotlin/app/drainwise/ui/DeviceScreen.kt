package app.drainwise.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drainwise.MonitorService
import app.drainwise.SetupChecklist
import app.drainwise.data.Capability
import app.drainwise.data.Exporter
import app.drainwise.data.toDomain
import app.drainwise.graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun DeviceScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val g = ctx.graph
    val scope = rememberCoroutineScope()
    val profile = remember { g.probe.profile() }
    val shizuku by g.shizuku.state.collectAsStateWithLifecycle()
    var calVersion by remember { mutableIntStateOf(0) }
    val caps by produceState(emptyList<Capability>(), shizuku, calVersion) {
        value = g.probe.capabilities(g.ledger.learnedCapacityMah(), g.settings.calibration != null)
    }
    var monitor by remember { mutableStateOf(g.settings.monitorEnabled) }
    var alerts by remember { mutableStateOf(g.settings.alertsEnabled) }
    var thrOn by remember { mutableFloatStateOf(g.settings.screenOnThreshold) }
    var thrOff by remember { mutableFloatStateOf(g.settings.screenOffThreshold) }
    var cooldown by remember { mutableFloatStateOf(g.settings.cooldownMinutes.toFloat()) }
    var status by remember { mutableStateOf<String?>(null) }

    fun export(uri: android.net.Uri?, build: suspend () -> String) {
        uri ?: return
        scope.launch {
            status = runCatching {
                val text = build()
                withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(text.toByteArray()) } }
                "Exported"
            }.getOrElse { "Export failed: ${it.message}" }
        }
    }
    suspend fun allStats() = withContext(Dispatchers.IO) {
        val snap = g.battery.snapshot()
        val cap = g.ledger.learnedCapacityMah()
        g.dao.allSessions().map { g.ledger.stats(it.toDomain(), System.currentTimeMillis(), snap, cap) }
    }
    val jsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        export(uri) { g.ledger.flush(); Exporter.ledgerJson(profile, allStats(), g.dao.allSamples()) }
    }
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        export(uri) { Exporter.sessionsCsv(allStats()) }
    }
    val diagLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        export(uri) { Exporter.diagnosticsJson(profile, caps, g.probe.shellDiagnostics()) }
    }

    LazyColumn(modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ScreenTitle("Device", "Capabilities, calibration and controls") }
        item {
            Card {
                Caption("Profile")
                Text("${profile.manufacturer} ${profile.marketName ?: profile.model}", style = MaterialTheme.typography.titleLarge)
                Text("${profile.skin} ${profile.skinVersion ?: ""} · Android ${profile.release} (API ${profile.sdkInt}) · model ${profile.model}", style = MaterialTheme.typography.bodyMedium)
                if (profile.isReferenceDevice) {
                    Pill("Reference profile: Vivo X200 FE", Green)
                    Text("Spec sheet battery ${profile.specCapacityMah} mAh (a published spec, shown for comparison, not a reading).", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { SetupChecklist(showAllDone = true) }
        item { Caption("What this phone exposes") }
        items(caps, key = { it.name }) { c ->
            Card {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(c.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    ConfidenceBadge(c.confidence)
                }
                Text(c.value, style = MaterialTheme.typography.bodyMedium.merge(Tabular))
                c.note?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        item {
            Card {
                Caption("Current calibration")
                val cal = g.settings.calibration
                Text(
                    cal?.let { "Units: ${if (it.toMicroAmps == 1.0) "µA (Android spec)" else "mA (OEM)"} · sign ${if (it.invert) "inverted by OEM" else "spec (negative = draining)"}" }
                        ?: "Learning: unplug and keep the screen on for a few minutes.",
                )
                TextButton(onClick = { g.settings.calibration = null; calVersion++ }) { Text("Re-learn") }
            }
        }
        item {
            Card {
                Caption("Ledger")
                ToggleRow("Live monitor", "Silent notification; records every % change. Off = 15-min watchdog only.", monitor) {
                    monitor = it; g.settings.monitorEnabled = it
                    if (it) MonitorService.start(ctx) else MonitorService.stop(ctx)
                }
            }
        }
        item {
            Card {
                Caption("Drain alerts")
                ToggleRow("Spike notifications", "Checked every 15 minutes, with a cooldown per app", alerts) { alerts = it; g.settings.alertsEnabled = it }
                LabeledSlider("Screen on above", "%.0f %%/h".format(Locale.ROOT, thrOn), thrOn, 5f..60f) { thrOn = it; g.settings.screenOnThreshold = it }
                LabeledSlider("Screen off above", "%.1f %%/h".format(Locale.ROOT, thrOff), thrOff, 1f..15f) { thrOff = it; g.settings.screenOffThreshold = it }
                LabeledSlider("Cooldown", "${cooldown.roundToInt()} min", cooldown, 15f..360f) { cooldown = it; g.settings.cooldownMinutes = it.roundToInt() }
            }
        }
        item {
            Card {
                Caption("Export")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { jsonLauncher.launch("drainwise-ledger.json") }) { Text("Ledger JSON") }
                    FilledTonalButton(onClick = { csvLauncher.launch("drainwise-sessions.csv") }) { Text("CSV") }
                }
                FilledTonalButton(onClick = { diagLauncher.launch("drainwise-diagnostics.json") }) { Text("Diagnostics JSON") }
                Text("No serial numbers, IDs or account data are included.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                status?.let { Text(it) }
            }
        }
        if (profile.manufacturer.equals("vivo", true)) {
            item {
                Card {
                    Caption("${profile.skin} tips")
                    Text(
                        "• Settings → Battery → Background power consumption → Drainwise → Allow\n" +
                            "• Settings → Apps → Drainwise → Autostart: on\n" +
                            "• In Recents, pull Drainwise down to lock it\n" +
                            "• Shizuku stops after a reboot: restart it with Wireless debugging",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        item {
            Text(
                "Drainwise 1.0 · Made with ❤️ by Md Ershadul Haque Khan",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 16.dp),
            )
        }
    }
}

@Composable
private fun ToggleRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, onChange)
    }
}

@Composable
private fun LabeledSlider(label: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.bodyMedium.merge(Tabular))
        }
        Slider(v, onChange, valueRange = range)
    }
}
