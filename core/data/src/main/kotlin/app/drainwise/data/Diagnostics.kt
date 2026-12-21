package app.drainwise.data

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import app.drainwise.domain.AlertPolicy
import app.drainwise.domain.AppDrain
import app.drainwise.domain.BatteryStatsParser
import app.drainwise.domain.Confidence
import app.drainwise.domain.DrainScoring
import app.drainwise.domain.Foreground
import app.drainwise.domain.PkgPower
import app.drainwise.domain.Session
import app.drainwise.domain.SessionStats
import app.drainwise.domain.Timeline
import app.drainwise.domain.UsageWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class DeviceProfile(
    val manufacturer: String,
    val model: String,
    val marketName: String?,
    val sdkInt: Int,
    val release: String,
    val skin: String,
    val skinVersion: String?,
    /** Vivo X200 FE: the reference device this app is calibrated against. */
    val isReferenceDevice: Boolean,
    /** Published battery spec for the reference device; shown as a spec, never as a measurement. */
    val specCapacityMah: Int?,
)

data class Capability(val name: String, val value: String, val confidence: Confidence, val note: String? = null)

class DeviceProbe(private val context: Context, private val battery: BatteryReader, private val shizuku: ShizukuController, private val usage: UsageSource) {

    fun profile(): DeviceProfile {
        val man = Build.MANUFACTURER.orEmpty()
        // OriginOS 7 reports ro.vivo.os.name = "vos"; the readable name is in ro.vivo.os.build.display.id ("OriginOS 7").
        val vivoDisplay = prop("ro.vivo.os.build.display.id")
        val vivoVer = prop("ro.vivo.os.version")
        val market = prop("ro.vivo.product.release.name").ifBlank { prop("ro.vivo.market.name") }
            .ifBlank { prop("ro.product.marketname") }.ifBlank { null }
        val (skin, ver) = when {
            man.equals("vivo", true) || vivoDisplay.isNotBlank() -> when {
                vivoDisplay.startsWith("OriginOS", true) -> "OriginOS" to vivoDisplay.drop(8).trim().ifBlank { vivoVer.ifBlank { null } }
                vivoDisplay.contains("Funtouch", true) -> "Funtouch OS" to vivoDisplay.substringAfterLast(' ').ifBlank { null }
                else -> "OriginOS / Funtouch OS" to vivoVer.ifBlank { null }
            }
            prop("ro.mi.os.version.name").isNotBlank() -> "HyperOS" to prop("ro.mi.os.version.name")
            prop("ro.miui.ui.version.name").isNotBlank() -> "MIUI" to prop("ro.miui.ui.version.name")
            prop("ro.build.version.oneui").isNotBlank() -> "One UI" to oneUi(prop("ro.build.version.oneui"))
            prop("ro.build.version.oplusrom").isNotBlank() -> "ColorOS / realme UI" to prop("ro.build.version.oplusrom")
            man.equals("nothing", true) -> "Nothing OS" to prop("ro.build.version.nothing").ifBlank { null }
            man.equals("google", true) -> "Pixel (stock Android)" to null
            else -> "Android" to null
        }
        val reference = man.equals("vivo", true) &&
            (Build.MODEL in REFERENCE_MODELS || market?.contains("X200 FE", true) == true || Build.MODEL.contains("X200 FE", true))
        return DeviceProfile(man, Build.MODEL, market, Build.VERSION.SDK_INT, Build.VERSION.RELEASE, skin, ver, reference, if (reference) 6500 else null)
    }

