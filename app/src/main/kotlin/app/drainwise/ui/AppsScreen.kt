package app.drainwise.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drainwise.data.ControlResult
import app.drainwise.domain.AppDrain
import app.drainwise.domain.PowerAction
import app.drainwise.domain.RiskTier
import app.drainwise.domain.SessionType
import app.drainwise.domain.formatHms
import app.drainwise.graph
import kotlinx.coroutines.launch
import java.util.Locale

private data class Pending(val action: PowerAction, val drain: AppDrain)

@Composable
fun AppsScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    val g = ctx.graph
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var scopeIdx by rememberSaveable { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    val shizuku by g.shizuku.state.collectAsStateWithLifecycle()
    val sessions by remember { g.ledger.sessionsFlow() }.collectAsStateWithLifecycle(emptyList())
    val controls by remember { g.control.activeControls }.collectAsStateWithLifecycle(emptyList())

    val rows by produceState<List<AppDrain>?>(null, scopeIdx, sessions.firstOrNull()?.id, shizuku, refresh) {
        val now = System.currentTimeMillis()
        val level = g.battery.snapshot()?.level ?: 0
        value = if (scopeIdx == 0) {
            sessions.firstOrNull { it.type == SessionType.DISCHARGE }?.let { g.apps.sessionDrain(it, now, level) } ?: emptyList()
        } else {
            // batterystats counts since the last full charge; match it with the last charge session that ended near full
            val lastFull = sessions.firstOrNull { it.type == SessionType.CHARGE && !it.isOpen && (it.endLevel ?: 0) >= 90 }
                ?: sessions.firstOrNull { it.type == SessionType.CHARGE && !it.isOpen }
            val since = lastFull?.endMillis ?: (now - 86_400_000)
            val drain = ((lastFull?.endLevel ?: 100) - level).coerceAtLeast(0).toDouble()
            g.apps.systemDrain(since, now, drain)
        }
    }
    var selected by remember { mutableStateOf<AppDrain?>(null) }
    var confirm by remember { mutableStateOf<Pending?>(null) }
    var adbCommand by remember { mutableStateOf<String?>(null) }

    fun run(p: Pending) {
        scope.launch {
            val label = g.catalog.meta(p.drain.pkg).label
            when (val r = g.control.apply(p.action, p.drain.pkg)) {
                ControlResult.Done -> {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    refresh++
                    val undo = p.action.undoLabel != null
                    val res = snackbar.showSnackbar("${p.action.label}: $label", actionLabel = if (undo) "Undo" else null, duration = SnackbarDuration.Long)
                    if (res == SnackbarResult.ActionPerformed) {
                        val u = g.control.undo(p.action, p.drain.pkg)
                        snackbar.showSnackbar(if (u == ControlResult.Done) "Undone: $label" else "Undo failed: $u")
                    }
                }
                is ControlResult.NeedsAdb -> adbCommand = r.command
                is ControlResult.Blocked -> snackbar.showSnackbar(r.reason)
                is ControlResult.Failed -> snackbar.showSnackbar("Failed: ${r.message.take(120)}")
            }
        }
    }

    Box(modifier) {
        LazyColumn(Modifier.padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { ScreenTitle("Apps", "Which apps use the most battery") }
            item { Segmented(listOf("This battery run", "Since full charge"), scopeIdx) { scopeIdx = it } }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    Muted(
                        if (scopeIdx == 0) "Shared out by screen time. Background use is not seen here."
                        else "Android's own per-app battery use, screen and background (needs Shizuku).",
                    )
                }
            }
            if (controls.isNotEmpty()) {
                item { Heading(Icons.Rounded.Shield, "Paused by Drainwise", Amber) }
                items(controls, key = { "c${it.id}" }) { c ->
                    val action = PowerAction.valueOf(c.kind)
                    Card {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            AppIcon(c.pkg, 36.dp)
                            Column(Modifier.weight(1f)) {
                                Text(g.catalog.meta(c.pkg).label, style = MaterialTheme.typography.titleSmall)
                                Muted("${action.label} · ${dateTime(c.atMillis)}")
                            }
                            FilledTonalButton(onClick = {
                                scope.launch {
                                    when (val r = g.control.undo(action, c.pkg)) {
                                        is ControlResult.NeedsAdb -> adbCommand = r.command
                                        is ControlResult.Failed -> snackbar.showSnackbar("Failed: ${r.message.take(120)}")
                                        else -> refresh++
                                    }
                                }
                            }) { Text(action.undoLabel ?: "Done") }
                        }
                    }
                }
            }
            val list = rows
            when {
                list == null && scopeIdx == 1 -> item {
                    Card {
                        Heading(Icons.Rounded.Lock, "Needs Shizuku", MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Start Shizuku and allow Drainwise (Device tab) to see this.", style = MaterialTheme.typography.bodyLarge)
                    }
                }
                list == null -> item { Muted("Loading…") }
                list.isEmpty() -> item {
                    Card {
                        Heading(Icons.Rounded.Apps, "Nothing yet")
                        Text(
                            if (g.usage.hasUsageAccess() || scopeIdx == 1) "No app use in this window yet. Unplug and use the phone for a while."
                            else "Allow Usage access (Device tab) to see which apps drain the battery.",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                else -> {
                    val top = list.maxOf { it.attributedPct }.takeIf { it > 0 } ?: 1.0
                    items(list.take(60), key = { it.pkg }) { d -> AppRow(d, top) { selected = d } }
                }
            }
            item { Spacer(Modifier.height(Space.s)) }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    selected?.let { d ->
        val meta = g.catalog.meta(d.pkg)
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppIcon(d.pkg, 48.dp)
                    Column {
                        Text(meta.label, style = MaterialTheme.typography.titleLarge)
                        Text(d.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { RiskBadge(meta.risk); TierBadge(d.tier); ConfidenceBadge(d.confidence) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                    ScoreRing(d.score, tierColor(d.tier), 64.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Text("%.1f%% of battery".format(Locale.ROOT, d.attributedPct), style = MaterialTheme.typography.titleMedium.merge(Tabular))
                        Muted("on screen ${friendly(d.foregroundMs)}" + (d.mah?.let { " · %.0f mAh".format(Locale.ROOT, it) } ?: "") +
                            (d.bgMah?.let { " (background %.0f)".format(Locale.ROOT, it) } ?: ""))
                        Muted("Efficiency score ${d.score}/100 · higher is better")
                    }
                }
                if (meta.risk.blocked) {
                    Text("Critical system app: Drainwise will not freeze, restrict or stop it.", color = Red)
                } else {
                    PowerAction.entries.forEach { a ->
                        OutlinedButton(onClick = { confirm = Pending(a, d); selected = null }, modifier = Modifier.fillMaxWidth()) {
                            Icon(
                                when (a) { PowerAction.FREEZE -> Icons.Rounded.AcUnit; PowerAction.RESTRICT_BACKGROUND -> Icons.Rounded.Bedtime; PowerAction.FORCE_STOP -> Icons.Rounded.StopCircle },
                                null, Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(Space.s))
                            Text(a.label)
                        }
                    }
                    if (shizuku != app.drainwise.data.ShizukuController.State.READY) {
                        Text("Without Shizuku you get the exact adb command to run from your computer.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    confirm?.let { p ->
        val meta = g.catalog.meta(p.drain.pkg)
        var understood by remember(p) { mutableStateOf(meta.risk == RiskTier.SAFE_USER) }
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("${p.action.label} ${meta.label}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RiskBadge(meta.risk)
                    Text(
                        when (p.action) {
                            PowerAction.FREEZE -> "Suspends the app: it cannot run, notify or sync until unfrozen. Data is kept."
                            PowerAction.RESTRICT_BACKGROUND -> "Stops it running in the background (RUN_ANY_IN_BACKGROUND = ignore). Alarms and sync may be delayed."
                            PowerAction.FORCE_STOP -> "Stops it now. It can start again when opened or triggered."
                        },
                    )
                    if (p.action.undoLabel != null) Text("You can undo from the snackbar or the Managed list.", style = MaterialTheme.typography.bodySmall)
                    if (meta.risk == RiskTier.OEM_CORE) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { understood = !understood }) {
                            Checkbox(understood, { understood = it })
                            Text("This is part of ${g.probe.profile().skin}. I understand features may break until I undo.")
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = understood, onClick = { confirm = null; run(p) }) { Text(p.action.label) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }

    adbCommand?.let { cmd ->
        AlertDialog(
            onDismissRequest = { adbCommand = null },
            title = { Text("Run over ADB") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Shizuku is not ready. Run this from a computer with the phone connected:")
                    Text(cmd, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", cmd))
                    adbCommand = null
                }) { Text("Copy") }
            },
            dismissButton = { TextButton(onClick = { adbCommand = null }) { Text("Close") } },
        )
    }
}

@Composable
private fun AppRow(d: AppDrain, top: Double, onClick: () -> Unit) {
    val g = LocalContext.current.graph
    val meta = remember(d.pkg) { g.catalog.meta(d.pkg) }
    val color = tierColor(d.tier)
    Card(Modifier.clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            AppIcon(d.pkg)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(meta.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(1f))
                    Text("%.1f%%".format(Locale.ROOT, d.attributedPct), style = MaterialTheme.typography.titleSmall.merge(Tabular), color = color)
                }
                SplitBar(listOf((d.attributedPct / top).toFloat() to color, (1 - d.attributedPct / top).toFloat() to Color.Transparent), height = 8.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Muted("on screen ${friendly(d.foregroundMs)}" + (d.mah?.let { " · %.0f mAh".format(Locale.ROOT, it) } ?: ""))
                    if (meta.risk != RiskTier.SAFE_USER) RiskBadge(meta.risk)
                }
            }
            ScoreRing(d.score, color)
        }
    }
}
