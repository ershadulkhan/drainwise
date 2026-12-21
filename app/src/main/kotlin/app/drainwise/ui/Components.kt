package app.drainwise.ui

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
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
import androidx.compose.ui.draw.drawWithCache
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

// Meaning colours stay fixed whatever the wallpaper, tuned to glow on a black (AMOLED) screen.
val Green = Color(0xFF3DF58A)
val Amber = Color(0xFFFFB13D)
val Red = Color(0xFFFF3D5A)
val Blue = Color(0xFF5B8CFF)
// Screen on / off / charging strip: checked for colorblind separation and glare on the black card.
val ScreenOnColor = Color(0xFFCC8C26)
val ScreenOffColor = Color(0xFF7079CF)
val StripCharging = Color(0xFF22B866)
val DrainSlow = Color(0xFF3DD6FF)
val DrainMid = Color(0xFF9C6BFF)
val DrainFast = Color(0xFFFF4FA3)
/** The accent sweep used for glows and highlights. */
val GlowSweep = listOf(DrainSlow, DrainMid, DrainFast)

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
    // Always dark with a true-black background: pixels that are off cost nothing on an AMOLED screen.
    val scheme = darkColorScheme(
        primary = Color(0xFF8AB4FF), onPrimary = Color.Black, primaryContainer = Color(0xFF1C2A55), onPrimaryContainer = Color(0xFFD9E2FF),
        secondary = Color(0xFFC58AFF), secondaryContainer = Color(0xFF221B40), onSecondaryContainer = Color(0xFFE6DCFF),
        tertiary = DrainFast,
        background = Color.Black, onBackground = Color(0xFFF2F3F7), surface = Color.Black, onSurface = Color(0xFFF2F3F7),
        surfaceVariant = Color(0xFF17191F), onSurfaceVariant = Color(0xFF9AA0AE),
        surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF07080A), surfaceContainer = Color(0xFF0C0D11),
        surfaceContainerHigh = Color(0xFF14161B), surfaceContainerHighest = Color(0xFF1C1F26),
        outline = Color(0xFF3A3F4B), outlineVariant = Color(0xFF22252D),
    )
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

/** A near-black card with a hairline edge. [glow] adds a soft colored halo for the one card that matters most. */
@Composable
fun Card(modifier: Modifier = Modifier, glow: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    val edge = if (glow) Brush.linearGradient(GlowSweep.map { it.copy(alpha = 0.55f) })
    else Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.03f)))
    Column(
        modifier.fillMaxWidth()
            .then(if (glow) Modifier.drawWithCache { val draw = halo(26.dp.toPx()); onDrawBehind { draw() } } else Modifier)
            .clip(shape).background(MaterialTheme.colorScheme.surfaceContainer).border(1.dp, edge, shape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(Space.m), content = content,
    )
}

/** The halo's gradient and blur, built once per card size. */
private fun androidx.compose.ui.draw.CacheDrawScope.halo(radius: Float): androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(0f, 0f, size.width, size.height, GlowSweep.map { it.copy(alpha = 0.28f).toArgb() }.toIntArray(), null, android.graphics.Shader.TileMode.CLAMP)
        maskFilter = android.graphics.BlurMaskFilter(22.dp.toPx(), android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    val l = 6.dp.toPx(); val t = 10.dp.toPx(); val r = size.width - 6.dp.toPx(); val b = size.height
    return { drawIntoCanvas { it.nativeCanvas.drawRoundRect(l, t, r, b, radius, radius, paint) } }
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

/**
 * Custom chrome (rings, graph labels, segment buttons) has fixed room, so it grows with the
 * user's text size only up to [max]; body text keeps growing (android-design-guidelines R4.4, mobile-taste 6.1).
 */
@Composable
fun CapFontScale(max: Float = 1.3f, content: @Composable () -> Unit) {
    val d = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, minOf(d.fontScale, max)),
        content = content,
    )
}

@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) = CapFontScale {
    val haptic = LocalHapticFeedback.current
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, label ->
            SegmentedButton(selected == i, { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelect(i) }, SegmentedButtonDefaults.itemShape(i, options.size), icon = { if (options.size < 3) SegmentedButtonDefaults.Icon(selected == i) }) { // three to a row leaves no room for the tick
                Text(label, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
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

private val ringGlow = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    style = android.graphics.Paint.Style.STROKE
    strokeCap = android.graphics.Paint.Cap.ROUND
}

/** Battery level as a glowing ring, coloured by how full it is. */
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
            ringGlow.color = color.copy(alpha = 0.8f).toArgb()
            ringGlow.strokeWidth = stroke
            ringGlow.maskFilter = android.graphics.BlurMaskFilter(10.dp.toPx(), android.graphics.BlurMaskFilter.Blur.NORMAL)
            drawIntoCanvas { it.nativeCanvas.drawArc(inset, inset, inset + arc.width, inset + arc.height, 135f, 270f * sweep, false, ringGlow) }
            drawArc(Brush.sweepGradient(listOf(color.copy(alpha = 0.7f), color)), 135f, 270f * sweep, false, Offset(inset, inset), arc, style = Stroke(stroke, cap = StrokeCap.Round))
        }
        CapFontScale(1.1f) { Column(horizontalAlignment = Alignment.CenterHorizontally, content = center) }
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
