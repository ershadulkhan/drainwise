package app.drainwise.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drainwise.SetupChecklist
import app.drainwise.data.BatterySnapshot
import app.drainwise.domain.AppDrain
import app.drainwise.domain.LevelSample
import app.drainwise.domain.SessionStats
import app.drainwise.domain.SessionType
import app.drainwise.domain.Span
import app.drainwise.domain.UsageWindow
import app.drainwise.graph
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Home: everything since you last unplugged, as one graph from 100% to 0%, colored by what the phone was doing. */
@Composable
fun NowScreen(modifier: Modifier, onOpenApps: () -> Unit = {}) {
    val g = LocalContext.current.graph
    val sessions by remember { g.ledger.sessionsFlow() }.collectAsStateWithLifecycle(emptyList())
    val open = sessions.firstOrNull { it.isOpen }
    val run = sessions.firstOrNull { it.type == SessionType.DISCHARGE } // the last battery run, finished or not
    val start = run?.startMillis ?: open?.startMillis
    val now by tickingNow()
    val snap by produceState<BatterySnapshot?>(null) {
        while (true) {
            value = g.battery.snapshot()
            delay(5_000)
        }
    }
    val profile = remember { g.probe.profile() }
    val capacity by produceState<Double?>(null, sessions.size) { value = g.ledger.learnedCapacityMah() ?: profile.specCapacityMah?.toDouble() }
    var window by remember { mutableStateOf<UsageWindow?>(null) }
    var runStats by remember { mutableStateOf<SessionStats?>(null) }
    var openStats by remember { mutableStateOf<SessionStats?>(null) }
    var apps by remember { mutableStateOf<List<AppDrain>>(emptyList()) }
    LaunchedEffect(start, open?.id, snap?.level, snap?.plugged, capacity) {
        while (start != null) {
            val t = System.currentTimeMillis()
            window = g.apps.window(start, t)
            runStats = run?.let { g.ledger.stats(it, t, snap, capacity) }
            openStats = open?.let { if (it.id == run?.id) runStats else g.ledger.stats(it, t, snap, capacity) }
            apps = run?.let { g.apps.sessionDrain(it, t, snap?.level ?: 0) }.orEmpty()
            delay(30_000)
        }
    }
    val samples by remember(start) { g.dao.samplesFlow(start ?: Long.MAX_VALUE) }.collectAsStateWithLifecycle(emptyList())

    LazyColumn(modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        item { ScreenTitle("Battery", "${profile.manufacturer} ${profile.marketName ?: profile.model}") }
        item { SetupChecklist() }
        val w = window
        if (start != null && w == null) { item { Muted("Loading…") }; return@LazyColumn }
        if (start == null || w == null) {
            item {
                Card {
                    Heading(Icons.Rounded.BatteryStd, "Getting ready")
                    Text("The graph starts the next time you unplug the phone.", style = MaterialTheme.typography.bodyLarge)
                }
            }
            return@LazyColumn
        }
        val charging = open?.type == SessionType.CHARGE
        val level = snap?.level ?: samples.lastOrNull()?.level ?: open?.startLevel ?: 0
        // The user is looking at the screen, so it is on now: stretch the last reading to this second.
        val screenOn = w.screenOn + Span(w.end, now)
        val chargeSpans = sessions.filter { it.type == SessionType.CHARGE && (it.endMillis ?: now) > start }
            .map { Span(maxOf(start, it.startMillis), it.endMillis ?: now) }
        val states = PhoneStates.of(start, now, screenOn, chargeSpans)
        val points = samples.map { it.toDomainSample() } + LevelSample(now, level, charging)
        fun levelAt(t: Long) = points.lastOrNull { it.atMillis <= t }?.level ?: points.first().level
        fun dropIn(spans: List<Span>) = spans.sumOf { (levelAt(it.start) - levelAt(it.end)).coerceAtLeast(0) }
        val usedOn = dropIn(states.screenOn)
        val usedOff = dropIn(states.screenOff)
        val total = (now - start).coerceAtLeast(1)

        // 1. Where the battery is now
        item {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                    BatteryRing(level, charging, 112.dp) {
                        Text("$level%", style = MaterialTheme.typography.headlineMedium.merge(Tabular), fontWeight = FontWeight.Bold)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(if (charging) "Charging" else "On battery", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = if (charging) Green else MaterialTheme.colorScheme.onSurface)
                        Text("${friendly(total)} since unplug", style = MaterialTheme.typography.titleMedium)
                        Muted("Unplugged at ${time(start)} with ${run?.startLevel ?: level}%")
                    }
                }
            }
        }

        // 2. The answer in two bars: time, then battery
        item {
            Card {
                Caption("Time since unplug")
                SplitBar(listOf(states.screenOnMs.toFloat() to ScreenOnColor, states.screenOffMs.toFloat() to ScreenOffColor, states.chargingMs.toFloat() to Green), height = 22.dp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    BigStat(ScreenOnColor, "Screen on", friendly(states.screenOnMs), "${pct(states.screenOnMs, total)}% of the time", Modifier.weight(1f))
                    BigStat(ScreenOffColor, "Screen off", friendly(states.screenOffMs), "${pct(states.screenOffMs, total)}% of the time", Modifier.weight(1f))
                    if (states.chargingMs > 0) BigStat(Green, "Charging", friendly(states.chargingMs), "${pct(states.chargingMs, total)}%", Modifier.weight(0.8f))
                }
                if (usedOn + usedOff > 0) {
                    Spacer(Modifier.height(Space.xs))
                    Caption("Battery used: ${usedOn + usedOff}%")
                    SplitBar(listOf(usedOn.toFloat() to ScreenOnColor, usedOff.toFloat() to ScreenOffColor), height = 22.dp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        BigStat(ScreenOnColor, "With screen on", "$usedOn%", rate(usedOn, states.screenOnMs), Modifier.weight(1f))
                        BigStat(ScreenOffColor, "With screen off", "$usedOff%", rate(usedOff, states.screenOffMs), Modifier.weight(1f))
                    }
                }
            }
        }

        // 3. The graph, 100% down to 0%
        item {
            Card {
                Caption("Battery level")
                BatteryChart(points, start, now, states, height = 230.dp, appAt = { t -> w.appAt(t)?.let { g.catalog.meta(it).label } })
                Muted("Tap or slide on the graph to see the time, the level and the app that was open.")
            }
        }

        // 4. Which apps used it
        if (apps.isNotEmpty()) {
            item {
                Card {
                    Caption("Apps that used the most")
                    val top = apps.take(5)
                    val max = top.maxOf { it.attributedPct }.coerceAtLeast(0.1)
                    top.forEach { d ->
                        val a = w.apps[d.pkg]
                        Row(Modifier.fillMaxWidth().clickable(onClick = onOpenApps), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            AppIcon(d.pkg, 38.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(g.catalog.meta(d.pkg).label, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(1f))
                                    Text("%.1f%%".format(Locale.ROOT, d.attributedPct), style = MaterialTheme.typography.titleMedium.merge(Tabular), fontWeight = FontWeight.Bold)
                                }
                                SplitBar(listOf((d.attributedPct / max).toFloat() to ScreenOnColor, (1 - d.attributedPct / max).toFloat() to Color.Transparent), height = 6.dp)
                                Muted(usageLine(a?.onScreenMs ?: d.foregroundMs, a?.backgroundMs ?: 0))
                            }
                        }
                    }
                    TextButton(onClick = onOpenApps, modifier = Modifier.fillMaxWidth()) {
                        Text("See all apps and stop them")
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = Space.s))
                    }
                }
            }
        }

        // 5. Small facts
        item {
            val cal = g.settings.calibration
            val ma = snap?.currentRaw?.let { raw -> cal?.milliAmps(raw) }
            val rate = runStats?.drainPerScreenOnHour
            TileRow {
                IconTile(Icons.Rounded.BatteryChargingFull, if (charging) Green else Blue, openStats?.mah?.let { "%.0f mAh".format(Locale.ROOT, it) } ?: "—", if (charging) "Added" else "Used", Modifier.weight(1f))
                IconTile(Icons.Rounded.Bolt, Amber, ma?.let { "%.0f mA".format(Locale.ROOT, it) } ?: "—", "Current now", Modifier.weight(1f))
            }
        }
        item {
            val rate = runStats?.drainPerScreenOnHour
            TileRow {
                IconTile(Icons.Rounded.Speed, when { rate == null -> Blue; rate > 16 -> Red; rate > 8 -> Amber; else -> Green }, rate?.let { "%.0f%% / h".format(Locale.ROOT, it) } ?: "—", "Per hour of screen", Modifier.weight(1f))
                IconTile(Icons.Rounded.Thermostat, Red, snap?.tempDeciC?.let { "%.1f°C".format(Locale.ROOT, it / 10.0) } ?: "—", "Temperature", Modifier.weight(1f))
            }
        }
        item { Spacer(Modifier.height(Space.s)) }
    }
}

private fun pct(part: Long, total: Long) = (part * 100 / total.coerceAtLeast(1)).toInt()
private fun rate(used: Int, ms: Long) = if (ms < 60_000 || used == 0) "" else "%.1f%% per hour".format(Locale.ROOT, used / (ms / 3_600_000.0))
fun usageLine(onScreenMs: Long, backgroundMs: Long) = listOfNotNull(
    onScreenMs.takeIf { it > 0 }?.let { "${friendly(it)} on screen" },
    backgroundMs.takeIf { it > 0 }?.let { "${friendly(it)} in background" },
).joinToString("  ·  ").ifEmpty { "Only a moment" }

/** A colored dot, a label, a big number and a small note under it. */
@Composable
fun BigStat(color: Color, label: String, value: String, note: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(10.dp).background(color, CircleShape))
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Text(value, style = MaterialTheme.typography.headlineSmall.merge(Tabular), fontWeight = FontWeight.Bold, maxLines = 1)
        if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

fun app.drainwise.data.SampleEntity.toDomainSample() = LevelSample(atMillis, level, plugged, screenOnMs)

fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
fun signed(n: Int) = if (n > 0) "+$n%" else "$n%"
