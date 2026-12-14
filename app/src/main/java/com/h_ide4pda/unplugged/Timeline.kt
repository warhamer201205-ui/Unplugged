package com.h_ide4pda.unplugged

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.AtomicFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/*
 * Discharge timeline: our own measurement, independent of the vendor's power model. The service
 * writes an event on battery when the % changes, the screen turns on or off and the network
 * changes; no timers. A plug-in writes a closing event with onBattery = false.
 */

const val NET_NONE = 0
const val NET_WIFI = 1
const val NET_MOBILE = 2

data class TimelineEvent(
    val t: Long,
    val level: Int,
    val counterUah: Long,
    val screenOn: Boolean,
    val net: Int,
    /** False for the event that closes a stretch on battery (the cable went in). */
    val onBattery: Boolean = true,
)

data class Condition(val screenOn: Boolean, val net: Int)

/** What "Where the charge went" covers. A sum of % over several days can exceed 100, so it is only shown for a session. */
enum class DrainPeriod {
    SESSION, DAY, WEEK;

    fun start(now: Long, sessionStart: Long?): Long = when (this) {
        SESSION -> sessionStart ?: (now - Timeline.KEEP_MS)
        DAY -> now - 24 * 3_600_000L
        WEEK -> now - Timeline.KEEP_MS
    }

    val showsTotalPercent get() = this == SESSION
}

data class Spend(val ms: Long = 0, val mah: Double = 0.0, val percent: Double = 0.0) {
    operator fun plus(o: Spend) = Spend(ms + o.ms, mah + o.mah, percent + o.percent)
    val percentPerHour get() = if (ms > 0) percent / (ms / 3_600_000.0) else 0.0
}

/** UsageStatsManager event, reduced to what is needed. */
data class UsageEvent(val t: Long, val type: Int, val pkg: String)

object Timeline {
    const val KEEP_MS = 7 * 24 * 3_600_000L
    const val MIN_ROW_MS = 60_000L
    /** Apps already open when the session started are found by looking this far back. */
    const val LOOKBACK_MS = 6 * 3_600_000L
    const val RESUMED = 1
    const val PAUSED = 2
    /** SCREEN_INTERACTIVE and SCREEN_NON_INTERACTIVE. */
    const val SCREEN_ON = 15
    const val SCREEN_OFF = 16
    const val SHUTDOWN = 26
    val USAGE_TYPES = setOf(RESUMED, PAUSED, SCREEN_ON, SCREEN_OFF, SHUTDOWN)

    /** Minutes between the axis labels, so that at most [maxLabels] fit; steps over a day are whole days. */
    fun axisStepMin(spanMs: Long, maxLabels: Int): Int {
        val minutes = spanMs / 60_000.0
        return listOf(1, 5, 10, 15, 30, 60, 120, 240, 480, 720, 1440, 2880, 10080)
            .firstOrNull { minutes / it < maxLabels } ?: 10080
    }

    /** A label gets the date when it is the first one drawn or the day changed since the previous one. */
    fun showDate(previous: Long?, t: Long, zone: TimeZone = TimeZone.getDefault()): Boolean {
        if (previous == null) return true
        fun day(ms: Long) = Calendar.getInstance(zone).apply { timeInMillis = ms }.let { it.get(Calendar.YEAR) * 400 + it.get(Calendar.DAY_OF_YEAR) }
        return day(previous) != day(t)
    }

    fun line(e: TimelineEvent) =
        "${e.t},${e.level},${e.counterUah},${if (e.screenOn) 1 else 0},${e.net},${if (e.onBattery) 1 else 0}"

    fun parse(line: String): TimelineEvent? {
        val p = line.trim().split(',')
        if (p.size != 6) return null
        return runCatching {
            TimelineEvent(p[0].toLong(), p[1].toInt(), p[2].toLong(), p[3] == "1", p[4].toInt(), p[5] == "1")
        }.getOrNull()
    }

    /** Stretches on battery: an event's state holds until the next event. */
    fun intervals(events: List<TimelineEvent>): List<Pair<TimelineEvent, TimelineEvent>> =
        events.zipWithNext().filter { (a, b) -> a.onBattery && b.t > a.t }