    /** Every battery counter the app can read on this phone, and how. Nothing unreadable is filled in. */
    suspend fun capabilities(learnedCapacityMah: Double?, calibrationKnown: Boolean): List<Capability> = withContext(Dispatchers.IO) {
        val s = battery.snapshot()
        val out = ArrayList<Capability>()
        fun api(name: String, v: String?, restrictedNote: String) =
            out.add(if (v != null) Capability(name, v, Confidence.EXACT_API) else Capability(name, "Not exposed", Confidence.OEM_RESTRICTED, restrictedNote))

        api("Level / plug / temperature", s?.let { "${it.level}% · ${if (it.plugged) "plugged" else "unplugged"} · ${it.tempDeciC?.div(10.0) ?: "?"} °C" }, "")
        api("Charge counter", s?.chargeUah?.let { "${it / 1000} mAh remaining" }, "This ROM does not expose CHARGE_COUNTER; mAh falls back to % × capacity.")
        api(
            "Current now", s?.currentRaw?.let { "raw $it${if (calibrationKnown) " (calibrated)" else " (calibrating: keep the screen on unplugged)"}" },
            "CURRENT_NOW is not exposed on this ROM.",
        )
        api("Energy counter", battery.longProp(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)?.takeIf { it > 0 }?.let { "${it / 1_000_000} mWh" }, "ENERGY_COUNTER is unsupported by most OEMs.")
        api("Cycle count (Android 14+)", s?.cycleCount?.toString(), "Needs Android 14+ and OEM support.")

        for ((label, file) in SYSFS) {
            val direct = readFile("$SYSFS_DIR/$file")
            val viaShell = if (direct == null && shizuku.ready) shizuku.exec("cat $SYSFS_DIR/$file").takeIf { it.ok }?.out?.trim()?.ifBlank { null } else null
            out += when {
                direct != null -> Capability(label, formatSysfs(file, direct), Confidence.EXACT_API, "sysfs, readable by apps")
                viaShell != null -> Capability(label, formatSysfs(file, viaShell), Confidence.EXACT_SHIZUKU, "sysfs via shell")
                else -> Capability(label, "Blocked", Confidence.OEM_RESTRICTED, if (shizuku.ready) "SELinux blocks this file even for the shell user." else "Blocked for apps; try again with Shizuku.")
            }
        }

        out += if (usage.hasUsageAccess()) Capability("Screen-on time", "System screen events", Confidence.EXACT_SYSTEM)
        else Capability("Screen-on time", "App receiver only (gaps if the app is killed)", Confidence.ESTIMATED_RECEIVER, "Grant Usage access for exact SOT.")

        out += when {
            shizuku.ready -> Capability("Per-app drain", "batterystats power model, incl. background", Confidence.EXACT_SHIZUKU)
            usage.hasUsageAccess() -> Capability("Per-app drain", "Foreground time share", Confidence.ESTIMATED_USAGESTATS, "Background drain needs Shizuku/ADB.")
            else -> Capability("Per-app drain", "Unavailable", Confidence.NEEDS_PERMISSION, "Grant Usage access.")
        }

        out += learnedCapacityMah?.let { Capability("Learned full capacity", "${it.toInt()} mAh", Confidence.ESTIMATED_CAPACITY, "Median of charge-counter swings ≥ 20 %.") }
            ?: Capability("Learned full capacity", "Needs a ≥ 20 % session with charge counter", Confidence.NEEDS_DATA)
        out
    }

    /** Extra raw facts for the diagnostics export (ADB-level detail when Shizuku is ready). */
    suspend fun shellDiagnostics(): Map<String, String> {
        if (!shizuku.ready) return emptyMap()
        return mapOf(
            "dumpsys battery" to shizuku.exec("dumpsys battery").out.trim(),
            "power_supply/battery" to shizuku.exec("ls $SYSFS_DIR").out.trim(),
            "deviceidle" to shizuku.exec("dumpsys deviceidle whitelist | grep -i ${context.packageName.substringBefore(".debug")} || true").out.trim(),
        )
    }

    private fun formatSysfs(file: String, v: String): String {
        val n = v.trim().toLongOrNull() ?: return v.trim()
        return if (file.startsWith("charge_full")) "${if (n > 100_000) n / 1000 else n} mAh" else n.toString()
    }

