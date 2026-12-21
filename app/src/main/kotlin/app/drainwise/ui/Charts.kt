package app.drainwise.ui

import androidx.compose.foundation.Canvas
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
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

/** How fast the battery falls, in % per hour: calm cyan, then violet, pink, and red when it is racing. */
fun drainColor(pctPerHour: Double): Color {
    val stops = listOf(0.0 to DrainSlow, 7.0 to DrainMid, 15.0 to DrainFast, 25.0 to Red)
    if (pctPerHour <= 0) return DrainSlow
    val i = stops.indexOfLast { it.first <= pctPerHour }
    if (i == stops.lastIndex) return stops.last().second
    val (a, ca) = stops[i]
    val (b, cb) = stops[i + 1]
    return lerp(ca, cb, ((pctPerHour - a) / (b - a)).toFloat())
}

/** The graph's line: evenly spaced points with the level, how fast it was falling, and whether it was charging. */
class Curve(val t: LongArray, val level: FloatArray, val rate: DoubleArray, val charging: BooleanArray) {
    val size get() = t.size
    fun indexAt(time: Long) = ((time - t.first()).toDouble() / (t.last() - t.first()).coerceAtLeast(1) * (size - 1)).toInt().coerceIn(0, size - 1)

    /** Up to [n] separate spots where the battery fell clearly faster than usual, fastest first. */
    fun peaks(n: Int = 3): List<Int> {
        val draining = (0 until size).filter { !charging[it] && rate[it] > 0 }
        if (draining.isEmpty()) return emptyList()
        val typical = draining.map { rate[it] }.sorted()[draining.size / 2]
        val gap = size / 8
        val out = ArrayList<Int>()
        for (i in draining.sortedByDescending { rate[it] }) {
            if (rate[i] < maxOf(3.0, typical * 1.5) || out.size == n) break
            if (out.none { kotlin.math.abs(it - i) < gap }) out += i
        }
        return out
    }

    /** The stretch where the battery fell fastest, if it fell at all. */
    fun fastest(): Int? = (0 until size).filter { !charging[it] && rate[it] > 0.5 }.maxByOrNull { rate[it] }
}

fun buildCurve(points: List<LevelSample>, start: Long, end: Long, charging: List<Span>, n: Int = 160): Curve? {
    val pts = points.sortedBy { it.atMillis }
    if (pts.isEmpty() || end <= start) return null
    // Readings come in 1% steps; joining them with straight lines shows the slope instead of stairs.
    fun levelAt(x: Long): Float {
        val i = pts.indexOfLast { it.atMillis <= x }
        if (i < 0) return pts.first().level.toFloat()
        if (i == pts.lastIndex) return pts[i].level.toFloat()
        val a = pts[i]
        val b = pts[i + 1]
        return a.level + (b.level - a.level) * ((x - a.atMillis).toFloat() / (b.atMillis - a.atMillis).coerceAtLeast(1))
    }
    val t = LongArray(n) { start + (end - start) * it / (n - 1) }
    val level = FloatArray(n) { levelAt(t[it]) }
    val k = (1_200_000L * (n - 1) / (end - start)).toInt().coerceIn(1, n / 16) // about 20 minutes either side, at most 1/16 of the graph
    val rate = DoubleArray(n) {
        val a = (it - k).coerceAtLeast(0)
        val b = (it + k).coerceAtMost(n - 1)
        (level[a] - level[b]) / ((t[b] - t[a]).coerceAtLeast(1) / 3_600_000.0)
    }
    return Curve(t, level, rate, BooleanArray(n) { i -> charging.any { t[i] in it } })
}

private val glowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    style = android.graphics.Paint.Style.STROKE
    strokeCap = android.graphics.Paint.Cap.ROUND
}

/** A soft blurred copy of a line under the sharp one, for the neon look on a black screen. */
fun DrawScope.glowLine(color: Color, from: Offset, to: Offset, width: Float, blur: Float) {
    glowPaint.color = color.toArgb()
    glowPaint.strokeWidth = width
    glowPaint.maskFilter = android.graphics.BlurMaskFilter(blur, android.graphics.BlurMaskFilter.Blur.NORMAL)
    drawIntoCanvas { it.nativeCanvas.drawLine(from.x, from.y, to.x, to.y, glowPaint) }
}

/**
 * Battery level over time as a glowing line: it climbs while charging (green) and falls while on battery,
 * colored by how fast it falls. Below 20% it turns red. Plug-in and unplug points are marked, and a strip
 * underneath shows when the screen was on or off. Drag or tap to read any moment.
 */
