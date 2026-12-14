package com.h_ide4pda.unplugged

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.AtomicFile
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/*
 * Charging mode. Samples are taken only while a cable is connected and live in memory (and in
 * charge.json, so a restart does not lose them). When the cable is pulled the samples are
 * dropped: only a summary of the last charge and the capacity estimates are kept.
 */

data class ChargeSample(
    val t: Long,
    val level: Int,
    /** Charging current in mA, always positive; 0 when not charging. */
    val ma: Double,
    val volt: Double,
    val tempC: Double,
    val counterUah: Long,
    val screenOn: Boolean = false,
    /** Signed battery current: negative when the battery drains although the cable is in. */
    val netMa: Double = ma,
)

data class ChargeLog(
    val connectedAt: Long,
    val startLevel: Int,
    val startCounterUah: Long,
    /** AC, USB, WIRELESS or DOCK. */
    val source: String,
    val limit: Int,
    val samples: List<ChargeSample> = emptyList(),
    val limitAt: Long? = null,
    /** What BatteryManager.computeChargeTimeRemaining() last returned, in ms (−1 = unknown). */
    val systemEtaMs: Long = -1,
    val segments: List<Segment> = emptyList(),
    /** Set while the charge waits for a possible continuation. */
    val endedAt: Long? = null,
    /** Level shown with [limitAt]. */
    val reachedLevel: Int? = null,
    /** When the current fell after the limit. */
    val fullAt: Long? = null,
) {
    /** The segments; a log written by 0.1.7 has none and counts as one connection. */
    val parts: List<Segment>
        get() = segments.ifEmpty {
            val last = samples.lastOrNull()
            if (last == null) emptyList() else listOf(
                Segment(connectedAt, last.t, startLevel, last.level, startCounterUah, last.counterUah, source),
            )
        }
}

data class ChargeSummary(
    val startAt: Long,
    val endAt: Long,
    val startLevel: Int,
    val endLevel: Int,
    val gainPercent: Int,
    val gainMah: Double,
    val avgW: Double,
    val peakW: Double,
    val capacityMah: Double?,
    val source: String,
)

data class CapacityEstimate(
    val at: Long, val gainPercent: Int, val gainMah: Double, val capacityMah: Double,
    /** Start of the charge it came from, so a continued charge replaces its own estimate. */
    val chargeId: Long = 0,
)

data class ChargeData(
    val current: ChargeLog? = null,
    val last: ChargeSummary? = null,
    val estimates: List<CapacityEstimate> = emptyList(),
    val paused: ChargeLog? = null,
)

object ChargeMath {
    /** Above this a current is not believable for a phone. */
    const val MAX_MA = 20_000.0
    private const val MICRO_THRESHOLD = 20_000.0
    const val WINDOW_MS = 4 * 60_000L
    const val MAX_SAMPLES = 3000
    const val SMOOTH_COUNT = 3
    const val SMOOTH_MS = 15_000L
    /** A smaller battery current than this counts as "not charging". */
    const val IDLE_MA = 50.0
    const val MIN_GAIN_PERCENT = 10
    const val ESTIMATES_USED = 5

    /**
     * Charging current in mA, positive. BATTERY_PROPERTY_CURRENT_NOW is in µA on most phones and its
     * sign differs between vendors, so the sign is dropped (the status tells whether it charges) and
     * a small value is taken as already being mA. When the property is 0, Long.MIN_VALUE or
     * unbelievable, the current comes from the CHARGE_COUNTER delta ([deltaMa]).
     */
    fun currentMa(rawUa: Long, charging: Boolean, deltaMa: Double?): Double {
        if (!charging) return 0.0
        val fromProperty = if (rawUa == 0L || rawUa == Long.MIN_VALUE) null else {
            val a = abs(rawUa.toDouble())
            if (a >= MICRO_THRESHOLD) a / 1000 else a
        }
        return fromProperty?.takeIf { it in 1.0..MAX_MA } ?: deltaMa?.coerceAtLeast(0.0) ?: 0.0
    }

