package com.h_ide4pda.unplugged

import android.content.Context
import android.provider.Settings
import android.util.Log
import kotlin.math.abs

/* Where the charge limit comes from: the system, else chosen by hand, else learned, else 100%. */

/** vivo keeps its limit here. Read only: writing it from outside does not change the limit. */
const val SYSTEM_LIMIT_KEY = "smart_charge_upper_value"
const val DEFAULT_LIMIT = 100

enum class LimitSource { SYSTEM, MANUAL, LEARNED, DEFAULT }

data class ChargeLimit(val percent: Int, val source: LimitSource)

/** Null when there is no such setting, it is out of range or the phone refuses to show it. */
fun systemLimit(read: () -> String?): Int? = try {
    read()?.trim()?.toIntOrNull()?.takeIf { it in 1..100 }
} catch (e: SecurityException) {
    runCatching { Log.w("Unplugged", "$SYSTEM_LIMIT_KEY is not readable: ${e.message}") } // Log is a stub in unit tests
    null
}

fun resolveLimit(system: Int?, manual: Int?, learned: Int?): ChargeLimit = when {
    system != null -> ChargeLimit(system, LimitSource.SYSTEM)
    manual != null -> ChargeLimit(manual, LimitSource.MANUAL)
    learned != null -> ChargeLimit(learned, LimitSource.LEARNED)
    else -> ChargeLimit(DEFAULT_LIMIT, LimitSource.DEFAULT)
}

/**
 * The learned limit after one reading with the cable in. Full with no current teaches the level;
 * real charging above the learned level shows that it is out of date.
 */
fun learnLimit(learned: Int?, status: Int, level: Int, currentMa: Double?): Int? = when {
    currentMa == null -> learned
    status == STATUS_FULL && abs(currentMa) <= ChargeMath.IDLE_MA && level in 1..100 -> level
    learned != null && level > learned && currentMa > ChargeMath.IDLE_MA -> null
    else -> learned
}

/** To be called when the cable goes in and when the app is opened. */
fun refreshSystemLimit(context: Context) = AppSettings.setSystemLimit(
    context,
    systemLimit { Settings.Secure.getString(context.contentResolver, SYSTEM_LIMIT_KEY) },
)
