package app.drainwise.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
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

private val PERIODS = listOf("7 days" to 7L, "30 days" to 30L, "All time" to 0L)

@Composable
fun RangesScreen(modifier: Modifier) {
    val g = LocalContext.current.graph
    val haptic = LocalHapticFeedback.current
    var period by rememberSaveable { mutableIntStateOf(1) }
    var from by rememberSaveable { mutableIntStateOf(80) }
    var to by rememberSaveable { mutableIntStateOf(70) }
    var slider by remember { mutableStateOf(to.toFloat()..from.toFloat()) }
    val since = remember(period) {
        val days = PERIODS[period].second
        if (days == 0L) 0L else System.currentTimeMillis() - days * 86_400_000
    }
    val spec = RangeSpec(from, to) // from > to is guaranteed by every setter below
    val presets by produceState(emptyList<RangeReport>(), since) { value = RangeSpec.PRESETS.map { g.ledger.rangeReport(it, since) } }
    val report by produceState<RangeReport?>(null, spec, since) { value = g.ledger.rangeReport(spec, since) }
    val charging by produceState<ChargingScreenReport?>(null, since) {
        value = g.ledger.chargingReport(since, System.currentTimeMillis(), g.battery.snapshot()?.level ?: 0)
    }
    fun select(a: Int, b: Int) {
        if (a <= b) return
        from = a; to = b
        slider = b.toFloat()..a.toFloat()
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    LazyColumn(modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        item { ScreenTitle("Ranges", "Screen time between two battery levels") }
        item { Segmented(PERIODS.map { it.first }, period) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); period = it } }

        items(presets.chunked(2)) { row ->
            TileRow {
                row.forEach { r ->
                    PresetCard(r, selected = r.spec == spec, Modifier.weight(1f)) { select(r.spec.fromLevel, r.spec.toLevel) }
                }
            }
        }

        // Pick your own range
        item {
            Card {
                Heading(Icons.Rounded.Tune, "Pick your own")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${slider.endInclusive.roundToInt()}% → ${slider.start.roundToInt()}%",
                        style = MaterialTheme.typography.titleLarge.merge(Tabular), fontWeight = FontWeight.Bold,
                    )
                    Muted("drag both ends")
                }
                RangeSlider(
                    value = slider,
                    onValueChange = { slider = it },
                    onValueChangeFinished = { select(slider.endInclusive.roundToInt(), slider.start.roundToInt()) },
                    valueRange = 0f..100f,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Muted("0%"); Muted("100%") }
            }
        }

        // The selected range in detail
        report?.let { r ->
            item { RangeDetail(r) }
            items(r.hits, key = { "${it.sessionId}-${it.startMillis}" }) { h ->
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(dateTime(h.startMillis), style = MaterialTheme.typography.bodyMedium)
                            Muted(if (h.complete) "took ${friendly(h.elapsedMs)}" else "not finished: still running or plugged in early")
                        }
                        Text(
                            formatHms(h.screenOnMs), style = MaterialTheme.typography.titleMedium.merge(Tabular),
                            color = if (h.complete) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        charging?.let { c ->
            item {
                Card {
                    Heading(Icons.Rounded.BatteryChargingFull, "Screen on while charging", Green)
                    SplitBar(listOf(c.screenOnMs.toFloat() to ScreenOnColor, (c.elapsedMs - c.screenOnMs).coerceAtLeast(0).toFloat() to ScreenOffColor))
                    Row(Modifier.fillMaxWidth()) {
                        Legend(ScreenOnColor, "Screen on", friendly(c.screenOnMs), Modifier.weight(1f))
                        Legend(Green, "Charging time", friendly(c.elapsedMs), Modifier.weight(1f))
                    }
                    Muted("${c.sessions} charges · +${c.pctGained}% in total. Not counted in the ranges above.")
                }
            }
        }
        item { Spacer(Modifier.height(Space.s)) }
    }
}

@Composable
private fun PresetCard(r: RangeReport, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Surface(
        modifier.clip(shape).clickable(onClick = onClick), shape = shape,
        color = if (selected) Blue.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainer,
        border = if (selected) BorderStroke(2.dp, Blue) else null,
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text(r.spec.label, style = MaterialTheme.typography.labelLarge.merge(Tabular), fontWeight = FontWeight.SemiBold)
            RangeStrip(r.spec.fromLevel, r.spec.toLevel, height = 8.dp)
            Text(
                r.avgScreenOnMs?.let(::formatHms) ?: "—",
                style = MaterialTheme.typography.titleLarge.merge(Tabular), fontWeight = FontWeight.Bold,
            )
            Muted(if (r.complete.isEmpty()) "no full run yet" else "${r.complete.size} run${if (r.complete.size == 1) "" else "s"}")
        }
    }
}

@Composable
private fun RangeDetail(r: RangeReport) {
    Card {
        Heading(Icons.Rounded.Insights, r.spec.label, Blue)
        RangeStrip(r.spec.fromLevel, r.spec.toLevel)
        val avg = r.avgScreenOnMs
        if (avg == null) {
            Text("No full run yet", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Muted("Use the phone on battery from ${r.spec.fromLevel}% down to ${r.spec.toLevel}% and it will show here.")
        } else {
            Text(formatHms(avg), style = MaterialTheme.typography.displaySmall.merge(Tabular))
            Muted("average screen-on time, from ${r.complete.size} full run${if (r.complete.size == 1) "" else "s"}")
        }
        Row(Modifier.fillMaxWidth()) {
            Legend(MaterialTheme.colorScheme.outline, "Usually takes", r.avgElapsedMs?.let(::friendly) ?: "—", Modifier.weight(1f))
            Legend(Blue, "Per hour of screen", r.pctPerScreenOnHour?.let { "%.1f%%".format(Locale.ROOT, it) } ?: "—", Modifier.weight(1f))
        }
        if (r.hits.size >= 2) {
            // Oldest to newest; unfinished runs drawn faint
            MiniBars(r.hits.reversed().map { if (it.complete) it.screenOnMs / 3_600_000f else null }, Blue, height = 80.dp)
            Muted("Each bar is one run · faint = not finished")
        }
    }
}
