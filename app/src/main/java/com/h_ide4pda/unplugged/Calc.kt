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

    data class Attributed(val apps: List<AppUsage>, val unallocated: AppUsage)

    /**
     * Distributes unallocated radio, Wi-Fi, Bluetooth and unexplained drain across apps
     * proportionally to their actual radio active time, network bytes, BT scans and wakelocks.
     */
    fun attribute(stats: Stats, unit: Units): Attributed {
        val whole = if (unit == Units.CHARGE) stats.dischargeMah else stats.computedDrainMah
        val rawUnallocated = (whole - stats.apps.sumOf { it.totalMah }).coerceAtLeast(0.0)
        if (rawUnallocated <= 0.0 || stats.apps.isEmpty()) {
            return Attributed(stats.apps, unallocated(stats, unit))
        }

        val known = stats.globalRest.filterValues { it <= rawUnallocated }
        val unexplained = (rawUnallocated - known.values.sum()).coerceAtLeast(0.0)

        // 1. Weights for mobile radio (prefer radioMs, fallback to mobile bytes)
        val totalRadioMs = stats.apps.sumOf { (it.radioMs ?: 0L).toDouble() }
        val totalMobileBytes = stats.apps.sumOf { ((it.mobileRx ?: 0L) + (it.mobileTx ?: 0L)).toDouble() }
        fun radioWeight(app: AppUsage): Double = when {
            totalRadioMs > 0 -> (app.radioMs ?: 0L) / totalRadioMs
            totalMobileBytes > 0 -> ((app.mobileRx ?: 0L) + (app.mobileTx ?: 0L)) / totalMobileBytes
            else -> 0.0
        }

        // 2. Weights for Wi-Fi
        val totalWifiBytes = stats.apps.sumOf { ((it.wifiRx ?: 0L) + (it.wifiTx ?: 0L)).toDouble() }
        fun wifiWeight(app: AppUsage): Double =
            if (totalWifiBytes > 0) ((app.wifiRx ?: 0L) + (app.wifiTx ?: 0L)) / totalWifiBytes else 0.0

        // 3. Weights for Bluetooth
        val totalBtMs = stats.apps.sumOf { (it.btScanMs ?: 0L).toDouble() }
        fun btWeight(app: AppUsage): Double =
            if (totalBtMs > 0) (app.btScanMs ?: 0L) / totalBtMs else 0.0

        // 4. Weights for unexplained drain (active radio + partial wakelocks)
        fun activityScore(app: AppUsage): Double =
            (app.radioMs ?: 0L) * 2.0 + (app.wakelockMs ?: 0L) * 1.0
        val totalActivity = stats.apps.sumOf(::activityScore)
        fun unexplainedWeight(app: AppUsage): Double =
            if (totalActivity > 0) activityScore(app) / totalActivity else 0.0

        val poolRadio = known["mobile_radio"] ?: 0.0
        val poolWifi = known["wifi"] ?: 0.0
        val poolBt = known["bluetooth"] ?: 0.0
        // Keep 20% of unexplained as baseline hardware/deep-sleep loss if there is activity
        val distributableUnexplained = if (totalActivity > 0) unexplained * 0.8 else 0.0

        val onShare = if (stats.dischargeMah > 0) {
            (stats.screenOnDischargeMah / stats.dischargeMah).coerceIn(0.0, 1.0)
        } else 0.5

        var distributedTotal = 0.0
        var distributedOn = 0.0
        var distributedOff = 0.0
        var usedRadio = 0.0
        var usedWifi = 0.0
        var usedBt = 0.0
        var usedUnexplained = 0.0

        val updatedApps = stats.apps.map { app ->
            val addRadio = poolRadio * radioWeight(app)
            val addWifi = poolWifi * wifiWeight(app)
            val addBt = poolBt * btWeight(app)
            val addUnexp = distributableUnexplained * unexplainedWeight(app)
            val addTotal = addRadio + addWifi + addBt + addUnexp

            if (addTotal <= 0.0) return@map app

            usedRadio += addRadio
            usedWifi += addWifi
            usedBt += addBt
            usedUnexplained += addUnexp
            distributedTotal += addTotal

            val appOnRatio = if (app.totalMah > 0) (app.onMah / app.totalMah).coerceIn(0.0, 1.0) else onShare
            val addOn = addTotal * appOnRatio
            val addOff = addTotal - addOn
            distributedOn += addOn
            distributedOff += addOff

            val newComponents = LinkedHashMap(app.components)
            if (addRadio > 0) newComponents["mobile_radio"] = (newComponents["mobile_radio"] ?: 0.0) + addRadio
            if (addWifi > 0) newComponents["wifi"] = (newComponents["wifi"] ?: 0.0) + addWifi
            if (addBt > 0) newComponents["bluetooth"] = (newComponents["bluetooth"] ?: 0.0) + addBt
            if (addUnexp > 0) newComponents[UNEXPLAINED] = (newComponents[UNEXPLAINED] ?: 0.0) + addUnexp

            app.copy(
                totalMah = app.totalMah + addTotal,
                onMah = app.onMah + addOn,
                offMah = app.offMah + addOff,
                components = newComponents,
            )
        }

        val remComponents = LinkedHashMap<String, Double>()
        known.forEach { (k, v) ->
            val left = when (k) {
                "mobile_radio" -> (v - usedRadio).coerceAtLeast(0.0)
                "wifi" -> (v - usedWifi).coerceAtLeast(0.0)
                "bluetooth" -> (v - usedBt).coerceAtLeast(0.0)
                else -> v
            }
            if (left > 0.01) remComponents[k] = left
        }
        val remUnexplained = (unexplained - usedUnexplained).coerceAtLeast(0.0)
        if (remUnexplained > 0.01) remComponents[UNEXPLAINED] = remUnexplained

        val remTotal = (rawUnallocated - distributedTotal).coerceAtLeast(0.0)
        val remOn = ((stats.screenOnDischargeMah - stats.apps.sumOf { it.onMah }) - distributedOn).coerceAtLeast(0.0)
        val remOff = ((stats.screenOffDischargeMah - stats.apps.sumOf { it.offMah }) - distributedOff).coerceAtLeast(0.0)

        val unalloc = AppUsage(
            uid = UNALLOCATED_UID,
            totalMah = remTotal,
            onMah = remOn,
            offMah = remOff,
            components = remComponents,
        )
        return Attributed(updatedApps, unalloc)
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
