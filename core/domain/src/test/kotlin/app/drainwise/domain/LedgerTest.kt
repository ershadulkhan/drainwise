package app.drainwise.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MIN = 60_000L
private const val HOUR = 60 * MIN

class SessionSplitterTest {
    @Test fun unplugOpensDischargeAndPlugClosesIt() {
        val s = SessionSplitter.split(
            listOf(
                PowerEvent(0, plugged = true, level = 40),
                PowerEvent(1 * HOUR, plugged = false, level = 100),
                PowerEvent(9 * HOUR, plugged = true, level = 22),
            ),
        )
        assertEquals(listOf(SessionType.CHARGE, SessionType.DISCHARGE, SessionType.CHARGE), s.map { it.type })
        val d = s[1]
        assertEquals(1 * HOUR, d.startMillis)
        assertEquals(9 * HOUR, d.endMillis)
        assertEquals(100, d.startLevel)
        assertEquals(22, d.endLevel)
        assertTrue(s.last().isOpen)
    }

    @Test fun duplicateBroadcastsNeverSplitOrMergeSessions() {
        val s = SessionSplitter.split(
            listOf(
                PowerEvent(0, false, 90),
                PowerEvent(5 * MIN, false, 89), // repeat unplug: ignored
                PowerEvent(HOUR, true, 70),
                PowerEvent(HOUR + 1, true, 70), // repeat plug: ignored
            ),
        )
        assertEquals(2, s.size)
        assertEquals(0L, s[0].startMillis)
        assertEquals(HOUR, s[0].endMillis)
    }

    @Test fun eventsOlderThanOpenSessionAreIgnored() {
        val open = Session(type = SessionType.DISCHARGE, startMillis = HOUR, startLevel = 80)
        assertNull(SessionSplitter.transition(open, PowerEvent(HOUR - 1, true, 81)))
    }

    @Test fun closingCarriesChargeCounters() {
        val open = Session(type = SessionType.DISCHARGE, startMillis = 0, startLevel = 80, startChargeUah = 4_000_000)
        val t = SessionSplitter.transition(open, PowerEvent(HOUR, true, 70, 3_500_000))!!
        assertEquals(3_500_000L, t.closed!!.endChargeUah)
        assertEquals(SessionType.CHARGE, t.opened.type)
        assertEquals(3_500_000L, t.opened.startChargeUah)
    }
}

class ScreenTimeTest {
    @Test fun countsOnlyOnIntervalsInsideWindow() {
        val ev = listOf(
            ScreenEvent(-10 * MIN, true), // on before window: counts from start
            ScreenEvent(10 * MIN, false),
            ScreenEvent(30 * MIN, true),
            ScreenEvent(45 * MIN, false),
            ScreenEvent(70 * MIN, true), // after window
        )
        assertEquals(25 * MIN, ScreenTime.onMillis(ev, 0, HOUR))
    }

    @Test fun stillOnAtEndCountsToEnd() {
        assertEquals(20 * MIN, ScreenTime.onMillis(listOf(ScreenEvent(40 * MIN, true)), 0, HOUR))
    }

    @Test fun noEventsUsesDefault() {
        assertEquals(0, ScreenTime.onMillis(emptyList(), 0, HOUR))
        assertEquals(HOUR, ScreenTime.onMillis(emptyList(), 0, HOUR, defaultOn = true))
    }

    @Test fun unsortedInputIsHandled() {
        val ev = listOf(ScreenEvent(20 * MIN, false), ScreenEvent(5 * MIN, true))
        assertEquals(15 * MIN, ScreenTime.onMillis(ev, 0, HOUR))
    }
}

class StatsTest {
    @Test fun exactMahFromChargeCounter() {
        val s = Session(1, SessionType.DISCHARGE, 0, 100, 6_000_000, 5 * HOUR, 60, 3_400_000, screenOnMs = 2 * HOUR)
        val st = Stats.of(s, 99 * HOUR, 0, null, 0, null)
        assertEquals(2_600.0, st.mah!!, 0.001)
        assertEquals(Confidence.EXACT_API, st.mahConfidence)
        assertEquals(3 * HOUR, st.screenOffMs)
        assertEquals(-40, st.deltaPct)
        assertEquals(20.0, st.drainPerScreenOnHour!!, 0.001)
    }

    @Test fun openSessionUsesLiveValuesAndCapacityEstimate() {
        val s = Session(1, SessionType.DISCHARGE, 0, 90)
        val st = Stats.of(s, HOUR, 80, null, 30 * MIN, 5000.0)
        assertEquals(HOUR, st.elapsedMs)
        assertEquals(30 * MIN, st.screenOnMs)
        assertEquals(500.0, st.mah!!, 0.001)
        assertEquals(Confidence.ESTIMATED_CAPACITY, st.mahConfidence)
    }

