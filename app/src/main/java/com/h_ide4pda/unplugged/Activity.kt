package com.h_ide4pda.unplugged

/** What the app list is sorted by. Everything but [USAGE] is time, not mAh. */
enum class AppSort { USAGE, RADIO, WAKE, BLUETOOTH }

object Activity {
    /** Time in ms the app is ranked by in this sort, 0 when it has none. */
    fun value(app: AppUsage, sort: AppSort): Long = when (sort) {
        AppSort.USAGE -> 0L
        AppSort.RADIO -> app.radioMs ?: 0L
        AppSort.WAKE -> app.wakelockMs ?: 0L
        AppSort.BLUETOOTH -> app.btScanMs ?: 0L
    }

    /** Sorted by the activity time descending; apps with zero are hidden. */
    fun <T> sorted(items: List<T>, sort: AppSort, usage: (T) -> AppUsage): List<T> =
        items.filter { value(usage(it), sort) > 0 }.sortedByDescending { value(usage(it), sort) }

    /** The apps that kept the mobile network on the longest. */
    fun <T> topRadio(items: List<T>, usage: (T) -> AppUsage, n: Int = 3): List<T> =
        sorted(items, AppSort.RADIO, usage).take(n)

    /** The longest wake locks of one app, by name. */
    fun topWakelocks(app: AppUsage, n: Int = 3): List<Pair<String, Long>> =
        app.wakelockTop.entries.sortedByDescending { it.value }.take(n).map { it.key to it.value }
}
