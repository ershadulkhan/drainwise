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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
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
    var selected by remember { mutableStateOf<Long?>(null) }
    var range by remember { mutableStateOf(0) }
    var appMode by remember { mutableStateOf(0) }
    val sessions by remember { g.ledger.sessionsFlow() }.collectAsStateWithLifecycle(emptyList())
    val open = sessions.firstOrNull { it.isOpen }
    val run = sessions.firstOrNull { it.type == SessionType.DISCHARGE } // the last battery run, finished or not
    val start = run?.startMillis ?: open?.startMillis
    // Every 30 s is enough for "21m since unplug" and spares rebuilding the graph and app scores every second.
    val now by tickingNow(30_000)
    // Since unplug, or a fixed look-back so charging stretches show the line climbing too.
    val from = remember(range, start) { if (range == 0) start else System.currentTimeMillis() - (if (range == 1) 24 else 72) * 3_600_000L }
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
    LaunchedEffect(from, open?.id, snap?.level, snap?.plugged, capacity) {
        selected = null
        while (from != null) {
            val t = System.currentTimeMillis()
            window = g.apps.window(from, t)
            runStats = run?.let { g.ledger.stats(it, t, snap, capacity) }
            openStats = open?.let { if (it.id == run?.id) runStats else g.ledger.stats(it, t, snap, capacity) }
            delay(30_000)
        }
    }
    val samples by remember(from) { g.dao.samplesFlow(from ?: Long.MAX_VALUE) }.collectAsStateWithLifecycle(emptyList())

    LazyColumn(modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        item { ScreenTitle("Battery", "${profile.manufacturer} ${profile.marketName ?: profile.model}") }
        item { SetupChecklist() }
        val w = window
        if (from != null && w == null) {
            // Placeholders shaped like the cards that are coming, so nothing jumps when they arrive
            item { Box(Modifier.fillMaxWidth().height(150.dp).background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(26.dp))) }
            item { Box(Modifier.fillMaxWidth().height(420.dp).background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(26.dp))) }
            return@LazyColumn
        }
        if (from == null || w == null) {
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
        val chargeRaw = sessions.filter { it.type == SessionType.CHARGE && (it.endMillis ?: now) > from }
        val chargeSpans = chargeRaw.map { Span(maxOf(from, it.startMillis), it.endMillis ?: now) }
        val marks = chargeRaw.flatMap { c -> listOfNotNull((c.startMillis to true).takeIf { c.startMillis > from }, c.endMillis?.let { it to false }) }
        val states = PhoneStates.of(if (range == 0) from else samples.firstOrNull()?.atMillis ?: from, now, screenOn, chargeSpans)
        val firstLevel = if (range == 0) run?.startLevel ?: level else samples.firstOrNull()?.level ?: level
        // A look-back starts at the first real reading, so nothing before it is made up.
        val graphFrom = if (range == 0) from else samples.firstOrNull()?.atMillis ?: from
        val points = listOf(LevelSample(graphFrom, firstLevel, false)) + samples.map { it.toDomainSample() } + LevelSample(now, level, charging)
        fun levelAt(t: Long) = points.lastOrNull { it.atMillis <= t }?.level ?: points.first().level
        fun dropIn(spans: List<Span>) = spans.sumOf { (levelAt(it.start) - levelAt(it.end)).coerceAtLeast(0) }
        val curve = buildCurve(points, graphFrom, now, chargeSpans)
        val rateNow = curve?.rate?.last() ?: 0.0
        // Time left at the pace measured in this view, like AccuBattery's estimate: overall, all screen on, all screen off.
        val onH = states.screenOnMs / 3_600_000.0
        val offH = states.screenOffMs / 3_600_000.0
        val onDrop = dropIn(states.screenOn)
        val offDrop = dropIn(states.screenOff)
        val left = if (onH + offH < 1.0 / 3 || onDrop + offDrop < 2) null else Triple(
            level / ((onDrop + offDrop) / (onH + offH)),
            if (onDrop > 0 && onH > 0.1) level / (onDrop / onH) else Double.NaN,
            if (offDrop > 0 && offH > 0.25) level / (offDrop / offH) else Double.NaN,
        )

        // 1. Level, glowing
        item {
            Card(glow = true) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                    BatteryRing(level, charging, size = 116.dp) {
                        Text("$level%", style = MaterialTheme.typography.headlineMedium.merge(Tabular), fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            if (charging) "Charging" else "On battery",
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = if (charging) Green else MaterialTheme.colorScheme.onSurface,
                        )
                        Muted(if (charging) "Plugged in" else "${friendly(now - (start ?: now))} since unplug, from ${run?.startLevel ?: level}%")
                        if (!charging) left?.let { (all, on, off) ->
                            Text("About ${long(all)} left", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            listOfNotNull(
                                on.takeIf { it.isFinite() }?.let { "Screen on only ${long(it)}" },
                                off.takeIf { it.isFinite() }?.let { "screen off only ${long(it)}" },
                            ).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { Muted(it.replaceFirstChar(Char::uppercase)) }
                        }
                        val (txt, c) = when {
                            charging && -rateNow < 0.5 -> "Holding at $level%" to Green // e.g. a phone that stops at 80% to protect the battery
                            charging -> "+%.0f%% per hour".format(Locale.ROOT, -rateNow) to Green
                            rateNow > 0.3 -> "−%.1f%% per hour now".format(Locale.ROOT, rateNow) to drainColor(rateNow)
                            else -> "Barely draining" to DrainSlow
                        }
                        Text(txt, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = c,
                            modifier = Modifier.background(c.copy(alpha = 0.14f), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
            }
        }

        // 2. The graph
        item {
            Card {
                Text("Battery level", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Segmented(listOf("Since unplug", "24 hours", "3 days"), range) { range = it }
                if (curve != null) {
                    MomentPanel(curve, states, w, selected, onSelect = { selected = it })
                    GlowGraph(curve, states, marks, selected, onSelect = { selected = it }, appAt = { w.appAt(it) })
                    // Wraps instead of colliding when the text size is large
                    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.l), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                        DrainKey(); Key(Green, "Charging"); Key(ScreenOnColor, "Screen on"); Key(ScreenOffColor, "Screen off")
                    }
                }
                HorizontalDivider()
                // Time on battery: screen on + screen off = total. Charging is kept out of all three.
                TimeTiles(
                    listOf(
                        TimeTile(ScreenOnColor, "Screen on", states.screenOnMs, "used $onDrop%"),
                        TimeTile(ScreenOffColor, "Screen off", states.screenOffMs, "used $offDrop%"),
                        TimeTile(MaterialTheme.colorScheme.primary, "Total", states.screenOnMs + states.screenOffMs, "used ${onDrop + offDrop}%"),
                    ),
                )
                if (states.chargingMs > 0) Muted("Plus ${friendly(states.chargingMs)} charging")
            }
        }

        // 3. Which apps used it, screen on or off
        val runApps = RunApps.of(w, points, chargeSpans, exclude = OwnPackages)
        val shown = when (appMode) {
            1 -> runApps.filter { it.onScreenPct > 0.05 }.sortedByDescending { it.onScreenPct }
            2 -> runApps.filter { it.lockedBackgroundMs > 0 }.sortedByDescending { it.lockedPct }
            else -> runApps
        }
        item {
            Card {
                Text("Battery use by app", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Segmented(listOf("All", "Screen on", "Screen off"), appMode) { appMode = it }
                Muted(when (appMode) {
                    1 -> "Battery used while each app was on screen."
                    2 -> "Apps that kept working with the screen off, and their share of that drain."
                    else -> "Everything each app used, screen on and off."
                })
                if (shown.isEmpty()) Muted("No app use in this time.")
                shown.take(6).forEachIndexed { i, st ->
                    if (i > 0) HorizontalDivider()
                    RunAppRow(st, w, mode = appMode, onClick = onOpenApps)
                }
                TextButton(onClick = onOpenApps, modifier = Modifier.fillMaxWidth()) {
                    Text("All apps, scores and how to stop them")
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.padding(start = Space.s))
                }
            }
        }

        // 4. Small facts
        item {
            val cal = g.settings.calibration
            val ma = snap?.currentRaw?.let { raw -> cal?.milliAmps(raw) }
            Column(Modifier.padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    MiniFact(if (charging) "Added" else "Used", openStats?.mah?.let { "%.0f mAh".format(Locale.ROOT, it) } ?: "—", Modifier.weight(1f))
                    val w = snap?.let { sn -> sn.currentRaw?.let { r -> sn.voltageMv?.let { v -> cal?.watts(r, v) } } }
                    MiniFact("Power", w?.let { "%.1f W".format(Locale.ROOT, kotlin.math.abs(it)) } ?: ma?.let { "%.0f mA".format(Locale.ROOT, kotlin.math.abs(it)) } ?: "—", Modifier.weight(1f))
                    MiniFact("Temperature", snap?.tempDeciC?.let { "%.1f°C".format(Locale.ROOT, it / 10.0) } ?: "—", Modifier.weight(1f))
                }
            }
        }
        item { Spacer(Modifier.height(Space.s)) }
    }
}

