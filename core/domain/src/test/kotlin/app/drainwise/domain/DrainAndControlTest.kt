package app.drainwise.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val MIN = 60_000L
private const val HOUR = 60 * MIN

class ForegroundTest {
    @Test fun splitsTimeBetweenAppsAndStopsAtScreenOff() {
        val ev = listOf(
            AppEvent(-5 * MIN, "a", AppEvent.Kind.RESUMED), // already open at window start
            AppEvent(10 * MIN, "b", AppEvent.Kind.RESUMED),
            AppEvent(25 * MIN, "b", AppEvent.Kind.PAUSED),
            AppEvent(30 * MIN, "c", AppEvent.Kind.RESUMED),
            AppEvent(40 * MIN, null, AppEvent.Kind.SCREEN_OFF),
            AppEvent(50 * MIN, "a", AppEvent.Kind.RESUMED),
        )
        val d = Foreground.durations(ev, 0, HOUR)
        assertEquals(10 * MIN + 10 * MIN, d["a"])
        assertEquals(15 * MIN, d["b"])
        assertEquals(10 * MIN, d["c"])
    }

    @Test fun pauseOfOtherAppIsIgnored() {
        val ev = listOf(AppEvent(0, "a", AppEvent.Kind.RESUMED), AppEvent(MIN, "z", AppEvent.Kind.PAUSED))
        assertEquals(HOUR, Foreground.durations(ev, 0, HOUR)["a"])
    }
}

class DrainScoringTest {
    @Test fun scoreAndTiers() {
        assertEquals(100, DrainScoring.score(0.0, HOUR))
        assertEquals(80, DrainScoring.score(5.0, HOUR)) // 5 %/h
        assertEquals(0, DrainScoring.score(30.0, HOUR))
        // 2 % in 1 minute of foreground: the 15-minute floor makes that 8 %/h, not 120 %/h
        assertEquals(68, DrainScoring.score(2.0, MIN))
        assertEquals(DrainTier.LOW, DrainScoring.tier(70))
        assertEquals(DrainTier.MEDIUM, DrainScoring.tier(40))
        assertEquals(DrainTier.HIGH, DrainScoring.tier(39))
    }

    @Test fun foregroundAttributionSplitsSessionDrain() {
        val r = DrainScoring.fromForeground(mapOf("a" to 3 * HOUR, "b" to HOUR), 40.0)
        assertEquals("a", r[0].pkg)
        assertEquals(30.0, r[0].attributedPct, 0.001)
        assertEquals(10.0, r[1].attributedPct, 0.001)
        assertTrue(r.all { it.confidence == Confidence.ESTIMATED_USAGESTATS })
    }

    @Test fun batteryStatsAttributionKeepsFgBg() {
        val r = DrainScoring.fromBatteryStats(
            mapOf("a" to PkgPower(300.0, 250.0, 50.0), "b" to PkgPower(100.0, 0.0, 100.0)),
            mapOf("a" to 2 * HOUR),
            40.0,
        )
        assertEquals(30.0, r[0].attributedPct, 0.001)
        assertEquals(100.0, r[1].bgMah!!, 0.001)
        assertEquals(Confidence.EXACT_SHIZUKU, r[1].confidence)
        // b drained 10 % with no foreground time: background drainer, scored worst
        assertTrue(r[1].score < r[0].score)
    }

    @Test fun emptyInputsGiveEmptyLists() {
        assertTrue(DrainScoring.fromForeground(emptyMap(), 10.0).isEmpty())
        assertTrue(DrainScoring.fromBatteryStats(emptyMap(), emptyMap(), 10.0).isEmpty())
    }
}

class BatteryStatsParserTest {
    private val modern = """
        Estimated power use (mAh):
            Capacity: 6500, Computed drain: 1234, actual drain: 1100-1300
            Global
              screen: 400 apps: 300 duration: 3h 2m
            UID u0a239: 120.5 fg: 100.25 bg: 20.25 fgs: 0 cached: 0 ( screen=60 cpu=40 )
            UID 1000: 80.1 fg: 0 bg: 80.1 fgs: 0 cached: 0 ( cpu=80 )
            UID u10a5: 3.0 fg: 1 bg: 2
          u0a239:
            Wake lock *alarm* realtime
            UID u0a239: 999 fg: 1 bg: 1
    """.trimIndent()