    private fun readFile(path: String): String? = runCatching { File(path).readText().trim() }.getOrNull()?.ifBlank { null }

    private fun prop(key: String): String = runCatching {
        Runtime.getRuntime().exec(arrayOf("getprop", key)).inputStream.bufferedReader().use { it.readText().trim() }
    }.getOrDefault("")

    private fun oneUi(raw: String): String = raw.toIntOrNull()?.let { "${it / 10000}.${it % 10000 / 100}" } ?: raw

    companion object {
        // Vivo X200 FE: model V2503 (ro.vivo.product.release.name = "X200 FE"), verified on Android 17 / OriginOS 7.
        val REFERENCE_MODELS = setOf("V2503")
        private const val SYSFS_DIR = "/sys/class/power_supply/battery"
        private val SYSFS = listOf(
            "Design capacity" to "charge_full_design",
            "Full-charge capacity" to "charge_full",
            "Cycle count (sysfs)" to "cycle_count",
        )
    }
}

class AppDrainRepository(
    private val usage: UsageSource,
    private val shizuku: ShizukuController,
    private val catalog: AppCatalog,
) {
    /** One session, from UsageStats foreground time. Honest about missing background drain. */
    suspend fun sessionDrain(session: Session, now: Long, currentLevel: Int): List<AppDrain> {
        val end = session.endMillis ?: now
        val fg = Foreground.durations(usage.appEvents(session.startMillis, end), session.startMillis, end)
        val drain = (session.startLevel - (session.endLevel ?: currentLevel)).coerceAtLeast(0).toDouble()
        return DrainScoring.fromForeground(fg, drain)
    }

    /** Screen on/off stretches and every app's on-screen and background stretches, for the timeline graphs. */
    suspend fun window(start: Long, end: Long) = UsageWindow(
        start, end,
        Timeline.screenOn(usage.screenEvents(start, end), start, end),
        Timeline.apps(usage.appEvents(start, end), start, end),
    )

    /** Since the last full charge, from the OS power model via Shizuku. Null when Shizuku is not ready. */
    suspend fun systemDrain(since: Long, now: Long, drainPct: Double): List<AppDrain>? {
        if (!shizuku.ready) return null
        val text = shizuku.exec("dumpsys batterystats | grep -iE '^ *uid [0-9u]'")
        var rows = BatteryStatsParser.parseText(text.out)
        if (rows.isEmpty()) rows = BatteryStatsParser.parseCheckin(shizuku.exec("dumpsys batterystats --checkin | grep ',pwi,'").out)
        val power = HashMap<String, PkgPower>()
        for (r in rows) {
            if (r.uid % 100_000 < 10_000) continue // system uids are not apps you can act on
            val pkg = catalog.packageForUid(r.uid) ?: continue
            val prev = power[pkg]
            power[pkg] = if (prev == null) r.power else PkgPower(prev.totalMah + r.power.totalMah)
        }
        val fg = Foreground.durations(usage.appEvents(since, now), since, now)
        return DrainScoring.fromBatteryStats(power, fg, drainPct)
    }
}

