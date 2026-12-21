package app.drainwise.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BatteryStd
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import app.drainwise.domain.formatHms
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
    LazyColumn(modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ScreenTitle("Sessions", "Unplug to plug-in, never merged") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("All", "Discharge", "Charge").forEachIndexed { i, label ->
                    FilterChip(filter == i, { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); filter = i }, { Text(label) })
                }
            }
        }
        if (shown.isEmpty()) item { Card { Text("No sessions yet. Plug in or unplug to start the ledger.") } }
        items(shown, key = { it.id }) { SessionCard(it) }
    }
}

@Composable
private fun SessionCard(s: Session) {
    val g = LocalContext.current.graph
    var expanded by remember { mutableStateOf(false) }
    val capacity by produceState<Double?>(null) { value = g.ledger.learnedCapacityMah() }
    val stats by produceState<SessionStats?>(null, s, capacity) {
        value = g.ledger.stats(s, System.currentTimeMillis(), g.battery.snapshot(), capacity)
    }
    val st = stats ?: return
    val charge = s.type == SessionType.CHARGE
    Card(Modifier.animateContentSize().clickable { expanded = !expanded }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(if (charge) Icons.Rounded.BatteryChargingFull else Icons.Rounded.BatteryStd, null, tint = if (charge) Green else MaterialTheme.colorScheme.primary)
            Text(if (charge) "Charge" else "Discharge", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (s.isOpen) Pill("Live", Green)
        }
        Text(
            "${dateTime(s.startMillis)} → ${s.endMillis?.let { dateTime(it) } ?: "now"}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            Text(formatHms(st.screenOnMs), style = MaterialTheme.typography.headlineMedium.merge(Tabular), fontWeight = FontWeight.Bold)
            Text("${s.startLevel}% → ${st.endLevel}%  ${signed(st.deltaPct)}", style = MaterialTheme.typography.titleMedium.merge(Tabular))
        }
        Text(
            "SOT · off ${formatHms(st.screenOffMs)} · total ${formatHms(st.elapsedMs)}" +
                (st.mah?.let { " · %.0f mAh".format(Locale.ROOT, it) } ?: ""),
            style = MaterialTheme.typography.bodySmall.merge(Tabular), color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (expanded) {
            ConfidenceBadge(st.mahConfidence)
            val samples by produceState(emptyList<app.drainwise.domain.LevelSample>(), s.id) {
                value = g.ledger.samplesFor(s.id).map { it.toDomainSample() }
            }
            LevelGraph(samples, height = 150.dp)
            st.drainPerScreenOnHour?.let {
                Text("%.1f %% per screen-on hour".format(Locale.ROOT, it), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
