package com.h_ide4pda.unplugged

import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Axis maths of the charge chart. */
object ChartScale {
    /** Top of the power axis: the peak rounded up to 10 W. */
    fun powerTop(peakW: Double): Int = (ceil(peakW / 10.0 - 1e-9).toInt() * 10).coerceAtLeast(10)

    /** Distance of the power labels; the grid is always every 10 W. */
    fun powerLabelStep(top: Int, expanded: Boolean): Int =
        if (expanded) (if (top <= 40) 10 else 20) else (if (top < 30) 10 else 20)

    /** Even degrees around the real range, at least 6° high. */
    fun tempRange(minC: Double, maxC: Double): Pair<Int, Int> {
        val low = floor((minC - 0.3) / 2).toInt() * 2
        var high = ceil((maxC + 0.3) / 2).toInt() * 2
        while (high - low < 6) high += 2
        return low to high
    }

    /** Every 4°, wider when the range would crowd the labels. */
    fun tempLabelStep(low: Int, high: Int): Int {
        var step = 4
        while ((high - low) / step + 1 > 4) step *= 2
        return step
    }

    /**
     * Height of [value] on an axis from [low] to [high]. [pad], half a label, is kept free above and below,
     * so the labels of the end lines sit on their lines instead of being pushed inside the canvas.
     */
    fun y(value: Double, low: Double, high: Double, height: Float, pad: Float): Float =
        height - pad - ((value - low) / (high - low)).toFloat() * (height - 2 * pad)

    /** The values that carry a label; the grid lines of both axes include every one of them. */
    fun labels(low: Int, high: Int, step: Int): List<Int> = (low..high step step).toList()

    /** Minutes between the time labels, so that at most [maxLabels] fit. */
    fun timeStepMin(spanMs: Long, maxLabels: Int): Int {
        val minutes = spanMs / 60_000.0
        if (minutes < 5) return 1
        return listOf(5, 10, 15, 30, 60, 120, 240).firstOrNull { minutes / it < maxLabels } ?: 480
    }

    /** Round clock times (local) within the chart. */
    fun timeTicks(startT: Long, endT: Long, stepMin: Int, zone: TimeZone = TimeZone.getDefault()): List<Long> {
        val step = stepMin * 60_000L
        val offset = zone.getOffset(startT).toLong()
        val first = Math.floorDiv(startT + offset + step - 1, step) * step - offset
        return generateSequence(first) { it + step }.takeWhile { it <= endT }.toList()
    }

    /** The point closest in time to [t]; -1 without points. */
    fun nearest(times: List<Long>, t: Long): Int = times.indices.minByOrNull { abs(times[it] - t) } ?: -1
}
