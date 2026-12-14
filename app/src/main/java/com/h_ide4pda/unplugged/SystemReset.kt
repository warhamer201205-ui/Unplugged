package com.h_ide4pda.unplugged

/*
 * "Start clock time" of batterystats is not an identifier: it is wall clock time, and it moves a little
 * when the clock is synchronised (51 s after a reboot on vivo). A reset is told by the counters.
 */

/** Absolute start of [s]; null when its clock string cannot be read. */
fun startEpoch(s: Stats): Long? = s.startEpochMs ?: clockMs(s.startClock)

/** The session key of the history: epoch ms; keys stored by earlier versions are local clock strings. */
fun sessionKey(key: String): String = if (key.toLongOrNull() != null) key else clockMs(key)?.toString() ?: key

/** A shift of the start time up to this, with growing counters, is the same statistics. */
const val CLOCK_SHIFT_MS = 3_600_000L

fun sameStart(old: Long?, new: Long?): Boolean =
    old != null && new != null && kotlin.math.abs(old - new) <= CLOCK_SHIFT_MS

/** Why [raw] is not a continuation of [snap]; null when it is one. */
fun resetReason(snap: Stats, raw: Stats): String? = when {
    raw.onBatteryMs < snap.onBatteryMs -> "time on battery went back, ${snap.onBatteryMs} -> ${raw.onBatteryMs} ms"
    raw.dischargeMah < snap.dischargeMah -> "discharge went back, ${snap.dischargeMah} -> ${raw.dischargeMah} mAh"
    !sameStart(startEpoch(snap), startEpoch(raw)) ->
        "start time moved over an hour, ${startEpoch(snap)} (${snap.startClock}) -> ${startEpoch(raw)} (${raw.startClock})"
    else -> null
}