    /** Current from two counter readings (µAh) and their times. */
    fun currentFromCounter(c1Uah: Long, t1: Long, c2Uah: Long, t2: Long): Double? {
        val dt = t2 - t1
        if (dt <= 0) return null
        return (c2Uah - c1Uah) / 1000.0 / (dt / 3_600_000.0)
    }

    fun powerW(ma: Double, volt: Double) = ma / 1000.0 * volt

    /**
     * Signed battery current. The vendor's sign of CURRENT_NOW is learned while charging
     * ([chargeSign]); without it the status and the counter delta decide the direction.
     */
    fun netMa(rawUa: Long, charging: Boolean, discharging: Boolean, chargeSign: Int, deltaMa: Double?): Double {
        if (rawUa == 0L || rawUa == Long.MIN_VALUE) return deltaMa ?: 0.0
        val a = abs(rawUa.toDouble())
        val ma = if (a >= MICRO_THRESHOLD) a / 1000 else a
        if (ma > MAX_MA) return deltaMa ?: 0.0
        val negative = when {
            charging -> false
            chargeSign != 0 -> (if (rawUa > 0) 1 else -1) != chargeSign
            discharging -> true
            else -> deltaMa != null && deltaMa < 0
        }
        return if (negative) -ma else ma
    }

    /** The samples averaged for the value at [index]: up to 3, none older than about 15 s. */
    private fun recent(samples: List<ChargeSample>, index: Int): List<ChargeSample> {
        val end = samples[index].t
        return samples.subList(maxOf(0, index - SMOOTH_COUNT + 1), index + 1)
            .filter { end - it.t <= SMOOTH_MS + 1_000 }
    }

    /** The one power shown everywhere; raw values are only for calculations. */
    fun smoothedW(samples: List<ChargeSample>, index: Int = samples.lastIndex): Double =
        if (index < 0) 0.0 else recent(samples, index).map { powerW(it.ma, it.volt) }.average()

    fun smoothedNetMa(samples: List<ChargeSample>): Double =
        if (samples.isEmpty()) 0.0 else recent(samples, samples.lastIndex).map { it.netMa }.average()

    /** Time spans with the screen on; a sample's state holds until the next sample. */
    fun screenOnIntervals(samples: List<ChargeSample>): List<Pair<Long, Long>> {
        val out = mutableListOf<Pair<Long, Long>>()
        for (i in 0 until samples.size - 1) {
            if (!samples[i].screenOn) continue
            val from = samples[i].t
            val to = samples[i + 1].t
            if (out.isNotEmpty() && out.last().second == from) out[out.lastIndex] = out.last().first to to
            else out += from to to
        }
        return out
    }

    /** The last 3–5 minutes (4) of charging, ending at the last sample. */
    fun window(samples: List<ChargeSample>): List<ChargeSample> {
        val end = samples.lastOrNull()?.t ?: return emptyList()
        return samples.filter { it.t >= end - WINDOW_MS }
    }

    /** Charge speed in %/min over [window]; needs at least a minute of data. */
    fun speedPctPerMin(window: List<ChargeSample>, capacityMah: Double?): Double? {
        if (window.size < 2) return null
        val a = window.first()
        val b = window.last()
        val minutes = (b.t - a.t) / 60_000.0
        if (minutes < 1.0) return null
        val percent = if (capacityMah != null && a.counterUah > 0 && b.counterUah > 0) {
            (b.counterUah - a.counterUah) / 1000.0 / capacityMah * 100
        } else {
            (b.level - a.level).toDouble()
        }
        return percent / minutes
    }

    /** Minutes to the limit: by the average current and the capacity, else by the speed. */
    fun etaMinutes(level: Int, limit: Int, capacityMah: Double?, avgMa: Double?, speedPctPerMin: Double?): Double? {
        if (level >= limit) return 0.0
        if (capacityMah != null && avgMa != null && avgMa >= 10) {
            return (limit - level) / 100.0 * capacityMah / avgMa * 60
        }
        if (speedPctPerMin != null && speedPctPerMin > 0.01) return (limit - level) / speedPctPerMin
        return null
    }

