package app.drainwise.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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
import app.drainwise.BuildConfig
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

    LazyColumn(modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        item { ScreenTitle("Device", "What your phone shares, and settings") }
        item {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                    Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PhoneAndroid, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text("${profile.manufacturer} ${profile.marketName ?: profile.model}", style = MaterialTheme.typography.titleLarge)
                        Muted("${profile.skin} ${profile.skinVersion ?: ""} · Android ${profile.release} · ${profile.model}")
                    }
                }
                if (profile.isReferenceDevice) {
                    Pill("Tuned for this phone", Green, Icons.Rounded.Verified)
                    Muted("Battery on the spec sheet: ${profile.specCapacityMah} mAh. Shown for comparison only, not measured.")
                }
            }
        }
        item { SetupChecklist(showAllDone = true) }
        item {
            Card {
                var open by rememberSaveable { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Heading(Icons.Rounded.Sensors, "What this phone shares") }
                    Muted(if (open) "Hide" else "${caps.count { it.confidence == app.drainwise.domain.Confidence.EXACT_API || it.confidence == app.drainwise.domain.Confidence.EXACT_SYSTEM }} of ${caps.size} readable · Show")
                }
                if (open) {
                    caps.forEach { c -> CapabilityRow(c) }
                    Muted("Tap a row for details.")
                }
            }
        }
        item {
            Card {
                Heading(Icons.Rounded.Bolt, "Current reading", Amber)
                val cal = g.settings.calibration
                Text(
                    cal?.let { "Units ${if (it.toMicroAmps == 1.0) "µA (Android standard)" else "mA (phone maker)"} · sign ${if (it.invert) "flipped by the phone maker" else "standard"}" }
                        ?: "Learning: unplug and keep the screen on for a few minutes.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = { g.settings.calibration = null; calVersion++ }) { Text("Learn again") }
            }
        }
        item {
            Card {
                Heading(Icons.Rounded.FiberManualRecord, "Recording", Red)
                ToggleRow("Live monitor", "Quiet notification that records every 1% change. Off = a check every 15 minutes.", monitor) {
                    monitor = it; g.settings.monitorEnabled = it
                    if (it) MonitorService.start(ctx) else MonitorService.stop(ctx)
                }
            }
        }
        item {
            Card {
                Heading(Icons.Rounded.NotificationsActive, "Drain alerts", Amber)
                ToggleRow("Warn me about fast drain", "Checked every 15 minutes, at most once per app per cooldown.", alerts) { alerts = it; g.settings.alertsEnabled = it }
                LabeledSlider("Screen on, above", "%.0f%% an hour".format(Locale.ROOT, thrOn), thrOn, 5f..60f) { thrOn = it; g.settings.screenOnThreshold = it }
                LabeledSlider("Screen off, above", "%.1f%% an hour".format(Locale.ROOT, thrOff), thrOff, 1f..15f) { thrOff = it; g.settings.screenOffThreshold = it }
                LabeledSlider("Wait between alerts", "${cooldown.roundToInt()} min", cooldown, 15f..360f) { cooldown = it; g.settings.cooldownMinutes = it.roundToInt() }
            }
        }
        item {
            Card {
                Heading(Icons.Rounded.IosShare, "Export")
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    FilledTonalButton(onClick = { jsonLauncher.launch("drainwise-ledger.json") }) { Text("Ledger JSON") }
                    FilledTonalButton(onClick = { csvLauncher.launch("drainwise-sessions.csv") }) { Text("CSV") }
                }
                FilledTonalButton(onClick = { diagLauncher.launch("drainwise-diagnostics.json") }) { Text("Diagnostics JSON") }
                Muted("No serial numbers, IDs or account data are included.")
                status?.let { Text(it) }
            }
        }
        if (profile.manufacturer.equals("vivo", true)) {
            item {
                Card {
                    Heading(Icons.Rounded.Lightbulb, "${profile.skin} tips", ScreenOnColor)
                    listOf(
                        "Settings → Battery → Background power consumption → Drainwise → Allow",
                        "Settings → Apps → Drainwise → Autostart: on",
                        "In Recents, pull Drainwise down to lock it",
                        "Shizuku stops after a restart: start it again with Wireless debugging",
                    ).forEachIndexed { i, tip ->
                        Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.Top) {
                            Box(Modifier.size(24.dp).background(ScreenOnColor.copy(alpha = 0.2f), CircleShape), contentAlignment = Alignment.Center) {
                                Text("${i + 1}", style = MaterialTheme.typography.labelMedium)
                            }
                            Text(tip, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        item {
            Text(
                "Drainwise ${BuildConfig.VERSION_NAME} · Made with ❤️ by Md Ershadul Haque Khan",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = Space.l),
            )
        }
    }
}

@Composable
private fun CapabilityRow(c: Capability) {
    var open by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open = !open }.padding(vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Column(Modifier.weight(1f)) {
                Text(c.name, style = MaterialTheme.typography.titleSmall)
                Muted(c.value)
            }
            ConfidenceBadge(c.confidence)
        }
        if (open) c.note?.takeIf { it.isNotBlank() }?.let { Muted(it) } ?: run { if (open) Muted(c.confidence.label) }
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
