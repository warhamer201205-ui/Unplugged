package com.h_ide4pda.unplugged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ChargeTest {
    private fun sample(tMin: Int, level: Int, ma: Double, counter: Long) =
        ChargeSample(tMin * 60_000L, level, ma, 4.0, 30.0, counter)

    @Test fun microAmpsPositive() = assertEquals(2500.0, ChargeMath.currentMa(2_500_000, true, null), 0.01)

    @Test fun negativeSignIsDropped() = assertEquals(2500.0, ChargeMath.currentMa(-2_500_000, true, null), 0.01)

    @Test fun smallValueIsAlreadyMilliAmps() = assertEquals(1800.0, ChargeMath.currentMa(1800, true, null), 0.01)

    @Test fun notChargingIsZero() = assertEquals(0.0, ChargeMath.currentMa(2_500_000, false, 900.0), 0.0)

    @Test fun zeroFallsBackToCounterDelta() = assertEquals(900.0, ChargeMath.currentMa(0, true, 900.0), 0.01)

    @Test fun minValueFallsBackToCounterDelta() = assertEquals(900.0, ChargeMath.currentMa(Long.MIN_VALUE, true, 900.0), 0.01)

    @Test fun implausibleFallsBackToCounterDelta() =
        assertEquals(700.0, ChargeMath.currentMa(90_000_000_000, true, 700.0), 0.01)

    @Test fun counterDeltaCurrent() {
        // 100 mAh in 6 minutes = 1000 mA
        assertEquals(1000.0, ChargeMath.currentFromCounter(1_000_000, 0, 1_100_000, 360_000)!!, 0.01)
        assertNull(ChargeMath.currentFromCounter(1, 5, 2, 5))
    }

    @Test fun power() = assertEquals(10.0, ChargeMath.powerW(2500.0, 4.0), 0.001)

    @Test fun etaFromCapacityAndCurrent() {
        // 20% of 5000 mAh = 1000 mAh at 2000 mA = 30 min
        assertEquals(30.0, ChargeMath.etaMinutes(60, 80, 5000.0, 2000.0, null)!!, 0.01)
    }

    @Test fun etaFromSpeedWhenNoCapacity() {
        assertEquals(10.0, ChargeMath.etaMinutes(70, 80, null, null, 1.0)!!, 0.01)
        assertNull(ChargeMath.etaMinutes(70, 80, null, null, null))
        assertEquals(0.0, ChargeMath.etaMinutes(80, 80, null, null, null)!!, 0.0)
    }

    @Test fun windowKeepsLastFourMinutes() {
        val s = (0..10).map { sample(it, 50 + it, 1000.0, 0) }
        assertEquals(5, ChargeMath.window(s).size)
    }

    @Test fun speedFromLevels() {
        val s = listOf(sample(0, 50, 1000.0, 0), sample(4, 54, 1000.0, 0))
        assertEquals(1.0, ChargeMath.speedPctPerMin(s, null)!!, 0.001)
    }

    @Test fun capacityEstimate() {
        assertEquals(5600.0, ChargeMath.estimateCapacityMah(1_120_000, 20)!!, 0.01)
    }

    @Test fun capacityRejectedBelowTenPercent() {
        assertNull(ChargeMath.estimateCapacityMah(500_000, 9))
        assertNotNull(ChargeMath.estimateCapacityMah(560_000, 10))
        assertNull(ChargeMath.estimateCapacityMah(0, 30))
    }

    @Test fun averageOfLatestEstimates() {
        val e = (1..7).map { CapacityEstimate(it.toLong(), 20, 1000.0, 5000.0 + it * 100) }
        val (avg, n) = ChargeMath.averageCapacity(e)!!
        assertEquals(5, n)
        assertEquals(5500.0, avg, 0.01) // 3..7 -> 5300..5700
    }

    @Test fun summaryKeepsTotalsAndEstimate() {
        val log = ChargeLog(
            0, 40, 2_000_000, "AC", 80,
            listOf(sample(0, 40, 2000.0, 2_000_000), sample(30, 60, 2000.0, 3_100_000)),
        )
        val (summary, estimate) = ChargeMath.summarize(log)!!
        assertEquals(20, summary.gainPercent)
        assertEquals(1100.0, summary.gainMah, 0.01)
        assertEquals(5500.0, estimate!!.capacityMah, 0.01)
    }

    @Test fun jsonRoundTrip() {
        val d = ChargeData(
            ChargeLog(1, 40, 5, "USB", 80, listOf(sample(0, 40, 1.5, 7)), 9, 1234),
            null, listOf(CapacityEstimate(3, 20, 1000.0, 5000.0)),
        )
        assertEquals(d, ChargeJson.fromJson(ChargeJson.toJson(d)))
    }

    /** One sample per 5 s at 4 V; [ma] of 5000 is 20 W. */
    private fun series(vararg ma: Double, screen: (Int) -> Boolean = { false }) =
        ma.mapIndexed { i, a -> ChargeSample(i * 5_000L, 50, a, 4.0, 30.0, 0, screen(i)) }

    @Test fun smoothingAveragesThreeSamples() {
        val s = series(1000.0, 2000.0, 3000.0, 4000.0)
        assertEquals(12.0, ChargeMath.smoothedW(s), 0.001)
        assertEquals(4.0, ChargeMath.smoothedW(s, 0), 0.001)
    }

    @Test fun longDipStaysVisible() {
        val s = series(7000.0, 7000.0, 0.0, 0.0, 0.0, 7000.0)
        assertEquals(0.0, ChargeMath.smoothedW(s, 4), 0.001)
    }

    @Test fun sparseSamplesAreNotAveraged() {
        val s = listOf(sample(0, 50, 5000.0, 0), sample(1, 50, 0.0, 0))
        assertEquals(0.0, ChargeMath.smoothedW(s), 0.001)
    }

    @Test fun peakIsOfSmoothedLine() {
        val s = series(3000.0, 3000.0, 9000.0, 3000.0)
        assertEquals(20.0, ChargeMath.avgPeakW(s).second, 0.001)
    }

    @Test fun screenIntervals() {
        val s = series(0.0, 0.0, 0.0, 0.0, 0.0, 0.0) { it in setOf(0, 1, 4) }
        assertEquals(listOf(0L to 10_000L, 20_000L to 25_000L), ChargeMath.screenOnIntervals(s))
    }

    @Test fun netCurrentSign() {
        assertEquals(-300.0, ChargeMath.netMa(-300_000, false, false, 1, null), 0.01)
        assertEquals(300.0, ChargeMath.netMa(-300_000, false, false, -1, null), 0.01)
        assertEquals(-300.0, ChargeMath.netMa(300_000, false, true, 0, null), 0.01)
        assertEquals(0.0, ChargeMath.netMa(0, false, false, 1, null), 0.0)
    }
}