    /** Capacity from one charge: Δ counter ÷ Δ% × 100. Not trusted below a 10% gain. */
    fun estimateCapacityMah(gainUah: Long, gainPercent: Int): Double? {
        if (gainPercent < MIN_GAIN_PERCENT || gainUah <= 0) return null
        return gainUah / 1000.0 / gainPercent * 100
    }

    /** Mean of the last estimates and how many were used. */
    fun averageCapacity(estimates: List<CapacityEstimate>): Pair<Double, Int>? {
        val used = estimates.takeLast(ESTIMATES_USED)
        if (used.isEmpty()) return null
        return used.map { it.capacityMah }.average() to used.size
    }

    fun avgPeakW(samples: List<ChargeSample>): Pair<Double, Double> {
        val watts = samples.filter { it.ma > 0 }.map { powerW(it.ma, it.volt) }
        if (watts.isEmpty()) return 0.0 to 0.0
        return watts.average() to samples.indices.maxOf { smoothedW(samples, it) }
    }

    /** Keeps the memory bounded: the older half is thinned out. */
    fun capSamples(samples: List<ChargeSample>, max: Int = MAX_SAMPLES): List<ChargeSample> {
        if (samples.size <= max) return samples
        val half = samples.size / 2
        return samples.take(half).filterIndexed { i, _ -> i % 2 == 0 } + samples.drop(half)
    }

    /** Totals of a finished charge, and the capacity estimate if the gain was big enough. */
    fun summarize(log: ChargeLog): Pair<ChargeSummary, CapacityEstimate?>? {
        val last = log.samples.lastOrNull() ?: return null
        if (log.samples.size < 2) return null
        val (gainPercent, gainUah) = Glue.gain(log.parts)
        val capacity = estimateCapacityMah(gainUah, gainPercent)
        val (avg, peak) = avgPeakW(log.samples)
        val summary = ChargeSummary(
            log.connectedAt, last.t, log.startLevel, last.level, gainPercent, gainUah / 1000.0,
            avg, peak, capacity, log.source,
        )
        return summary to capacity?.let { CapacityEstimate(last.t, gainPercent, gainUah / 1000.0, it, log.connectedAt) }
    }

    /** Own estimate first; the system's one only when ours is not available. */
    fun eta(log: ChargeLog, limit: Int, capacityMah: Double?): Double? {
        val last = log.samples.lastOrNull() ?: return null
        val window = window(Glue.currentSamples(log))
        val avg = window.takeIf { it.isNotEmpty() }?.map { it.ma }?.average()
        return etaMinutes(last.level, limit, capacityMah, avg, speedPctPerMin(window, capacityMah))
            ?: log.systemEtaMs.takeIf { it > 0 }?.let { it / 60_000.0 }
    }
}

/** Mean of the charge estimates, else the firmware value, else the rated one entered by hand. */
fun capacityFor(context: Context, firmwareMah: Double?): Double? =
    ChargeMath.averageCapacity(ChargeStore.get(context).estimates)?.first
        ?: firmwareMah
        ?: context.getSharedPreferences("settings", 0).getInt("rated", 0).takeIf { it > 0 }?.toDouble()

/** What to say after the limit instead of a power; null while the battery still takes current. */
fun idleText(context: Context, samples: List<ChargeSample>): String? {
    if (samples.isEmpty()) return null
    val ma = ChargeMath.smoothedNetMa(samples)
    return when {
        abs(ma) < ChargeMath.IDLE_MA -> context.getString(R.string.charge_idle)
        ma < 0 -> context.getString(R.string.charge_draining, num(-ma, 0))
        else -> null
    }
}

fun sourceKind(plugged: Int) = when (plugged) {
    2 -> "USB"
    4 -> "WIRELESS"
    8 -> "DOCK"
    else -> "AC"
}

object ChargeJson {
    private fun sampleJson(s: ChargeSample) = JSONArray(listOf(s.t, s.level, s.ma, s.volt, s.tempC, s.counterUah, s.screenOn, s.netMa))

    private fun sampleFrom(a: JSONArray) =
        ChargeSample(
            a.getLong(0), a.getInt(1), a.getDouble(2), a.getDouble(3), a.getDouble(4), a.getLong(5),
            a.optBoolean(6), a.optDouble(7, a.getDouble(2)),
        )

