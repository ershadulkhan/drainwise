package app.drainwise.ui

import androidx.compose.foundation.Canvas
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

/** Teal: an app working in the background (a foreground service), whatever the screen is doing. */
val BackgroundColor = Color(0xFF30B0C7)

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

/**
 * Battery % from 100 down to 0 over [start, end]. The area under the line is colored by what the phone was doing:
 * yellow screen on, purple screen off, green charging, with the same colors in a strip along the bottom.
 * With [appAt] it is touchable: a tap or a drag shows the time, the level, the state and the app on screen.
 */
@Composable
fun BatteryChart(
    samples: List<LevelSample>,
    start: Long,
    end: Long,
    states: PhoneStates,
    modifier: Modifier = Modifier,
    height: Dp = 240.dp,
    appAt: ((Long) -> String?)? = null,
) {
    val measurer = rememberTextMeasurer()
    val haptic = LocalHapticFeedback.current
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val label = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    var scrub by remember(start) { mutableStateOf<Long?>(null) }
    val gutter = 34.dp
    fun levelAt(t: Long) = samples.lastOrNull { it.atMillis <= t }?.level ?: samples.firstOrNull()?.level

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (appAt != null) {
            val t = scrub
            Row(Modifier.fillMaxWidth().heightIn(min = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (t == null) {
                    Key(ScreenOnColor, "Screen on"); Key(ScreenOffColor, "Screen off"); Key(Green, "Charging")
                } else {
                    val (state, color) = states.at(t)
                    Box(Modifier.size(10.dp).background(color, CircleShape))
                    Text(
                        listOfNotNull(time(t), levelAt(t)?.let { "$it%" }, state, appAt(t)).joinToString("  ·  "),
                        style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    )
                }
            }
        }
        val touch = if (appAt == null) Modifier else Modifier
            .pointerInput(start, end) {
                fun tAt(x: Float) = start + ((x / (size.width - gutter.toPx())).coerceIn(0f, 1f) * (end - start)).toLong()
                detectTapGestures { o -> scrub = tAt(o.x); haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
            }
            .pointerInput(start, end) {
                fun tAt(x: Float) = start + ((x / (size.width - gutter.toPx())).coerceIn(0f, 1f) * (end - start)).toLong()
                detectHorizontalDragGestures { change, _ -> scrub = tAt(change.position.x); change.consume() }
            }
        Canvas(Modifier.fillMaxWidth().height(height).then(touch)) {
            val right = gutter.toPx()
            val top = 8.dp.toPx()
            val strip = 14.dp.toPx()
            val axis = 18.dp.toPx()
            val plotH = size.height - top - strip - axis - 6.dp.toPx()
            val w = size.width - right
            val span = (end - start).coerceAtLeast(1).toFloat()
            fun x(t: Long) = ((t - start) / span * w).coerceIn(0f, w)
            fun y(level: Int) = top + (100 - level) / 100f * plotH
            val bottom = y(0)

            for (lvl in intArrayOf(100, 50, 0)) {
                drawLine(grid, Offset(0f, y(lvl)), Offset(w, y(lvl)), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 8f)))
                val l = measurer.measure("$lvl%", label)
                drawText(l, topLeft = Offset(w + 6.dp.toPx(), y(lvl) - l.size.height / 2f))
            }
            val groups = listOf(states.screenOff to ScreenOffColor, states.screenOn to ScreenOnColor, states.charging to Green)
            // state strip along the bottom
            val stripTop = bottom + 6.dp.toPx()
            drawRoundRect(surface, Offset(0f, stripTop), Size(w, strip), CornerRadius(strip / 2))
            for ((spans, c) in groups) for (s in spans) {
                drawRect(c, Offset(x(s.start), stripTop), Size((x(s.end) - x(s.start)).coerceAtLeast(1f), strip))
            }
            // time axis
            val mid = start + (end - start) / 2
            for ((t, align) in listOf(start to 0f, mid to 0.5f, end to 1f)) {
                val l = measurer.measure(time(t), label)
                drawText(l, topLeft = Offset((x(t) - l.size.width * align).coerceIn(0f, w - l.size.width), stripTop + strip + 4.dp.toPx()))
            }

            if (samples.isEmpty()) return@Canvas
            val line = Path().apply { moveTo(x(samples.first().atMillis), y(samples.first().level)) }
            for (i in 1 until samples.size) {
                line.lineTo(x(samples[i].atMillis), y(samples[i - 1].level))
                line.lineTo(x(samples[i].atMillis), y(samples[i].level))
            }
            val area = Path().apply {
                addPath(line)
                lineTo(x(samples.last().atMillis), bottom)
                lineTo(x(samples.first().atMillis), bottom)
                close()
            }
            drawPath(area, Brush.verticalGradient(listOf(ink.copy(alpha = 0.14f), ink.copy(alpha = 0.02f)), top, bottom))
            for ((spans, c) in groups) for (s in spans) clipRect(left = x(s.start), right = x(s.end)) {
                drawPath(line, c, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
            }
            val last = samples.last()
            dot(Offset(x(last.atMillis), y(last.level)), ink)

            scrub?.let { t ->
                val xx = x(t)
                drawLine(ink.copy(alpha = 0.6f), Offset(xx, top), Offset(xx, stripTop + strip), 1.5.dp.toPx())
                levelAt(t)?.let { dot(Offset(xx, y(it)), states.at(t).second) }
            }
        }
    }
}

private fun DrawScope.dot(at: Offset, color: Color) {
    drawCircle(Color.White, 7.dp.toPx(), at)
    drawCircle(color, 5.dp.toPx(), at)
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
