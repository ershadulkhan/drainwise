package app.drainwise.ui

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import app.drainwise.domain.Confidence
import app.drainwise.domain.DrainTier
import app.drainwise.domain.LevelSample
import app.drainwise.domain.RiskTier
import app.drainwise.graph
import kotlinx.coroutines.delay

// Meaning colours stay fixed whatever the wallpaper, so green always means charging and blue always draining.
val Green = Color(0xFF34C759)
val Amber = Color(0xFFFF9F0A)
val Red = Color(0xFFFF453A)
val Blue = Color(0xFF0A84FF)
val ScreenOnColor = Color(0xFFFFC233)
val ScreenOffColor = Color(0xFF5E5CE6)

/** 4 dp spacing scale. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
}

/** Tabular figures so the HH:MM:SS hero does not jitter as digits change. */
val Tabular = TextStyle(fontFeatureSettings = "tnum")

fun levelColor(level: Int) = when {
    level >= 50 -> Green
    level >= 20 -> Amber
    else -> Red
}

/** "2h 14m", "14m", "45s": durations people read at a glance. The SOT hero keeps HH:MM:SS. */
fun friendly(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m}m"
        else -> "${s}s"
    }
}

@Composable
fun DrainwiseTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Color(0xFF7CDB9A), secondary = Color(0xFF8FB5FF), background = Color(0xFF0B0D10), surface = Color(0xFF0B0D10))
        else -> lightColorScheme(primary = Color(0xFF136C34), secondary = Color(0xFF2A5BC7), background = Color(0xFFF7F8FA), surface = Color(0xFFF7F8FA))
    }
    val base = MaterialTheme.typography
    val type = base.copy(
        displayLarge = base.displayLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-2).sp),
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-1).sp),
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
    )
    MaterialTheme(colorScheme = scheme, typography = type, content = content)
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    Column(Modifier.padding(top = Space.s, bottom = Space.xs)) {
        Text(title, style = MaterialTheme.typography.headlineLarge)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(Space.m), content = content)
    }
}

@Composable
fun Caption(text: String) =
    Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** A card heading: a tinted icon, then the caption. */
@Composable
fun Heading(icon: ImageVector, text: String, tint: Color = MaterialTheme.colorScheme.primary) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Caption(text)
    }
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Pill(text: String, color: Color, icon: ImageVector? = null, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(50), color = color.copy(alpha = 0.16f)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, tint = color, modifier = Modifier.size(14.dp))
            else Box(Modifier.size(6.dp).drawBehind { drawCircle(color) })
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

private data class BadgeLook(val word: String, val color: Color, val icon: ImageVector, val meaning: String)

private fun look(c: Confidence) = when (c) {
    Confidence.EXACT_SHIZUKU -> BadgeLook("Exact", Green, Icons.Rounded.CheckCircle, "Read by the system shell through Shizuku or ADB.")
    Confidence.EXACT_API -> BadgeLook("Exact", Green, Icons.Rounded.CheckCircle, "Read straight from Android's battery API.")
    Confidence.EXACT_SYSTEM -> BadgeLook("Exact", Green, Icons.Rounded.CheckCircle, "Timed from Android's own screen on/off records.")
    Confidence.ESTIMATED_USAGESTATS -> BadgeLook("Estimate", Amber, Icons.Rounded.WarningAmber, "Shared out by how long each app was on screen. Background use is not seen.")
    Confidence.ESTIMATED_CAPACITY -> BadgeLook("Estimate", Amber, Icons.Rounded.WarningAmber, "Battery % multiplied by the capacity, because the phone hides its charge counter.")
    Confidence.ESTIMATED_RECEIVER -> BadgeLook("Estimate", Amber, Icons.Rounded.WarningAmber, "Timed by Drainwise itself. Grant Usage access for the exact system record.")
    Confidence.NEEDS_PERMISSION -> BadgeLook("Setup", Color.Gray, Icons.Rounded.Tune, "Needs a permission. See Setup.")
    Confidence.NEEDS_DATA -> BadgeLook("Not yet", Color.Gray, Icons.Rounded.HourglassEmpty, "Needs more battery history before it can be measured.")
    Confidence.OEM_RESTRICTED -> BadgeLook("Blocked", Color.Gray, Icons.Rounded.Lock, "This phone does not share it. Drainwise never guesses it.")
}

/** One short word with an icon; tap it to see where the number came from. */
@Composable
fun ConfidenceBadge(c: Confidence) {
    val l = look(c)
    var open by remember { mutableStateOf(false) }
    Pill(l.word, l.color, l.icon, Modifier.clip(RoundedCornerShape(50)).clickable { open = true })
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            icon = { Icon(l.icon, null, tint = l.color) },
            title = { Text(c.label) },
            text = { Text(l.meaning) },
            confirmButton = { TextButton(onClick = { open = false }) { Text("OK") } },
        )
    }
}

