package app.drainwise.domain

import kotlin.math.abs
import kotlin.math.max

enum class RiskTier(val label: String, val blocked: Boolean) {
    SAFE_USER("Safe user app", false),
    OEM_CORE("OriginOS/OEM core", false),
    CRITICAL_SYSTEM("Critical system", true),
}

data class AppFacts(
    val pkg: String,
    val isSystem: Boolean,
    val isDefaultLauncher: Boolean = false,
    val isDefaultIme: Boolean = false,
    val isSelf: Boolean = false,
)

object RiskClassifier {
    // Suspending any of these can leave the phone without calls, settings, a keyboard, a home screen or a way to undo.
    private val critical = setOf(
        "android", "com.android.systemui", "com.android.phone", "com.android.settings", "com.android.shell",
        "com.android.bluetooth", "com.android.nfc", "com.android.se", "com.android.server.telecom",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.google.android.gms", "com.google.android.gsf", "com.android.keychain",
        "com.android.location.fused", "com.android.externalstorage", "com.android.mms.service",
        "com.android.emergency", "com.google.android.webview", "com.android.webview",
        "moe.shizuku.privileged.api", "com.vivo.daemonService", "com.vivo.permissionmanager",
        "com.android.incallui", "com.android.dialer", "com.google.android.dialer",
    )
    private val criticalPrefixes = listOf(
        "com.android.providers.", "com.android.networkstack", "com.google.android.networkstack",
        "com.android.cellbroadcast", "com.google.android.cellbroadcast", "com.android.wifi",
        "com.qualcomm.qti.telephony", "com.mediatek.ims",
    )

    fun classify(f: AppFacts): RiskTier = when {
        f.isSelf || f.isDefaultLauncher || f.isDefaultIme -> RiskTier.CRITICAL_SYSTEM
        f.pkg in critical || criticalPrefixes.any { f.pkg.startsWith(it) } -> RiskTier.CRITICAL_SYSTEM
        f.isSystem -> RiskTier.OEM_CORE
        else -> RiskTier.SAFE_USER
    }
}

enum class PowerAction(val label: String, val undoLabel: String?) {
    FREEZE("Freeze", "Unfreeze"),
    RESTRICT_BACKGROUND("Restrict background", "Allow background"),
    FORCE_STOP("Force stop", null),
}

object ShellCommands {
    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /** Package names go into a shell, so anything that is not a plain package name is refused. */
    fun isValidPackage(pkg: String) = PKG.matches(pkg)

    fun apply(a: PowerAction, pkg: String): String {
        require(isValidPackage(pkg)) { "Not a package name: $pkg" }
        return when (a) {
            PowerAction.FREEZE -> "pm suspend --user 0 $pkg"
            PowerAction.RESTRICT_BACKGROUND -> "cmd appops set $pkg RUN_ANY_IN_BACKGROUND ignore"
            PowerAction.FORCE_STOP -> "am force-stop $pkg"
        }
    }

    fun undo(a: PowerAction, pkg: String): String? {
        require(isValidPackage(pkg)) { "Not a package name: $pkg" }
        return when (a) {
            PowerAction.FREEZE -> "pm unsuspend --user 0 $pkg"
            PowerAction.RESTRICT_BACKGROUND -> "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow"
            PowerAction.FORCE_STOP -> null
        }
    }
}

object AlertPolicy {
    /** % per hour between the first and last unplugged reading; null if under 10 minutes apart or plugged in between. */
    fun drainRatePctPerHour(samples: List<LevelSample>): Double? {
        if (samples.any { it.plugged }) return null
        val s = samples.sortedBy { it.atMillis }
        val first = s.firstOrNull() ?: return null
        val last = s.last()
        val span = last.atMillis - first.atMillis
        if (span < 10 * 60_000) return null
        return (first.level - last.level) / (span / 3_600_000.0)
    }

    fun shouldAlert(now: Long, lastAlertAt: Long?, cooldownMs: Long, rate: Double?, threshold: Double): Boolean =
        rate != null && rate >= threshold && (lastAlertAt == null || now - lastAlertAt >= cooldownMs)
}

/**
 * Android documents CURRENT_NOW as µA with negative = discharging. Many OEMs report mA, flip the sign,
 * or report CHARGE_COUNTER in mAh. These rules turn raw readings into consistent units.
 */
data class CurrentCalibration(val toMicroAmps: Double = 1.0, val invert: Boolean = false) {
    /** Signed mA, negative while draining. */
    fun milliAmps(raw: Long): Double = raw * toMicroAmps / 1000.0 * (if (invert) -1 else 1)

    /** Signed watts (negative while draining), as Wattz and Charge-X show it: current × voltage. */
    fun watts(raw: Long, milliVolts: Int): Double = milliAmps(raw) * milliVolts / 1_000_000.0

    companion object {
        /**
         * Infer from readings taken while unplugged with the screen on (always above ~100 mA, so a median
         * under 20 000 can only be mA). Do not feed screen-off readings: deep sleep in µA looks like mA.
         */
        fun infer(screenOnDischargingRaw: List<Long>): CurrentCalibration? {
            val xs = screenOnDischargingRaw.filter { it != 0L && it != Long.MIN_VALUE && it != Int.MIN_VALUE.toLong() }
            if (xs.size < 5) return null
            val median = xs.map { abs(it) }.sorted()[xs.size / 2]
            return CurrentCalibration(
                toMicroAmps = if (median < 20_000) 1000.0 else 1.0,
                invert = xs.count { it > 0 } > xs.size / 2,
            )
        }

        /** µAh. A reading 10x below the smallest plausible battery at this level must be in mAh. */
        fun normalizeChargeCounter(raw: Long, level: Int): Long? {
            if (raw <= 0 || raw == Long.MIN_VALUE || raw == Int.MIN_VALUE.toLong()) return null
            return if (raw < max(level, 1) * 2_000L) raw * 1000 else raw
        }
    }
}
