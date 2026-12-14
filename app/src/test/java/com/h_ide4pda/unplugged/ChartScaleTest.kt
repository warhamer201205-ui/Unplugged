package com.h_ide4pda.unplugged

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class ChartScaleTest {
    private val min = 60_000L

    @Test fun powerTop() =
        assertEquals(listOf(40, 70, 80, 110), listOf(33.0, 67.0, 80.0, 110.0).map(ChartScale::powerTop))

    @Test fun powerLabels() {
        assertEquals(20, ChartScale.powerLabelStep(40, false))
        assertEquals(10, ChartScale.powerLabelStep(40, true))
        assertEquals(20, ChartScale.powerLabelStep(80, true))
    }

    @Test fun temperatureRange() {
        assertEquals(34 to 42, ChartScale.tempRange(34.3, 40.8))
        val (low, high) = ChartScale.tempRange(30.0, 30.2)
        assertEquals(6, high - low)
        assertEquals(0, low % 2)
    }

    @Test fun timeStepByLength() {
        assertEquals(10, ChartScale.timeStepMin(35 * min, 5))
        assertEquals(5, ChartScale.timeStepMin(35 * min, 12))
        assertEquals(5, ChartScale.timeStepMin(18 * min, 5))
        assertEquals(15, ChartScale.timeStepMin(55 * min, 5))
        assertEquals(30, ChartScale.timeStepMin(100 * min, 5))
    }

    @Test fun ticksAreRoundClockTimes() {
        val ticks = ChartScale.timeTicks(49 * min, 84 * min, 10, TimeZone.getTimeZone("UTC"))
        assertEquals(listOf(50 * min, 60 * min, 70 * min, 80 * min), ticks)
    }

    @Test fun nearestPoint() {
        val times = listOf(0L, 5_000L, 10_000L, 600_000L)
        assertEquals(1, ChartScale.nearest(times, 7_000L))
        assertEquals(3, ChartScale.nearest(times, 400_000L))
        assertEquals(0, ChartScale.nearest(times, -5L))
        assertEquals(-1, ChartScale.nearest(emptyList(), 1L))
    }

    @Test fun temperatureLabelsAreEvenlySpacedOnGridLines() {
        val (low, high) = ChartScale.tempRange(30.5, 41.5)
        val labels = ChartScale.labels(low, high, ChartScale.tempLabelStep(low, high))
        val grid = (low..high step 2).toList()
        org.junit.Assert.assertTrue(grid.containsAll(labels))
        val height = 72f
        val pad = 8f
        val ys = labels.map { ChartScale.y(it.toDouble(), low.toDouble(), high.toDouble(), height, pad) }
        val gaps = ys.zipWithNext { a, b -> a - b }
        gaps.forEach { org.junit.Assert.assertEquals(gaps.first(), it, 0.001f) }
        // Nothing needs pushing inside: a label of height 2·pad fits around every line.
        ys.forEach { org.junit.Assert.assertTrue(it - pad >= -0.001f && it + pad <= height + 0.001f) }
    }

    @Test fun powerAxisEndsKeepRoomForTheirLabels() {
        org.junit.Assert.assertEquals(112f, ChartScale.y(0.0, 0.0, 40.0, 120f, 8f), 0.001f)
        org.junit.Assert.assertEquals(8f, ChartScale.y(40.0, 0.0, 40.0, 120f, 8f), 0.001f)
        org.junit.Assert.assertEquals(60f, ChartScale.y(20.0, 0.0, 40.0, 120f, 8f), 0.001f)
    }
}