/** Above the graph: the moment under your finger, or where the battery fell fastest. Fixed height so the graph never jumps. */
@Composable
private fun MomentPanel(curve: Curve, states: PhoneStates, w: UsageWindow, selected: Long?, onSelect: (Long?) -> Unit) {
    val g = LocalContext.current.graph
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            val i = selected?.let { curve.indexAt(it) } ?: curve.fastest()
            if (i == null) { Muted("Tap or drag across the graph to see any moment."); return@Row }
            val t = curve.t[i]
            val charging = curve.charging[i]
            val c = if (charging) Green else drainColor(curve.rate[i])
            val pkg = w.appAt(t)
            // Screen off: name what was still running then, so a drain with the phone locked has a culprit.
            val busy = if (pkg != null) emptyList() else w.apps.values.filter { a -> a.pkg !in OwnPackages && a.background.any { t in it } }.map { it.pkg }
            Box(Modifier.size(10.dp).background(c, CircleShape))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                if (selected == null) Text("FASTEST DRAIN", style = MaterialTheme.typography.labelSmall, color = c, fontWeight = FontWeight.Bold)
                Text(
                    "${time(t)} · ${curve.level[i].toInt()}%",
                    style = MaterialTheme.typography.titleSmall.merge(Tabular), fontWeight = FontWeight.Bold,
                )
                Text(
                    if (charging) "Charging +%.0f%% per hour".format(Locale.ROOT, -curve.rate[i].coerceAtMost(0.0))
                    else "Draining %.1f%% per hour".format(Locale.ROOT, curve.rate[i].coerceAtLeast(0.0)),
                    style = MaterialTheme.typography.bodyMedium, color = c, fontWeight = FontWeight.SemiBold,
                )
                Muted(states.at(t).first + when {
                    pkg != null -> " · ${g.catalog.meta(pkg).label}"
                    busy.isNotEmpty() -> " · running: " + busy.take(2).joinToString { g.catalog.meta(it).label } + (if (busy.size > 2) " +${busy.size - 2}" else "")
                    else -> ""
                })
            }
            (pkg ?: busy.firstOrNull())?.let { AppIcon(it, 30.dp) }
            if (selected != null) TextButton(onClick = { onSelect(null) }) { Text("Clear") }
            else TextButton(onClick = { onSelect(t) }) { Text("Show") }
        }
    }
}