    @Test fun parsesModernTextKeepingFirstBlock() {
        val r = BatteryStatsParser.parseText(modern).associateBy { it.uid }
        assertEquals(120.5, r[10239]!!.power.totalMah, 0.001)
        assertEquals(20.25, r[10239]!!.power.bgMah!!, 0.001)
        assertEquals(80.1, r[1000]!!.power.totalMah, 0.001)
        assertEquals(3.0, r[1010005]!!.power.totalMah, 0.001)
    }

    @Test fun parsesAndroid17TextWithOmittedZeroParts() {
        // captured from a Vivo X200 FE on Android 17 / OriginOS 7
        val r = BatteryStatsParser.parseText(
            "  UID u0a109: 0.0656\n  UID u0a88: 0.0309 bg: 0.0309\n  UID 1000: 0.00458 bg: 0.00458",
        ).associateBy { it.uid }
        assertEquals(0.0656, r[10109]!!.power.totalMah, 1e-9)
        assertNull(r[10109]!!.power.bgMah)
        assertNull(r[10088]!!.power.fgMah)
        assertEquals(0.0309, r[10088]!!.power.bgMah!!, 1e-9)
        assertEquals(3, r.size)
    }

    @Test fun parsesLegacyText() {
        val r = BatteryStatsParser.parseText("    Uid u0a12: 4.5 ( cpu=4.5 )")
        assertEquals(10012, r.single().uid)
        assertNull(r.single().power.fgMah)
    }

    @Test fun parsesCheckin() {
        val r = BatteryStatsParser.parseCheckin(
            """
            9,0,i,vers,36,214,AP1A,AP1A
            9,10123,l,pwi,uid,12.5,0,0,0
            9,1000,l,pwi,uid,7.25,0,0,0
            9,0,l,pwi,scrn,40.1,0,0,0
            """.trimIndent(),
        ).associateBy { it.uid }
        assertEquals(12.5, r[10123]!!.power.totalMah, 0.001)
        assertEquals(2, r.size)
    }

    @Test fun uidFormats() {
        assertEquals(10123, BatteryStatsParser.uidOf("u0a123"))
        assertEquals(1000, BatteryStatsParser.uidOf("u0s1000"))
        assertEquals(99003, BatteryStatsParser.uidOf("u0i3"))
        assertEquals(1000, BatteryStatsParser.uidOf("1000"))
        assertNull(BatteryStatsParser.uidOf("bogus"))
    }
}

class ControlTest {
    @Test fun riskTiers() {
        assertEquals(RiskTier.SAFE_USER, RiskClassifier.classify(AppFacts("com.example.game", isSystem = false)))
        assertEquals(RiskTier.OEM_CORE, RiskClassifier.classify(AppFacts("com.vivo.gallery", isSystem = true)))
        assertEquals(RiskTier.CRITICAL_SYSTEM, RiskClassifier.classify(AppFacts("com.android.systemui", isSystem = true)))
        assertEquals(RiskTier.CRITICAL_SYSTEM, RiskClassifier.classify(AppFacts("com.android.providers.media", isSystem = true)))
        assertEquals(RiskTier.CRITICAL_SYSTEM, RiskClassifier.classify(AppFacts("com.x.launcher", false, isDefaultLauncher = true)))
        assertEquals(RiskTier.CRITICAL_SYSTEM, RiskClassifier.classify(AppFacts("com.x.kbd", false, isDefaultIme = true)))
        assertEquals(RiskTier.CRITICAL_SYSTEM, RiskClassifier.classify(AppFacts("moe.shizuku.privileged.api", false)))
        assertTrue(RiskTier.CRITICAL_SYSTEM.blocked)
    }

    @Test fun commandsAndUndo() {
        assertEquals("pm suspend --user 0 com.a.b", ShellCommands.apply(PowerAction.FREEZE, "com.a.b"))
        assertEquals("pm unsuspend --user 0 com.a.b", ShellCommands.undo(PowerAction.FREEZE, "com.a.b"))
        assertEquals("cmd appops set com.a.b RUN_ANY_IN_BACKGROUND ignore", ShellCommands.apply(PowerAction.RESTRICT_BACKGROUND, "com.a.b"))
        assertEquals("cmd appops set com.a.b RUN_ANY_IN_BACKGROUND allow", ShellCommands.undo(PowerAction.RESTRICT_BACKGROUND, "com.a.b"))
        assertNull(ShellCommands.undo(PowerAction.FORCE_STOP, "com.a.b"))
    }

