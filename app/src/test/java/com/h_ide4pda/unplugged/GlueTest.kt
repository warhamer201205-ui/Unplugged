package com.h_ide4pda.unplugged

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlueTest {
    private val min = 60_000L

    private fun sample(t: Long, level: Int) = ChargeSample(t, level, 3000.0, 4.0, 30.0, level * 50_000L)

    private fun ChargeData.add(t: Long, level: Int, source: String = "AC") =
        Glue.accept(this, sample(t, level), source, 80)

    /** 20→25 on mains, then unplugged at minute 2. */
    private fun first() = Glue.finish(ChargeData().add(0, 20).add(2 * min, 25), 2 * min)

    @Test fun nineMinutesContinuesElevenDoesNot() {
        assertEquals(0L, first().add(11 * min, 25).current!!.connectedAt)
        assertEquals(13 * min, first().add(13 * min, 25).current!!.connectedAt)
    }

    @Test fun dropOfTwoContinuesThreeDoesNot() {
        assertEquals(0L, first().add(5 * min, 23).current!!.connectedAt)
        assertEquals(5 * min, first().add(5 * min, 22).current!!.connectedAt)
    }

    @Test fun gainIsSummedOverSegments() {
        val log = first().add(5 * min, 23, "USB").add(40 * min, 80, "USB").current!!
        assertEquals(2, log.parts.size)
        assertEquals(62 to 3_100_000L, Glue.gain(log.parts))
        assertEquals(listOf("AC", "USB"), Glue.sources(log.parts))
        assertEquals(3 * min, Glue.breakMs(log.parts))
        val record = Glue.record(log)!!
        assertEquals(62, record.gainPercent)
        assertEquals(5000.0, record.capacityMah!!, 0.01)
        assertTrue(record.points.any { it.breakBefore })
    }

    @Test fun noGainIsNotRecorded() {
        assertNull(Glue.record(ChargeData().add(0, 79).add(min, 79, "USB").current!!))
        assertNull(Glue.record(ChargeData().add(0, 79).add(30 * min, 79).current!!))
        assertEquals(1, Glue.record(ChargeData().add(0, 79).add(min, 80).current!!)!!.gainPercent)
    }

    @Test fun shortConnectionDoesNotNameTheSource() {
        val log = ChargeData().add(0, 79).add(10_000, 79).add(15_000, 79, "USB").add(75_000, 80, "USB").current!!
        assertEquals(2, log.parts.size)
        assertEquals(listOf("USB"), Glue.sources(log.parts))
        assertEquals(listOf("AC"), Glue.sources(listOf(Segment(0, 5_000, 79, 79, 0, 0, "AC"), Segment(6_000, 7_000, 79, 79, 0, 0, "USB"))))
    }

    @Test fun breakUnderAMinuteIsNotShown() {
        val a = Segment(0, min, 20, 22, 0, 0, "AC")
        assertNull(Glue.shownBreakMin(listOf(a, Segment(min + 40_000, 5 * min, 22, 25, 0, 0, "AC"))))
        assertEquals(3, Glue.shownBreakMin(listOf(a, Segment(4 * min, 5 * min, 22, 25, 0, 0, "AC"))))
        assertNull(Glue.shownBreakMin(listOf(a)))
    }

    @Test fun sessionGainCoversTheGluedCharge() {
        val state = SessionState().connect(20, ChargeSource.GRID, 0)
            .disconnect(2 * min, 25).connect(25, ChargeSource.GRID, 5 * min)
        assertEquals(60, state.charge.gain(80))
        assertEquals(Decision.AUTO, decide(state.charge.source, state.charge.gain(80)))
        assertFalse(state.charge.limitReached)
    }

    @Test fun handledLimitIsNotHandledTwice() {
        var state = SessionState().connect(20, ChargeSource.GRID, 0)
        state = state.copy(charge = state.charge.copy(limitReached = true))
        assertTrue(state.disconnect(min, 80).connect(79, ChargeSource.GRID, 2 * min).charge.limitReached)
        assertFalse(state.disconnect(min, 80).connect(79, ChargeSource.GRID, 20 * min).charge.limitReached)
    }

    @Test fun unfinishedChargeContinuesAfterRestart() {
        val saved = ChargeData().add(0, 20).add(min, 22)
        val restored = ChargeJson.fromJson(JSONObject(ChargeJson.toJson(saved).toString()))
        val log = restored.add(30 * min, 60).current!!
        assertEquals(0L, log.connectedAt)
        assertEquals(1, log.parts.size)
        assertEquals(3, log.samples.size)
    }

    @Test fun readsChargeJsonOf017() {
        val old = """{"current":{"connectedAt":1000,"startLevel":24,"startCounter":1200000,"source":"AC","limit":80,
            "systemEta":-1,"samples":[[1000,24,3000,4,30,1200000,true,3000],[6000,25,3000,4,31,1250000,false,3000]]},
            "estimates":[{"at":5,"gainPercent":20,"gainMah":1100,"capacity":5500}]}"""
        val data = ChargeJson.fromJson(JSONObject(old))
        assertEquals(2, data.current!!.samples.size)
        assertEquals(5500.0, data.estimates.single().capacityMah, 0.01)
        assertNull(data.paused)
        val log = data.add(11_000, 26).current!!
        assertEquals(1000L, log.connectedAt)
        assertEquals(2 to 100_000L, Glue.gain(log.parts))
    }

    @Test fun noScreenLinesGivesNoSplit() {
        val stats = Parser.parse(
            """
            |  Start clock time: 2026-12-01-10-00-00
            |  Time on battery: 1h 0m 0s 0ms (100.0%) realtime
            |  Estimated power use (mAh):
            |    UID u0a143: 120 fg: 1m 0s 0ms screen=120 audio=0
            |    UID u0a144: 10 fg: 1m 0s 0ms cpu=10
            |      (on battery, screen on) cpu=4
            |      (on battery, screen off/doze) cpu=6
            """.trimMargin(),
        )
        val bare = stats.apps.first { it.uid == 10143 }
        assertTrue(bare.noSplit)
        assertEquals(120.0, bare.onMah, 0.01)
        assertEquals(0.0, bare.offMah, 0.01)
        val full = stats.apps.first { it.uid == 10144 }
        assertFalse(full.noSplit)
        assertEquals(4.0, full.onMah, 0.01)
    }
}