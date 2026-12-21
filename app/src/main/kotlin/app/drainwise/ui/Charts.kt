package app.drainwise.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.drainwise.domain.LevelSample
import app.drainwise.domain.Span
import app.drainwise.domain.Timeline

/** Light blue: an app working while you are not looking at it, the same color as screen off. */
val BackgroundColor = ScreenOffColor

/** Pale green: a stretch spent charging, so it reads apart from the battery-level bars. */
val ChargingBar = Color(0xFFA8EDB4)

/** What the phone was doing in each stretch of a window. The three lists never overlap. */
data class PhoneStates(val screenOn: List<Span>, val screenOff: List<Span>, val charging: List<Span>) {
    val screenOnMs get() = screenOn.sumOf { it.ms }
    val screenOffMs get() = screenOff.sumOf { it.ms }
    val chargingMs get() = charging.sumOf { it.ms }

    fun at(t: Long) = when {
        charging.any { t in it } -> "Charging" to Green
        screenOn.any { t in it } -> "Screen on" to ScreenOnColor
        else -> "Screen off" to ScreenOffColor
    }

    companion object {
        /** Charging wins over the screen state, so the colors never mix. */
        fun of(start: Long, end: Long, screenOn: List<Span>, charging: List<Span>): PhoneStates {
            val battery = Timeline.complement(charging, start, end)
            val on = Timeline.intersect(screenOn, battery)
            return PhoneStates(on, Timeline.intersect(Timeline.complement(screenOn, start, end), battery), Timeline.intersect(charging, listOf(Span(start, end))))
        }
    }
}

/** One stretch of a run, for the bar charts: the level at its end and how its time was spent. */
data class Slot(val start: Long, val end: Long, val fromLevel: Int, val level: Int, val charging: Boolean, val onMs: Long, val offMs: Long) {
    val ms get() = end - start
}

/** Cuts [start, end] into clock-aligned stretches (1, 5, 10, 15, 30 minutes, or 1–4 hours), at most 24, so bars stay put as time passes. */
fun buildSlots(start: Long, end: Long, points: List<LevelSample>, states: PhoneStates): List<Slot> {
    val minute = 60_000L
    val step = longArrayOf(1, 5, 10, 15, 30, 60, 120, 240).map { it * minute }.firstOrNull { (end - start) / it < 24 } ?: (240 * minute)
    val zone = java.util.TimeZone.getDefault()
    fun floor(t: Long): Long { val off = zone.getOffset(t); return (t + off) / step * step - off }
    fun levelAt(t: Long) = points.lastOrNull { it.atMillis <= t }?.level ?: points.firstOrNull()?.level ?: 0
    val out = ArrayList<Slot>()
    var a = floor(start)
    while (a < end) {
        val from = maxOf(a, start)
        val to = minOf(a + step, end)
        val r = listOf(Span(from, to))
        out += Slot(from, to, levelAt(from), levelAt(to), Timeline.overlapMs(states.charging, r) * 2 > to - from, Timeline.overlapMs(states.screenOn, r), Timeline.overlapMs(states.screenOff, r))
        a += step
    }
    return out
}

/**
 * The phone's day in two bar charts, like the battery screens on iPhone and Pixel: battery level on top
 * (green, red when low, pale green while charging) and screen activity below (dark blue on, light blue off).
 * With [onSelect], tapping a bar selects that stretch and dims the rest.
 */
