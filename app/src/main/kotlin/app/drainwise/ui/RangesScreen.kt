package app.drainwise.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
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
import app.drainwise.data.ChargingScreenReport
import app.drainwise.domain.RangeReport
import app.drainwise.domain.RangeSpec
import app.drainwise.domain.formatHms
import app.drainwise.graph
import java.util.Locale
import kotlin.math.roundToInt

private val PERIODS = listOf("7 days" to 7L, "30 days" to 30L, "All" to 0L)

@Composable
fun RangesScreen(modifier: Modifier) {
    val g = LocalContext.current.graph
    val haptic = LocalHapticFeedback.current
    var period by rememberSaveable { mutableIntStateOf(1) }
    var from by rememberSaveable { mutableIntStateOf(80) }
    var to by rememberSaveable { mutableIntStateOf(70) }
    var slider by remember { mutableStateOf(70f..80f) }
    val since = remember(period) {
        val days = PERIODS[period].second
        if (days == 0L) 0L else System.currentTimeMillis() - days * 86_400_000
    }
    val spec = RangeSpec(from, to)
    val presets by produceState(emptyList<RangeReport>(), since) { value = RangeSpec.PRESETS.map { g.ledger.rangeReport(it, since) } }
    val report by produceState<RangeReport?>(null, spec, since) { value = g.ledger.rangeReport(spec, since) }
    val charging by produceState<ChargingScreenReport?>(null, since) {
        value = g.ledger.chargingReport(since, System.currentTimeMillis(), g.battery.snapshot()?.level ?: 0)
    }

    LazyColumn(modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ScreenTitle("Ranges", "Exact SOT between battery levels, per discharge session") }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PERIODS.forEachIndexed { i, (label, _) ->
                    FilterChip(period == i, { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); period = i }, { Text(label) })
                }
            }
        }
        items(presets.chunked(2)) { row ->
            TileRow {
                row.forEach { r ->
                    StatTile(
                        r.spec.label, r.avgScreenOnMs?.let(::formatHms) ?: "—",
                        Modifier.weight(1f).clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            from = r.spec.fromLevel; to = r.spec.toLevel
                            slider = to.toFloat()..from.toFloat()
                        },
                    ) {
                        Text("${r.complete.size} complete · ${r.hits.size - r.complete.size} partial", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item {
            Card {
                Caption("Custom range")
                Text("${slider.endInclusive.roundToInt()}% → ${slider.start.roundToInt()}%", style = MaterialTheme.typography.titleLarge.merge(Tabular))
                RangeSlider(value = slider, onValueChange = { slider = it }, valueRange = 0f..100f, steps = 99)
                Button(
                    onClick = {
                        val a = slider.endInclusive.roundToInt()
                        val b = slider.start.roundToInt()
                        if (a > b) { from = a; to = b; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                    },
                ) { Text("Show this range") }
            }
        }
        report?.let { r ->
            item {
                Card {
                    Caption(r.spec.label)
                    Text(r.avgScreenOnMs?.let(::formatHms) ?: "No complete run yet", style = MaterialTheme.typography.displaySmall.merge(Tabular), fontWeight = FontWeight.Bold)
                    Text("average screen-on time across ${r.complete.size} complete runs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TileRow {
                        StatTile("Avg elapsed", r.avgElapsedMs?.let(::formatHms) ?: "—", Modifier.weight(1f))
                        StatTile("% per SOT hour", r.pctPerScreenOnHour?.let { "%.1f".format(Locale.ROOT, it) } ?: "—", Modifier.weight(1f))
                    }
                }
            }
            items(r.hits, key = { "${it.sessionId}-${it.startMillis}" }) { h ->
                Card {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(dateTime(h.startMillis), style = MaterialTheme.typography.bodyMedium)
                        if (!h.complete) Pill("Partial: still running or plugged early", Amber)
                    }
                    Text("SOT ${formatHms(h.screenOnMs)} · elapsed ${formatHms(h.elapsedMs)}", style = MaterialTheme.typography.titleSmall.merge(Tabular))
                }
            }
        }
        charging?.let { c ->
            item {
                Card {
                    Caption("Charging with screen on")
                    TileRow {
                        StatTile("Screen on", formatHms(c.screenOnMs), Modifier.weight(1f))
                        StatTile("Charging time", formatHms(c.elapsedMs), Modifier.weight(1f))
                    }
                    Text("${c.sessions} charge sessions · +${c.pctGained}% total · kept separate from discharge SOT", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
