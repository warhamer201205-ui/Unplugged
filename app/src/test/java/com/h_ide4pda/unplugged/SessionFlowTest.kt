package com.h_ide4pda.unplugged

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** The 13 Dec case: mains, 22→80%, limit 80 from the system, cable pulled at 80%. */
class SessionFlowTest {
    private val min = 60_000L
    private val t0 = 1_797_000_000_000L
    private val limit = ChargeLimit(80, LimitSource.SYSTEM)

    private fun stats() = Parser.parse(
        """
        |  Start clock time: 2026-12-11-03-11-00
        |  Time on battery: 54h 0m 0s 0ms (100.0%) realtime
        """.trimMargin(),
    )

    private fun event(s: SessionState, level: Int, plug: Int, status: Int, t: Long, canRead: Boolean = true) =
        SessionFlow.onBattery(s, BatteryNow(level, plug, status), limit, t, canRead)

    /** What the service does after a restart: only session.json survives. */
    private fun restart(s: SessionState) = StatsJson.stateFromJson(JSONObject(StatsJson.stateToJson(s).toString()))

    private fun connectedAt80(): Pair<SessionState, SnapshotRequest> {
        val connected = event(SessionState(), 22, 1, 2, t0).state
        assertTrue(connected.charge.connected)
        assertEquals(22, connected.charge.connectLevel)
        val reached = event(connected, 80, 1, 4, t0 + 90 * min)
        assertNotNull(reached.request)
        return reached.state to reached.request!!
    }

    @Test fun mainsToTheSystemLimitStartsAtUnplug() {
        val (atLimit, request) = connectedAt80()
        assertEquals(SnapshotRequest(80, ChargeSource.GRID, 58, false), request)
        // Not handled before the snapshot exists.
        assertTrue(atLimit.charge.reached)
        assertFalse(atLimit.charge.limitReached)
        assertFalse(atLimit.charge.decided)

        val saved = SessionFlow.onSnapshot(atLimit, request, stats(), t0 + 91 * min)
        assertNotNull(saved.state.active)
        assertTrue(saved.state.charge.decided)
        assertTrue(saved.state.charge.limitReached)
        assertNull(saved.ask)

        val unplugAt = t0 + 100 * min
        val out = event(saved.state, 80, 0, 3, unplugAt).state
        assertEquals(unplugAt, out.active!!.startedAtMs)
        val shown = out.shown(stats())
        assertEquals(clockString(unplugAt), shown.startClock)
        assertEquals(80, shown.startLevel)
        assertNull(out.pending)
    }

    @Test fun sameAfterTheServiceRestarts() {
        val (atLimit, request) = connectedAt80()
        // Killed between the limit and the snapshot, and again before the unplug.
        val saved = SessionFlow.onSnapshot(restart(atLimit), request, stats(), t0 + 91 * min).state
        val unplugAt = t0 + 100 * min
        val out = event(restart(saved), 80, 0, 3, unplugAt).state
        assertEquals(clockString(unplugAt), restart(out).shown(stats()).startClock)
    }

    @Test fun missedSnapshotIsTakenAtUnplug() {
        val (atLimit, _) = connectedAt80()
        val unplugAt = t0 + 100 * min
        // The snapshot never came while the cable was in: still not "decided".
        val unplugged = event(atLimit, 80, 0, 3, unplugAt)
        assertFalse(unplugged.state.charge.decided)
        assertNotNull(unplugged.request)
        val request = unplugged.request!!
        assertTrue(request.atUnplug)
        assertEquals(58, request.gain)

        val saved = SessionFlow.onSnapshot(unplugged.state, request, stats(), unplugAt + 3_000)
        assertTrue(saved.state.charge.decided)
        assertEquals(clockString(unplugAt), saved.state.shown(stats()).startClock)
        // Handled: nothing more is asked.
        assertNull(event(saved.state, 79, 0, 3, unplugAt + min).request)
    }

    @Test fun failedSnapshotIsRetriedWhileTheCableIsIn() {
        val connected = event(SessionState(), 22, 1, 2, t0).state
        val first = event(connected, 80, 1, 4, t0 + min, canRead = false)
        assertNull(first.request)
        assertTrue(first.state.charge.reached)
        assertFalse(first.state.charge.decided)
        assertTrue(first.logs.any { "limit reached" in it })
        val again = event(first.state, 80, 1, 4, t0 + 2 * min)
        assertNotNull(again.request)
        // The reached line is logged once.
        assertTrue(again.logs.none { "limit reached" in it })
    }

    @Test fun missedSnapshotExpiresAfterHalfAnHour() {
        val (atLimit, _) = connectedAt80()
        val unplugAt = t0 + 100 * min
        val out = event(atLimit, 80, 0, 3, unplugAt, canRead = false).state
        assertNull(event(out, 79, 0, 3, unplugAt + 31 * min).request)
        assertNotNull(event(out, 79, 0, 3, unplugAt + 5 * min).request)
    }

    @Test fun pluggedInAtTheLimitChargedNothing() {
        val step = event(SessionState(), 80, 1, 4, t0)
        assertNull(step.request)
        assertTrue(step.state.charge.limitReached)
        assertTrue(step.logs.any { "nothing" in it })
    }

