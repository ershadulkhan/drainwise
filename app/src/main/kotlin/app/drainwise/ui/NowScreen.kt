package app.drainwise.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.Icon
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

    LazyColumn(modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        item { ScreenTitle("Now", "${profile.manufacturer} ${profile.marketName ?: profile.model}") }
        item { SetupChecklist() }
        val b = base
        if (open == null || b == null) {
            item {
                Card {
                    Heading(Icons.Rounded.BatteryStd, "Getting ready")
                    Text("Recording starts with the next battery change, or when you plug in or unplug.", style = MaterialTheme.typography.bodyLarge)
                }
            }
            return@LazyColumn
        }
        val (stats, at) = b
        // The user is looking at the screen, so it is on: extend the last computed SOT live.
        val live = (now - at).coerceAtLeast(0)
        val sot = stats.screenOnMs + live
        val elapsed = stats.elapsedMs + live
        val off = (elapsed - sot).coerceAtLeast(0)
        val level = snap?.level ?: stats.endLevel
        val charging = open.type == SessionType.CHARGE
        val accent = if (charging) Green else Blue

        // Hero: battery ring + screen-on time
        item {
            Card {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    BatteryRing(level, charging) {
                        Icon(
                            if (charging) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd, null,
                            tint = if (charging) Green else levelColor(level), modifier = Modifier.size(22.dp),
                        )
                        Text("$level%", style = MaterialTheme.typography.displaySmall.merge(Tabular))
                        Text(if (charging) "Charging" else "On battery", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(Space.xs))
                    Caption(if (charging) "Screen on while charging" else "Screen on since unplug")
                    Text(formatHms(sot), style = MaterialTheme.typography.displayLarge.merge(Tabular), fontSize = 56.sp)
                    ConfidenceBadge(if (exactScreen) Confidence.EXACT_SYSTEM else Confidence.ESTIMATED_RECEIVER)
                    Muted("${if (charging) "Plugged in" else "Unplugged"} at ${time(open.startMillis)} · ${open.startLevel}% → $level%")
                }
            }
        }

        // Where the time went: screen on vs off
        item {
            Card {
                Heading(Icons.Rounded.Contrast, "Screen on vs off", ScreenOnColor)
                SplitBar(listOf(sot.toFloat() to ScreenOnColor, off.toFloat() to ScreenOffColor))
                Row(Modifier.fillMaxWidth()) {
                    Legend(ScreenOnColor, "Screen on", friendly(sot), Modifier.weight(1f))
                    Legend(ScreenOffColor, "Screen off", friendly(off), Modifier.weight(1f))
                    Legend(MaterialTheme.colorScheme.outline, "Total", friendly(elapsed), Modifier.weight(1f))
                }
            }
        }

        // Drain speed (only meaningful on battery)
        if (!charging) {
            item {
                Card {
                    Heading(Icons.Rounded.Speed, "Drain speed", Blue)
                    val rate = stats.drainPerScreenOnHour
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Text(
                            rate?.let { "%.1f%%".format(Locale.ROOT, it) } ?: "Measuring…",
                            style = MaterialTheme.typography.headlineMedium.merge(Tabular), fontWeight = FontWeight.Bold,
                        )
                        if (rate != null) Muted("per hour of screen", Modifier.padding(bottom = 6.dp))
                    }
                    DrainMeter(rate)
                    if (rate == null) Muted("Shows after 5 minutes of screen time and a 1% drop.")
                }
            }
        }

        // Small facts
        item {
            val cal = g.settings.calibration
            val ma = snap?.currentRaw?.let { raw -> cal?.milliAmps(raw) }
            TileRow {
                IconTile(
                    Icons.Rounded.BatteryChargingFull, accent,
                    stats.mah?.let { "%.0f mAh".format(Locale.ROOT, it) } ?: "—",
                    if (charging) "Added" else "Used", Modifier.weight(1f),
                ) { ConfidenceBadge(stats.mahConfidence) }
                IconTile(
                    Icons.Rounded.Bolt, Amber,
                    ma?.let { "%.0f mA".format(Locale.ROOT, it) } ?: if (snap?.currentRaw == null) "—" else "Learning",
                    "Current", Modifier.weight(1f),
                ) { ConfidenceBadge(if (snap?.currentRaw == null) Confidence.OEM_RESTRICTED else Confidence.EXACT_API) }
                IconTile(
                    Icons.Rounded.Thermostat, Red,
                    snap?.tempDeciC?.let { "%.1f°C".format(Locale.ROOT, it / 10.0) } ?: "—",
                    "Temperature", Modifier.weight(1f),
                )
            }
        }

        // Graph
        item {
            Card {
                Heading(Icons.Rounded.Timeline, "Battery over this session", accent)
                val pts = samples.map { it.toDomainSample() } + LevelSample(now, level, charging)
                LevelGraph(pts, color = accent)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Muted(time(open.startMillis))
                    Text("now", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        item { Spacer(Modifier.height(Space.s)) }
    }
}

fun app.drainwise.data.SampleEntity.toDomainSample() = LevelSample(atMillis, level, plugged, screenOnMs)

fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
fun signed(n: Int) = if (n > 0) "+$n%" else "$n%"
