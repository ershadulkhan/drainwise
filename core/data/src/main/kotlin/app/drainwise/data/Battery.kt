package app.drainwise.data

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import app.drainwise.domain.AppEvent
import app.drainwise.domain.CurrentCalibration
import app.drainwise.domain.ScreenEvent
import app.drainwise.domain.ScreenTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

data class BatterySnapshot(
    val atMillis: Long,
    val level: Int,
    val plugged: Boolean,
    val status: Int,
    val tempDeciC: Int?,
    val voltageMv: Int?,
    /** CURRENT_NOW as the OEM reports it; apply [CurrentCalibration] before showing. */
    val currentRaw: Long?,
    /** Normalised to µAh. */
    val chargeUah: Long?,
    val cycleCount: Int?,
)

class BatteryReader(private val context: Context) {
    private val bm = context.getSystemService(BatteryManager::class.java)

    /** Reads the sticky ACTION_BATTERY_CHANGED (or the one a receiver just got). No receiver is registered. */
    fun snapshot(intent: Intent? = null): BatterySnapshot? {
        val i = intent ?: context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val raw = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
        if (raw < 0) return null
        val level = (raw * 100f / scale).roundToInt().coerceIn(0, 100)
        return BatterySnapshot(
            atMillis = System.currentTimeMillis(),
            level = level,
            plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
            status = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN),
            tempDeciC = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE },
            voltageMv = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1).takeIf { it > 0 },
            currentRaw = longProp(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != 0L },
            chargeUah = longProp(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.let { CurrentCalibration.normalizeChargeCounter(it, level) },
            cycleCount = if (Build.VERSION.SDK_INT >= 34) i.getIntExtra(BatteryManager.EXTRA_CYCLE_COUNT, -1).takeIf { it >= 0 } else null,
        )
    }

    fun longProp(id: Int): Long? = runCatching { bm.getLongProperty(id) }.getOrNull()
        ?.takeIf { it != Long.MIN_VALUE && it != Int.MIN_VALUE.toLong() }
}

/** Screen and app usage from the system's own UsageStats events, with the app's receiver log as fallback. */
class UsageSource(private val context: Context, private val dao: LedgerDao) {
    private val usm = context.getSystemService(UsageStatsManager::class.java)

    fun hasUsageAccess(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    /** The system keeps these events across app kills and reboots, so SOT survives OriginOS killing us. */
    suspend fun screenEvents(start: Long, end: Long): List<ScreenEvent> = withContext(Dispatchers.IO) {
        val from = start - LOOKBACK
        if (hasUsageAccess()) {
            val out = ArrayList<ScreenEvent>()
            val ev = usm.queryEvents(from, end)
            val e = UsageEvents.Event()
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e)
                when (e.eventType) {
                    UsageEvents.Event.SCREEN_INTERACTIVE -> out += ScreenEvent(e.timeStamp, true)
                    UsageEvents.Event.SCREEN_NON_INTERACTIVE -> out += ScreenEvent(e.timeStamp, false)
                }
            }
            out
        } else {
            dao.screenEvents(from, end).map { ScreenEvent(it.atMillis, it.screenOn) }
        }
    }

    suspend fun screenOnMs(start: Long, end: Long): Long = ScreenTime.onMillis(screenEvents(start, end), start, end)

    suspend fun appEvents(start: Long, end: Long): List<AppEvent> = withContext(Dispatchers.IO) {
        if (!hasUsageAccess()) return@withContext emptyList()
        val out = ArrayList<AppEvent>()
        val ev = usm.queryEvents(start - LOOKBACK, end)
        val e = UsageEvents.Event()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> out += AppEvent(e.timeStamp, e.packageName, AppEvent.Kind.RESUMED)
                UsageEvents.Event.ACTIVITY_PAUSED -> out += AppEvent(e.timeStamp, e.packageName, AppEvent.Kind.PAUSED)
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> out += AppEvent(e.timeStamp, null, AppEvent.Kind.SCREEN_OFF)
                UsageEvents.Event.FOREGROUND_SERVICE_START -> out += AppEvent(e.timeStamp, e.packageName, AppEvent.Kind.SERVICE_START)
                UsageEvents.Event.FOREGROUND_SERVICE_STOP -> out += AppEvent(e.timeStamp, e.packageName, AppEvent.Kind.SERVICE_STOP)
            }
        }
        out
    }

    private companion object {
        const val LOOKBACK = 24 * 3_600_000L
    }
}

class Settings(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var monitorEnabled: Boolean
        get() = p.getBoolean("monitor", true)
        set(v) = p.edit().putBoolean("monitor", v).apply()
    var alertsEnabled: Boolean
        get() = p.getBoolean("alerts", true)
        set(v) = p.edit().putBoolean("alerts", v).apply()
    /** %/hour while the screen is mostly on. */
    var screenOnThreshold: Float
        get() = p.getFloat("thrOn", 25f)
        set(v) = p.edit().putFloat("thrOn", v).apply()
    /** %/hour while the screen is mostly off (idle drain). */
    var screenOffThreshold: Float
        get() = p.getFloat("thrOff", 4f)
        set(v) = p.edit().putFloat("thrOff", v).apply()
    var cooldownMinutes: Int
        get() = p.getInt("cooldown", 60)
        set(v) = p.edit().putInt("cooldown", v).apply()
    var calibration: CurrentCalibration?
        get() = if (!p.contains("calUnit")) null else CurrentCalibration(p.getFloat("calUnit", 1f).toDouble(), p.getBoolean("calInv", false))
        set(v) {
            if (v == null) p.edit().remove("calUnit").remove("calInv").apply()
            else p.edit().putFloat("calUnit", v.toMicroAmps.toFloat()).putBoolean("calInv", v.invert).apply()
        }
}

/** Learns the OEM's CURRENT_NOW units and sign from screen-on, unplugged readings, once. */
class CalibrationLearner(private val settings: Settings) {
    private val readings = ArrayList<Long>()

    fun observe(s: BatterySnapshot, interactive: Boolean) {
        if (settings.calibration != null || s.plugged || !interactive) return
        s.currentRaw?.let { readings += it }
        if (readings.size >= 8) {
            CurrentCalibration.infer(readings)?.let { settings.calibration = it }
            readings.clear()
        }
    }
}
