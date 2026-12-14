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

    /**
     * % of battery per hour. From mAh and the firmware capacity: the system's whole percent reads 0%/h
     * after a short time with a little drain. Without a capacity the percent is all there is.
     */
    fun perHour(mah: Double, percent: Double, ms: Long, capacityMah: Double?): Double? {
        if (ms <= 0) return null
        val hours = ms / 3_600_000.0
        return if (capacityMah != null && capacityMah > 0) mah / hours / capacityMah * 100 else percent / hours
    }

    /** One decimal; a positive rate under 0.1 reads "<0.1". */
    fun rateText(perHour: Double): String =
        if (perHour > 0 && perHour < 0.1) "<" + num(0.1) else num(perHour, 1, 1)

    /** A spent percent the system rounds to 0 while mAh were used reads "<1". */
    fun spentText(percent: Int, mah: Double): String = if (percent == 0 && mah > 0) "<1" else pct(percent.toDouble())

    /**
     * Time and percent of the top card. In an own session on battery both come from the unplug moment
     * and level: the system's counters skip the time the phone was off or rebooting. A charge inside the
     * session lowers the level difference, so the system's percent wins when it is bigger.
     */
    fun sinceUnplug(stats: Stats, level: Int, charging: Boolean, now: Long): Pair<Long, Int> {
        val from = stats.startEpochMs
        val start = stats.startLevel
        if (charging || from == null || start == null) return stats.onBatteryMs to stats.amountUpper
        return (now - from).coerceAtLeast(0) to maxOf(start - level, stats.amountUpper)
    }

    /** Under this the drain is too small to extrapolate. */
    private const val MIN_FORECAST_MAH = 50.0

    /** Hours until empty at the rate of [mah] in [ms]; from mAh, as the whole percent is too coarse. */
    private fun hoursLeft(level: Int, mah: Double, ms: Long, capacityMah: Double?): Double? {
        if (capacityMah == null || capacityMah <= 0 || ms <= 0 || mah < MIN_FORECAST_MAH) return null
        return level * capacityMah / 100 / (mah / (ms / 3_600_000.0))
    }

    /** Hours of screen time left, or null when there is not enough data. */
    fun forecastHours(level: Int, stats: Stats, capacityMah: Double? = stats.capacityMah): Double? {
        if (stats.screenOnMs < 15 * 60_000L) return null
        return hoursLeft(level, stats.screenOnDischargeMah, stats.screenOnMs, capacityMah)
    }

    /**
     * Hours left at the average drain since unplugging, screen on and off together.
     * The drain must not be derived from start level − current level: vivo keeps the statistics when
     * the phone is topped up to the 80% limit, so the start level is not known.
     */
    fun overallHours(level: Int, stats: Stats, capacityMah: Double? = stats.capacityMah): Double? {
        if (stats.onBatteryMs < 3_600_000L) return null
        return hoursLeft(level, stats.dischargeMah, stats.onBatteryMs, capacityMah)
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
        // The system says 0% after a little drain: then the capacity tells the share of the battery.
        Units.CHARGE -> if (stats.amountUpper > 0 && stats.dischargeMah > 0) mah / stats.dischargeMah * stats.amountUpper
        else mah / (stats.capacityMah?.takeIf { it > 0 } ?: Double.POSITIVE_INFINITY) * 100
        Units.SHARE -> if (stats.computedDrainMah > 0) mah / stats.computedDrainMah * 100 else 0.0
    }
}
