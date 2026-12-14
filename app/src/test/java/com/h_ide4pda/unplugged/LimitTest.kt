package com.h_ide4pda.unplugged

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LimitTest {
    @Test fun sourcePriority() {
        assertEquals(ChargeLimit(80, LimitSource.SYSTEM), resolveLimit(80, 90, 95))
        assertEquals(ChargeLimit(90, LimitSource.MANUAL), resolveLimit(null, 90, 95))
        assertEquals(ChargeLimit(95, LimitSource.LEARNED), resolveLimit(null, null, 95))
        assertEquals(ChargeLimit(100, LimitSource.DEFAULT), resolveLimit(null, null, null))
    }

    @Test fun systemValueOrNothing() {
        assertEquals(80, systemLimit { "80" })
        assertNull(systemLimit { null })
        assertNull(systemLimit { "0" })
        assertNull(systemLimit { "101" })
        assertNull(systemLimit { throw SecurityException("hidden") })
    }

    @Test fun learnsOnlyFullWithNoCurrent() {
        assertEquals(80, learnLimit(null, STATUS_FULL, 80, 0.0))
        assertEquals(80, learnLimit(null, STATUS_FULL, 80, -50.0))
        assertNull(learnLimit(null, STATUS_FULL, 100, 400.0))
        assertNull(learnLimit(null, 4, 80, 0.0))
        assertNull(learnLimit(null, STATUS_FULL, 80, null))
    }

    @Test fun chargingAboveForgetsTheLearnedLimit() {
        assertNull(learnLimit(80, 2, 81, 900.0))
        assertEquals(80, learnLimit(80, 2, 80, 900.0))
    }

    private fun sample(sec: Int, level: Int, ma: Double) =
        ChargeSample(sec * 1000L, level, 0.0, 4.0, 30.0, 0, netMa = ma)

    /** Feeds samples one by one, as the recorder does. */
    private fun run(vararg samples: ChargeSample, limit: Int = 100): ChargeLog {
        var data = ChargeData()
        samples.forEach {
            val previous = data.current
            val next = Glue.accept(data, it, "AC", limit)
            data = next.copy(current = ChargeEnd.track(next.current!!, previous, 2))
        }
        return data.current!!
    }

    /** 100% at 30 s, 400 mA until 600 s, then nothing. */
    private fun toppedUp(until: Int) = run(
        sample(0, 99, 900.0), sample(30, 100, 400.0), sample(300, 100, 300.0),
        *(600..until step 30).map { sample(it, 100, 0.0) }.toTypedArray(),
    )

    @Test fun toppingUpThenCharged() {
        val topping = run(sample(0, 99, 900.0), sample(30, 100, 400.0))
        assertEquals(30_000L, topping.limitAt)
        assertEquals(EndState.TOPPING_UP, ChargeEnd.state(topping))

        val waiting = toppedUp(630)
        assertNull(waiting.fullAt)
        assertEquals(EndState.REACHED, ChargeEnd.state(waiting))

        val done = toppedUp(660)
        assertEquals(600_000L, done.fullAt)
        assertEquals(EndState.DONE, ChargeEnd.state(done))
        assertEquals(9, ChargeEnd.toppingMin(done.limitAt, done.fullAt))
    }

    @Test fun smoothingLagDoesNotMoveTheEnd() {
        val s = listOf(sample(0, 100, 400.0), sample(5, 100, 400.0)) + (2..16).map { sample(it * 5, 100, 0.0) }
        assertEquals(10_000L, ChargeEnd.endedAt(s, 0))
    }

    @Test fun currentComingBackRestartsTheMinute() {
        val s = listOf(sample(0, 100, 0.0), sample(30, 100, 400.0), sample(60, 100, 0.0), sample(90, 100, 0.0))
        assertNull(ChargeEnd.endedAt(s, 0))
    }

    @Test fun raisedLimitStartsOver() {
        val at80 = run(sample(0, 80, 0.0), limit = 80)
        val next = Glue.accept(ChargeData(at80), sample(30, 80, 900.0), "AC", 100).current!!
        assertNull(ChargeEnd.track(next, at80, 2).limitAt)
    }

    @Test fun endTimesGoToHistory() {
        val record = Glue.record(toppedUp(660))!!
        val read = HistoryJson.fromJson(JSONArray(HistoryJson.toJson(listOf(record)).toString())).single()
        assertEquals(30_000L, read.limitAt)
        assertEquals(100, read.reachedLevel)
        assertEquals(600_000L, read.fullAt)
        val data = ChargeData(toppedUp(660))
        assertEquals(data, ChargeJson.fromJson(JSONObject(ChargeJson.toJson(data).toString())))
    }
}
