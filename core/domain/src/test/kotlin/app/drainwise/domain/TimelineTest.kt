package app.drainwise.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimelineTest {
    @Test fun screenOnStretchesStartFromStateBeforeWindow() {
        val ev = listOf(ScreenEvent(-5, true), ScreenEvent(10, false), ScreenEvent(20, true), ScreenEvent(30, false), ScreenEvent(90, true))
        assertEquals(listOf(Span(0, 10), Span(20, 30), Span(90, 100)), Timeline.screenOn(ev, 0, 100))
        assertEquals(ScreenTime.onMillis(ev, 0, 100), Timeline.screenOn(ev, 0, 100).sumOf { it.ms })
    }

    @Test fun appsSplitOnScreenAndBackground() {
        val ev = listOf(
            AppEvent(5, "a", AppEvent.Kind.RESUMED), AppEvent(15, "b", AppEvent.Kind.RESUMED),
            AppEvent(25, null, AppEvent.Kind.SCREEN_OFF),
            AppEvent(12, "c", AppEvent.Kind.SERVICE_START), AppEvent(13, "c", AppEvent.Kind.SERVICE_START),
            AppEvent(40, "c", AppEvent.Kind.SERVICE_STOP), AppEvent(60, "c", AppEvent.Kind.SERVICE_STOP),
            AppEvent(70, "d", AppEvent.Kind.SERVICE_STOP), // started before the window
            AppEvent(80, "e", AppEvent.Kind.SERVICE_START), // still running at the end
        )
        val w = Timeline.apps(ev, 0, 100)
        assertEquals(listOf(Span(5, 15)), w["a"]!!.onScreen)
        assertEquals(listOf(Span(15, 25)), w["b"]!!.onScreen)
        assertEquals(listOf(Span(12, 60)), w["c"]!!.background)
        assertEquals(listOf(Span(0, 70)), w["d"]!!.background)
        assertEquals(listOf(Span(80, 100)), w["e"]!!.background)
        val uw = UsageWindow(0, 100, emptyList(), w)
        assertEquals("b", uw.appAt(20)); assertNull(uw.appAt(30))
    }

    @Test fun overlapAndComplement() {
        val on = listOf(Span(0, 10), Span(20, 30))
        assertEquals(listOf(Span(10, 20), Span(30, 50)), Timeline.complement(on, 0, 50))
        assertEquals(listOf(Span(5, 10), Span(20, 25)), Timeline.intersect(listOf(Span(5, 25)), on))
        assertEquals(10, Timeline.overlapMs(listOf(Span(5, 25)), on))
    }
}
