package com.h_ide4pda.unplugged

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityTest {
    private val dump = """
Statistics since last charge:
  Start clock time: 2026-12-05-19-08-49
  Time on battery: 5h 0m 33s 930ms (100,0%) realtime, 3h 1m 2s 5ms (60,2%) uptime
  Discharge: 100 mAh

  Estimated power use (mAh):
    Capacity: 5798, Computed drain: 1170, actual drain: 1170
    UID u0a486: 82.1 fg: 15.8 (36m 58s 933ms)
      cpu=32.0
    UID 1000: 10.0
      cpu=10.0

  1000:
    Mobile radio active: 9m 18s 113ms (3,1%) 104x @ 27.3 mspp
    Wake lock NetworkStats: 1m 37s 892ms partial (959 times) max=157 actual=108280, 1m 48s 280ms background partial (959 times) max=157 realtime
    Wake lock *job*r/android/X: 30ms partial (1 times) max=166 actual=166
    Wake lock AudioMix realtime
    Wake lock Window:UDfinger: 3s 197ms draw (46 times) realtime
    Sensor GPS: 23s 268ms realtime (0 times), 23s 268ms background (0 times)
  1001:
    Wake lock RILJ: 2s 0ms partial (5 times) max=1 actual=1
  u0a486:
    Mobile radio active: 1h 15m 18s 484ms (27,2%) 242x @ 59.4 mspp
    Bluetooth Scan (total blamed realtime): 1h 0m 0s 0ms  (1 times) (currently running)
    Bluetooth Scan (total actual realtime): 3h 48m 17s 482ms  (162 times) (currently running)
    Bluetooth Scan (background realtime): 1h 44m 0s 0ms  (162 times) (currently running in background)
    Wake lock telegram:notification_delay_lock: 1h 30m 0s 0ms partial (3 times) max=1 actual=1
    Wake lock NotificationManagerService:post:uz.unnarsx.cherrygram: 1m 0s 0ms partial (28 times) max=1 actual=1
    Wake lock Other: 1d 1h 0m 0s 0ms partial (1 times) max=1 actual=1
    Sensor GPS: 21m 0s 0ms realtime (3 times), 1m background (1 times)
      Wakeup alarm *walarm*:com.x/.Y: 4 times
      Wakeup alarm *walarm*:JS idleness: 3 times
      Wakeup alarm *walarm*:zero: 0 times
  u0a1:
    Mobile radio AP wakeups: 2
"""

    private val apps by lazy { Parser.parse(dump).apps.associateBy { it.uid } }

    @Test fun radioTimeAndCount() {
        val a = apps.getValue(10486)
        assertEquals(4_518_484L, a.radioMs)
        assertEquals(242L, a.radioCount)
    }

    @Test fun bluetoothTotalAndBackground() {
        val a = apps.getValue(10486)
        assertEquals(3 * 3_600_000L + 48 * 60_000L + 17_482L, a.btScanMs)
        assertEquals(104 * 60_000L, a.btScanBgMs)
        assertNull(apps.getValue(SYSTEM_UID).btScanMs)
    }

    @Test fun wakelocksSumPartialOnlyAndTopNames() {
        val a = apps.getValue(10486)
        val day = 86_400_000L
        assertEquals(day + 3_600_000L + 90 * 60_000L + 60_000L, a.wakelockMs)
        assertEquals(listOf("Other", "telegram:notification_delay_lock"), Activity.topWakelocks(a).map { it.first }.take(2))
        assertEquals(3, Activity.topWakelocks(a, 5).size)
        // 1000 and 1001 both fold into the system row; draw and empty lines are ignored.
        assertEquals(97_892L + 30L + 2_000L, apps.getValue(SYSTEM_UID).wakelockMs)
    }

    @Test fun gpsAndAlarms() {
        assertEquals(21 * 60_000L, apps.getValue(10486).gpsMs)
        assertEquals(23_268L, apps.getValue(SYSTEM_UID).gpsMs)
        assertEquals(7L, apps.getValue(10486).alarmWakeups)
        assertNull(apps.getValue(SYSTEM_UID).alarmWakeups)
    }

    @Test fun systemUidsMerge() {
        val s = apps.getValue(SYSTEM_UID)
        assertEquals(104L, s.radioCount)
        assertEquals(9 * 60_000L + 18_113L, s.radioMs)
    }

    @Test fun snapshotSubtraction() {
        val before = AppUsage(
            10486, radioMs = 1_000_000, radioCount = 40, btScanMs = 600_000, btScanBgMs = 100_000, gpsMs = 60_000,
            wakelockMs = 100_000, wakelockTop = mapOf("a" to 100_000L), alarmWakeups = 2,
        )
        val now = apps.getValue(10486)
        val diff = stats(listOf(now)).minus(stats(listOf(before))).apps.single()
        assertEquals(4_518_484L - 1_000_000L, diff.radioMs)
        assertEquals(202L, diff.radioCount)
        assertEquals(now.btScanMs!! - 600_000L, diff.btScanMs)
        assertEquals(now.btScanBgMs!! - 100_000L, diff.btScanBgMs)
        assertEquals(21 * 60_000L - 60_000L, diff.gpsMs)
        assertEquals(now.wakelockMs!! - 100_000L, diff.wakelockMs)
        assertEquals(5L, diff.alarmWakeups)
        // A name the snapshot did not have counts from zero; "a" is not in the current dump.
        assertTrue("Other" in diff.wakelockTop)
        assertNull(stats(listOf(now.copy(gpsMs = null))).minus(stats(listOf(before))).apps.single().gpsMs)
    }

    @Test fun snapshotJsonRoundTrip() {
        val a = apps.getValue(10486)
        val back = StatsJson.fromJson(JSONObject(StatsJson.toJson(stats(listOf(a))).toString())).apps.single()
        assertEquals(a.radioCount, back.radioCount)
        assertEquals(a.btScanMs, back.btScanMs)
        assertEquals(a.btScanBgMs, back.btScanBgMs)
        assertEquals(a.gpsMs, back.gpsMs)
        assertEquals(a.wakelockMs, back.wakelockMs)
        assertEquals(a.wakelockTop, back.wakelockTop)
        assertEquals(a.alarmWakeups, back.alarmWakeups)
    }

    private fun dump(radio: String) = """
Statistics since last charge:
  Start clock time: 2026-12-13-18-02-59
  Time on battery: 5h 0m 33s 930ms (100,0%) realtime, 3h 1m 2s 5ms (60,2%) uptime
  Discharge: 100 mAh

  Estimated power use (mAh):
    Capacity: 5798, Computed drain: 1170, actual drain: 1170
    UID u0a486: 82.1 fg: 15.8 (36m 58s 933ms)
      cpu=32.0

  u0a486:
    Mobile radio active: $radio
    Wake lock telegram:audio_record_lock: 31s 476ms full (3 times) realtime
    Wake lock WindowManager/displayId:0: 4m 4s 838ms full (26 times)
    Wake lock GCoreFlp realtime
"""

    @Test fun realCherrygramLines() {
        val before = Parser.parse(dump("1h 15m 18s 484ms (27,2%) 242x @ 59.4 mspp"))
        val now = Parser.parse(dump("1h 15m 24s 312ms (26,4%) 245x @ 59.0 mspp"))
        val d = now.minus(before).apps.single { it.uid == 10486 }
        assertEquals(5_828L, d.radioMs)
        assertEquals(3L, d.radioCount)
        // "full" wake locks are not partial ones, and a line without time is skipped.
        assertNull(now.apps.single { it.uid == 10486 }.wakelockMs)
    }

    @Test fun snapshotWithoutActivityFieldsHidesCounts() {
        val now = Parser.parse(dump("1h 15m 24s 312ms (26,4%) 245x @ 59.0 mspp"))
        val oldSnapshot = Parser.parse(dump("1h 15m 18s 484ms (27,2%) 242x @ 59.4 mspp")).let {
            it.copy(hasActivity = false, apps = it.apps.map { a -> a.copy(radioCount = null) })
        }
        val d = now.minus(oldSnapshot).apps.single { it.uid == 10486 }
        assertEquals(5_828L, d.radioMs)
        assertNull(d.radioCount)
        assertNull(d.wakelockMs)
        assertNull(d.alarmWakeups)
    }

    @Test fun storedSnapshotMarker() {
        val s = Parser.parse(dump("1h 15m 18s 484ms (27,2%) 242x @ 59.4 mspp"))
        assertTrue(StatsJson.fromJson(StatsJson.toJson(s)).hasActivity)
        val json = StatsJson.toJson(s)
        json.remove("act")
        assertTrue("0.1.13 snapshot has the radio count", StatsJson.fromJson(json).hasActivity)
        val old = StatsJson.toJson(s.copy(hasActivity = false, apps = s.apps.map { it.copy(radioCount = null, wakelockMs = null) }))
        old.remove("act")
        assertTrue("0.1.12 snapshot has none", !StatsJson.fromJson(old).hasActivity)
    }

    @Test fun sortHidesZerosAndOrders() {
        val list = listOf(
            AppUsage(1, radioMs = 100, btScanMs = 5),
            AppUsage(2, radioMs = 0, wakelockMs = 9),
            AppUsage(3, radioMs = 300),
            AppUsage(4),
        )
        assertEquals(listOf(3, 1), Activity.sorted(list, AppSort.RADIO) { it }.map { it.uid })
        assertEquals(listOf(2), Activity.sorted(list, AppSort.WAKE) { it }.map { it.uid })
        assertEquals(listOf(1), Activity.sorted(list, AppSort.BLUETOOTH) { it }.map { it.uid })
        assertEquals(listOf(3, 1), Activity.topRadio(list, { it }, 3).map { it.uid })
        assertEquals(listOf(3), Activity.topRadio(list, { it }, 1).map { it.uid })
    }

    private fun stats(apps: List<AppUsage>) = Stats(
        startClock = "x", onBatteryMs = 1, screenOnMs = 0, screenOffMs = 0, dischargeMah = 0.0,
        screenOnDischargeMah = 0.0, screenOffDischargeMah = 0.0, amountUpper = 0, amountScreenOn = 0,
        amountScreenOff = 0, capacityMah = null, computedDrainMah = 0.0, apps = apps,
    )
}
