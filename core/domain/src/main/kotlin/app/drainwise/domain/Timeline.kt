package app.drainwise.domain

/** A stretch of time [start, end). */
data class Span(val start: Long, val end: Long) {
    val ms get() = end - start
    operator fun contains(t: Long) = t in start until end
}

/** When one app ran: on screen (an activity in front) and in the background (a foreground service running). */
data class AppActivity(val pkg: String, val onScreen: List<Span>, val background: List<Span>) {
    val onScreenMs get() = onScreen.sumOf { it.ms }
    val backgroundMs get() = background.sumOf { it.ms }
}

/** Everything that happened between [start] and [end]: screen on/off stretches and each app's activity. */
data class UsageWindow(val start: Long, val end: Long, val screenOn: List<Span>, val apps: Map<String, AppActivity>) {
    /** The app on screen at [t], if any. */
    fun appAt(t: Long): String? = apps.values.firstOrNull { a -> a.onScreen.any { t in it } }?.pkg

    /** The same window cut to [from, to]: only what happened inside it, and only apps that did something there. */
    fun slice(from: Long, to: Long): UsageWindow {
        val r = listOf(Span(maxOf(from, start), minOf(to, end)))
        return UsageWindow(
            r[0].start, r[0].end, Timeline.intersect(screenOn, r),
            apps.mapValues { (_, a) -> AppActivity(a.pkg, Timeline.intersect(a.onScreen, r), Timeline.intersect(a.background, r)) }
                .filterValues { it.onScreenMs + it.backgroundMs > 0 },
        )
    }
}

object Timeline {
    /** Screen-on stretches inside [start, end]; same rule as [ScreenTime.onMillis]. */
    fun screenOn(events: List<ScreenEvent>, start: Long, end: Long, defaultOn: Boolean = false): List<Span> {
        if (end <= start) return emptyList()
        val sorted = events.sortedBy { it.atMillis }
        var on = sorted.lastOrNull { it.atMillis <= start }?.on ?: defaultOn
        var since = start
        val out = ArrayList<Span>()
        for (e in sorted) {
            if (e.atMillis <= start) continue
            if (e.atMillis >= end) break
            if (on && !e.on) out += Span(since, e.atMillis)
            if (!on && e.on) since = e.atMillis
            on = e.on
        }
        if (on) out += Span(since, end)
        return out.filter { it.ms > 0 }
    }

    /** Per-app activity inside [start, end]. Screen-off ends the app on screen; services are counted per package. */
    fun apps(events: List<AppEvent>, start: Long, end: Long): Map<String, AppActivity> {
        val fg = HashMap<String, MutableList<Span>>()
        val bg = HashMap<String, MutableList<Span>>()
        var current: String? = null
        var since = start
        val running = HashMap<String, Int>()
        val bgSince = HashMap<String, Long>()
        fun close(at: Long) {
            current?.let { if (at > since) fg.getOrPut(it) { ArrayList() } += Span(since, at) }
            current = null
        }
        for (e in events.sortedBy { it.atMillis }) {
            val t = e.atMillis.coerceIn(start, end)
            val pkg = e.pkg
            when (e.kind) {
                AppEvent.Kind.RESUMED -> { close(t); current = pkg; since = t }
                AppEvent.Kind.PAUSED -> if (pkg == current) close(t)
                AppEvent.Kind.SCREEN_OFF -> close(t)
                AppEvent.Kind.SERVICE_START -> if (pkg != null) {
                    val n = running[pkg] ?: 0
                    if (n == 0) bgSince[pkg] = t
                    running[pkg] = n + 1
                }
                AppEvent.Kind.SERVICE_STOP -> if (pkg != null) {
                    val n = running[pkg] ?: 0 // a stop with no start seen means it began before the lookback
                    if (n <= 1) {
                        val from = bgSince.remove(pkg) ?: start
                        if (t > from) bg.getOrPut(pkg) { ArrayList() } += Span(from, t)
                        running[pkg] = 0
                    } else running[pkg] = n - 1
                }
            }
        }
        close(end)
        for ((pkg, from) in bgSince) if (end > from) bg.getOrPut(pkg) { ArrayList() } += Span(from, end)
        return (fg.keys + bg.keys).associateWith { AppActivity(it, fg[it].orEmpty(), bg[it].orEmpty()) }
    }

    /** Millis of [a] that also fall inside [b]. */
    fun overlapMs(a: List<Span>, b: List<Span>): Long =
        a.sumOf { x -> b.sumOf { y -> (minOf(x.end, y.end) - maxOf(x.start, y.start)).coerceAtLeast(0) } }

    /** The parts of [a] that are also inside [b]. */
    fun intersect(a: List<Span>, b: List<Span>): List<Span> =
        a.flatMap { x -> b.mapNotNull { y -> Span(maxOf(x.start, y.start), minOf(x.end, y.end)).takeIf { it.ms > 0 } } }.sortedBy { it.start }

    /** The parts of [start, end] not covered by [spans] (sorted, non-overlapping). */
    fun complement(spans: List<Span>, start: Long, end: Long): List<Span> {
        val out = ArrayList<Span>()
        var cursor = start
        for (s in spans.sortedBy { it.start }) {
            if (s.start > cursor) out += Span(cursor, minOf(s.start, end))
            cursor = maxOf(cursor, s.end)
        }
        if (cursor < end) out += Span(cursor, end)
        return out.filter { it.ms > 0 }
    }
}
