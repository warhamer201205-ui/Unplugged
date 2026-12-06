package com.h_ide4pda.unplugged

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTest {
    private fun app(uid: Int, total: Double, on: Double, off: Double, rx: Long? = null) =
        AppUsage(
            uid, total, on, off, mapOf("cpu" to total), fgMs = 1000L * total.toLong(), mobileRx = rx,
            radioMs = 600_000, radioPercent = 10.0, wakeups = 10,
        )

    private fun stats(
        start: String = "2026-12-05-19-08-49",
        onBattery: Long = 10 * 3_600_000L,
        upper: Int = 40,
        apps: List<AppUsage> = listOf(app(10001, 100.0, 90.0, 10.0, rx = 5000), app(1, 50.0, 40.0, 10.0)),
    ) = Stats(
        startClock = start, onBatteryMs = onBattery, screenOnMs = 4 * 3_600_000L, screenOffMs = 6 * 3_600_000L,
        dischargeMah = 400.0, screenOnDischargeMah = 300.0, screenOffDischargeMah = 100.0,
        amountUpper = upper, amountScreenOn = 30, amountScreenOff = 10, capacityMah = 5800.0,
        computedDrainMah = 380.0, apps = apps, globalRest = mapOf("cpu" to 5.0),
    )

    // Decision

    @Test fun gridWithBigGainIsApplied() {
        assertEquals(Decision.AUTO, decide(ChargeSource.GRID, 20))
        assertEquals(Decision.AUTO, decide(ChargeSource.GRID, 55))
    }

    @Test fun smallGainOrPcAsks() {
        assertEquals(Decision.ASK, decide(ChargeSource.GRID, 19))
        assertEquals(Decision.ASK, decide(ChargeSource.PC, 20))
        assertEquals(Decision.ASK, decide(ChargeSource.PC, 60))
    }

    @Test fun sources() {
        assertEquals(ChargeSource.PC, sourceOf(2))
        assertEquals(ChargeSource.GRID, sourceOf(1))
        assertEquals(ChargeSource.GRID, sourceOf(4))
        assertEquals(ChargeSource.GRID, sourceOf(8))
    }

    @Test fun limitReachedByStatusOrLevel() {
        assertTrue(limitReached(true, STATUS_FULL, 78, 80))
        assertTrue(limitReached(true, 2, 80, 80))
        assertTrue(limitReached(true, 2, 93, 90))
        assertFalse(limitReached(true, 2, 79, 80))
        assertFalse(limitReached(false, STATUS_FULL, 100, 80))
        assertFalse(limitReached(false, 3, 85, 80))
    }

    // Subtraction

    @Test fun subtractsSnapshot() {
        val snap = stats(onBattery = 6 * 3_600_000L, upper = 25, apps = listOf(app(10001, 60.0, 50.0, 10.0, rx = 2000)))
        val now = stats(
            onBattery = 7 * 3_600_000L,
            apps = listOf(app(10001, 100.0, 90.0, 10.0, rx = 5000), app(10002, 7.0, 7.0, 0.0), app(1, 50.0, 40.0, 10.0)),
        )
        val s = now.minus(snap)
        assertEquals(3_600_000L, s.onBatteryMs)
        assertEquals(15, s.amountUpper)
        assertEquals(0.0, s.dischargeMah, 0.0)
        val byUid = s.apps.associateBy { it.uid }
        assertEquals(40.0, byUid.getValue(10001).totalMah, 1e-9)
        assertEquals(40.0, byUid.getValue(10001).onMah, 1e-9)
        assertEquals(0.0, byUid.getValue(10001).offMah, 1e-9)
        assertEquals(3000L, byUid.getValue(10001).mobileRx)
        assertEquals(40.0, byUid.getValue(10001).components.getValue("cpu"), 1e-9)
        // A UID missing from the snapshot counts from zero.
        assertEquals(7.0, byUid.getValue(10002).totalMah, 1e-9)
        assertEquals(50.0, byUid.getValue(1).totalMah, 1e-9)
        // Share of time is recounted against the new session length.
        assertEquals(0.0, byUid.getValue(10001).radioMs!!.toDouble(), 0.0)
    }

    @Test fun negativeValuesBecomeZero() {
        val big = stats(onBattery = 20 * 3_600_000L, upper = 60, apps = listOf(app(10001, 500.0, 400.0, 100.0, rx = 9000)))
        val s = stats().minus(big)
        assertEquals(0L, s.onBatteryMs)
        assertEquals(0, s.amountUpper)
        assertEquals(0.0, s.apps.first { it.uid == 10001 }.totalMah, 0.0)
        assertEquals(0L, s.apps.first { it.uid == 10001 }.mobileRx)
        assertNull(s.apps.first { it.uid == 10001 }.radioPercent)
    }

    @Test fun shownSession() {
        val snap = SessionSnap(stats(onBattery = 6 * 3_600_000L, upper = 25), 1_000_000L, 80, ChargeSource.GRID, 30)
        val state = SessionState(active = Active(snap, startedAtMs = 5_000_000L, startLevel = 79))
        val s = state.shown(stats(onBattery = 7 * 3_600_000L))
        assertEquals(79, s.startLevel)
        assertEquals(clockString(5_000_000L), s.startClock)
        assertEquals(3_600_000L, s.onBatteryMs)
        // Until the cable is pulled, the moment the limit was reached is shown.
        val waiting = SessionState(active = Active(snap)).shown(stats())
        assertEquals(80, waiting.startLevel)
        assertEquals(clockString(1_000_000L), waiting.startClock)
        assertEquals(stats(), SessionState().shown(stats()))
    }

    // Reset by the system

    @Test fun resetOfStartClockDropsSnapshots() {
        val snap = SessionSnap(stats(), 1L, 80, ChargeSource.PC, 12)
        val state = SessionState(active = Active(snap), pending = snap)
        val same = state.validFor(stats())
        assertEquals(state, same)
        val reset = state.validFor(stats(start = "2026-12-07-08-00-00"))
        assertNull(reset.active)
        assertNull(reset.pending)
    }

    // Connection flow

    @Test fun newConnectionDropsOldQuestion() {
        val snap = SessionSnap(stats(), 1L, 80, ChargeSource.PC, 12)
        val state = SessionState(pending = snap, charge = ChargeState(connected = false))
        val connected = state.connect(40, ChargeSource.GRID)
        assertNull(connected.pending)
        assertEquals(40, connected.charge.connectLevel)
        assertFalse(connected.charge.limitReached)
    }

    @Test fun yesBeforeUnplugWaitsForUnplug() {
        val snap = SessionSnap(stats(), 1_000L, 80, ChargeSource.GRID, 30)
        val connected = SessionState(pending = snap).connect(50, ChargeSource.GRID).copy(pending = snap)
        val applied = connected.applyPending()
        assertNull(applied.pending)
        assertNull(applied.active!!.startedAtMs)
        val unplugged = applied.disconnect(9_000L, 80)
        assertEquals(9_000L, unplugged.active!!.startedAtMs)
        assertEquals(80, unplugged.active!!.startLevel)
    }

    @Test fun yesAfterUnplugUsesTheUnplugMoment() {
        val snap = SessionSnap(stats(), 1_000L, 80, ChargeSource.PC, 12)
        val state = SessionState().connect(68, ChargeSource.PC).copy(pending = snap).disconnect(9_000L, 79)
        assertEquals(snap, state.pending)
        val applied = state.applyPending()
        assertEquals(9_000L, applied.active!!.startedAtMs)
        assertEquals(79, applied.active!!.startLevel)
    }

    // Storage

    @Test fun jsonRoundTrip() {
        val snap = SessionSnap(stats(), 1_000L, 80, ChargeSource.PC, 12)
        val state = SessionState(
            active = Active(snap, 5_000L, 79),
            pending = snap.copy(source = null),
            charge = ChargeState(true, 55, ChargeSource.GRID, true, 7L, 78),
        )
        val back = StatsJson.stateFromJson(JSONObject(StatsJson.stateToJson(state).toString()))
        assertEquals(state, back)
        assertEquals(SessionState(), StatsJson.stateFromJson(JSONObject(StatsJson.stateToJson(SessionState()).toString())))
    }
}
