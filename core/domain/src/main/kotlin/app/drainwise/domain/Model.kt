package app.drainwise.domain

import java.util.Locale

enum class SessionType { DISCHARGE, CHARGE }

/** A plug or unplug, with the battery state read at that moment. */
data class PowerEvent(val atMillis: Long, val plugged: Boolean, val level: Int, val chargeUah: Long? = null)

/**
 * One ledger row. Unplug opens a DISCHARGE session, plug-in closes it and opens a CHARGE session.
 * [screenOnMs] is frozen when the session closes; open sessions compute it live.
 */
data class Session(
    val id: Long = 0,
    val type: SessionType,
    val startMillis: Long,
    val startLevel: Int,
    val startChargeUah: Long? = null,
    val endMillis: Long? = null,
    val endLevel: Int? = null,
    val endChargeUah: Long? = null,
    val screenOnMs: Long? = null,
) {
    val isOpen get() = endMillis == null
}

/** A battery % reading inside one session. [screenOnMs] is the screen-on time since the session started. */
data class LevelSample(val atMillis: Long, val level: Int, val plugged: Boolean, val screenOnMs: Long = 0)

data class ScreenEvent(val atMillis: Long, val on: Boolean)

/** How a number was obtained. Shown as a badge next to every value so nothing looks more exact than it is. */
enum class Confidence(val label: String) {
    EXACT_SHIZUKU("Exact via ADB/Shizuku"),
    EXACT_API("Exact via BatteryManager"),
    EXACT_SYSTEM("Exact via system screen events"),
    ESTIMATED_USAGESTATS("Estimated via UsageStats"),
    ESTIMATED_CAPACITY("Estimated from % × capacity"),
    ESTIMATED_RECEIVER("Estimated via app screen events"),
    NEEDS_PERMISSION("Needs permission"),
    NEEDS_DATA("Not measured yet"),
    OEM_RESTRICTED("OEM-restricted"),
}

/** HH:MM:SS with Latin digits whatever the phone language, so the hero stays tabular. */
fun formatHms(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
}
