package app.drainwise.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.vector.ImageVector
import app.drainwise.domain.Timeline
import app.drainwise.domain.UsageWindow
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
import androidx.compose.material3.HorizontalDivider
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
import app.drainwise.domain.AppRunStat
import app.drainwise.domain.RunApps
import app.drainwise.domain.SessionType
import app.drainwise.domain.formatHms
import app.drainwise.graph
import kotlinx.coroutines.launch
import java.util.Locale

private data class Pending(val action: PowerAction, val pkg: String)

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

    var runStats by remember { mutableStateOf<List<AppRunStat>?>(null) }
    val data by produceState<Pair<List<AppDrain>?, UsageWindow?>>(null to null, scopeIdx, sessions.firstOrNull()?.id, shizuku, refresh) {
        val now = System.currentTimeMillis()
        val level = g.battery.snapshot()?.level ?: 0
        value = if (scopeIdx == 0) {
            val run = sessions.firstOrNull { it.type == SessionType.DISCHARGE }
            val w = run?.let { g.apps.window(it.startMillis, it.endMillis ?: now) }
            runStats = if (run == null || w == null) emptyList() else RunApps.of(w, runLevels(g, run, now, level), exclude = setOf(ctx.packageName))
            emptyList<AppDrain>() to w
        } else {
            // batterystats counts since the last full charge; match it with the last charge session that ended near full
            val lastFull = sessions.firstOrNull { it.type == SessionType.CHARGE && !it.isOpen && (it.endLevel ?: 0) >= 90 }
                ?: sessions.firstOrNull { it.type == SessionType.CHARGE && !it.isOpen }
            val since = lastFull?.endMillis ?: (now - 86_400_000)
            val drain = ((lastFull?.endLevel ?: 100) - level).coerceAtLeast(0).toDouble()
            g.apps.systemDrain(since, now, drain) to g.apps.window(since, now)
        }
    }
    val rows = data.first
    val window = data.second
    var selected by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Pending?>(null) }
    var adbCommand by remember { mutableStateOf<String?>(null) }

    fun run(p: Pending) {
        scope.launch {
            val label = g.catalog.meta(p.pkg).label
            when (val r = g.control.apply(p.action, p.pkg)) {
                ControlResult.Done -> {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    refresh++
                    val undo = p.action.undoLabel != null
                    val res = snackbar.showSnackbar("${p.action.label}: $label", actionLabel = if (undo) "Undo" else null, duration = SnackbarDuration.Long)
                    if (res == SnackbarResult.ActionPerformed) {
                        val u = g.control.undo(p.action, p.pkg)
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
            item { ScreenTitle("Apps", "Tap an app to see when it ran and to stop it") }
            item { Segmented(listOf("This battery run", "Since full charge"), scopeIdx) { scopeIdx = it } }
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
                list.isEmpty() && scopeIdx == 1 -> item {
                    Card {
                        Heading(Icons.Rounded.Apps, "Nothing yet")
                        Text(
                            if (g.usage.hasUsageAccess() || scopeIdx == 1) "No app use in this window yet. Unplug and use the phone for a while."
                            else "Allow Usage access (Device tab) to see which apps drain the battery.",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
                scopeIdx == 0 -> {
                    val stats = runStats.orEmpty()
                    if (stats.isEmpty()) item { Card { Heading(Icons.Rounded.Apps, "Nothing yet"); Text("No app use since you unplugged yet.", style = MaterialTheme.typography.bodyLarge) } }
                    else {
                        item { Card { Caption("Since you unplugged"); RunTotals(stats) } }
                        item { StripKey() }
                        item {
                            Card {
                                stats.take(80).forEachIndexed { i, st ->
                                    if (i > 0) HorizontalDivider()
                                    RunAppRow(st, window) { selected = st.pkg }
                                }
                            }
                        }
                    }
                }
                else -> {
                    item { StripKey() }
                    items(list.take(60), key = { it.pkg }) { d -> AppRow(d.pkg, d, window) { selected = d.pkg } }
                }
            }
            // Apps that never came on screen but kept working in the background
            val hidden = window?.apps?.values.orEmpty()
                .filter { it.backgroundMs > 0 && rows?.none { r -> r.pkg == it.pkg } != false }
                .sortedByDescending { it.backgroundMs }.take(30)
            if (hidden.isNotEmpty() && scopeIdx == 1) {
                item { Heading(Icons.Rounded.VisibilityOff, "Working in the background", BackgroundColor) }
                items(hidden, key = { "bg" + it.pkg }) { a -> AppRow(a.pkg, null, window) { selected = a.pkg } }
            }
            item { Spacer(Modifier.height(Space.s)) }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    selected?.let { pkg ->
        val meta = g.catalog.meta(pkg)
        val d = rows?.firstOrNull { it.pkg == pkg }
        val act = window?.apps?.get(pkg)
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppIcon(pkg, 52.dp)
                    Column(Modifier.weight(1f)) {
                        Text(meta.label, style = MaterialTheme.typography.titleLarge)
                        Text(pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val stat = if (scopeIdx == 0) runStats?.firstOrNull { it.pkg == pkg } else null
                if (stat != null) ScoreExplained(stat)
                else if (d != null) {
                    Text("%.1f%% of the battery".format(Locale.ROOT, d.attributedPct) + (d.mah?.let { " · %.0f mAh".format(Locale.ROOT, it) } ?: ""),
                        style = MaterialTheme.typography.headlineSmall.merge(Tabular), fontWeight = FontWeight.Bold)
                }
                if (meta.risk != RiskTier.SAFE_USER && pkg != ctx.packageName) RiskBadge(meta.risk)
                val w = window
                if (w != null) {
                    Caption("When it ran")
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.l)) { Key(ScreenOnColor, "On screen"); Key(BackgroundColor, "In background") }
                    ActivityStrip(act?.onScreen.orEmpty(), act?.background.orEmpty(), w.start, w.end, height = 18.dp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Muted(time(w.start)); Muted(time(w.end)) }
                    val bg = act?.background.orEmpty()
                    val bgScreenOff = Timeline.overlapMs(bg, Timeline.complement(w.screenOn, w.start, w.end))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        StateStat(ScreenOnColor, "On screen", friendly(act?.onScreenMs ?: d?.foregroundMs ?: 0), Modifier.weight(1f))
                        StateStat(BackgroundColor, "In background", friendly((act?.backgroundMs ?: 0) - bgScreenOff), Modifier.weight(1f))
                        StateStat(ScreenOffColor, "While locked", friendly(bgScreenOff), Modifier.weight(1f))
                    }
                    d?.bgMah?.let { Muted("Android counts %.0f mAh of its use as background.".format(Locale.ROOT, it)) }
                }
                Caption("What you can do")
                if (pkg == ctx.packageName) {
                    Muted("This is Drainwise. Its background time is the live monitor; turn it off in the Device tab.")
                } else if (meta.risk.blocked) {
                    Text("Critical system app: Drainwise will not freeze, restrict or stop it.", color = Red)
                } else {
                    PowerAction.entries.sortedByDescending { it.ordinal }.forEach { a ->
                        ActionRow(
                            when (a) { PowerAction.FREEZE -> Icons.Rounded.AcUnit; PowerAction.RESTRICT_BACKGROUND -> Icons.Rounded.Bedtime; PowerAction.FORCE_STOP -> Icons.Rounded.StopCircle },
                            when (a) { PowerAction.FORCE_STOP -> "Stop it now"; PowerAction.RESTRICT_BACKGROUND -> "Block background use"; PowerAction.FREEZE -> "Freeze it" },
                            when (a) {
                                PowerAction.FORCE_STOP -> "Closes it and removes it from the background. It can start again later."
                                PowerAction.RESTRICT_BACKGROUND -> "It only runs while you use it. You can undo."
                                PowerAction.FREEZE -> "It cannot run at all until you unfreeze it. Data is kept."
                            },
                        ) { confirm = Pending(a, pkg); selected = null }
                    }
                    if (shizuku != app.drainwise.data.ShizukuController.State.READY) {
                        Muted("Without Shizuku you get the exact adb command to run from a computer.")
                    }
                }
                ActionRow(Icons.Rounded.Settings, "Open app settings", "Android's own page: force stop, battery limits, uninstall.") {
                    ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
                }
            }
        }
    }

    confirm?.let { p ->
        val meta = g.catalog.meta(p.pkg)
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
private fun AppRow(pkg: String, d: AppDrain?, window: UsageWindow?, onClick: () -> Unit) {
    val g = LocalContext.current.graph
    val meta = remember(pkg) { g.catalog.meta(pkg) }
    val act = window?.apps?.get(pkg)
    Card(Modifier.clickable(onClick = onClick)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            AppIcon(pkg)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(meta.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(1f))
                    if (d != null) Text("%.1f%%".format(Locale.ROOT, d.attributedPct), style = MaterialTheme.typography.titleMedium.merge(Tabular), fontWeight = FontWeight.Bold)
                }
                if (window != null) ActivityStrip(act?.onScreen.orEmpty(), act?.background.orEmpty(), window.start, window.end, height = 12.dp)
                Muted(usageLine(act?.onScreenMs ?: d?.foregroundMs ?: 0, act?.backgroundMs ?: 0))
            }
        }
    }
}

@Composable
private fun StripKey() = Row(horizontalArrangement = Arrangement.spacedBy(Space.l), verticalAlignment = Alignment.CenterVertically) {
    Key(ScreenOnColor, "On screen")
    Key(BackgroundColor, "In the background")
}

@Composable
private fun ActionRow(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Muted(detail)
            }
        }
    }
}

/** Battery levels over a run, with its start and its end (or now) pinned so every stretch has a level. */
suspend fun runLevels(g: app.drainwise.Graph, run: app.drainwise.domain.Session, now: Long, currentLevel: Int): List<app.drainwise.domain.LevelSample> {
    val end = run.endMillis ?: now
    return listOf(app.drainwise.domain.LevelSample(run.startMillis, run.startLevel, false)) +
        g.dao.samples(run.startMillis, end).map { it.toDomainSample() } +
        app.drainwise.domain.LevelSample(end, run.endLevel ?: currentLevel, false)
}