class AlertEngine(
    private val dao: LedgerDao,
    private val usage: UsageSource,
    private val catalog: AppCatalog,
    private val settings: Settings,
    private val notify: (key: String, title: String, text: String) -> Unit,
) {
    /** Hourly drain-rate check with per-app cooldowns. Called from the 15-minute watchdog, never in a loop. */
    suspend fun check(now: Long, current: BatterySnapshot?) {
        if (!settings.alertsEnabled || current == null || current.plugged) return
        val from = now - WINDOW
        val samples = dao.samples(from, now).map { it.toDomain() } + current.let { app.drainwise.domain.LevelSample(it.atMillis, it.level, it.plugged) }
        val rate = AlertPolicy.drainRatePctPerHour(samples) ?: return
        val screenOn = usage.screenOnMs(from, now) > WINDOW / 2
        val threshold = (if (screenOn) settings.screenOnThreshold else settings.screenOffThreshold).toDouble()
        val top = Foreground.durations(usage.appEvents(from, now), from, now).maxByOrNull { it.value }?.takeIf { it.value >= 5 * 60_000 }
        val key = top?.key ?: "idle"
        if (!AlertPolicy.shouldAlert(now, dao.lastAlert(key), settings.cooldownMinutes * 60_000L, rate, threshold)) return
        val r = "%.1f".format(java.util.Locale.ROOT, rate)
        if (top != null) notify(key, "Drain spike: ${catalog.meta(top.key).label}", "Battery falling at $r %/h while ${catalog.meta(top.key).label} was in use.")
        else notify(key, "Idle drain spike", "Battery falling at $r %/h with the screen mostly off. Check the Apps tab.")
        dao.setAlert(AlertStateEntity(key, now))
    }

    private companion object {
        const val WINDOW = 60 * 60_000L
    }
}

object Exporter {
    fun ledgerJson(profile: DeviceProfile, stats: List<SessionStats>, samples: List<SampleEntity>): String = JSONObject().apply {
        put("app", "Drainwise")
        put("exportedAt", System.currentTimeMillis())
        put("device", profileJson(profile))
        put("sessions", JSONArray().apply { stats.forEach { put(sessionJson(it)) } })
        put("samples", JSONArray().apply {
            samples.forEach {
                put(JSONObject().put("sessionId", it.sessionId).put("at", it.atMillis).put("level", it.level).put("plugged", it.plugged)
                    .put("screenOnMs", it.screenOnMs).putOpt("currentRaw", it.currentRaw).putOpt("chargeUah", it.chargeUah)
                    .putOpt("tempDeciC", it.tempDeciC).putOpt("voltageMv", it.voltageMv))
            }
        })
    }.toString(2)

    fun sessionsCsv(stats: List<SessionStats>): String = buildString {
        appendLine("id,type,start,end,start_pct,end_pct,delta_pct,elapsed_ms,screen_on_ms,screen_off_ms,mah,mah_source")
        stats.forEach { s ->
            val x = s.session
            appendLine(listOf(x.id, x.type, x.startMillis, x.endMillis ?: "", x.startLevel, s.endLevel, s.deltaPct, s.elapsedMs, s.screenOnMs, s.screenOffMs,
                s.mah?.let { "%.1f".format(java.util.Locale.ROOT, it) } ?: "", s.mahConfidence.label).joinToString(","))
        }
    }

    /** No serial numbers, ANDROID_ID or account data: only model, OS and battery capabilities. */
    fun diagnosticsJson(profile: DeviceProfile, caps: List<Capability>, shell: Map<String, String>): String = JSONObject().apply {
        put("device", profileJson(profile))
        put("capabilities", JSONArray().apply {
            caps.forEach { put(JSONObject().put("name", it.name).put("value", it.value).put("confidence", it.confidence.label).putOpt("note", it.note)) }
        })
        put("shell", JSONObject(shell))
    }.toString(2)

    private fun profileJson(p: DeviceProfile) = JSONObject().put("manufacturer", p.manufacturer).put("model", p.model).putOpt("marketName", p.marketName)
        .put("sdk", p.sdkInt).put("release", p.release).put("skin", p.skin).putOpt("skinVersion", p.skinVersion)
        .put("referenceDevice", p.isReferenceDevice).putOpt("specCapacityMah", p.specCapacityMah)

    private fun sessionJson(s: SessionStats) = JSONObject().put("id", s.session.id).put("type", s.session.type.name)
        .put("start", s.session.startMillis).putOpt("end", s.session.endMillis).put("startPct", s.session.startLevel).put("endPct", s.endLevel)
        .put("elapsedMs", s.elapsedMs).put("screenOnMs", s.screenOnMs).put("screenOffMs", s.screenOffMs)
        .putOpt("mah", s.mah).put("mahSource", s.mahConfidence.label)
}
