package app.drainwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drainwise.SetupChecklist
import app.drainwise.data.BatterySnapshot
import app.drainwise.domain.Confidence
import app.drainwise.domain.LevelSample
import app.drainwise.domain.SessionStats
import app.drainwise.domain.SessionType
import app.drainwise.domain.formatHms
import app.drainwise.graph
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NowScreen(modifier: Modifier) {
    val g = LocalContext.current.graph
    val sessions by remember { g.ledger.sessionsFlow() }.collectAsStateWithLifecycle(emptyList())
    val open = sessions.firstOrNull { it.isOpen }
    val now by tickingNow()
    val snap by produceState<BatterySnapshot?>(null) {
        while (true) {
            value = g.battery.snapshot()
            delay(5_000)
        }
    }
    val profile = remember { g.probe.profile() }
    val capacity by produceState<Double?>(null, sessions.size) { value = g.ledger.learnedCapacityMah() ?: profile.specCapacityMah?.toDouble() }
    var base by remember { mutableStateOf<Pair<SessionStats, Long>?>(null) }
    LaunchedEffect(open?.id, snap?.level, snap?.plugged, capacity) {
        while (open != null) {
            val t = System.currentTimeMillis()
            base = g.ledger.stats(open, t, snap, capacity) to t
            delay(30_000)
        }
    }
    val samples by remember(open?.startMillis) { g.dao.samplesFlow(open?.startMillis ?: Long.MAX_VALUE) }.collectAsStateWithLifecycle(emptyList())
    val exactScreen = remember(now / 60_000) { g.usage.hasUsageAccess() }

    LazyColumn(modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { ScreenTitle("Now", "${profile.manufacturer} ${profile.model} · ${profile.skin} ${profile.skinVersion ?: ""} · Android ${profile.release}") }
        item { SetupChecklist() }
        val b = base
        if (open == null || b == null) {
            item { Card { Caption("Waiting"); Text("The first session starts with the next battery reading or plug change.") } }
            return@LazyColumn
        }
        val (stats, at) = b
        // The user is looking at the screen, so it is on: extend the last computed SOT live.
        val live = (now - at).coerceAtLeast(0)
        val sot = stats.screenOnMs + live
        val elapsed = stats.elapsedMs + live
        val level = snap?.level ?: stats.endLevel
        val charging = open.type == SessionType.CHARGE
        item {
            Card {
                Caption(if (charging) "Screen on while charging" else "Screen on since unplug")
                Text(formatHms(sot), style = MaterialTheme.typography.displayLarge.merge(Tabular), fontSize = 64.sp)
                ConfidenceBadge(if (exactScreen) Confidence.EXACT_SYSTEM else Confidence.ESTIMATED_RECEIVER)
                Text(
                    "Since ${time(open.startMillis)} at ${open.startLevel}% · now $level% (${signed(level - open.startLevel)})",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            TileRow {
                StatTile("Screen off", formatHms((elapsed - sot).coerceAtLeast(0)), Modifier.weight(1f))
                StatTile("Elapsed", formatHms(elapsed), Modifier.weight(1f))
            }
        }
        item {
            TileRow {
                StatTile(if (charging) "mAh added" else "mAh used", stats.mah?.let { "%.0f".format(Locale.ROOT, it) } ?: "—", Modifier.weight(1f)) {
                    ConfidenceBadge(stats.mahConfidence)
                }
                val rate = stats.drainPerScreenOnHour
                StatTile("Per SOT hour", rate?.let { "%.1f %%".format(Locale.ROOT, it) } ?: "—", Modifier.weight(1f)) {
                    Text("battery used per hour of screen", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item {
            val cal = g.settings.calibration
            val ma = snap?.currentRaw?.let { raw -> cal?.milliAmps(raw) }
            TileRow {
                StatTile("Current", ma?.let { "%.0f mA".format(Locale.ROOT, it) } ?: if (snap?.currentRaw == null) "—" else "Calibrating", Modifier.weight(1f)) {
                    ConfidenceBadge(if (snap?.currentRaw == null) Confidence.OEM_RESTRICTED else Confidence.EXACT_API)
                }
                StatTile("Temperature", snap?.tempDeciC?.let { "%.1f °C".format(Locale.ROOT, it / 10.0) } ?: "—", Modifier.weight(1f))
            }
        }
        item {
            Card {
                Caption("This session")
                val pts = samples.map { it.toDomainSample() } + LevelSample(now, level, charging)
                LevelGraph(pts)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(time(open.startMillis), style = MaterialTheme.typography.labelSmall)
                    Text("now", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

fun app.drainwise.data.SampleEntity.toDomainSample() = LevelSample(atMillis, level, plugged, screenOnMs)

fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
fun signed(n: Int) = if (n > 0) "+$n%" else "$n%"
