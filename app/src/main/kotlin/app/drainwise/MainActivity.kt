package app.drainwise

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drainwise.data.ShizukuController
import app.drainwise.ui.AppsScreen
import app.drainwise.ui.Card
import app.drainwise.ui.DeviceScreen
import app.drainwise.ui.DrainwiseTheme
import app.drainwise.ui.Green
import app.drainwise.ui.Amber
import app.drainwise.ui.Heading
import app.drainwise.ui.SplitBar
import app.drainwise.ui.NowScreen
import app.drainwise.ui.HistoryScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // The app is always black, so the status and navigation bar icons stay light.
        enableEdgeToEdge(androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        if (graph.settings.monitorEnabled) MonitorService.start(this)
        setContent { DrainwiseTheme { Root() } }
    }
}

private enum class Tab(val label: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    NOW("Battery", Icons.Rounded.BatteryChargingFull),
    APPS("Apps", Icons.Rounded.Apps),
    HISTORY("History", Icons.Rounded.History),
    DEVICE("Device", Icons.Rounded.PhoneAndroid),
}

@Composable
private fun Root() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val haptic = LocalHapticFeedback.current
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val ctx = LocalContext.current
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    Scaffold(
        bottomBar = {
            NavigationBar(containerColor = androidx.compose.ui.graphics.Color.Black) {
                Tab.entries.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = {
                            if (tab != i) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            tab = i
                        },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        val m = Modifier.fillMaxSize().padding(pad)
        when (Tab.entries[tab]) {
            Tab.NOW -> NowScreen(m) { tab = Tab.APPS.ordinal }
            Tab.APPS -> AppsScreen(m)
            Tab.HISTORY -> HistoryScreen(m)
            Tab.DEVICE -> DeviceScreen(m)
        }
    }
}

/** What still needs granting, re-checked every time the user comes back from Settings. */
@Composable
fun SetupChecklist(showAllDone: Boolean = false) {
    val ctx = LocalContext.current
    val g = ctx.graph
    var usage by remember { mutableStateOf(g.usage.hasUsageAccess()) }
    var notifs by remember { mutableStateOf(true) }
    var unrestricted by remember { mutableStateOf(true) }
    val shizuku by g.shizuku.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        usage = g.usage.hasUsageAccess()
        notifs = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        unrestricted = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        g.shizuku.refresh()
        onPauseOrDispose {}
    }
    val allDone = usage && notifs && unrestricted && shizuku == ShizukuController.State.READY
    // Outside the Device tab, only nag about the steps the ledger needs; Shizuku is optional.
    if (!showAllDone && usage && notifs && unrestricted) return
    val done = listOf(usage, notifs, unrestricted, shizuku == ShizukuController.State.READY).count { it }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Heading(Icons.Rounded.Checklist, "Setup", if (allDone) Green else Amber)
            Spacer(Modifier.weight(1f))
            Text("$done of 4 done", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SplitBar(listOf(done.toFloat() to (if (allDone) Green else Amber), (4 - done).toFloat() to Color.Transparent), height = 8.dp)
        Step("Usage access", "Exact screen-on time and per-app usage", usage) {
            ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        Step("Notifications", "Live ledger status and drain alerts", notifs) {
            ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
        }
        Step("Unrestricted battery", "Stops OriginOS / OEM skins from killing the ledger", unrestricted) {
            requestUnrestricted(ctx)
        }
        Step("Shizuku (optional)", shizuku.label + " · background drain, freeze, sysfs", shizuku == ShizukuController.State.READY) {
            when (shizuku) {
                ShizukuController.State.NO_PERMISSION -> g.shizuku.requestPermission()
                ShizukuController.State.NOT_INSTALLED ->
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                else -> g.shizuku.openShizukuApp()?.let { ctx.startActivity(it) }
            }
        }
    }
}

private fun requestUnrestricted(ctx: Context) {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
    runCatching { ctx.startActivity(direct) }.onFailure { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
}

@Composable
private fun Step(title: String, detail: String, done: Boolean, onFix: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(
            if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null,
            tint = if (done) Green else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!done) FilledTonalButton(onClick = onFix) { Text("Set up") }
    }
}
