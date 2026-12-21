package app.drainwise

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.drainwise.domain.SessionType
import app.drainwise.domain.formatHms
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

private const val TAG = "Drainwise"

/**
 * The live ledger. Holds no wakelocks and polls nothing: it only reacts to ACTION_BATTERY_CHANGED and screen
 * on/off, which the system delivers anyway. The notification sits in the silent, minimised channel.
 */
class MonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var lastLevel = -1
    private var lastPlugged: Boolean? = null
    private var widgetAt = 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val g = graph
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val s = g.battery.snapshot(intent) ?: return
                    val interactive = getSystemService(PowerManager::class.java).isInteractive
                    scope.launch {
                        g.ledger.onBattery(s)
                        g.calibrator.observe(s, interactive)
                        val changed = s.level != lastLevel || s.plugged != lastPlugged
                        if (changed) {
                            lastLevel = s.level
                            lastPlugged = s.plugged
                            updateNotification()
                        }
                        // The widget's times move without a % change; this broadcast comes anyway, so nothing is woken for it.
                        if (changed || interactive && s.atMillis - widgetAt >= 60_000) {
                            widgetAt = s.atMillis
                            BatteryWidget.update(this@MonitorService)
                        }
                    }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF -> {
                    val on = intent.action == Intent.ACTION_SCREEN_ON
                    val at = System.currentTimeMillis()
                    scope.launch {
                        g.ledger.onScreen(on, at)
                        if (on) BatteryWidget.update(this@MonitorService)
                    }
                }
            }
        }
    }

    private val graph get() = applicationContext.graph

    override fun onCreate() {
        super.onCreate()
        // specialUse exists from Android 14; earlier versions reject an unknown type, so they get none.
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        val started = runCatching {
            ServiceCompat.startForeground(this, Notifications.MONITOR_ID, Notifications.monitor(this, "Recording battery sessions"), type)
        }
        if (started.isFailure) {
            Log.w(TAG, "foreground refused: ${started.exceptionOrNull()?.javaClass?.simpleName}")
            stopSelf()
            return
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        // Baseline for the receiver fallback: without it, screen-on time before the first toggle is lost.
        val on = getSystemService(PowerManager::class.java).isInteractive
        val g = graph
        scope.launch { g.ledger.onScreen(on, System.currentTimeMillis()) }
        Log.i(TAG, "monitor started")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        scope.cancel()
        val g = graph
        g.appScope.launch { g.ledger.flush() }
        Log.i(TAG, "monitor stopped")
        super.onDestroy()
    }

    private suspend fun updateNotification() {
        val g = graph
        val snap = g.battery.snapshot() ?: return
        val open = g.dao.openSession() ?: return
        val now = System.currentTimeMillis()
        val sot = g.usage.screenOnMs(open.startMillis, now)
        val kind = if (open.kind == SessionType.CHARGE.name) "Charging" else "On battery"
        val w = g.settings.calibration?.let { c -> snap.currentRaw?.let { r -> snap.voltageMv?.let { v -> c.watts(r, v) } } }
        val power = w?.let { " · %.1f W".format(java.util.Locale.ROOT, kotlin.math.abs(it)) } ?: ""
        val text = "$kind · ${snap.level}%$power · screen on ${formatHms(sot)}"
        getSystemService(NotificationManager::class.java).notify(Notifications.MONITOR_ID, Notifications.monitor(this, text))
    }

    companion object {
        /** Safe from anywhere: Android 12+ refuses background FGS starts, so failures are logged, not thrown. */
        fun start(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, MonitorService::class.java)) }
                .onFailure { Log.w(TAG, "monitor not started: ${it.javaClass.simpleName}") }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, MonitorService::class.java))
        }
    }
}

/** Manifest-declared, so plug and unplug are recorded even when OriginOS has killed the monitor. */
class PowerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val plugged = when (intent.action) {
            Intent.ACTION_POWER_CONNECTED -> true
            Intent.ACTION_POWER_DISCONNECTED -> false
            else -> return
        }
        val g = context.graph
        val pending = goAsync()
        g.appScope.launch {
            try {
                g.battery.snapshot()?.let { g.ledger.onPowerEvent(plugged, it) }
                Log.i(TAG, "power ${if (plugged) "connected" else "disconnected"}")
            } finally {
                pending.finish()
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val g = context.graph
        val pending = goAsync()
        g.appScope.launch {
            try {
                g.battery.snapshot()?.let { g.ledger.onBattery(it) }
                if (g.settings.monitorEnabled) MonitorService.start(context)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * Every 15 minutes (batched by WorkManager and deferred in Doze): reconcile the plug state, record a reading
 * if the monitor is dead, flush, revive the monitor, and check drain spikes.
 */
class WatchdogWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val g = applicationContext.graph
        val now = System.currentTimeMillis()
        val snap = g.battery.snapshot()
        snap?.let { g.ledger.onBattery(it) }
        g.ledger.flush()
        if (g.settings.monitorEnabled) MonitorService.start(applicationContext)
        runCatching { g.alerts.check(now, snap) }.onFailure { Log.w(TAG, "alert check failed", it) }
        g.ledger.prune(now)
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                "watchdog", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES).build(),
            )
        }
    }
}