/** "9h 20m", "2d 3h", or "—" when there is not enough to say. */
private fun long(hours: Double): String = when {
    hours.isNaN() || hours <= 0 -> "—"
    hours >= 48 -> "${(hours / 24).toInt()}d ${(hours % 24).toInt()}h"
    else -> friendly((hours * 3_600_000).toLong())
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
fun BigStat(color: Color, label: String, value: String, note: String, modifier: Modifier = Modifier) = CapFontScale(1.2f) {
    // Three to a row: past 1.2x a word like "Background" no longer fits its column and splits mid-word
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // The dot is part of the text, so a long word wraps whole onto the next line instead of splitting
        Text(
            androidx.compose.ui.text.buildAnnotatedString {
                pushStyle(androidx.compose.ui.text.SpanStyle(color = color)); append("● "); pop(); append(label)
            },
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.headlineSmall.merge(Tabular), fontWeight = FontWeight.Bold, maxLines = 1)
        if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

class TimeTile(val color: Color, val label: String, val ms: Long, val note: String)

/** Highlighted times side by side, all in one text size: the longest decides, so "12h 55m" still fits a third of the card. */
@Composable
private fun TimeTiles(tiles: List<TimeTile>) = CapFontScale(1.1f) {
    val size = if (tiles.any { friendly(it.ms).length > 6 }) 22.sp else 26.sp
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        tiles.forEach { t ->
            Column(
                Modifier.weight(1f).background(t.color.copy(alpha = 0.16f), RoundedCornerShape(18.dp)).padding(horizontal = 10.dp, vertical = 12.dp)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(Modifier.size(width = 22.dp, height = 4.dp).background(t.color, RoundedCornerShape(50)))
                Text(t.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                Text(
                    buildAnnotatedString {
                        // Big digits, small units
                        friendly(t.ms).forEach { c ->
                            if (c.isDigit()) append(c) else withStyle(SpanStyle(fontSize = 14.sp)) { append(c) }
                        }
                    },
                    style = MaterialTheme.typography.headlineSmall.merge(Tabular), fontSize = size, fontWeight = FontWeight.ExtraBold, maxLines = 1,
                )
                Text(t.note, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

fun app.drainwise.data.SampleEntity.toDomainSample() = LevelSample(atMillis, level, plugged, screenOnMs)

fun time(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
fun dateTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
fun signed(n: Int) = if (n > 0) "+$n%" else "$n%"