    private fun logJson(c: ChargeLog) = JSONObject().apply {
        put("connectedAt", c.connectedAt)
        put("startLevel", c.startLevel)
        put("startCounter", c.startCounterUah)
        put("source", c.source)
        put("limit", c.limit)
        putOpt("limitAt", c.limitAt)
        put("systemEta", c.systemEtaMs)
        put("samples", JSONArray(c.samples.map(::sampleJson)))
        if (c.segments.isNotEmpty()) put("segments", JSONArray(c.segments.map(HistoryJson::segment)))
        putOpt("endedAt", c.endedAt)
        putOpt("reachedLevel", c.reachedLevel)
        putOpt("fullAt", c.fullAt)
    }

    private fun logFrom(c: JSONObject): ChargeLog {
        val samples = c.getJSONArray("samples")
        return ChargeLog(
            c.getLong("connectedAt"), c.getInt("startLevel"), c.getLong("startCounter"),
            c.getString("source"), c.getInt("limit"),
            List(samples.length()) { sampleFrom(samples.getJSONArray(it)) },
            if (c.has("limitAt")) c.getLong("limitAt") else null,
            c.optLong("systemEta", -1),
            HistoryJson.segments(c.optJSONArray("segments")),
            if (c.has("endedAt")) c.getLong("endedAt") else null,
            if (c.has("reachedLevel")) c.getInt("reachedLevel") else null,
            if (c.has("fullAt")) c.getLong("fullAt") else null,
        )
    }

    fun toJson(d: ChargeData) = JSONObject().apply {
        d.current?.let { put("current", logJson(it)) }
        d.paused?.let { put("paused", logJson(it)) }
        d.last?.let { s ->
            put("last", JSONObject().apply {
                put("startAt", s.startAt)
                put("endAt", s.endAt)
                put("startLevel", s.startLevel)
                put("endLevel", s.endLevel)
                put("gainPercent", s.gainPercent)
                put("gainMah", s.gainMah)
                put("avgW", s.avgW)
                put("peakW", s.peakW)
                putOpt("capacity", s.capacityMah)
                put("source", s.source)
            })
        }
        put("estimates", JSONArray(d.estimates.map {
            JSONObject().put("at", it.at).put("gainPercent", it.gainPercent)
                .put("gainMah", it.gainMah).put("capacity", it.capacityMah).put("charge", it.chargeId)
        }))
    }

    fun fromJson(o: JSONObject): ChargeData {
        val estimates = o.optJSONArray("estimates")
        return ChargeData(
            current = o.optJSONObject("current")?.let(::logFrom),
            paused = o.optJSONObject("paused")?.let(::logFrom),
            last = o.optJSONObject("last")?.let { s ->
                ChargeSummary(
                    s.getLong("startAt"), s.getLong("endAt"), s.getInt("startLevel"), s.getInt("endLevel"),
                    s.getInt("gainPercent"), s.getDouble("gainMah"), s.getDouble("avgW"), s.getDouble("peakW"),
                    if (s.has("capacity")) s.getDouble("capacity") else null, s.getString("source"),
                )
            },
            estimates = estimates?.let { a ->
                List(a.length()) {
                    val e = a.getJSONObject(it)
                    CapacityEstimate(e.getLong("at"), e.getInt("gainPercent"), e.getDouble("gainMah"), e.getDouble("capacity"), e.optLong("charge"))
                }
            }.orEmpty(),
        )
    }
}

/** charge.json in filesDir; [state] is what the charging screen watches. */
object ChargeStore {
    val state = mutableStateOf(ChargeData())
    private var loaded = false
    private var persistedAt = 0L

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "charge.json"))

    @Synchronized
    fun get(context: Context): ChargeData {
        if (!loaded) {
            state.value = runCatching { ChargeJson.fromJson(JSONObject(String(file(context).readFully()))) }
                .getOrDefault(ChargeData())
            loaded = true
        }
        return state.value
    }

    /** Written at once when [persist] is set, otherwise at most once a minute. */
    @Synchronized
    fun update(context: Context, persist: Boolean, change: (ChargeData) -> ChargeData): ChargeData {
        val new = change(get(context))
        state.value = new
        val now = SystemClock.elapsedRealtime()
        if (persist || now - persistedAt >= 60_000) {
            persistedAt = now
            val target = file(context)
            val stream = target.startWrite()
            try {
                stream.write(ChargeJson.toJson(new).toString().toByteArray())
                target.finishWrite(stream)
            } catch (e: Exception) {
                target.failWrite(stream)
            }
        }
        return new
    }
}

