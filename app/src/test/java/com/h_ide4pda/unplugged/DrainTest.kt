package com.h_ide4pda.unplugged

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrainTest {
    private val min = 60_000L

    private val dump = """
        |  Start clock time: 2026-12-01-10-00-00
        |  Time on battery: 1h 0m 0s 0ms (100.0%) realtime
        |  Estimated power use (mAh):
        |    UID 1000: 10 bg: 10
        |      cpu=8 cpu:bg=8 wakelock=2
        |      (on battery, screen on) cpu=6
        |      (on battery, screen off/doze) cpu=2 wakelock=2
        |    UID 0: 4 bg: 4
        |      cpu=4
        |    UID u0a143: 5 fg: 1m 0s 0ms cpu=5
        |
        |  1000:
        |    Proc android.hardware.graphics.composer@3.4-service:
        |      CPU: 22m 28s 710ms usr + 1h 16m 25s 630ms krn ; 0ms fg
        |    Proc system:
        |      CPU: 5s 0ms usr + 500ms krn ; 0ms fg
        |  0:
        |    Proc kworker/1:18-events:
        |      CPU: 0ms usr + 30ms krn ; 0ms fg
        |  u0a143:
        |    Proc com.app:
        |      CPU: 1s 0ms usr + 0ms krn ; 0ms fg
        """.trimMargin()

    @Test fun procCpuLines() {
        assertEquals(1_348_710L + 4_585_630L, Parser.procCpuMs("CPU: 22m 28s 710ms usr + 1h 16m 25s 630ms krn ; 0ms fg"))
        assertEquals(5_500L, Parser.procCpuMs("      CPU: 5s 0ms usr + 500ms krn ; 0ms fg"))
        assertEquals(86_400_000L + 30L, Parser.procCpuMs("CPU: 1d 0ms usr + 30ms krn ; 0ms fg"))
        assertNull(Parser.procCpuMs("Proc system:"))
    }

    @Test fun systemUidsAndProcesses() {
        val s = Parser.parse(dump)
        assertEquals(mapOf(1000 to 10.0, 0 to 4.0), s.systemUids)
        assertEquals(mapOf(1000 to 8.0, 0 to 4.0), s.systemCpu)
        assertEquals(
            listOf(
                Proc(1000, "android.hardware.graphics.composer@3.4-service", 5_934_340),
                Proc(1000, "system", 5_500),
                Proc(0, "kworker/1:18-events", 30),
            ),
            s.procs,
        )
        val system = s.apps.first { it.uid == SYSTEM_UID }
        assertEquals(6.0, system.componentsOn["cpu"]!!, 0.001)
        assertEquals(2.0, system.componentsOff["wakelock"]!!, 0.001)
    }

    @Test fun processShareOfUidCpu() {
        val rows = SystemProcs.top(Parser.parse(dump))
        assertEquals("android.hardware.graphics.composer@3.4-service", rows.first().name)
        assertEquals(8.0 * 5_934_340 / 5_939_840, rows[0].mah!!, 1e-6)
        assertEquals(8.0 * 5_500 / 5_939_840, rows[1].mah!!, 1e-6)
        assertEquals(4.0, rows[2].mah!!, 1e-6)
        assertNull(SystemProcs.share(null, 10, 20))
        assertEquals(3.0, SystemProcs.share(6.0, 10, 20)!!, 1e-9)
    }

    @Test fun procsCountFromTheSnapshot() {
        val before = Parser.parse(dump)
        val after = before.copy(procs = before.procs.map { if (it.name == "system") it.copy(cpuMs = it.cpuMs + 60_000) else it })
        assertEquals(listOf(Proc(1000, "system", 60_000)), after.minus(before).procs)
        assertEquals(before, StatsJson.fromJson(JSONObject(StatsJson.toJson(before).toString())))
    }

    private fun ev(tMin: Long, level: Int, counter: Long, screen: Boolean, net: Int, battery: Boolean = true) =
        TimelineEvent(tMin * min, level, counter, screen, net, battery)

    @Test fun drainByScreenAndNetwork() {
        val events = listOf(
            ev(0, 80, 4_000_000, false, NET_WIFI),
            ev(30, 79, 3_900_000, true, NET_WIFI),
            ev(60, 76, 3_600_000, true, NET_MOBILE),
            ev(90, 75, 3_500_000, true, NET_MOBILE, battery = false),
            ev(120, 90, 4_200_000, false, NET_WIFI),
            ev(150, 89, 4_150_000, false, NET_WIFI),
        )
        val c = Timeline.byCondition(events)
        assertEquals(Spend(60 * min, 150.0, 2.0), c[Condition(false, NET_WIFI)])
        assertEquals(Spend(30 * min, 300.0, 3.0), c[Condition(true, NET_WIFI)])
        assertEquals(Spend(30 * min, 100.0, 1.0), c[Condition(true, NET_MOBILE)])
        assertEquals(3, c.size)
        assertEquals(2.0, c.getValue(Condition(false, NET_WIFI)).percentPerHour, 1e-9)
    }

    @Test fun appDrainIsInterpolated() {
        val events = listOf(
            ev(0, 80, 4_000_000, true, NET_WIFI),
            ev(60, 74, 3_400_000, true, NET_WIFI),
            ev(120, 71, 3_100_000, true, NET_WIFI),
        )
        val spend = Timeline.forApps(events, mapOf("a" to listOf(10 * min to 40 * min), "b" to listOf(50 * min to 70 * min)))
        assertEquals(30 * min, spend.getValue("a").ms)
        assertEquals(300.0, spend.getValue("a").mah, 1e-6)
        assertEquals(3.0, spend.getValue("a").percent, 1e-6)
        assertEquals(150.0, spend.getValue("b").mah, 1e-6)
    }

    @Test fun screenStateComesFromTheSystemEvents() {
        fun e(m: Long, uah: Long, on: Boolean) = TimelineEvent(m * 60_000, 80, uah, on, NET_WIFI)
        // The service saw the screen off 12 minutes late and never saw the dark stretch at all.
        val recorded = listOf(e(0, 1_000_000, true), e(30, 970_000, true), e(60, 940_000, true))
        val usage = listOf(
            UsageEvent(18 * 60_000L, Timeline.SCREEN_OFF, ""),
            UsageEvent(40 * 60_000L, Timeline.SCREEN_ON, ""),
        )
        val rows = Timeline.byCondition(Timeline.withScreen(recorded, usage))
        val on = rows.getValue(Condition(true, NET_WIFI))
        val off = rows.getValue(Condition(false, NET_WIFI))
        org.junit.Assert.assertEquals(38 * 60_000L, on.ms)
        org.junit.Assert.assertEquals(22 * 60_000L, off.ms)
        org.junit.Assert.assertEquals(60.0, on.mah + off.mah, 0.01)
        org.junit.Assert.assertEquals(recorded, Timeline.withScreen(recorded, emptyList()))
    }

    @Test fun screenTimeByEvents() {
        val usage = listOf(
            UsageEvent(0, Timeline.SCREEN_ON, ""), UsageEvent(30 * 60_000L, Timeline.SCREEN_OFF, ""),
            UsageEvent(40 * 60_000L, Timeline.SCREEN_ON, ""),
        )
        org.junit.Assert.assertEquals(40 * 60_000L to 10 * 60_000L, Timeline.screenTime(usage, 10 * 60_000L, 60 * 60_000L))
    }

    @Test fun mixedStretchIsSharedByCurrent() {
        fun e(m: Long, uah: Long) = TimelineEvent(m * 60_000, 80, uah, true, NET_WIFI)
        val usage = listOf(UsageEvent(30 * 60_000L, Timeline.SCREEN_OFF, ""))
        val recorded = listOf(e(0, 1_000_000), e(60, 900_000))
        val rows = Timeline.byCondition(Timeline.withScreen(recorded, usage, 400.0, 100.0))
        org.junit.Assert.assertEquals(80.0, rows.getValue(Condition(true, NET_WIFI)).mah, 0.01)
        org.junit.Assert.assertEquals(20.0, rows.getValue(Condition(false, NET_WIFI)).mah, 0.01)
        org.junit.Assert.assertEquals(1, Timeline.mixed(recorded, usage))
        // A measurement right after the change: the charge is the measured one.
        val late = listOf(UsageEvent(60 * 60_000L - 5_000, Timeline.SCREEN_OFF, ""))
        val measured = Timeline.byCondition(Timeline.withScreen(recorded, late, 400.0, 100.0))
        org.junit.Assert.assertEquals(100.0, measured.getValue(Condition(true, NET_WIFI)).mah, 0.01)
        org.junit.Assert.assertEquals(0.0, measured.getValue(Condition(false, NET_WIFI)).mah, 0.01)
    }

    @Test fun startReportSaysWhatBecomesOfTheSession() {
        val stats = Stats(
            startClock = "2026-12-13-18-02-59", onBatteryMs = 10, screenOnMs = 0, screenOffMs = 0, dischargeMah = 1.0,
            screenOnDischargeMah = 0.0, screenOffDischargeMah = 0.0, amountUpper = 0, amountScreenOn = 0,
            amountScreenOff = 0, capacityMah = null, computedDrainMah = 0.0, apps = emptyList(),
        )
        val state = SessionState(active = Active(SessionSnap(stats, 1, 80, null, 0)))
        org.junit.Assert.assertTrue(startReport(state, stats).single().endsWith(": kept"))
        org.junit.Assert.assertTrue("reset" in startReport(state, stats.copy(onBatteryMs = 5)).single())
        org.junit.Assert.assertTrue(startReport(SessionState(), stats).single().startsWith("no session"))
    }

    @Test fun foregroundIntervals() {
        val usage = listOf(
            UsageEvent(0, Timeline.RESUMED, "A"),
            UsageEvent(10 * min, Timeline.RESUMED, "B"),
            UsageEvent(20 * min, Timeline.PAUSED, "B"),
            UsageEvent(25 * min, Timeline.RESUMED, "A"),
            UsageEvent(30 * min, Timeline.SCREEN_OFF, ""),
        )
        val open = Timeline.foreground(usage, 5 * min, 60 * min)
        assertEquals(listOf(5 * min to 10 * min, 25 * min to 30 * min), open["A"])
        assertEquals(listOf(10 * min to 20 * min), open["B"])
    }

    @Test fun windowStartsAtTheSession() {
        val all = listOf(ev(0, 80, 4_000_000, false, NET_WIFI), ev(60, 74, 3_400_000, true, NET_WIFI))
        val w = Timeline.window(all, 30 * min, ev(90, 72, 3_100_000, true, NET_MOBILE))
        assertEquals(3, w.size)
        assertEquals(30 * min, w.first().t)
        assertEquals(3_700_000L, w.first().counterUah)
        val line = Timeline.line(w.last())
        assertEquals(w.last(), Timeline.parse(line))
        assertTrue(Timeline.parse("garbage") == null)
    }
}
