package app.drainwise.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RunAppsTest {
    private val h = 3_600_000L

    @Test
    fun onScreenDropsBelongToTheAppOnScreenAndAddUp() {
        // 0–1h video on screen (100 -> 80), 1–2h reader on screen (80 -> 75), 2–4h screen off with a tracker (75 -> 71)
        val w = UsageWindow(
            0, 4 * h,
            screenOn = listOf(Span(0, 2 * h)),
            apps = mapOf(
                "video" to AppActivity("video", listOf(Span(0, h)), emptyList()),
                "reader" to AppActivity("reader", listOf(Span(h, 2 * h)), emptyList()),
                "tracker" to AppActivity("tracker", emptyList(), listOf(Span(2 * h, 4 * h))),
            ),
        )
        val levels = listOf(LevelSample(0, 100, false), LevelSample(h - 1, 80, false), LevelSample(2 * h - 1, 75, false), LevelSample(4 * h - 1, 71, false))
        val byPkg = RunApps.of(w, levels).associateBy { it.pkg }

        assertEquals(20.0, byPkg.getValue("video").onScreenPct, 1e-9)
        assertEquals(5.0, byPkg.getValue("reader").onScreenPct, 1e-9)
        assertEquals(25.0, byPkg.values.sumOf { it.onScreenPct }, 1e-9)
        // the tracker ran the whole screen-off time: it gets half of the 4% screen-off drop
        assertEquals(2.0, byPkg.getValue("tracker").lockedPct, 1e-9)
        assertEquals(2 * h, byPkg.getValue("tracker").lockedBackgroundMs)
        // the heavy app scores lower than the light one; the tracker loses 10 points per % of screen-off drop it got
        assertTrue(byPkg.getValue("video").score < byPkg.getValue("reader").score)
        assertEquals(80, byPkg.getValue("tracker").score)
        assertEquals("video", RunApps.of(w, levels).first().pkg)
    }

    @Test
    fun chargingCountsForNothing() {
        val w = UsageWindow(0, 2 * h, listOf(Span(0, 2 * h)), mapOf("a" to AppActivity("a", listOf(Span(0, 2 * h)), emptyList())))
        val levels = listOf(LevelSample(0, 50, false), LevelSample(h, 40, false), LevelSample(2 * h - 1, 60, false))
        val a = RunApps.of(w, levels, charging = listOf(Span(h, 2 * h))).single()
        assertEquals(10.0, a.onScreenPct, 1e-9)
        assertEquals(h, a.onScreenMs)
    }

    @Test
    fun scoreScale() {
        assertEquals(70, RunApps.score(10.0, 0.0, 0))
        assertEquals(89, RunApps.score(0.0, 1.1, 0))
        assertEquals(100, RunApps.score(0.0, 0.0, 0))
        assertEquals(0, RunApps.score(50.0, 0.0, 0))
        assertEquals("Battery hungry", RunApps.label(30))
    }

    @Test
    fun sliceKeepsOnlyWhatHappenedInside() {
        val w = UsageWindow(0, 4 * h, listOf(Span(0, 2 * h)), mapOf(
            "a" to AppActivity("a", listOf(Span(0, h)), emptyList()),
            "b" to AppActivity("b", listOf(Span(h, 2 * h)), listOf(Span(3 * h, 4 * h))),
        ))
        val s = w.slice(h / 2, 3 * h / 2)
        assertEquals(h, s.screenOn.sumOf { it.ms })
        assertEquals(h / 2, s.apps.getValue("a").onScreenMs)
        assertEquals(h / 2, s.apps.getValue("b").onScreenMs)
        assertEquals(0L, s.apps.getValue("b").backgroundMs)
        assertEquals(setOf("b"), w.slice(3 * h, 4 * h).apps.keys)
    }
}