/** One sample per call, called by the service's timer and by the charging screen while it is open. */
object ChargeRecorder {
    private const val MIN_GAP_MS = 4_000L
    private const val DELTA_MIN_MS = 15_000L

    @Synchronized
    fun sample(context: Context) {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        var data = ChargeStore.get(context)
        val now = System.currentTimeMillis()
        if (plugged == 0) {
            if (data.current != null) finish(context, now)
            else if (Glue.purge(data, now) != data) ChargeStore.update(context, persist = true) { Glue.purge(it, now) }
            return
        }
        val last = data.current?.samples?.lastOrNull()
        if (last != null && now - last.t < MIN_GAP_MS) return

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 /
            intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
        data.current?.let {
            if (Glue.isStale(it, now, level)) {
                finish(context, now)
                data = ChargeStore.get(context)
            }
        }
        val manager = context.getSystemService(BatteryManager::class.java)
        val counter = manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).coerceAtLeast(0)
        val delta = data.current?.samples?.lastOrNull()?.takeIf { now - it.t >= DELTA_MIN_MS && it.counterUah > 0 && counter > 0 }
            ?.let { ChargeMath.currentFromCounter(it.counterUah, it.t, counter, now) }
        val raw = manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING
        val ma = ChargeMath.currentMa(raw, charging, delta)
        val prefs = context.getSharedPreferences("charge", 0)
        var sign = prefs.getInt("sign", 0)
        // Only a clear charging current teaches the sign.
        if (charging && raw != Long.MIN_VALUE && ma > 500 && raw != 0L) {
            val seen = if (raw > 0) 1 else -1
            if (seen != sign) {
                sign = seen
                prefs.edit().putInt("sign", sign).apply()
            }
        }
        val net = ChargeMath.netMa(raw, charging, status == BatteryManager.BATTERY_STATUS_DISCHARGING, sign, delta)
        val screenOn = context.getSystemService(PowerManager::class.java).isInteractive
        val voltRaw = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val volt = if (voltRaw > 100) voltRaw / 1000.0 else voltRaw.toDouble()
        val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
        if (data.current == null) refreshSystemLimit(context)
        val limit = AppSettings.chargeLimit(context)
        val systemEta = runCatching { manager.computeChargeTimeRemaining() }.getOrDefault(-1L)
        val sample = ChargeSample(now, level, ma, volt, temp, counter, screenOn, net)
        val previous = data.current ?: data.paused
        val updated = ChargeStore.update(context, persist = data.current == null) { d ->
            val next = Glue.accept(d, sample, sourceKind(plugged), limit)
            val log = ChargeEnd.track(next.current!!, previous, status)
            next.copy(current = log.copy(systemEtaMs = systemEta))
        }
        val log = updated.current!!
        // The marks must survive a restart, so they are written at once.
        if (log.limitAt != previous?.limitAt || log.fullAt != previous?.fullAt) {
            ChargeStore.update(context, persist = true) { it }
        }
        val known = raw != Long.MIN_VALUE
        AppSettings.setLearnedLimit(
            context,
            learnLimit(
                AppSettings.learnedLimit(context), status, level,
                if (known) ChargeMath.smoothedNetMa(Glue.currentSamples(log)) else null,
            ),
        )
    }

    /** The cable is out: totals go to the history. */
    private fun finish(context: Context, now: Long) {
        val log = ChargeStore.get(context).current ?: return
        Glue.record(log)?.let { ChargeHistoryStore.save(context, it) }
        ChargeStore.update(context, persist = true) { Glue.finish(it, now) }
    }
}
