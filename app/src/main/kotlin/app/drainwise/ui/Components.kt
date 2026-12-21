package app.drainwise.ui

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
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

val Green = Color(0xFF34C759)
val Amber = Color(0xFFFF9F0A)
val Red = Color(0xFFFF453A)

/** Tabular figures so the HH:MM:SS hero does not jitter as digits change. */
val Tabular = TextStyle(fontFeatureSettings = "tnum")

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
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
    )
    MaterialTheme(colorScheme = scheme, typography = type, content = content)
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineLarge)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
fun Caption(text: String) =
    Text(text.uppercase(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Pill(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.16f)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(6.dp).drawBehind { drawCircle(color) })
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
fun ConfidenceBadge(c: Confidence) = Pill(
    c.label,
    when (c) {
        Confidence.EXACT_SHIZUKU, Confidence.EXACT_API, Confidence.EXACT_SYSTEM -> Green
        Confidence.ESTIMATED_USAGESTATS, Confidence.ESTIMATED_CAPACITY, Confidence.ESTIMATED_RECEIVER -> Amber
        Confidence.NEEDS_PERMISSION, Confidence.NEEDS_DATA, Confidence.OEM_RESTRICTED -> Color.Gray
    },
)

@Composable
fun TierBadge(t: DrainTier) = Pill(t.label, when (t) { DrainTier.LOW -> Green; DrainTier.MEDIUM -> Amber; DrainTier.HIGH -> Red })

@Composable
fun RiskBadge(r: RiskTier) = Pill(r.label, when (r) { RiskTier.SAFE_USER -> Green; RiskTier.OEM_CORE -> Amber; RiskTier.CRITICAL_SYSTEM -> Red })

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, sub: (@Composable () -> Unit)? = null) {
    Surface(modifier, shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Caption(label)
            Text(value, style = MaterialTheme.typography.titleLarge.merge(Tabular), fontWeight = FontWeight.SemiBold)
            sub?.invoke()
        }
    }
}

@Composable
fun TileRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)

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

/** Battery % as a step line (the level holds until the next reading), with 100 / 80 / 20 / 0 guides. */
@Composable
fun LevelGraph(samples: List<LevelSample>, modifier: Modifier = Modifier, height: Dp = 180.dp) {
    val measurer = rememberTextMeasurer()
    val discharge = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(modifier.fillMaxWidth().height(height)) {
        val left = 40.dp.toPx()
        val top = 8.dp.toPx()
        val plotH = size.height - top * 2
        val w = size.width - left
        fun y(level: Int) = top + (100 - level) / 100f * plotH
        for (lvl in intArrayOf(100, 80, 20, 0)) {
            val yy = y(lvl)
            drawLine(gridColor, Offset(left, yy), Offset(size.width, yy), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            val layout = measurer.measure("$lvl%", labelStyle)
            drawText(layout, topLeft = Offset(0f, yy - layout.size.height / 2f))
        }
        if (samples.size < 2) return@Canvas
        val t0 = samples.first().atMillis
        val span = (samples.last().atMillis - t0).coerceAtLeast(1).toFloat()
        fun x(t: Long) = left + (t - t0) / span * w
        val fill = Path().apply { moveTo(x(t0), y(0)); lineTo(x(t0), y(samples.first().level)) }
        for (i in 1 until samples.size) {
            val a = samples[i - 1]
            val b = samples[i]
            val c = if (a.plugged) Green else discharge
            drawLine(c, Offset(x(a.atMillis), y(a.level)), Offset(x(b.atMillis), y(a.level)), 2.5.dp.toPx())
            drawLine(c, Offset(x(b.atMillis), y(a.level)), Offset(x(b.atMillis), y(b.level)), 2.5.dp.toPx())
            fill.lineTo(x(b.atMillis), y(a.level))
            fill.lineTo(x(b.atMillis), y(b.level))
        }
        fill.lineTo(x(samples.last().atMillis), y(0))
        fill.close()
        drawPath(fill, Brush.verticalGradient(listOf(discharge.copy(alpha = 0.22f), Color.Transparent), startY = top, endY = top + plotH))
    }
}