    @Test fun pcAsksInsteadOfResetting() {
        val connected = event(SessionState(), 30, 2, 2, t0).state
        val reached = event(connected, 80, 2, 4, t0 + min)
        val saved = SessionFlow.onSnapshot(reached.state, reached.request!!, stats(), t0 + 2 * min)
        assertNull(saved.state.active)
        assertNotNull(saved.state.pending)
        assertNotNull(saved.ask)
    }

    @Test fun replugWithinTenMinutesKeepsTheDecision() {
        val (atLimit, request) = connectedAt80()
        val saved = SessionFlow.onSnapshot(atLimit, request, stats(), t0 + 91 * min).state
        val out = event(saved, 80, 0, 3, t0 + 100 * min).state
        val again = event(out, 79, 1, 2, t0 + 105 * min)
        assertTrue(again.state.charge.limitReached)
        assertNull(again.request)
    }

    // session.json of older versions and the stuck one of 13 Dec

    @Test fun oldSessionJsonStillWorks() {
        val old = JSONObject(
            """{"charge":{"connected":true,"connectLevel":22,"source":"GRID","limitReached":false}}""",
        )
        val state = StatsJson.stateFromJson(old)
        assertFalse(state.charge.reached)
        val reached = event(state, 80, 1, 4, t0)
        val saved = SessionFlow.onSnapshot(reached.state, reached.request!!, stats(), t0 + 1_000).state
        val out = event(saved, 80, 0, 3, t0 + min).state
        assertEquals(clockString(t0 + min), out.shown(stats()).startClock)
    }

    @Test fun stuckStateOfTheBugDoesNotBlockTheNextCharge() {
        val stuck = StatsJson.stateFromJson(
            JSONObject(
                """{"charge":{"connected":false,"connectLevel":22,"source":"GRID","limitReached":false,
                "unplugAt":1797095778565,"unplugLevel":80,"carried":0,"decided":true}}""",
            ),
        )
        assertNull(stuck.active)
        val next = 1_797_095_778_565L + 6 * 3_600_000L
        val connected = event(stuck, 25, 1, 2, next).state
        assertFalse(connected.charge.decided)
        val reached = event(connected, 80, 1, 4, next + 80 * min)
        assertEquals(55, reached.request!!.gain)
    }

    // "Where the charge went": the periods and the axis

    @Test fun periodsStartFromTheirOwnMoment() {
        val now = 10 * 86_400_000L
        val session = now - 54 * 3_600_000L
        assertEquals(session, DrainPeriod.SESSION.start(now, session))
        assertEquals(now - 86_400_000L, DrainPeriod.DAY.start(now, session))
        assertEquals(now - 7 * 86_400_000L, DrainPeriod.WEEK.start(now, session))
        assertEquals(now - 7 * 86_400_000L, DrainPeriod.SESSION.start(now, null))
        assertTrue(DrainPeriod.SESSION.showsTotalPercent)
        assertFalse(DrainPeriod.DAY.showsTotalPercent)
        assertFalse(DrainPeriod.WEEK.showsTotalPercent)
    }

    @Test fun periodChangesWhatIsCounted() {
        val h = 3_600_000L
        val now = 100 * h
        fun e(hAgo: Long, level: Int, counter: Long) = TimelineEvent(now - hAgo * h, level, counter, false, NET_WIFI)
        val all = listOf(e(60, 100, 5_000_000), e(40, 90, 4_500_000), e(20, 80, 4_000_000), e(2, 70, 3_500_000))
        val end = TimelineEvent(now, 69, 3_450_000, false, NET_WIFI)
        fun total(p: DrainPeriod) = Timeline.byCondition(Timeline.window(all, p.start(now, now - 54 * h), end))
            .values.fold(Spend()) { a, b -> a + b }
        val session = total(DrainPeriod.SESSION)
        val day = total(DrainPeriod.DAY)
        val week = total(DrainPeriod.WEEK)
        assertEquals(54 * h, session.ms)
        assertEquals(24 * h, day.ms)
        assertEquals(60 * h, week.ms)
        assertTrue(day.mah < session.mah && session.mah < week.mah)
        assertTrue(week.percent > session.percent)
    }

    @Test fun axisDateOnlyOnTheFirstLabelAndAtANewDay() {
        val utc = TimeZone.getTimeZone("UTC")
        val day = 86_400_000L
        assertTrue(Timeline.showDate(null, 8 * 3_600_000L, utc))
        assertFalse(Timeline.showDate(8 * 3_600_000L, 12 * 3_600_000L, utc))
        assertTrue(Timeline.showDate(20 * 3_600_000L, day + 1_000L, utc))
        assertFalse(Timeline.showDate(day + 1_000L, day + 3_600_000L, utc))
    }

    @Test fun axisStepsKeepLabelsApart() {
        assertEquals(10, Timeline.axisStepMin(35 * min, 5))
        assertEquals(720, Timeline.axisStepMin(54 * 60 * min, 5))
        assertEquals(2880, Timeline.axisStepMin(7 * 24 * 60 * min, 5))
        assertEquals(1440, Timeline.axisStepMin(4 * 24 * 60 * min, 5))
    }
}
