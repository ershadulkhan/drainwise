package app.drainwise

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.drainwise.data.AlertEngine
import app.drainwise.data.AppCatalog
import app.drainwise.data.AppDrainRepository
import app.drainwise.data.BatteryReader
import app.drainwise.data.CalibrationLearner
import app.drainwise.data.DeviceProbe
import app.drainwise.data.LedgerDb
import app.drainwise.data.LedgerRepository
import app.drainwise.data.PowerControl
import app.drainwise.data.Settings
import app.drainwise.data.ShizukuController
import app.drainwise.data.UsageSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Hand-wired dependencies: a dozen singletons do not need a DI framework. */
class Graph(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dao = LedgerDb.create(app).dao()
    val settings = Settings(app)
    val battery = BatteryReader(app)
    val usage = UsageSource(app, dao)
    val ledger = LedgerRepository(dao, usage)
    val shizuku = ShizukuController(app)
    val catalog = AppCatalog(app)
    val apps = AppDrainRepository(usage, shizuku, catalog)
    val control = PowerControl(shizuku, dao, catalog)
    val probe = DeviceProbe(app, battery, shizuku, usage)
    val calibrator = CalibrationLearner(settings)
    val alerts = AlertEngine(dao, usage, catalog, settings) { key, title, text -> Notifications.alert(app, key, title, text) }
}

class App : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
        Notifications.createChannels(this)
        WatchdogWorker.schedule(this)
        // The monitor is started from the activity, boot and the watchdog; starting it here would crash when a
        // receiver wakes the process in the background (ForegroundServiceStartNotAllowedException).
    }
}

val Context.graph: Graph get() = (applicationContext as App).graph

object Notifications {
    const val MONITOR = "monitor"
    const val ALERTS = "alerts"
    const val MONITOR_ID = 1

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(MONITOR, "Battery ledger", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Silent, always-on status while the ledger records sessions"
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(ALERTS, "Drain alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Spikes in battery drain, with a cooldown per app"
            },
        )
    }

    fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun monitor(ctx: Context, text: String) = NotificationCompat.Builder(ctx, MONITOR)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle("Drainwise ledger")
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(openApp(ctx))
        .build()

    fun alert(ctx: Context, key: String, title: String, text: String) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        NotificationManagerCompat.from(ctx).notify(
            key.hashCode(),
            NotificationCompat.Builder(ctx, ALERTS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx))
                .build(),
        )
    }
}