fun tierColor(t: DrainTier) = when (t) { DrainTier.LOW -> Green; DrainTier.MEDIUM -> Amber; DrainTier.HIGH -> Red }

@Composable
fun TierBadge(t: DrainTier) = Pill(t.label, tierColor(t))

@Composable
fun RiskBadge(r: RiskTier) = Pill(
    r.label,
    when (r) { RiskTier.SAFE_USER -> Green; RiskTier.OEM_CORE -> Amber; RiskTier.CRITICAL_SYSTEM -> Red },
    if (r.blocked) Icons.Rounded.Block else null,
)

/** A small tile: tinted icon, value, label underneath. */
@Composable
fun IconTile(icon: ImageVector, tint: Color, value: String, label: String, modifier: Modifier = Modifier, extra: (@Composable () -> Unit)? = null) {
    Surface(modifier, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(32.dp).background(tint.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
            }
            Text(value, style = MaterialTheme.typography.titleMedium.merge(Tabular), maxLines = 1)
            Muted(label)
            extra?.invoke()
        }
    }
}

@Composable
fun TileRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)

@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, label ->
            SegmentedButton(selected == i, { onSelect(i) }, SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label, maxLines = 1) }
        }
    }
}

@Composable
fun AppIcon(pkg: String, size: Dp = 40.dp) {
    val ctx = LocalContext.current
    val bmp = remember(pkg) { ctx.graph.catalog.icon(pkg)?.toBitmap(96, 96)?.asImageBitmap() }
    if (bmp != null) Image(bmp, null, Modifier.size(size))
    else Box(Modifier.size(size))
}

@Composable
fun tickingNow(periodMs: Long = 1000): State<Long> = produceState(System.currentTimeMillis()) {
    while (true) {
        value = System.currentTimeMillis()
        delay(periodMs)
    }
}

/** Battery level as a ring, coloured by how full it is. */
@Composable
fun BatteryRing(level: Int, charging: Boolean, size: Dp = 168.dp, center: @Composable ColumnScope.() -> Unit) {
    val sweep by animateFloatAsState(level.coerceIn(0, 100) / 100f, tween(700), label = "ring")
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val color = if (charging) Green else levelColor(level)
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 14.dp.toPx()
            val inset = stroke / 2
            val arc = Size(this.size.width - stroke, this.size.height - stroke)
            drawArc(track, 135f, 270f, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
            drawArc(color, 135f, 270f * sweep, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, content = center)
    }
}

/** Proportional bar of parts (value, colour), e.g. screen on vs screen off. */
@Composable
fun SplitBar(parts: List<Pair<Float, Color>>, modifier: Modifier = Modifier, height: Dp = 14.dp) {
    val total = parts.sumOf { it.first.toDouble() }.toFloat()
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50))) {
        drawRect(track)
        if (total <= 0f) return@Canvas
        var x = 0f
        val gap = 2.dp.toPx()
        parts.forEach { (v, c) ->
            val w = v / total * size.width
            if (w > 0f) drawRect(c, Offset(x, 0f), Size((w - gap).coerceAtLeast(1f), size.height))
            x += w
        }
    }
}

@Composable
fun Legend(color: Color, label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Column {
            Muted(label)
            Text(value, style = MaterialTheme.typography.titleSmall.merge(Tabular))
        }
    }
}

/** A 0–100 % battery bar with the from→to stretch lit, so "80 → 20" reads as a picture. */
@Composable
fun RangeStrip(from: Int, to: Int, modifier: Modifier = Modifier, color: Color = Blue, height: Dp = 10.dp) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        val lo = minOf(from, to).coerceIn(0, 100) / 100f * size.width
        val hi = maxOf(from, to).coerceIn(0, 100) / 100f * size.width
        drawRoundRect(color, Offset(lo, 0f), Size((hi - lo).coerceAtLeast(size.height), size.height), r)
    }
}

/** Simple bar chart; `null` values are drawn as faint stubs (e.g. partial runs). */
@Composable
fun MiniBars(values: List<Float?>, color: Color, modifier: Modifier = Modifier, height: Dp = 96.dp) {
    val faint = MaterialTheme.colorScheme.surfaceContainerHighest
    val max = values.maxOfOrNull { it ?: 0f }?.takeIf { it > 0f } ?: 1f
    Canvas(modifier.fillMaxWidth().height(height)) {
        if (values.isEmpty()) return@Canvas
        val slot = size.width / values.size
        val w = (slot * 0.62f).coerceAtMost(28.dp.toPx())
        values.forEachIndexed { i, v ->
            val h = ((v ?: 0f) / max * size.height).coerceAtLeast(4.dp.toPx())
            val x = i * slot + (slot - w) / 2
            drawRoundRect(if (v == null) faint else color, Offset(x, size.height - h), Size(w, h), CornerRadius(6.dp.toPx()))
        }
    }
}

