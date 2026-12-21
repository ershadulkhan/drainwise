package app.drainwise.domain

import kotlin.math.abs

object SessionSplitter {
    data class Transition(val closed: Session?, val opened: Session)

    fun typeFor(plugged: Boolean) = if (plugged) SessionType.CHARGE else SessionType.DISCHARGE

    /**
     * Strict boundaries: a plug state change always closes the open session and opens the other kind.
     * A repeat of the current state (duplicate broadcast, worker reconcile) is ignored, so sessions are
     * never split by noise and pre-plug screen time is never merged into the next discharge.
     */
    fun transition(open: Session?, e: PowerEvent): Transition? {
        val type = typeFor(e.plugged)
        val next = Session(type = type, startMillis = e.atMillis, startLevel = e.level, startChargeUah = e.chargeUah)
        if (open == null) return Transition(null, next)
        if (open.type == type || e.atMillis < open.startMillis) return null
        return Transition(open.copy(endMillis = e.atMillis, endLevel = e.level, endChargeUah = e.chargeUah), next)
    }

    fun split(events: List<PowerEvent>): List<Session> {
        val out = mutableListOf<Session>()
        var open: Session? = null
        for (e in events.sortedBy { it.atMillis }) {
            val t = transition(open, e) ?: continue
            t.closed?.let(out::add)
            open = t.opened
        }
        open?.let(out::add)
        return out
    }
}

object ScreenTime {
    /** Screen-on millis inside [start, end]. The state at [start] is the last event before it, else [defaultOn]. */
    fun onMillis(events: List<ScreenEvent>, start: Long, end: Long, defaultOn: Boolean = false): Long {
        if (end <= start) return 0
        val sorted = events.sortedBy { it.atMillis }
        var on = sorted.lastOrNull { it.atMillis <= start }?.on ?: defaultOn
        var cursor = start
        var total = 0L
        for (e in sorted) {
            if (e.atMillis <= start) continue
            if (e.atMillis >= end) break
            if (on) total += e.atMillis - cursor
            cursor = e.atMillis
            on = e.on
        }
        if (on) total += end - cursor
        return total
    }
}

data class SessionStats(
    val session: Session,
    val elapsedMs: Long,
    val screenOnMs: Long,
    val endLevel: Int,
    val mah: Double?,
    val mahConfidence: Confidence,
) {
    val screenOffMs get() = (elapsedMs - screenOnMs).coerceAtLeast(0)
    /** Signed: negative while draining, positive while charging. */
    val deltaPct get() = endLevel - session.startLevel
    /** % lost per hour of screen-on time; null until there is a meaningful amount of both. */
    val drainPerScreenOnHour: Double?
        get() = if (session.type == SessionType.DISCHARGE && screenOnMs >= 5 * 60_000 && deltaPct < 0)
            -deltaPct / (screenOnMs / 3_600_000.0) else null
}

object Stats {
    fun of(
        session: Session,
        now: Long,
        currentLevel: Int,
        currentChargeUah: Long?,
        liveScreenOnMs: Long,
        capacityMah: Double?,
    ): SessionStats {
        val end = session.endMillis ?: now
        val endLevel = session.endLevel ?: currentLevel
        val endCharge = if (session.isOpen) currentChargeUah else session.endChargeUah
        val elapsed = (end - session.startMillis).coerceAtLeast(0)
        val on = (session.screenOnMs ?: liveScreenOnMs).coerceIn(0, elapsed)
        val start = session.startChargeUah
        val delta = abs(endLevel - session.startLevel)
        val (mah, conf) = when {
            start != null && endCharge != null -> abs(endCharge - start) / 1000.0 to Confidence.EXACT_API
            capacityMah != null -> delta / 100.0 * capacityMah to Confidence.ESTIMATED_CAPACITY
            else -> null to Confidence.OEM_RESTRICTED
        }
        return SessionStats(session, elapsed, on, endLevel, mah, conf)
    }

    /**
     * Full-charge capacity learned from sessions with real charge-counter readings and at least a 20 % swing.
     * Median, so one odd session (calibration jump, OS update) does not skew it.
     */
    fun learnedCapacityMah(sessions: List<Session>): Double? {
        val xs = sessions.mapNotNull { s ->
            val a = s.startChargeUah ?: return@mapNotNull null
            val b = s.endChargeUah ?: return@mapNotNull null
            val dl = abs((s.endLevel ?: return@mapNotNull null) - s.startLevel)
            if (dl < 20) null else abs(b - a) / 1000.0 / dl * 100
        }.sorted()
        return if (xs.isEmpty()) null else xs[xs.size / 2]
    }
}

data class RangeSpec(val fromLevel: Int, val toLevel: Int) {
    init {
        require(fromLevel in 1..100 && toLevel in 0..99 && fromLevel > toLevel) { "Range must go down, e.g. 80 → 70" }
    }
    val label get() = "$fromLevel% → $toLevel%"

    companion object {
        val PRESETS = listOf(RangeSpec(80, 70), RangeSpec(80, 20), RangeSpec(100, 80), RangeSpec(100, 1))
    }
}

data class RangeHit(
    val sessionId: Long,
    val startMillis: Long,
    val endMillis: Long,
    val screenOnMs: Long,
    val complete: Boolean,
) {
    val elapsedMs get() = endMillis - startMillis
}

data class RangeReport(val spec: RangeSpec, val hits: List<RangeHit>) {
    val complete get() = hits.filter { it.complete }
    val avgScreenOnMs: Long? get() = complete.takeIf { it.isNotEmpty() }?.map { it.screenOnMs }?.average()?.toLong()
    val avgElapsedMs: Long? get() = complete.takeIf { it.isNotEmpty() }?.map { it.elapsedMs }?.average()?.toLong()
    val pctPerScreenOnHour: Double?
        get() = avgScreenOnMs?.takeIf { it > 0 }?.let { (spec.fromLevel - spec.toLevel) / (it / 3_600_000.0) }
}

object RangeQuery {
    /**
     * Within one discharge session: when the level first reached [RangeSpec.fromLevel], then [RangeSpec.toLevel].
     * Samples must include the session's opening sample. A session that started below the range is skipped,
     * because only part of the range happened in it. "100% → 1%" also ends on 0%.
     */
    fun find(sessionId: Long, samples: List<LevelSample>, spec: RangeSpec): RangeHit? {
        val sorted = samples.sortedBy { it.atMillis }
        if (sorted.isEmpty() || sorted.first().level < spec.fromLevel) return null
        val start = sorted.firstOrNull { it.level <= spec.fromLevel } ?: return null // not down to `from` yet
        val end = sorted.firstOrNull { it.atMillis >= start.atMillis && it.level <= spec.toLevel }
        val last = end ?: sorted.last()
        return RangeHit(sessionId, start.atMillis, last.atMillis, (last.screenOnMs - start.screenOnMs).coerceAtLeast(0), end != null)
    }
}

/**
 * Hours until empty (draining) or full (charging) at this run's average pace; null until the run
 * has 20 minutes and a 2% change behind it, or when charging is held (vivo's 80% cap).
 */
fun hoursToGo(startLevel: Int, startMillis: Long, level: Int, nowMillis: Long, charging: Boolean): Double? {
    val hours = (nowMillis - startMillis) / 3_600_000.0
    val moved = if (charging) level - startLevel else startLevel - level
    if (hours < 1.0 / 3 || moved < 2) return null
    val perHour = moved / hours
    return (if (charging) 100 - level else level) / perHour
}