    fun mah(a: TimelineEvent, b: TimelineEvent) =
        if (a.counterUah > 0 && b.counterUah > 0) ((a.counterUah - b.counterUah) / 1000.0).coerceAtLeast(0.0) else 0.0

    fun percent(a: TimelineEvent, b: TimelineEvent) = (a.level - b.level).coerceAtLeast(0).toDouble()

    /**
     * The events from [from] to [now]: the state at [from] comes from the event before it, with the
     * counter interpolated to that moment.
     */
    fun window(all: List<TimelineEvent>, from: Long, now: TimelineEvent): List<TimelineEvent> {
        val sorted = all.sortedBy { it.t }
        val after = sorted.filter { it.t > from && it.t < now.t }
        val first = sorted.lastOrNull { it.t <= from }?.let { before ->
            val next = after.firstOrNull() ?: now
            val inside = before.onBattery && next.t > before.t
            val share = if (inside) (from - before.t).toDouble() / (next.t - before.t) else 0.0
            val counter = if (inside && before.counterUah > 0 && next.counterUah > 0) {
                before.counterUah + ((next.counterUah - before.counterUah) * share).toLong()
            } else before.counterUah
            before.copy(t = from, counterUah = counter, level = Math.round(before.level + (next.level - before.level) * share).toInt())
        }
        return listOfNotNull(first) + after + now
    }

    fun byCondition(events: List<TimelineEvent>): Map<Condition, Spend> {
        val out = LinkedHashMap<Condition, Spend>()
        intervals(events).forEach { (a, b) ->
            val key = Condition(a.screenOn, a.net)
            out[key] = (out[key] ?: Spend()) + Spend(b.t - a.t, mah(a, b), percent(a, b))
        }
        return out
    }

    /** Time with the screen on and off by the system's events, from the first known state on. */
    fun screenTime(usage: List<UsageEvent>, from: Long, to: Long): Pair<Long, Long> {
        var on = 0L
        var off = 0L
        var state: Boolean? = null
        var since = from
        fun add(until: Long) {
            val ms = (minOf(until, to) - since).coerceAtLeast(0)
            if (state == true) on += ms else if (state == false) off += ms
            since = maxOf(since, minOf(until, to))
        }
        usage.filter { it.type == SCREEN_ON || it.type == SCREEN_OFF }.sortedBy { it.t }.forEach {
            add(it.t)
            state = it.type == SCREEN_ON
        }
        add(to)
        return on to off
    }

    /** A measured event this close to a screen change gives the charge at the change. */
    const val MEASURED_MS = 10_000L

    /** Stretches in which the screen changed state. */
    fun mixed(events: List<TimelineEvent>, usage: List<UsageEvent>): Int {
        val split = withScreen(events, usage).map { it.t }.toSet() - events.map { it.t }.toSet()
        return intervals(events).count { (a, b) -> split.any { it > a.t && it < b.t } }
    }

    /**
     * The screen state taken from the system's screen events. Our own events come late when the process
     * is frozen with the screen off, so the dark stretches got lost. A stretch is split where the screen
     * changed. Its drain is shared by time × [onMa] or [offMa], the session's average current in each
     * state; a change next to a measured event takes that event's charge. Before the first system event
     * our own state stays.
     */
    fun withScreen(
        events: List<TimelineEvent>, usage: List<UsageEvent>, onMa: Double = 1.0, offMa: Double = 1.0,
    ): List<TimelineEvent> {
        val screen = usage.filter { it.type == SCREEN_ON || it.type == SCREEN_OFF }.sortedBy { it.t }
        if (screen.isEmpty()) return events
        var next = 0
        var on: Boolean? = null
        fun advance(t: Long) {
            while (next < screen.size && screen[next].t <= t) on = screen[next++].type == SCREEN_ON
        }
        val out = ArrayList<TimelineEvent>()
        events.forEachIndexed { i, a ->
            advance(a.t)
            val first = a.copy(screenOn = on ?: a.screenOn)
            out += first
            val b = events.getOrNull(i + 1) ?: return@forEachIndexed
            val pieces = mutableListOf(first.t to first.screenOn)
            while (next < screen.size && screen[next].t < b.t) {
                val t = screen[next].t
                advance(t)
                pieces += t to (on == true)
            }
            fun weight(k: Int): Double {
                val end = pieces.getOrNull(k + 1)?.first ?: b.t
                return (end - pieces[k].first) * (if (pieces[k].second) onMa else offMa)
            }
            val total = pieces.indices.sumOf(::weight)
            var done = 0.0
            for (k in 1 until pieces.size) {
                done += weight(k - 1)
                val (t, state) = pieces[k]
                val share = when {
                    t - a.t <= MEASURED_MS -> 0.0
                    b.t - t <= MEASURED_MS -> 1.0
                    total > 0 -> done / total
                    else -> (t - a.t).toDouble() / (b.t - a.t)
                }
                val counter = if (a.counterUah > 0 && b.counterUah > 0) {
                    a.counterUah + ((b.counterUah - a.counterUah) * share).toLong()
                } else a.counterUah
                val level = Math.round(a.level + (b.level - a.level) * share).toInt()
                out += a.copy(t = t, counterUah = counter, level = level, screenOn = state)
            }
        }
        return out
    }

