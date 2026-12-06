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

    /**
     * Hours left at the average drain since unplugging, screen on and off together.
     * The spent percentage is "Amount discharged (upper bound)", the same number as in the header.
     * It must not be derived from start level − current level: vivo keeps the statistics when
     * the phone is topped up to the 80% limit, so the start level is not known.
     */
    fun overallHours(level: Int, stats: Stats): Double? {
        val spent = stats.amountUpper
        if (stats.onBatteryMs < 3_600_000L || spent < 2) return null
        return level / (spent / (stats.onBatteryMs / 3_600_000.0))
    }

    /**
     * Drain that no row accounts for. The total is measured against Computed drain; in the
     * "% charge" unit against Discharge, so that all rows add up to the level drop.
     * Global has no overall figure per screen state, so on/off are differences too.
     */
    fun unallocated(stats: Stats, unit: Units): AppUsage {
        val whole = if (unit == Units.CHARGE) stats.dischargeMah else stats.computedDrainMah
        val total = (whole - stats.apps.sumOf { it.totalMah }).coerceAtLeast(0.0)
        val known = stats.globalRest.filterValues { it <= total }
        val unexplained = (total - known.values.sum()).coerceAtLeast(0.0)
        return AppUsage(
            uid = UNALLOCATED_UID,
            totalMah = total,
            onMah = (stats.screenOnDischargeMah - stats.apps.sumOf { it.onMah }).coerceAtLeast(0.0),
            offMah = (stats.screenOffDischargeMah - stats.apps.sumOf { it.offMah }).coerceAtLeast(0.0),
            components = known + (UNEXPLAINED to unexplained),
        )
    }

    const val UNEXPLAINED = "unexplained"

    fun convert(mah: Double, unit: Units, stats: Stats): Double = when (unit) {
        Units.MAH -> mah
        Units.CHARGE -> if (stats.dischargeMah > 0) mah / stats.dischargeMah * stats.amountUpper else 0.0
        Units.SHARE -> if (stats.computedDrainMah > 0) mah / stats.computedDrainMah * 100 else 0.0
    }
}
