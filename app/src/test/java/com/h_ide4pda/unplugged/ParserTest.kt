package com.h_ide4pda.unplugged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class ParserTest {
    // Synthetic sample built from the lines in the task description.
    private val sample = """
Statistics since last charge:
  Start clock time: 2026-12-05-19-08-49
  Time on battery: 5h 0m 33s 930ms (100,0%) realtime, 3h 1m 2s 5ms (60,2%) uptime
  Time on battery screen off: 2h 45m 47s 709ms (55,2%) realtime, 1h 0m 0s 0ms (20,0%) uptime
  Screen on: 2h 14m 46s 221ms (44,8%) 20x, Interactive: 2h 14m 0s 0ms (44,6%)
  Discharge: 1182 mAh
  Screen off discharge: 125 mAh
  Screen on discharge: 1057 mAh
  Amount discharged (upper bound): 16
  Amount discharged while screen on: 15
  Amount discharged while screen off: 1

  Estimated power use (mAh):
    Capacity: 5798, Computed drain: 1170, actual drain: 1170
    Global
    screen: 500 apps: 400
    UID u0a486: 82.1 fg: 15.8 (36m 58s 933ms) bg: 0.926 (1m 42s 228ms) fgs: 15.3 (4h 27m 34s 477ms) cached: 0.00376 (529ms)
      screen=50.1 cpu=32.0 cpu:fg=15.7 audio=0.0569 (6s 404ms)
      (on battery, screen on) screen=50.1 cpu=31.3 cpu:fg=15.7
      (on battery, screen off/doze) cpu=0.681
    UID 1000: 10.0 fg: 1.0
      cpu=10.0
    UID 1001: 2.5
      cpu=2.5

  u0a486:
    Mobile network: 21,18MB received, 3,29MB sent (packets 1 received, 1 sent)
    Mobile radio active: 1h 1m 25s 234ms (22,8%) 87x @ 1 mspp
    Mobile radio AP wakeups: 74
    Wi-Fi network: 1,00KB received, 512B sent (packets 1 received, 1 sent)
    Something unknown: 1
  u0a1:
    Mobile radio AP wakeups: 2
"""

    @Test fun commonLines() {
        val s = Parser.parse(sample)
        assertEquals("2026-12-05-19-08-49", s.startClock)
        assertEquals(18_033_930L, s.onBatteryMs)
        assertEquals(9_947_709L, s.screenOffMs)
        assertEquals(8_086_221L, s.screenOnMs)
        assertEquals(1182.0, s.dischargeMah, 0.0)
        assertEquals(16, s.amountUpper)
        assertEquals(15, s.amountScreenOn)
        assertEquals(1, s.amountScreenOff)
        assertEquals(5798.0, s.capacityMah!!, 0.0)
        assertEquals(1170.0, s.computedDrainMah, 0.0)
    }

    @Test fun apps() {
        val apps = Parser.parse(sample).apps.associateBy { it.uid }
        val a = apps.getValue(10486)
        assertEquals(82.1, a.totalMah, 1e-9)
        assertEquals(81.4, a.onMah, 1e-9)
        assertEquals(0.681, a.offMah, 1e-9)
        assertEquals(setOf("screen", "cpu", "audio"), a.components.keys)
        assertEquals(2_218_933L, a.fgMs)
        assertEquals(529L, a.cachedMs)
        assertEquals((21.18 * 1024 * 1024).toLong(), a.mobileRx)
        assertEquals(1024L, a.wifiRx)
        assertEquals(512L, a.wifiTx)
        assertEquals(3_685_234L, a.radioMs)
        assertEquals(22.8, a.radioPercent!!, 1e-9)
        assertEquals(74L, a.wakeups)
        assertEquals(12.5, apps.getValue(SYSTEM_UID).totalMah, 1e-9)
        assertEquals(0.0, apps.getValue(SYSTEM_UID).onMah, 0.0)
        assertNull(apps.getValue(10001).fgMs)
    }

    @Test fun calculations() {
        val s = Parser.parse(sample)
        assertEquals(100, Calc.startLevel(90, 16))
        assertEquals(84 * 57.98 / (1057 / (8_086_221 / 3_600_000.0)), Calc.forecastHours(84, s)!!, 1e-9)
        assertNull(Calc.forecastHours(84, s.copy(screenOnDischargeMah = 49.0)))
        assertNull(Calc.forecastHours(84, s.copy(capacityMah = null)))
        assertEquals(16.0, Calc.convert(1182.0, Units.CHARGE, s), 1e-9)
    }

    @Test fun capacityAndCycles() {
        var h = History()
        listOf(5000L, 5200L, 5100L).forEachIndexed { i, cap ->
            val full = cap * 1000
            h = h.add(Snapshot(i * 10L, 90, full * 90 / 100, false, "s$i", 0))
            h = h.add(Snapshot(i * 10L + 1, 30, full * 30 / 100, false, "s$i", 60))
            h = h.add(Snapshot(i * 10L + 2, 80, full * 80 / 100, true, "s$i", 60))
        }
        assertEquals(5100.0, h.capacity()!!, 0.001)
        assertEquals(1.8, h.cycles, 1e-9)
    }

    @Test fun overallForecast() {
        val s = Parser.parse(sample)
        assertEquals(84 * 57.98 / (1182 / (18_033_930 / 3_600_000.0)), Calc.overallHours(84, s)!!, 1e-9)
        assertNull(Calc.overallHours(84, s.copy(onBatteryMs = 3_599_999)))
        assertNull(Calc.overallHours(84, s.copy(dischargeMah = 49.0)))
    }

    /** A little drain: the system still says 0%, the forecast works from mAh. */
    @Test fun forecastOfSmallDrain() {
        val s = Parser.parse(sample).copy(
            capacityMah = 5800.0, amountUpper = 0, amountScreenOn = 0, dischargeMah = 58.0,
            onBatteryMs = 2 * 3_600_000L, screenOnDischargeMah = 50.0, screenOnMs = 15 * 60_000L,
        )
        // 80% is 4640 mAh: at 29 mA 160 h, at 200 mA with the screen on 23.2 h.
        assertEquals(160.0, Calc.overallHours(80, s)!!, 1e-9)
        assertEquals(23.2, Calc.forecastHours(80, s)!!, 1e-9)
        assertNull(Calc.forecastHours(80, s.copy(screenOnMs = 15 * 60_000L - 1)))
    }

    @Test fun overallForecastAfterTopUp() {
        val s = Parser.parse(sample).copy(capacityMah = 5800.0, dischargeMah = 4350.0, onBatteryMs = (18 * 60 + 4) * 60_000L)
        assertEquals(19.27, Calc.overallHours(80, s)!!, 0.01)
    }

    @Test fun unallocatedOnRealDump() {
        val file = File("../fixtures/batterystats_charged.txt")
        assumeTrue("no real dump in fixtures/", file.exists())
        val s = Parser.parse(file.readText())
        for (unit in listOf(Units.SHARE, Units.CHARGE)) {
            val rest = Calc.unallocated(s, unit)
            val sum = (s.apps + rest).sumOf { Calc.convert(it.totalMah, unit, s) }
            assertEquals(if (unit == Units.SHARE) 100.0 else s.amountUpper.toDouble(), sum, 0.1)
            assertEquals(rest.totalMah, rest.components.values.sum(), 1e-6)
        }
        val rest = Calc.unallocated(s, Units.MAH)
        println("unallocated=${rest.totalMah} on=${rest.onMah} off=${rest.offMah} components=${rest.components}")
        println("globalRest=${s.globalRest}")
    }

    /** Values below are read by eye from the dump captured on the phone. */
    @Test fun realDump() {
        val file = File("../fixtures/batterystats_charged.txt")
        assumeTrue("no real dump in fixtures/", file.exists())
        val s = Parser.parse(file.readText())
        assertEquals("2026-12-05-19-08-49", s.startClock)
        assertEquals(20_380_887L, s.onBatteryMs)
        assertEquals(9_747_026L, s.screenOnMs)
        assertEquals(10_633_861L, s.screenOffMs)
        assertEquals(1384.0, s.dischargeMah, 0.0)
        assertEquals(1237.0, s.screenOnDischargeMah, 0.0)
        assertEquals(147.0, s.screenOffDischargeMah, 0.0)
        assertEquals(20, s.amountUpper)
        assertEquals(19, s.amountScreenOn)
        assertEquals(1, s.amountScreenOff)
        assertEquals(5798.0, s.capacityMah!!, 0.0)
        assertEquals(1384.0, s.computedDrainMah, 0.0)

        val apps = s.apps.associateBy { it.uid }
        val a = apps.getValue(10486)
        assertEquals(89.0, a.totalMah, 1e-9)
        assertEquals(2_433_632L, a.fgMs)
        assertEquals(setOf("screen", "cpu", "audio", "sensors", "wakelock"), a.components.keys)
        assertEquals(53.8, a.components.getValue("screen"), 1e-9)
        // The screen on/off split must add up to the total, within dumpsys rounding.
        s.apps.filter { it.totalMah > 5 }.forEach {
            assertEquals("uid ${it.uid}", it.components.values.sum(), it.onMah + it.offMah, it.totalMah * 0.03)
        }
        assertTrue(apps.containsKey(SYSTEM_UID))
        assertTrue(s.apps.any { it.mobileRx != null })
        assertTrue(s.apps.any { it.wifiRx != null })
        assertTrue(s.apps.any { it.radioMs != null && it.wakeups != null })

        val top = s.apps.sortedByDescending { it.totalMah }.take(5)
        top.forEach { println("uid=${it.uid} total=${it.totalMah} on=${it.onMah} off=${it.offMah} rx=${it.mobileRx} wifi=${it.wifiRx}") }
        println("apps=${s.apps.size} sum=${s.apps.sumOf { it.totalMah }}")
    }
}