    @Test fun shellInjectionRefused() {
        assertFalse(ShellCommands.isValidPackage("com.a; reboot"))
        assertFalse(ShellCommands.isValidPackage("com.a\$(id)"))
        assertFalse(ShellCommands.isValidPackage("nodots"))
        assertTrue(ShellCommands.isValidPackage("com.vivo.browser"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun applyRejectsBadPackage() { ShellCommands.apply(PowerAction.FORCE_STOP, "a.b && rm -rf /") }

    @Test fun alertPolicyRateAndCooldown() {
        val s = listOf(LevelSample(0, 80, false), LevelSample(30 * MIN, 70, false))
        assertEquals(20.0, AlertPolicy.drainRatePctPerHour(s)!!, 0.001)
        assertNull(AlertPolicy.drainRatePctPerHour(listOf(LevelSample(0, 80, false), LevelSample(5 * MIN, 79, false))))
        assertNull(AlertPolicy.drainRatePctPerHour(s + LevelSample(40 * MIN, 71, true)))
        assertTrue(AlertPolicy.shouldAlert(HOUR, null, HOUR, 20.0, 15.0))
        assertFalse(AlertPolicy.shouldAlert(HOUR, 30 * MIN, HOUR, 20.0, 15.0)) // cooling down
        assertTrue(AlertPolicy.shouldAlert(2 * HOUR, 30 * MIN, HOUR, 20.0, 15.0))
        assertFalse(AlertPolicy.shouldAlert(HOUR, null, HOUR, 10.0, 15.0))
    }

    @Test fun currentCalibration() {
        // OEM reports mA with positive = discharging
        val c = CurrentCalibration.infer(listOf(450L, 520, 610, 480, 700))!!
        assertEquals(1000.0, c.toMicroAmps, 0.0)
        assertTrue(c.invert)
        assertEquals(-450.0, c.milliAmps(450), 0.001)
        // Spec-compliant µA, negative = discharging
        val s = CurrentCalibration.infer(listOf(-450_000L, -520_000, -610_000, -480_000, -700_000))!!
        assertEquals(1.0, s.toMicroAmps, 0.0)
        assertFalse(s.invert)
        assertEquals(-450.0, s.milliAmps(-450_000), 0.001)
        assertNull(CurrentCalibration.infer(listOf(1L, 2)))
    }

    @Test fun chargeCounterUnits() {
        assertEquals(3_250_000L, CurrentCalibration.normalizeChargeCounter(3_250, 50)) // mAh -> µAh
        assertEquals(3_250_000L, CurrentCalibration.normalizeChargeCounter(3_250_000, 50))
        assertEquals(65_000L, CurrentCalibration.normalizeChargeCounter(65, 1))
        assertNull(CurrentCalibration.normalizeChargeCounter(0, 50))
        assertNull(CurrentCalibration.normalizeChargeCounter(Long.MIN_VALUE, 50))
    }
}

class WattsTest {
    @Test fun wattsFromMicroAmpsAndMillivolts() {
        // 2 A charging at 4.2 V is 8.4 W; draining reads negative.
        assertEquals(8.4, CurrentCalibration().watts(2_000_000, 4200), 1e-9)
        assertEquals(-2.0, CurrentCalibration(toMicroAmps = 1000.0).watts(-500, 4000), 1e-9)
    }
}

class HoursToGoTest {
    @Test fun paceOfTheRun() {
        // 10% in 2 h leaves 60% for 12 h; charging 20% in 1 h needs 2 h for the last 40%.
        assertEquals(12.0, hoursToGo(70, 0, 60, 7_200_000, charging = false)!!, 1e-9)
        assertEquals(2.0, hoursToGo(40, 0, 60, 3_600_000, charging = true)!!, 1e-9)
        assertNull(hoursToGo(70, 0, 69, 7_200_000, charging = false))
        assertNull(hoursToGo(70, 0, 60, 600_000, charging = false))
    }
}