    /** Time each app was in front, from ACTIVITY_RESUMED / PAUSED; screen off and shutdown end it. */
    fun foreground(events: List<UsageEvent>, from: Long, to: Long): Map<String, List<Pair<Long, Long>>> {
        val out = LinkedHashMap<String, MutableList<Pair<Long, Long>>>()
        var app: String? = null
        var since = 0L
        fun close(at: Long) {
            val a = app ?: return
            val s = maxOf(since, from)
            val e = minOf(at, to)
            if (e > s) out.getOrPut(a) { mutableListOf() }.add(s to e)
            app = null
        }
        events.sortedBy { it.t }.forEach { e ->
            when (e.type) {
                RESUMED -> {
                    close(e.t)
                    app = e.pkg
                    since = e.t
                }
                PAUSED -> if (e.pkg == app) close(e.t)
                SCREEN_OFF, SHUTDOWN -> close(e.t)
            }
        }
        close(to)
        return out
    }

    /** Drain while each app was open: the counter is taken as linear between two events. */
    fun forApps(events: List<TimelineEvent>, open: Map<String, List<Pair<Long, Long>>>): Map<String, Spend> {
        val parts = intervals(events)
        return open.mapValues { (_, list) ->
            list.fold(Spend()) { acc, (s, e) ->
                parts.fold(acc) { sum, (a, b) ->
                    val overlap = minOf(e, b.t) - maxOf(s, a.t)
                    if (overlap <= 0) sum else {
                        val f = overlap.toDouble() / (b.t - a.t)
                        sum + Spend(overlap, mah(a, b) * f, percent(a, b) * f)
                    }
                }
            }
        }
    }
}

/** "2026-12-01-10-00-00" of batterystats and of own sessions. */
fun clockMs(clock: String): Long? =
    runCatching { SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).parse(clock)?.time }.getOrNull()

fun netType(caps: NetworkCapabilities?): Int = when {
    caps == null -> NET_NONE
    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NET_WIFI
    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NET_MOBILE
    else -> NET_NONE
}

fun currentNet(context: Context): Int {
    val cm = context.getSystemService(ConnectivityManager::class.java)
    return runCatching { netType(cm.getNetworkCapabilities(cm.activeNetwork)) }.getOrDefault(NET_NONE)
}

/** timeline.csv in filesDir: one line per event, appended. */
object TimelineStore {
    private fun file(context: Context) = File(context.filesDir, "timeline.csv")

    @Synchronized
    fun add(context: Context, e: TimelineEvent) {
        runCatching { file(context).appendText(Timeline.line(e) + "\n") }
    }

    @Synchronized
    fun load(context: Context): List<TimelineEvent> =
        runCatching { file(context).readLines().mapNotNull(Timeline::parse) }.getOrDefault(emptyList())

    /** Keeps the current session and the last 7 days. */
    @Synchronized
    fun prune(context: Context, keepFrom: Long) {
        val all = load(context)
        val kept = all.filter { it.t >= keepFrom }
        if (kept.size == all.size) return
        val target = AtomicFile(file(context))
        val stream = target.startWrite()
        try {
            stream.write(kept.joinToString("") { Timeline.line(it) + "\n" }.toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
        }
    }
}
