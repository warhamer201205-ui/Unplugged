package com.h_ide4pda.unplugged

enum class Units { MAH, CHARGE, SHARE }

data class Rate(val percentPerHour: Double, val milliAmps: Double)

object Calc {
    fun startLevel(current: Int, upper: Int): Int = (current + upper).coerceAtMost(100)

    fun rate(percent: Int, mah: Double, ms: Long): Rate? {
        if (ms <= 0) return null
        val hours = ms / 3_600_000.0
        return Rate(percent / hours, mah / hours)
    }

    /** Hours of screen time left, or null when there is not enough data. */
    fun forecastHours(level: Int, stats: Stats): Double? {
        if (stats.screenOnMs < 15 * 60_000L || stats.amountScreenOn < 2) return null
        val rate = rate(stats.amountScreenOn, stats.screenOnDischargeMah, stats.screenOnMs) ?: return null
        return level / rate.percentPerHour
    }

    fun convert(mah: Double, unit: Units, stats: Stats): Double = when (unit) {
        Units.MAH -> mah
        Units.CHARGE -> if (stats.dischargeMah > 0) mah / stats.dischargeMah * stats.amountUpper else 0.0
        Units.SHARE -> if (stats.computedDrainMah > 0) mah / stats.computedDrainMah * 100 else 0.0
    }
}
