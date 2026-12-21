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
import app.drainwise.domain.Timeline
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.HorizontalDivider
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
import app.drainwise.domain.RunApps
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
    val self = LocalContext.current.packageName
    var selected by remember { mutableStateOf<Int?>(null) }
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
    LaunchedEffect(start, open?.id, snap?.level, snap?.plugged, capacity) {
        while (start != null) {
            val t = System.currentTimeMillis()
            window = g.apps.window(start, t)
            runStats = run?.let { g.ledger.stats(it, t, snap, capacity) }
            openStats = open?.let { if (it.id == run?.id) runStats else g.ledger.stats(it, t, snap, capacity) }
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
        val points = listOf(LevelSample(start, run?.startLevel ?: level, false)) + samples.map { it.toDomainSample() } + LevelSample(now, level, charging)
        fun levelAt(t: Long) = points.lastOrNull { it.atMillis <= t }?.level ?: points.first().level
        fun dropIn(spans: List<Span>) = spans.sumOf { (levelAt(it.start) - levelAt(it.end)).coerceAtLeast(0) }
        val slots = buildSlots(start, now, points, states)
        val pick = selected?.let { slots.getOrNull(it) }

        // 1. Level, the two bar charts and the totals, in one card
        item {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("$level%", style = MaterialTheme.typography.displayMedium.merge(Tabular), fontWeight = FontWeight.Bold)
                        Text(
                            if (charging) "Charging" else "On battery for ${friendly(now - start)}",
                            style = MaterialTheme.typography.titleMedium, color = if (charging) Green else MaterialTheme.colorScheme.onSurface,
                        )
                        Muted("Unplugged at ${time(start)} with ${run?.startLevel ?: level}%")
                    }
                    BatteryGlyph(level, charging)
                }
                Spacer(Modifier.height(Space.xs))
                UsageBars(slots, selected = selected, onSelect = { selected = it })
                if (pick == null) Muted("Tap a bar to see that time and the apps used in it.")
                else Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${time(pick.start)} – ${time(pick.end)}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text(
                            listOf(
                                if (pick.charging) "Charging" else "Battery ${pick.fromLevel}% → ${pick.level}%",
                                "screen on ${friendly(pick.onMs)}",
                                "off ${friendly(pick.offMs)}",
                            ).joinToString("  ·  "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                HorizontalDivider()
                val sel = pick?.let { listOf(Span(it.start, it.end)) }
                val on = sel?.let { Timeline.intersect(states.screenOn, it) } ?: states.screenOn
                val off = sel?.let { Timeline.intersect(states.screenOff, it) } ?: states.screenOff
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    BigStat(ScreenOnColor, "Screen on", friendly(on.sumOf { it.ms }), "used ${dropIn(on)}%", Modifier.weight(1f))
                    BigStat(ScreenOffColor, "Screen off", friendly(off.sumOf { it.ms }), "used ${dropIn(off)}%", Modifier.weight(1f))
                    if (pick == null && states.chargingMs > 0) BigStat(Green, "Charging", friendly(states.chargingMs), "", Modifier.weight(0.8f))
                }
            }
        }

        // 2. Battery use by app, for the whole run or the bar you tapped
        val scopeWindow = pick?.let { w.slice(it.start, it.end) } ?: w
        val runApps = RunApps.of(scopeWindow, points, chargeSpans, exclude = setOf(self))
        item {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Battery use by app", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (pick != null) TextButton(onClick = { selected = null }) { Text("Show all") }
                }
                Muted(if (pick != null) "${time(pick.start)} – ${time(pick.end)}" else "Since you unplugged")
                if (runApps.isEmpty()) Muted("No app use in this time.")
                runApps.take(6).forEachIndexed { i, st ->
                    if (i > 0) HorizontalDivider()
                    RunAppRow(st, scopeWindow, onClick = onOpenApps)
                }
                TextButton(onClick = onOpenApps, modifier = Modifier.fillMaxWidth()) {
                    Text("All apps, scores and how to stop them")
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = Space.s))
                }
            }
        }

        // 3. Small facts
        item {
            val cal = g.settings.calibration
            val ma = snap?.currentRaw?.let { raw -> cal?.milliAmps(raw) }
            Card {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    MiniFact(if (charging) "Added" else "Used", openStats?.mah?.let { "%.0f mAh".format(Locale.ROOT, it) } ?: "—", Modifier.weight(1f))
                    MiniFact("Current", ma?.let { "%.0f mA".format(Locale.ROOT, it) } ?: "—", Modifier.weight(1f))
                    MiniFact("Temperature", snap?.tempDeciC?.let { "%.1f°C".format(Locale.ROOT, it / 10.0) } ?: "—", Modifier.weight(1f))
                }
            }
        }
        item { Spacer(Modifier.height(Space.s)) }
    }
}

@Composable
private fun MiniFact(label: String, value: String, modifier: Modifier) = Column(modifier) {
    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.titleMedium.merge(Tabular), fontWeight = FontWeight.Bold, maxLines = 1)
}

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
