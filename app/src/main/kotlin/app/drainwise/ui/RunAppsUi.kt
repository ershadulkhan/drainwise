package app.drainwise.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.drainwise.domain.AppRunStat
import app.drainwise.domain.UsageWindow
import app.drainwise.graph
import java.util.Locale

fun scoreColor(score: Int) = when {
    score >= 60 -> Green
    score >= 40 -> Amber
    else -> Red
}

/** The app's battery score out of 100, as a small colored chip. */
@Composable
fun ScoreChip(score: Int) {
    val c = scoreColor(score)
    Box(Modifier.background(c.copy(alpha = 0.18f), RoundedCornerShape(8.dp)).padding(horizontal = 7.dp, vertical = 2.dp)) {
        Text("$score/100", style = MaterialTheme.typography.labelMedium.merge(Tabular), color = c, fontWeight = FontWeight.Bold)
    }
}

/** Totals for every app in a run: screen time, background time, locked background time. */
@Composable
fun RunTotals(stats: List<AppRunStat>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        BigStat(ScreenOnColor, "On screen", friendly(stats.sumOf { it.onScreenMs }), apps(stats.count { it.onScreenMs > 0 }), Modifier.weight(1f))
        BigStat(BackgroundColor, "Background", friendly(stats.sumOf { it.backgroundMs }), apps(stats.count { it.backgroundMs > 0 }), Modifier.weight(1f))
        BigStat(MaterialTheme.colorScheme.outline, "While locked", friendly(stats.sumOf { it.lockedBackgroundMs }), apps(stats.count { it.lockedBackgroundMs > 0 }), Modifier.weight(1f))
    }
}

private fun apps(n: Int) = if (n == 1) "1 app" else "$n apps"

fun runUsageLine(s: AppRunStat) = listOfNotNull(
    s.onScreenMs.takeIf { it > 0 }?.let { "${friendly(it)} on screen" },
    s.backgroundMs.takeIf { it > 0 }?.let { bg ->
        "${friendly(bg)} in background" + (s.lockedBackgroundMs.takeIf { it > 0 }?.let { " (${friendly(it)} locked)" } ?: "")
    },
).joinToString("  ·  ").ifEmpty { "Only a moment" }

/** One app in a run: name, score, battery %, when it ran, and its times. */
@Composable
fun RunAppRow(s: AppRunStat, window: UsageWindow?, modifier: Modifier = Modifier, mode: Int = 0, onClick: (() -> Unit)? = null) {
    // mode: 0 everything, 1 only while on screen, 2 only while the screen was off
    val pct = when (mode) { 1 -> s.onScreenPct; 2 -> s.lockedPct; else -> s.totalPct }
    val pctColor = MaterialTheme.colorScheme.onSurface // numbers stay in the text color; the strip carries the meaning
    val g = LocalContext.current.graph
    val act = window?.apps?.get(s.pkg)
    Row(
        modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        AppIcon(s.pkg, 38.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(g.catalog.meta(s.pkg).label, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(1f))
                ScoreChip(s.score)
                Text("%.1f%%".format(Locale.ROOT, pct), style = MaterialTheme.typography.titleMedium.merge(Tabular), fontWeight = FontWeight.Bold, color = pctColor)
            }
            if (window != null) ActivityStrip(act?.onScreen.orEmpty(), act?.background.orEmpty(), window.start, window.end, height = 10.dp)
            Muted(runUsageLine(s))
        }
    }
}

/** What the score means, in plain words, for the app sheet. */
@Composable
fun ScoreExplained(s: AppRunStat) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
        ScoreRing(s.score, scoreColor(s.score), 64.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(app.drainwise.domain.RunApps.label(s.score), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = scoreColor(s.score))
            Muted("Battery score out of 100. Higher is better.")
        }
    }
    val lines = listOfNotNull(
        s.onScreenMs.takeIf { it > 0 }?.let { "Uses about %.0f%% battery per hour on screen".format(Locale.ROOT, s.pctPerScreenHour) },
        s.lockedBackgroundMs.takeIf { it > 0 }?.let { "Worked ${friendly(it)} while the phone was locked" },
        (s.backgroundMs - s.lockedBackgroundMs).takeIf { it > 0 }?.let { "Worked ${friendly(it)} in the background while you used other apps" },
        "%.1f%% of the battery in this run".format(Locale.ROOT, s.totalPct),
    )
    lines.forEach { Text("•  $it", style = MaterialTheme.typography.bodyMedium, color = Color.Unspecified) }
}

/** Drainwise itself, release and test builds: its own monitor would only take blame from real apps. */
val OwnPackages = setOf("app.drainwise", "app.drainwise.debug")
