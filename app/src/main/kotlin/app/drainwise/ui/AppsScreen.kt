package app.drainwise.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
        LazyColumn(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { ScreenTitle("Apps", "Drain attribution, efficiency score and power controls") }
            item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("This discharge", "Since full charge").forEachIndexed { i, label ->
                        SegmentedButton(scopeIdx == i, { scopeIdx = i }, SegmentedButtonDefaults.itemShape(i, 2)) { Text(label) }
                    }
                }
            }
            item {
                Text(
                    if (scopeIdx == 0) "Foreground time share of this session's drain (UsageStats). Background drain is not visible without Shizuku."
                    else "The OS power model's own per-app mAh, foreground and background, via Shizuku/ADB.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (controls.isNotEmpty()) {
                item { Caption("Managed by Drainwise") }
                items(controls, key = { "c${it.id}" }) { c ->
                    val action = PowerAction.valueOf(c.kind)
                    Card {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AppIcon(c.pkg, 32.dp)
                            Column(Modifier.weight(1f)) {
                                Text(g.catalog.meta(c.pkg).label, style = MaterialTheme.typography.titleSmall)
                                Text("${action.label} since ${dateTime(c.atMillis)}", style = MaterialTheme.typography.bodySmall)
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
                list == null && scopeIdx == 1 -> item { Card { Caption("Needs Shizuku"); Text("Start Shizuku and grant Drainwise permission (Device tab) to read batterystats.") } }
                list == null -> item { Text("Loading…") }
                list.isEmpty() -> item { Card { Text(if (g.usage.hasUsageAccess() || scopeIdx == 1) "No app activity in this window yet." else "Grant Usage access to see per-app drain.") } }
                else -> items(list.take(60), key = { it.pkg }) { d -> AppRow(d) { selected = d } }
            }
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
                Text(
                    "Score ${d.score}/100 · %.1f %% of battery · foreground %s".format(Locale.ROOT, d.attributedPct, formatHms(d.foregroundMs)) +
                        (d.mah?.let { " · %.0f mAh".format(Locale.ROOT, it) } ?: "") +
                        (d.bgMah?.let { " (bg %.0f)".format(Locale.ROOT, it) } ?: ""),
                    style = MaterialTheme.typography.bodyMedium.merge(Tabular),
                )
                if (meta.risk.blocked) {
                    Text("Critical system app: Drainwise will not freeze, restrict or stop it.", color = Red)
                } else {
                    PowerAction.entries.forEach { a ->
                        OutlinedButton(onClick = { confirm = Pending(a, d); selected = null }, modifier = Modifier.fillMaxWidth()) { Text(a.label) }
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
private fun AppRow(d: AppDrain, onClick: () -> Unit) {
    val g = LocalContext.current.graph
    val meta = remember(d.pkg) { g.catalog.meta(d.pkg) }
    Card(Modifier.clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppIcon(d.pkg)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(meta.label, style = MaterialTheme.typography.titleSmall)
                Text(
                    "%.1f %% · fg %s".format(Locale.ROOT, d.attributedPct, formatHms(d.foregroundMs)) + (d.mah?.let { " · %.0f mAh".format(Locale.ROOT, it) } ?: ""),
                    style = MaterialTheme.typography.bodySmall.merge(Tabular), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { TierBadge(d.tier); if (meta.risk != RiskTier.SAFE_USER) RiskBadge(meta.risk) }
            }
            Text(
                d.score.toString(), style = MaterialTheme.typography.headlineSmall.merge(Tabular), fontWeight = FontWeight.Bold,
                color = when (d.tier) { app.drainwise.domain.DrainTier.LOW -> Green; app.drainwise.domain.DrainTier.MEDIUM -> Amber; else -> Red },
            )
        }
    }
}
