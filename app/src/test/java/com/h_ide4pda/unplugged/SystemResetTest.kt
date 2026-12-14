package com.h_ide4pda.unplugged

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SystemResetTest {
    private fun stats(start: String, onBattery: Long = 10_000_000, mah: Double = 400.0) = Stats(
        startClock = start, onBatteryMs = onBattery, screenOnMs = 0, screenOffMs = 0, dischargeMah = mah,
        screenOnDischargeMah = 0.0, screenOffDischargeMah = 0.0, amountUpper = 0, amountScreenOn = 0,
        amountScreenOff = 0, capacityMah = null, computedDrainMah = 0.0, apps = emptyList(),
    )

    private val old = "2026-12-13-18-02-59"
    private val shifted = "2026-12-13-18-03-50"

    private fun <T> zone(id: String, block: () -> T): T {
        val old = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(id))
        try {
            return block()
        } finally {
            TimeZone.setDefault(old)
        }
    }

    /** Dubai to Poland: the system prints the same moment three hours earlier. */
    @Test fun anotherTimeZoneIsNotAReset() {
        val (stored, history) = zone("GMT+04:00") {
            val state = SessionState(active = Active(SessionSnap(stats("2026-12-25-12-00-00"), 1L, 80, null, 0), 1L, 80))
            StatsJson.stateToJson(state).toString() to
                History().add(Snapshot(1, 70, 1, false, clockMs("2026-12-25-12-00-00").toString(), 10))
        }
        zone("GMT+01:00") {
            val raw = stats("2026-12-25-09-00-00", 12_000_000, 450.0)
            val state = StatsJson.stateFromJson(JSONObject(stored))
            assertNull(resetReason(state.active!!.snap.stats, raw))
            assertEquals(state to emptyList<String>(), state.check(raw))
            val next = history.add(Snapshot(2, 69, 1, false, startEpoch(raw).toString(), 11))
            assertEquals(1, next.sessionMax.size)
            // A shift of 51 s and counters going back, in the new zone.
            assertNotNull(state.validFor(stats("2026-12-25-09-00-51", 12_000_000, 450.0)).active)
            assertNull(state.validFor(stats("2026-12-25-09-00-00", 9_000_000, 450.0)).active)
        }
    }

    /** A snapshot and history keys of an earlier version, converted in the zone of the first read. */
    @Test fun oldStringsBecomeEpoch() = zone("GMT+04:00") {
        val json = StatsJson.toJson(stats(old))
        json.remove("startEpoch")
        assertEquals(clockMs(old), StatsJson.fromJson(json).startEpochMs)
        val history = History(listOf(Snapshot(1, 70, 1, false, old, 10)), mapOf(old to 10), 1).withEpochKeys()
        assertEquals(mapOf(clockMs(old).toString() to 10), history.sessionMax)
        assertEquals(clockMs(old).toString(), history.snapshots.single().session)
        assertEquals(history, history.withEpochKeys())
    }

    private fun state() = SessionState(
        active = Active(SessionSnap(stats(old), 1L, 80, null, 0), 1L, 80),
        pending = SessionSnap(stats(old), 2L, 80, ChargeSource.PC, 10),
    )

    @Test fun clockShiftWithGrowingCountersKeepsTheSnapshot() {
        val (s, logs) = state().check(stats(shifted, 12_000_000, 450.0))
        assertEquals(shifted, s.active!!.snap.stats.startClock)
        assertEquals(shifted, s.pending!!.stats.startClock)
        assertEquals(80, s.active!!.startLevel)
        assertEquals(2, logs.size)
        // Nothing to do or to log the next time.
        assertEquals(s to emptyList<String>(), s.check(stats(shifted, 13_000_000, 460.0)))
    }

    @Test fun countersGoingBackAreAReset() {
        for (raw in listOf(stats(old, 9_000_000, 450.0), stats(shifted, 12_000_000, 399.0))) {
            val (s, logs) = state().check(raw)
            assertNull(s.active)
            assertNull(s.pending)
            assertTrue(logs.all { "removed" in it })
        }
    }

    @Test fun clockShiftOverAnHourIsAReset() {
        assertNull(resetReason(stats(old), stats("2026-12-13-19-02-59")))
        assertNotNull(resetReason(stats(old), stats("2026-12-13-19-03-00")))
        assertNull(state().validFor(stats("2026-12-14-08-00-00", 12_000_000, 450.0)).active)
    }

    @Test fun historyKeepsOneSessionAcrossAShift() {
        fun snap(time: Long, session: String, amount: Int) = Snapshot(time, 70, 1, false, session, amount)
        val old = sessionKey(old)
        val shifted = sessionKey(shifted)
        val h = History().add(snap(1, old, 10)).add(snap(2, shifted, 12))
        assertEquals(mapOf(shifted to 12), h.sessionMax)
        assertEquals(listOf(shifted, shifted), h.snapshots.map { it.session })
        assertEquals(1L, h.currentStart())
        // A counter going back is a new session even within the hour.
        assertEquals(2, History().add(snap(1, old, 10)).add(snap(2, shifted, 1)).sessionMax.size)
    }
}