/** How fast the battery drains per hour of screen: a three-zone bar with a marker. */
@Composable
fun DrainMeter(pctPerHour: Double?, modifier: Modifier = Modifier) {
    val max = 30f
    val zones = listOf(8f to Green, 8f to Amber, 14f to Red) // gentle < 8, normal 8–16, heavy > 16 %/h
    val marker = MaterialTheme.colorScheme.onSurface
    val dot = MaterialTheme.colorScheme.surface
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(Modifier.fillMaxWidth().height(22.dp)) {
            val barH = 10.dp.toPx()
            val y = (size.height - barH) / 2
            var x = 0f
            zones.forEachIndexed { i, (span, c) ->
                val w = span / max * size.width
                drawRoundRect(c.copy(alpha = 0.85f), Offset(x, y), Size(w - if (i < 2) 3.dp.toPx() else 0f, barH), CornerRadius(barH / 2))
                x += w
            }
            pctPerHour?.let {
                val r = 9.dp.toPx()
                val mx = (it.toFloat().coerceIn(0f, max) / max * size.width).coerceIn(r, size.width - r)
                drawCircle(marker, r, Offset(mx, size.height / 2))
                drawCircle(dot, 5.dp.toPx(), Offset(mx, size.height / 2))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Muted("Gentle"); Muted("Normal"); Muted("Heavy")
        }
    }
}

/** Ring with a number in the middle, e.g. an app's 0–100 efficiency score. */
@Composable
fun ScoreRing(score: Int, color: Color, size: Dp = 48.dp) {
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val stroke = 4.dp.toPx()
            val arc = Size(this.size.width - stroke, this.size.height - stroke)
            drawArc(track, -90f, 360f, false, Offset(stroke / 2, stroke / 2), arc, style = Stroke(stroke))
            drawArc(color, -90f, 360f * score.coerceIn(0, 100) / 100f, false, Offset(stroke / 2, stroke / 2), arc, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        Text(score.toString(), style = MaterialTheme.typography.titleSmall.merge(Tabular), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

/** Battery % over time as a step line (the level holds until the next reading), with 100 / 80 / 20 / 0 guides. */
@Composable
fun LevelGraph(samples: List<LevelSample>, modifier: Modifier = Modifier, height: Dp = 180.dp, color: Color = Blue) {
    val measurer = rememberTextMeasurer()
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val dot = MaterialTheme.colorScheme.surface
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(modifier.fillMaxWidth().height(height)) {
        val right = 36.dp.toPx()
        val top = 8.dp.toPx()
        val plotH = size.height - top * 2
        val w = size.width - right
        fun y(level: Int) = top + (100 - level) / 100f * plotH
        for (lvl in intArrayOf(100, 80, 20, 0)) {
            val yy = y(lvl)
            drawLine(gridColor, Offset(0f, yy), Offset(w, yy), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 8f)))
            val layout = measurer.measure("$lvl%", labelStyle)
            drawText(layout, topLeft = Offset(w + 6.dp.toPx(), yy - layout.size.height / 2f))
        }
        if (samples.size < 2) return@Canvas
        val t0 = samples.first().atMillis
        val span = (samples.last().atMillis - t0).coerceAtLeast(1).toFloat()
        fun x(t: Long) = (t - t0) / span * w
        val line = Path().apply { moveTo(x(t0), y(samples.first().level)) }
        for (i in 1 until samples.size) {
            line.lineTo(x(samples[i].atMillis), y(samples[i - 1].level))
            line.lineTo(x(samples[i].atMillis), y(samples[i].level))
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(x(samples.last().atMillis), y(0))
            lineTo(x(t0), y(0))
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.35f), Color.Transparent), startY = top, endY = top + plotH))
        drawPath(line, color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
        // plugged-in stretches drawn in green on top
        for (i in 1 until samples.size) {
            val a = samples[i - 1]
            if (!a.plugged) continue
            drawLine(Green, Offset(x(a.atMillis), y(a.level)), Offset(x(samples[i].atMillis), y(a.level)), 3.dp.toPx(), StrokeCap.Round)
        }
        val last = samples.last()
        drawCircle(color, 6.dp.toPx(), Offset(x(last.atMillis), y(last.level)))
        drawCircle(dot, 3.dp.toPx(), Offset(x(last.atMillis), y(last.level)))
    }
}
