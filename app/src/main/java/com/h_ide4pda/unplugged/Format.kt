package com.h_ide4pda.unplugged

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun num(value: Double, digits: Int = 1, minDigits: Int = 0): String =
    NumberFormat.getNumberInstance(Locale.getDefault()).apply {
        maximumFractionDigits = digits
        minimumFractionDigits = minDigits
    }.format(value)

/** Values for apps: anything positive below 0.05 reads as "<0.1". */
fun small(value: Double): String = if (value > 0 && value < 0.05) "<" + num(0.1) else num(value)

/** A percent of drain or share: under 10 always with one decimal ("4.0"), from 10 with up to [digits]. */
fun pct(value: Double, digits: Int = 1): String = when {
    value > 0 && value < 0.05 -> "<" + num(0.1)
    value < 9.95 -> num(value, 1, 1)
    else -> num(value, digits)
}

fun duration(context: Context, ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes >= 60) {
        context.getString(R.string.d_hm, (minutes / 60).toInt(), (minutes % 60).toInt())
    } else {
        context.getString(R.string.d_m, minutes.toInt())
    }
}

/** Like [duration], but a positive time under a minute reads "<1 min" instead of "0 min". */
fun shortDuration(context: Context, ms: Long): String =
    if (ms in 1 until 60_000) context.getString(R.string.d_lt_m) else duration(context, ms)

/** "2026-12-05-19-08-49" → local clock time; the date is added when it is not today. */
fun startTime(context: Context, raw: String): String {
    val date = runCatching { SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).parse(raw) }.getOrNull() ?: return raw
    return clock(context, date.time)
}

/** Clock time, with the date when it is not today. */
fun clock(context: Context, time: Long): String {
    val text = DateFormat.getTimeFormat(context).format(Date(time))
    return if (DateUtils.isToday(time)) text else "${shortDate(time)}, $text"
}

fun shortDate(time: Long): String =
    SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), "dMMM"), Locale.getDefault())
        .format(Date(time))

fun bytes(context: Context, value: Long): String {
    val units = listOf(R.string.size_b, R.string.size_kb, R.string.size_mb, R.string.size_gb)
    var v = value.toDouble()
    var i = 0
    while (v >= 1024 && i < units.lastIndex) {
        v /= 1024
        i++
    }
    return context.getString(units[i], num(v))
}