@Composable
fun UsageBars(
    slots: List<Slot>,
    modifier: Modifier = Modifier,
    selected: Int? = null,
    onSelect: ((Int?) -> Unit)? = null,
    levelHeight: Dp = 150.dp,
    activityHeight: Dp = 84.dp,
) {
    if (slots.isEmpty()) return
    val measurer = rememberTextMeasurer()
    val haptic = LocalHapticFeedback.current
    val grid = MaterialTheme.colorScheme.outlineVariant
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val label = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val gutter = 36.dp
    val touch = if (onSelect == null) Modifier else Modifier.pointerInput(slots.size, selected) {
        detectTapGestures { o ->
            val i = (o.x / (size.width - gutter.toPx()) * slots.size).toInt()
            if (i in slots.indices) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelect(if (i == selected) null else i) }
        }
    }
    fun DrawScope.bars(h: Float, draw: DrawScope.(i: Int, x: Float, w: Float) -> Unit) {
        val plot = size.width - gutter.toPx()
        val slotW = plot / slots.size
        val w = (slotW * 0.7f).coerceAtMost(18.dp.toPx())
        slots.indices.forEach { i -> draw(i, i * slotW + (slotW - w) / 2, w) }
    }
    fun DrawScope.axis(text: String, y: Float) {
        val l = measurer.measure(text, label)
        drawText(l, topLeft = Offset(size.width - gutter.toPx() + 6.dp.toPx(), (y - l.size.height / 2f).coerceIn(0f, size.height - l.size.height)))
    }
    fun alpha(i: Int) = if (selected == null || selected == i) 1f else 0.3f

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Battery level", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Canvas(Modifier.fillMaxWidth().height(levelHeight).then(touch)) {
            val plot = size.width - gutter.toPx()
            for (lvl in intArrayOf(100, 50, 0)) {
                val y = size.height * (100 - lvl) / 100f
                drawLine(grid, Offset(0f, y), Offset(plot, y), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 8f)))
                axis("$lvl%", y)
            }
            bars(size.height) { i, x, w ->
                val s = slots[i]
                val c = when { s.charging -> ChargingBar; s.level <= 20 -> Red; else -> Green }
                val top = size.height * (100 - s.level.coerceIn(1, 100)) / 100f
                drawRoundRect(c.copy(alpha = c.alpha * alpha(i)), Offset(x, top), Size(w, size.height - top), CornerRadius(w / 3))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text("Screen activity", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val slotMs = slots.maxOf { it.ms }.coerceAtLeast(1) // a full stretch; the first and last may be shorter
        Canvas(Modifier.fillMaxWidth().height(activityHeight).then(touch)) {
            val plot = size.width - gutter.toPx()
            for ((f, t) in listOf(0f to friendly(slotMs), 1f to "0")) {
                val y = size.height * f
                drawLine(grid, Offset(0f, y), Offset(plot, y), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 8f)))
                axis(t, y)
            }
            bars(size.height) { i, x, w ->
                val s = slots[i]
                val on = size.height * s.onMs / slotMs
                val off = size.height * s.offMs / slotMs
                drawRoundRect(track.copy(alpha = 0.6f * alpha(i)), Offset(x, 0f), Size(w, size.height), CornerRadius(w / 3))
                if (off > 0) drawRoundRect(ScreenOffColor.copy(alpha = alpha(i)), Offset(x, size.height - on - off), Size(w, off + on), CornerRadius(w / 3))
                if (on > 0) drawRoundRect(ScreenOnColor.copy(alpha = alpha(i)), Offset(x, size.height - on), Size(w, on), CornerRadius(w / 3))
            }
        }
        Row(Modifier.fillMaxWidth().padding(end = gutter)) {
            Text(time(slots.first().start), style = label)
            Spacer(Modifier.weight(1f))
            Text(time(slots[slots.size / 2].start), style = label)
            Spacer(Modifier.weight(1f))
            Text(time(slots.last().end), style = label)
        }
    }
}

/** A small battery outline filled to [level], like the status bar icon. */
@Composable
fun BatteryGlyph(level: Int, charging: Boolean, modifier: Modifier = Modifier) {
    val outline = MaterialTheme.colorScheme.onSurface
    val fill = when { charging -> Green; level <= 20 -> Red; else -> Green }
    Canvas(modifier.size(64.dp, 30.dp)) {
        val nub = 4.dp.toPx()
        val body = Size(size.width - nub - 2.dp.toPx(), size.height)
        val stroke = 2.dp.toPx()
        drawRoundRect(outline.copy(alpha = 0.5f), Offset.Zero, body, CornerRadius(8.dp.toPx()), style = Stroke(stroke))
        drawRoundRect(outline.copy(alpha = 0.5f), Offset(body.width + 2.dp.toPx(), size.height * 0.32f), Size(nub, size.height * 0.36f), CornerRadius(2.dp.toPx()))
        val pad = 4.dp.toPx()
        drawRoundRect(fill, Offset(pad, pad), Size((body.width - 2 * pad) * level.coerceIn(0, 100) / 100f, body.height - 2 * pad), CornerRadius(5.dp.toPx()))
    }
}

@Composable
fun Key(color: Color, text: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
    Box(Modifier.size(10.dp).background(color, CircleShape))
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** One app over [start, end]: yellow while on screen, teal while working in the background. */
@Composable
fun ActivityStrip(onScreen: List<Span>, background: List<Span>, start: Long, end: Long, modifier: Modifier = Modifier, height: Dp = 10.dp) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    Canvas(modifier.fillMaxWidth().height(height)) {
        val span = (end - start).coerceAtLeast(1).toFloat()
        fun x(t: Long) = ((t - start) / span * size.width).coerceIn(0f, size.width)
        val r = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        for (s in background) drawRect(BackgroundColor, Offset(x(s.start), size.height * 0.2f), Size((x(s.end) - x(s.start)).coerceAtLeast(2f), size.height * 0.6f))
        for (s in onScreen) drawRect(ScreenOnColor, Offset(x(s.start), 0f), Size((x(s.end) - x(s.start)).coerceAtLeast(2f), size.height))
    }
}

/** A number with a colored bar above it, matching the graph's colors. */
@Composable
fun StateStat(color: Color, label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth().height(5.dp).background(color, CircleShape))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium.merge(Tabular), fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
