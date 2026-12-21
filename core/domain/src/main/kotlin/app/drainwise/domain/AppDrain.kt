package app.drainwise.domain

import kotlin.math.max
import kotlin.math.roundToInt

data class AppEvent(val atMillis: Long, val pkg: String?, val kind: Kind) {
    enum class Kind { RESUMED, PAUSED, SCREEN_OFF }
}

object Foreground {
    /** Foreground millis per package inside [start, end], from usage events. Screen-off ends the current app. */
    fun durations(events: List<AppEvent>, start: Long, end: Long): Map<String, Long> {
        val out = HashMap<String, Long>()
        var current: String? = null
        var since = start
        fun close(at: Long) {
            current?.let { out.merge(it, at - since, Long::plus) }
            current = null
        }
        for (e in events.sortedBy { it.atMillis }) {
            val t = e.atMillis.coerceIn(start, end)
            when (e.kind) {
                AppEvent.Kind.RESUMED -> { close(t); current = e.pkg; since = t }
                AppEvent.Kind.PAUSED -> if (e.pkg == current) close(t)
                AppEvent.Kind.SCREEN_OFF -> close(t)
            }
        }
        close(end)
        return out.filterValues { it > 0 }
    }
}

enum class DrainTier(val label: String) { LOW("Low drain"), MEDIUM("Medium drain"), HIGH("High drain") }

data class AppDrain(
    val pkg: String,
    val foregroundMs: Long,
    /** Share of the drain attributed to this app, 0–100. */
    val sharePct: Double,
    /** Battery % attributed to this app. */
    val attributedPct: Double,
    val mah: Double?,
    val fgMah: Double?,
    val bgMah: Double?,
    val score: Int,
    val tier: DrainTier,
    val confidence: Confidence,
)

data class PkgPower(val totalMah: Double, val fgMah: Double? = null, val bgMah: Double? = null)

object DrainScoring {
    /**
     * 0–100, higher is more efficient. Penalises % used per foreground hour, with a 15-minute floor so an
     * app that drains in the background with almost no foreground time scores badly instead of dividing by zero.
     */
    fun score(attributedPct: Double, foregroundMs: Long): Int {
        val hours = max(foregroundMs / 3_600_000.0, 0.25)
        return (100 - attributedPct / hours * 4).roundToInt().coerceIn(0, 100)
    }

    fun tier(score: Int) = when {
        score >= 70 -> DrainTier.LOW
        score >= 40 -> DrainTier.MEDIUM
        else -> DrainTier.HIGH
    }

    /** No privileged access: split the session's drain by foreground time. Background drain is invisible here. */
    fun fromForeground(fg: Map<String, Long>, sessionDrainPct: Double): List<AppDrain> {
        val total = fg.values.sum().takeIf { it > 0 } ?: return emptyList()
        return fg.map { (pkg, ms) ->
            val share = ms * 100.0 / total
            val pct = share / 100 * sessionDrainPct
            val s = score(pct, ms)
            AppDrain(pkg, ms, share, pct, null, null, null, s, tier(s), Confidence.ESTIMATED_USAGESTATS)
        }.sortedByDescending { it.attributedPct }
    }

    /** Shizuku/ADB: the OS power model's own per-app mAh, including background work. */
    fun fromBatteryStats(power: Map<String, PkgPower>, fg: Map<String, Long>, drainPct: Double): List<AppDrain> {
        val total = power.values.sumOf { it.totalMah }.takeIf { it > 0 } ?: return emptyList()
        return power.map { (pkg, p) ->
            val share = p.totalMah * 100 / total
            val pct = share / 100 * drainPct
            val ms = fg[pkg] ?: 0
            val s = score(pct, ms)
            AppDrain(pkg, ms, share, pct, p.totalMah, p.fgMah, p.bgMah, s, tier(s), Confidence.EXACT_SHIZUKU)
        }.sortedByDescending { it.attributedPct }
    }
}

object BatteryStatsParser {
    data class UidPower(val uid: Int, val power: PkgPower)

    // Android 12+: "UID u0a239: 12.6 fg: 10.9 bg: 1.66 ..."; Android 17 drops zero parts: "UID u0a88: 0.03 bg: 0.03";
    // older: "Uid u0a123: 12.3 ( cpu=... )"
    private val text = Regex("""^\s*UID\s+(u\d+[asi]\d+|\d+):\s+([\d.]+)(.*)$""", RegexOption.IGNORE_CASE)
    private val fgPart = Regex("""\bfg:\s+([\d.]+)""")
    private val bgPart = Regex("""\bbg:\s+([\d.]+)""")
    private val formatted = Regex("""u(\d+)([asi])(\d+)""")

    /** Parses `dumpsys batterystats` text. Keeps the first block per uid (the since-last-charge section). */
    fun parseText(out: String): List<UidPower> {
        val seen = LinkedHashMap<Int, UidPower>()
        out.lineSequence().forEach { line ->
            val m = text.find(line) ?: return@forEach
            val uid = uidOf(m.groupValues[1]) ?: return@forEach
            val total = m.groupValues[2].toDoubleOrNull() ?: return@forEach
            val rest = m.groupValues[3].substringBefore('(')
            seen.getOrPut(uid) {
                UidPower(uid, PkgPower(total, fgPart.find(rest)?.groupValues?.get(1)?.toDoubleOrNull(), bgPart.find(rest)?.groupValues?.get(1)?.toDoubleOrNull()))
            }
        }
        return seen.values.toList()
    }

    /** Parses `dumpsys batterystats --checkin` "pwi,uid" lines: `9,<uid>,l,pwi,uid,<mAh>,...`. */
    fun parseCheckin(out: String): List<UidPower> = out.lineSequence().mapNotNull { line ->
        val c = line.split(',')
        if (c.size > 5 && c[3] == "pwi" && c[4] == "uid") {
            val uid = c[1].toIntOrNull() ?: return@mapNotNull null
            val mah = c[5].toDoubleOrNull() ?: return@mapNotNull null
            UidPower(uid, PkgPower(mah))
        } else null
    }.groupBy { it.uid }.map { (uid, xs) -> UidPower(uid, PkgPower(xs.sumOf { it.power.totalMah })) }

    /** "u0a123" -> 10123, "u10a5" -> 1010005, "u0s1000" -> 1000, "u0i3" -> 99003, "1000" -> 1000. */
    fun uidOf(token: String): Int? {
        token.toIntOrNull()?.let { return it }
        val m = formatted.matchEntire(token) ?: return null
        val user = m.groupValues[1].toInt()
        val n = m.groupValues[3].toInt()
        val appId = when (m.groupValues[2]) { "a" -> 10_000 + n; "i" -> 99_000 + n; else -> n }
        return user * 100_000 + appId
    }
}
