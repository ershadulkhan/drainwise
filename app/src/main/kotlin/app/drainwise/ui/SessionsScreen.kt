package app.drainwise.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drainwise.domain.Session
import app.drainwise.domain.SessionStats
import app.drainwise.domain.SessionType
import app.drainwise.graph
import java.util.Locale

@Composable
fun SessionsScreen(modifier: Modifier) {
    val g = LocalContext.current.graph
    val sessions by remember { g.ledger.sessionsFlow() }.collectAsStateWithLifecycle(emptyList())
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val haptic = LocalHapticFeedback.current
    val shown = sessions.filter {
        when (filter) { 1 -> it.type == SessionType.DISCHARGE; 2 -> it.type == SessionType.CHARGE; else -> true }
    }
    // Finished discharges, oldest first, so the chart reads left to right.
    val recent = sessions.filter { it.type == SessionType.DISCHARGE && !it.isOpen && it.screenOnMs != null }.take(10).reversed()

    LazyColumn(modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        item {
            Segmented(listOf("All", "On battery", "Charging"), filter) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); filter = it
            }
        }
        if (recent.size >= 2 && filter != 2) {
            item {
                Card {
                    Heading(Icons.Rounded.BarChart, "Screen on per battery run", ScreenOnColor)
                    MiniBars(recent.map { (it.screenOnMs ?: 0L) / 3_600_000f }, ScreenOnColor)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Muted("older")
                        Muted("best ${friendly(recent.maxOf { it.screenOnMs ?: 0L })}")
                        Muted("latest")
                    }
                }
            }
        }
        if (shown.isEmpty()) {
            item {
                Card {
                    Heading(Icons.Rounded.BatteryStd, "Nothing yet")
                    Text("Plug in or unplug to start the first session.", style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        items(shown, key = { it.id }) { SessionCard(it) }
        item { Spacer(Modifier.height(Space.s)) }
    }
}

@Composable
private fun SessionCard(s: Session) {
    val g = LocalContext.current.graph
    val self = LocalContext.current.packageName
    var expanded by remember { mutableStateOf(false) }
    val capacity by produceState<Double?>(null) { value = g.ledger.learnedCapacityMah() }
    val stats by produceState<SessionStats?>(null, s, capacity) {
        value = g.ledger.stats(s, System.currentTimeMillis(), g.battery.snapshot(), capacity)
    }
    val st = stats ?: return
    val charge = s.type == SessionType.CHARGE
    val accent = if (charge) Green else Blue
    Card(Modifier.animateContentSize().clickable { expanded = !expanded }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Box(Modifier.size(40.dp).background(accent.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(if (charge) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd, null, tint = accent)
            }
            Column(Modifier.weight(1f)) {
                Text(if (charge) "Charging" else "On battery", style = MaterialTheme.typography.titleMedium)
                Muted(dateTime(s.startMillis))
            }
            if (s.isOpen) Pill("Live", Green)
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${s.startLevel}% → ${st.endLevel}%", style = MaterialTheme.typography.titleLarge.merge(Tabular), fontWeight = FontWeight.Bold)
            Text(signed(st.deltaPct), style = MaterialTheme.typography.titleLarge.merge(Tabular), color = accent)
        }
        // The same graph as the home screen, small: level over time, colored by screen on / off / charging
        val end = s.endMillis ?: (s.startMillis + st.elapsedMs)
        val samples by produceState(emptyList<app.drainwise.domain.LevelSample>(), s.id, end) {
            value = g.ledger.samplesFor(s.id).map { it.toDomainSample() } + app.drainwise.domain.LevelSample(end, st.endLevel, charge)
        }
        val win by produceState<app.drainwise.domain.UsageWindow?>(null, s.id, end / 60_000) {
            value = g.apps.window(s.startMillis, end)
        }
        val states = PhoneStates.of(s.startMillis, end, win?.screenOn.orEmpty(), if (charge) listOf(app.drainwise.domain.Span(s.startMillis, end)) else emptyList())
        var picked by remember(s.id) { mutableStateOf<Long?>(null) }
        val curve = remember(samples, states) { buildCurve(samples, s.startMillis, end, states.charging) }
        if (curve != null) GlowGraph(curve, states, emptyList(), picked, { picked = it }, height = 170.dp)
        // Android drops screen events after about a week; without them the % can't be split, so it is left out
        val split = !charge && samples.isNotEmpty() && kotlin.math.abs(states.screenOnMs - st.screenOnMs) < 120_000
        fun used(spans: List<app.drainwise.domain.Span>): String {
            if (!split) return ""
            fun levelAt(t: Long) = samples.lastOrNull { it.atMillis <= t }?.level ?: s.startLevel
            return "used ${spans.sumOf { (levelAt(it.start) - levelAt(it.end)).coerceAtLeast(0) }}%"
        }
        TimeTiles(
            listOf(
                TimeTile(ScreenOnColor, "Screen on", st.screenOnMs, used(states.screenOn)),
                TimeTile(ScreenOffColor, "Screen off", st.screenOffMs, used(states.screenOff)),
                TimeTile(if (charge) Green else MaterialTheme.colorScheme.primary, "Total", st.elapsedMs, st.mah?.let { "%.0f mAh".format(Locale.ROOT, it) } ?: ""),
            ),
        )
        if (!expanded && !charge) Muted("Tap to see which apps used this run")
        if (expanded && !charge) {
            val w = win
            val apps = remember(w, samples) { if (w == null || samples.size < 2) null else app.drainwise.domain.RunApps.of(w, samples, exclude = OwnPackages) }
            var all by remember { mutableStateOf(false) }
            Caption("Apps in this run")
            when {
                apps == null -> Muted("Loading…")
                apps.isEmpty() -> Muted("No app use recorded. Android keeps app history for about a week.")
                else -> {
                    RunTotals(apps)
                    (if (all) apps else apps.take(8)).forEachIndexed { i, st -> if (i > 0) HorizontalDivider(); RunAppRow(st, w) }
                    if (apps.size > 8) TextButton(onClick = { all = !all }) { Text(if (all) "Show fewer" else "Show all ${apps.size} apps") }
                }
            }
        }
        if (expanded) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                Muted("mAh")
                ConfidenceBadge(st.mahConfidence)
            }
            st.drainPerScreenOnHour?.let {
                Text("%.1f%% per hour of screen".format(Locale.ROOT, it), style = MaterialTheme.typography.bodyMedium)
                DrainMeter(it)
            }
            Muted("Ended ${s.endMillis?.let { dateTime(it) } ?: "— still running"}")
        }
    }
}