@Composable
fun GlowGraph(
    curve: Curve,
    states: PhoneStates,
    marks: List<Pair<Long, Boolean>>,
    selected: Long?,
    onSelect: (Long?) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 230.dp,
    appAt: (Long) -> String? = { null },
) = CapFontScale(1.2f) { GlowGraphBody(curve, states, marks, selected, onSelect, modifier, height, appAt) }

@Composable
private fun GlowGraphBody(
    curve: Curve,
    states: PhoneStates,
    marks: List<Pair<Long, Boolean>>,
    selected: Long?,
    onSelect: (Long?) -> Unit,
    modifier: Modifier,
    height: Dp,
    appAt: (Long) -> String?,
) {
    val ctx = LocalContext.current
    val peaks = remember(curve) { curve.peaks() }
    val icons = remember(curve) {
        peaks.mapNotNull { appAt(curve.t[it]) }.distinct().associateWith { pkg ->
            runCatching { ctx.packageManager.getApplicationIcon(pkg).toBitmap(48, 48).asImageBitmap() }.getOrNull()
        }
    }
    val tagBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val ink = MaterialTheme.colorScheme.onSurface
    val tagText = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val haptic = LocalHapticFeedback.current
    val label = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val gutter = 34.dp
    val reveal = remember(curve.t.first()) { Animatable(0f) }
    LaunchedEffect(reveal) { reveal.animateTo(1f, tween(1200, easing = FastOutSlowInEasing)) }
    // Read only in the small overlay's draw, so each frame repaints one dot and not the whole graph.
    val pulse = rememberInfiniteTransition(label = "pulse").animateFloat(0f, 1f, infiniteRepeatable(tween(1800), RepeatMode.Restart), label = "p")
    val selIdx = selected?.let { curve.indexAt(it) }
    LaunchedEffect(selIdx?.let { curve.level[it].toInt() }) { if (selIdx != null) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }

    fun timeAt(x: Float, width: Float) = curve.t.first() + ((x / width).coerceIn(0f, 1f) * (curve.t.last() - curve.t.first())).toLong()
    val lastColor = when {
        curve.charging.last() -> Green
        curve.level.last() <= 20f -> Red
        else -> drainColor(curve.rate.last())
    }
    val summary = buildString {
        append("Battery graph, ${curve.level.first().toInt()}% at ${time(curve.t.first())} to ${curve.level.last().toInt()}% at ${time(curve.t.last())}.")
        marks.forEach { (t, plugged) -> append(if (plugged) " Plugged in at ${time(t)}." else " Unplugged at ${time(t)}.") }
        curve.fastest()?.let { append(" Fastest drain at ${time(curve.t[it])}, %.0f%% per hour.".format(java.util.Locale.ROOT, curve.rate[it])) }
    }
    Box(modifier.fillMaxWidth().height(height).semantics { contentDescription = summary }) {
    Canvas(
        Modifier.matchParentSize().graphicsLayer()
            .pointerInput(curve) { detectTapGestures { o -> onSelect(timeAt(o.x, size.width - gutter.toPx())) } }
            .pointerInput(curve) {
                detectHorizontalDragGestures(onDragStart = { o -> onSelect(timeAt(o.x, size.width - gutter.toPx())) }) { change, _ ->
                    change.consume()
                    onSelect(timeAt(change.position.x, size.width - gutter.toPx()))
                }
            },
    ) {
        val plotW = size.width - gutter.toPx()
        val top = 22.dp.toPx()
        val stripH = 10.dp.toPx()
        val bottom = size.height - stripH - 26.dp.toPx()
        val gh = bottom - top
        fun x(i: Int) = plotW * i / (curve.size - 1)
        fun xt(time: Long) = plotW * ((time - curve.t.first()).toFloat() / (curve.t.last() - curve.t.first()).coerceAtLeast(1))
        fun y(level: Float) = top + gh * (100f - level.coerceIn(0f, 100f)) / 100f
        fun colorAt(i: Int) = when {
            curve.charging[i] -> Green
            curve.level[i] <= 20f -> Red
            else -> drainColor(curve.rate[i])
        }

        // Low-battery zone and guides
        drawRect(Red.copy(alpha = 0.07f), Offset(0f, y(20f)), Size(plotW, bottom - y(20f)))
        for (lvl in intArrayOf(100, 50, 20, 0)) {
            val c = if (lvl == 20) Red.copy(alpha = 0.5f) else grid
            drawLine(c, Offset(0f, y(lvl.toFloat())), Offset(plotW, y(lvl.toFloat())), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 9f)))
            val l = measurer.measure("$lvl%", if (lvl == 20) label.copy(color = Red) else label)
            drawText(l, topLeft = Offset(plotW + 6.dp.toPx(), y(lvl.toFloat()) - l.size.height / 2f))
        }

        // Faint lines on round clock hours, so any spot can be read against the time
        run {
            val span = curve.t.last() - curve.t.first()
            val stepH = longArrayOf(1, 2, 3, 6, 12, 24).firstOrNull { span / (it * 3_600_000L) <= 8 } ?: 168L // a phone left alone for weeks
            val step = stepH * 3_600_000L
            val zone = java.util.TimeZone.getDefault()
            val first = curve.t.first()
            var h = (first + zone.getOffset(first)) / step * step - zone.getOffset(first) + step
            while (h < curve.t.last()) {
                drawLine(grid.copy(alpha = 0.6f), Offset(xt(h), top), Offset(xt(h), bottom), 1.dp.toPx())
                h += step
            }
        }

        clipRect(right = plotW * reveal.value + 12.dp.toPx()) {
            // Soft fill under the line, then the glow, then the sharp line
            for (i in 1 until curve.size) {
                val c = colorAt(i)
                val p = Path().apply {
                    moveTo(x(i - 1), y(curve.level[i - 1])); lineTo(x(i), y(curve.level[i])); lineTo(x(i), bottom); lineTo(x(i - 1), bottom); close()
                }
                drawPath(p, Brush.verticalGradient(listOf(c.copy(alpha = 0.30f), c.copy(alpha = 0f)), startY = y(curve.level[i]), endY = bottom))
            }
            for (i in 1 until curve.size) glowLine(colorAt(i).copy(alpha = 0.75f), Offset(x(i - 1), y(curve.level[i - 1])), Offset(x(i), y(curve.level[i])), 6.dp.toPx(), 7.dp.toPx())
            for (i in 1 until curve.size) drawLine(colorAt(i), Offset(x(i - 1), y(curve.level[i - 1])), Offset(x(i), y(curve.level[i])), 2.5.dp.toPx(), StrokeCap.Round)

            // Plug-in and unplug points
            var lastLabelX = -1e9f
            marks.sortedBy { it.first }.forEach { (time, plugged) ->
                val mx = xt(time)
                val lv = curve.level[curve.indexAt(time)]
                val c = if (plugged) Green else Color.White
                drawLine(c.copy(alpha = 0.35f), Offset(mx, top - 4.dp.toPx()), Offset(mx, bottom), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
                drawCircle(c, 4.dp.toPx(), Offset(mx, y(lv)))
                drawCircle(Color.Black, 2.dp.toPx(), Offset(mx, y(lv)))
                if (mx - lastLabelX > 92.dp.toPx()) {
                    val l = measurer.measure((if (plugged) "Plugged " else "Unplugged ") + "${lv.toInt()}%", label.copy(color = ink, fontWeight = FontWeight.Bold))
                    drawText(l, topLeft = Offset((mx - l.size.width / 2f).coerceIn(0f, plotW - l.size.width), 0f))
                    lastLabelX = mx
                }
            }
        }

        // Tags on the few spots where the battery fell fastest: how fast, and the app on screen then
        val placed = ArrayList<androidx.compose.ui.geometry.Rect>()
        if (reveal.value > 0.98f && selIdx == null) peaks.forEach { i ->
            val p = Offset(x(i), y(curve.level[i]))
            val l = measurer.measure("−%.0f%%/h".format(java.util.Locale.ROOT, curve.rate[i]), tagText)
            val icon = appAt(curve.t[i])?.let { icons[it] }
            val iconS = 14.dp.toPx()
            val pad = 6.dp.toPx()
            val dot = 6.dp.toPx()
            val w = pad + dot + 4.dp.toPx() + l.size.width + (if (icon != null) 4.dp.toPx() + iconS else 0f) + pad
            val h = maxOf(l.size.height.toFloat(), iconS) + 6.dp.toPx()
            val tx = (p.x - w / 2).coerceIn(0f, plotW - w)
            // Above the line if it fits, else below; skip the tag rather than cover another one
            // ...and prefer the side that leaves the other tagged points visible
            if (placed.any { it.contains(p) }) return@forEach
            fun hidesPoint(y0: Float) = peaks.any { it != i && androidx.compose.ui.geometry.Rect(tx, y0, tx + w, y0 + h).inflate(4.dp.toPx()).contains(Offset(x(it), y(curve.level[it]))) }
            val spots = listOf(p.y - 14.dp.toPx() - h, p.y + 14.dp.toPx()).filter { it > top && it + h < bottom }.sortedBy { hidesPoint(it) }
            val ty = spots.firstOrNull { y0 -> placed.none { it.overlaps(androidx.compose.ui.geometry.Rect(tx, y0, tx + w, y0 + h).inflate(3.dp.toPx())) } } ?: return@forEach
            val above = ty < p.y
            placed += androidx.compose.ui.geometry.Rect(tx, ty, tx + w, ty + h)
            val c = colorAt(i)
            drawLine(c.copy(alpha = 0.6f), p, Offset(p.x, if (above) ty + h else ty), 1.dp.toPx())
            drawCircle(c, 3.5.dp.toPx(), p)
            drawRoundRect(tagBg, Offset(tx, ty), Size(w, h), CornerRadius(h / 2))
            drawRoundRect(c.copy(alpha = 0.7f), Offset(tx, ty), Size(w, h), CornerRadius(h / 2), style = Stroke(1.dp.toPx()))
            drawCircle(c, dot / 2, Offset(tx + pad + dot / 2, ty + h / 2))
            drawText(l, topLeft = Offset(tx + pad + dot + 4.dp.toPx(), ty + (h - l.size.height) / 2))
            if (icon != null) drawImage(icon, dstOffset = androidx.compose.ui.unit.IntOffset((tx + w - pad - iconS).toInt(), (ty + (h - iconS) / 2).toInt()), dstSize = androidx.compose.ui.unit.IntSize(iconS.toInt(), iconS.toInt()))
        }

        // Screen on / off / charging strip
        val sy = size.height - stripH - 18.dp.toPx()
        drawRoundRect(track, Offset(0f, sy), Size(plotW, stripH), CornerRadius(stripH / 2))
        fun strip(spans: List<Span>, c: Color) = spans.forEach {
            val a = xt(it.start).coerceIn(0f, plotW)
            val b = xt(it.end).coerceIn(0f, plotW)
            if (b - a > 0.5f) drawRect(c, Offset(a, sy), Size(b - a, stripH))
        }
        clipRect(right = plotW * reveal.value) {
            strip(states.screenOff, ScreenOffColor); strip(states.screenOn, ScreenOnColor); strip(states.charging, StripCharging)
        }

        // Times along the bottom
        listOf(0f, 0.5f, 1f).forEach { f ->
            val l = measurer.measure(time(curve.t.first() + ((curve.t.last() - curve.t.first()) * f).toLong()), label)
            drawText(l, topLeft = Offset((plotW * f - l.size.width * f), size.height - l.size.height))
        }

        // The moment being read
        if (selIdx != null) {
            val sx = x(selIdx)
            val sp = Offset(sx, y(curve.level[selIdx]))
            val c = colorAt(selIdx)
            drawLine(Color.White.copy(alpha = 0.55f), Offset(sx, top - 6.dp.toPx()), Offset(sx, sy + stripH), 1.5.dp.toPx())
            glowLine(c, sp, sp, 14.dp.toPx(), 10.dp.toPx())
            drawCircle(Color.White, 6.dp.toPx(), sp)
            drawCircle(c, 4.dp.toPx(), sp)
        }
    }
    // Now: a pulsing dot at the end of the line, on its own layer (same geometry as above)
    Box(Modifier.matchParentSize().drawBehind {
        if (reveal.value < 0.98f) return@drawBehind
        val p = pulse.value
        val plotW = size.width - gutter.toPx()
        val top = 22.dp.toPx()
        val bottom = size.height - 10.dp.toPx() - 26.dp.toPx()
        val end = Offset(plotW, top + (bottom - top) * (100f - curve.level.last().coerceIn(0f, 100f)) / 100f)
        drawCircle(lastColor.copy(alpha = 0.35f * (1 - p)), 5.dp.toPx() + 12.dp.toPx() * p, end)
        drawCircle(lastColor, 5.dp.toPx(), end)
    })
    }
}

/** A small gradient pill: the drain colors from slow to fast. */
@Composable
fun DrainKey() = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    Text("Slow", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Box(Modifier.size(54.dp, 8.dp).background(Brush.horizontalGradient(listOf(DrainSlow, DrainMid, DrainFast, Red)), CircleShape))
    Text("Fast drain", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