    @Test fun noCountersNoCapacityIsReportedAsRestrictedNotInvented() {
        val st = Stats.of(Session(1, SessionType.DISCHARGE, 0, 90), HOUR, 80, null, 0, null)
        assertNull(st.mah)
        assertEquals(Confidence.OEM_RESTRICTED, st.mahConfidence)
    }

    @Test fun learnedCapacityIgnoresSmallSwingsAndUsesMedian() {
        fun s(a: Long, b: Long, la: Int, lb: Int) =
            Session(0, SessionType.CHARGE, 0, la, a, 1, lb, b)
        val sessions = listOf(
            s(1_000_000, 4_250_000, 20, 70), // 6500
            s(1_000_000, 4_000_000, 20, 70), // 6000
            s(1_000_000, 4_500_000, 20, 70), // 7000
            s(1_000_000, 1_500_000, 50, 55), // 5% swing: ignored
        )
        assertEquals(6500.0, Stats.learnedCapacityMah(sessions)!!, 0.001)
    }
}

class RangeQueryTest {
    // 100% -> 0% over 100 minutes, 1% per minute, screen on the whole time.
    private val fullDrain = (100 downTo 0).map { lvl ->
        val t = (100 - lvl) * MIN
        LevelSample(t, lvl, plugged = false, screenOnMs = t)
    }

    @Test fun eightyToSeventy() {
        val h = RangeQuery.find(7, fullDrain, RangeSpec(80, 70))!!
        assertTrue(h.complete)
        assertEquals(20 * MIN, h.startMillis)
        assertEquals(30 * MIN, h.endMillis)
        assertEquals(10 * MIN, h.screenOnMs)
    }

    @Test fun eightyToTwentyAndHundredToEighty() {
        assertEquals(60 * MIN, RangeQuery.find(1, fullDrain, RangeSpec(80, 20))!!.screenOnMs)
        assertEquals(20 * MIN, RangeQuery.find(1, fullDrain, RangeSpec(100, 80))!!.screenOnMs)
    }

    @Test fun hundredToOneEndsAtOnePercent() {
        val h = RangeQuery.find(1, fullDrain, RangeSpec(100, 1))!!
        assertTrue(h.complete)
        assertEquals(99 * MIN, h.elapsedMs)
    }

    @Test fun skippedLevelsUseFirstReadingAtOrBelowBoundary() {
        val jumpy = listOf(LevelSample(0, 85, false, 0), LevelSample(MIN, 78, false, MIN), LevelSample(9 * MIN, 69, false, 5 * MIN))
        val h = RangeQuery.find(1, jumpy, RangeSpec(80, 70))!!
        assertEquals(MIN, h.startMillis)
        assertEquals(4 * MIN, h.screenOnMs)
    }

    @Test fun sessionStartingBelowRangeIsSkipped() {
        assertNull(RangeQuery.find(1, fullDrain.filter { it.level <= 75 }, RangeSpec(80, 70)))
    }

    // Regression: unplugged at 82 %, still above 80 % -> the Ranges tab crashed with NoSuchElementException.
    @Test fun sessionNotYetDownToFromLevelIsSkipped() {
        val early = listOf(LevelSample(0, 82, false, 0), LevelSample(MIN, 81, false, MIN))
        assertNull(RangeQuery.find(1, early, RangeSpec(80, 70)))
    }

    @Test fun unfinishedRangeIsPartial() {
        val h = RangeQuery.find(1, fullDrain.filter { it.level >= 50 }, RangeSpec(80, 20))!!
        assertFalse(h.complete)
        val report = RangeReport(RangeSpec(80, 20), listOf(h))
        assertNull(report.avgScreenOnMs)
    }

    @Test fun reportAveragesCompleteHits() {
        val r = RangeReport(
            RangeSpec(80, 70),
            listOf(RangeHit(1, 0, HOUR, 30 * MIN, true), RangeHit(2, 0, HOUR, 90 * MIN, true), RangeHit(3, 0, HOUR, 1, false)),
        )
        assertEquals(HOUR, r.avgScreenOnMs)
        assertEquals(10.0, r.pctPerScreenOnHour!!, 0.001)
    }

    @Test(expected = IllegalArgumentException::class)
    fun upwardRangeRejected() { RangeSpec(20, 80) }

    @Test fun formatsHms() {
        assertEquals("00:00:00", formatHms(-5))
        assertEquals("01:02:03", formatHms(HOUR + 2 * MIN + 3_000))
        assertEquals("27:00:00", formatHms(27 * HOUR))
    }
}
