package app.drainwise.domain

import kotlin.math.roundToInt

/** One app over one battery run: how long it was used, how long it worked unseen, what it cost, and a 0–100 score. */
data class AppRunStat(
    val pkg: String,
    val onScreenMs: Long,
    val backgroundMs: Long,
    /** Background time while the screen was off (the phone in your pocket). */
    val lockedBackgroundMs: Long,
    /** Battery % that dropped while this app was on screen. */
    val onScreenPct: Double,
    /** Its estimated share of the drop while the screen was off. */
    val lockedPct: Double,
    /** Battery % per hour while on screen, steadied toward the run's average when the app was used only briefly. */
    val pctPerScreenHour: Double,
    /** 0–100, higher is kinder to the battery. */
    val score: Int,
) {
    val totalPct get() = onScreenPct + lockedPct
}

object RunApps {
    /** Brief use leans on the run's average: like 15 minutes of average use added to every app. */
    private const val PRIOR_HOURS = 0.25

    /** At most half of the screen-off drop goes to apps; the rest is the phone itself idling and on the network. */
    private const val LOCKED_SHARE = 0.5

    /**
     * Builds the per-app breakdown of a run from measured battery levels. The battery % lost during each stretch
     * an app was on screen is that app's, so the shares add up to the real screen-on drop. Charging stretches
     * count for nothing. [exclude] leaves out packages such as the monitor itself, whose steady background
     * service would otherwise take a share of every screen-off drop.
     */
    fun of(window: UsageWindow, levels: List<LevelSample>, charging: List<Span> = emptyList(), exclude: Set<String> = emptySet()): List<AppRunStat> {
        if (levels.isEmpty()) return emptyList()
        val sorted = levels.sortedBy { it.atMillis }
        fun levelAt(t: Long) = sorted.lastOrNull { it.atMillis <= t }?.level ?: sorted.first().level
        fun drop(spans: List<Span>) = spans.sumOf { (levelAt(it.start) - levelAt(it.end)).coerceAtLeast(0) }.toDouble()

        val battery = Timeline.complement(charging, window.start, window.end)
        val screenOff = Timeline.intersect(Timeline.complement(window.screenOn, window.start, window.end), battery)
        val offMs = screenOff.sumOf { it.ms }
        val offDrop = drop(screenOff)

        val apps = window.apps.values.filter { it.pkg !in exclude }.map { a ->
            val on = Timeline.intersect(a.onScreen, battery)
            Triple(a, on, Timeline.overlapMs(a.background, screenOff))
        }
        val totalOnMs = apps.sumOf { (_, on, _) -> on.sumOf { it.ms } }
        val totalOnDrop = apps.sumOf { (_, on, _) -> drop(on) }
        val avgRate = if (totalOnMs > 0) totalOnDrop / (totalOnMs / HOUR) else 0.0
        val lockedTotal = apps.sumOf { it.third }.coerceAtLeast(offMs).coerceAtLeast(1)

        return apps.map { (a, on, lockedMs) ->
            val onMs = on.sumOf { it.ms }
            val onDrop = drop(on)
            val rate = (onDrop + avgRate * PRIOR_HOURS) / (onMs / HOUR + PRIOR_HOURS)
            val locked = offDrop * LOCKED_SHARE * lockedMs / lockedTotal
            AppRunStat(
                pkg = a.pkg,
                onScreenMs = onMs,
                backgroundMs = a.backgroundMs,
                lockedBackgroundMs = lockedMs,
                onScreenPct = onDrop,
                lockedPct = locked,
                pctPerScreenHour = rate,
                score = score(if (onMs > 0) rate else 0.0, locked, a.backgroundMs - lockedMs),
            )
        }.filter { it.onScreenMs > 0 || it.backgroundMs > 0 }
            .sortedWith(compareByDescending<AppRunStat> { it.totalPct }.thenByDescending { it.onScreenMs + it.backgroundMs })
    }

    /**
     * 100 minus: 3 points per % an hour on screen (about 10%/h is typical, so ~70), 10 points per % of the
     * screen-off drop it is blamed for (an idle service on a phone that barely drains loses little), and
     * 2 points per hour of background work while you used other apps, at most 10.
     */
    fun score(pctPerScreenHour: Double, lockedPct: Double, awakeBackgroundMs: Long): Int =
        (100 - 3 * pctPerScreenHour - 10 * lockedPct - minOf(10.0, 2 * awakeBackgroundMs.coerceAtLeast(0) / HOUR))
            .roundToInt().coerceIn(0, 100)

    fun label(score: Int) = when {
        score >= 80 -> "Very battery friendly"
        score >= 60 -> "Battery friendly"
        score >= 40 -> "Average"
        else -> "Battery hungry"
    }

    private const val HOUR = 3_600_000.0
}
