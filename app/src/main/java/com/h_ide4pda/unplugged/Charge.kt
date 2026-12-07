package com.h_ide4pda.unplugged

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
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
)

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

data class CapacityEstimate(val at: Long, val gainPercent: Int, val gainMah: Double, val capacityMah: Double)

data class ChargeData(
    val current: ChargeLog? = null,
    val last: ChargeSummary? = null,
    val estimates: List<CapacityEstimate> = emptyList(),
)

object ChargeMath {
    /** Above this a current is not believable for a phone. */
    const val MAX_MA = 20_000.0
    private const val MICRO_THRESHOLD = 20_000.0
    const val WINDOW_MS = 4 * 60_000L
    const val MAX_SAMPLES = 720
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
        return watts.average() to watts.max()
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
        val gainPercent = last.level - log.startLevel
        val gainUah = if (log.startCounterUah > 0 && last.counterUah > 0) last.counterUah - log.startCounterUah else 0L
        val capacity = estimateCapacityMah(gainUah, gainPercent)
        val (avg, peak) = avgPeakW(log.samples)
        val summary = ChargeSummary(
            log.connectedAt, last.t, log.startLevel, last.level, gainPercent, gainUah / 1000.0,
            avg, peak, capacity, log.source,
        )
        return summary to capacity?.let { CapacityEstimate(last.t, gainPercent, gainUah / 1000.0, it) }
    }

    /** Own estimate first; the system's one only when ours is not available. */
    fun eta(log: ChargeLog, limit: Int, capacityMah: Double?): Double? {
        val last = log.samples.lastOrNull() ?: return null
        val window = window(log.samples)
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

fun sourceKind(plugged: Int) = when (plugged) {
    2 -> "USB"
    4 -> "WIRELESS"
    8 -> "DOCK"
    else -> "AC"
}

object ChargeJson {
    private fun sampleJson(s: ChargeSample) = JSONArray(listOf(s.t, s.level, s.ma, s.volt, s.tempC, s.counterUah))

    private fun sampleFrom(a: JSONArray) =
        ChargeSample(a.getLong(0), a.getInt(1), a.getDouble(2), a.getDouble(3), a.getDouble(4), a.getLong(5))

    fun toJson(d: ChargeData) = JSONObject().apply {
        d.current?.let { c ->
            put("current", JSONObject().apply {
                put("connectedAt", c.connectedAt)
                put("startLevel", c.startLevel)
                put("startCounter", c.startCounterUah)
                put("source", c.source)
                put("limit", c.limit)
                putOpt("limitAt", c.limitAt)
                put("systemEta", c.systemEtaMs)
                put("samples", JSONArray(c.samples.map(::sampleJson)))
            })
        }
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
                .put("gainMah", it.gainMah).put("capacity", it.capacityMah)
        }))
    }

    fun fromJson(o: JSONObject): ChargeData {
        val estimates = o.optJSONArray("estimates")
        return ChargeData(
            current = o.optJSONObject("current")?.let { c ->
                val samples = c.getJSONArray("samples")
                ChargeLog(
                    c.getLong("connectedAt"), c.getInt("startLevel"), c.getLong("startCounter"),
                    c.getString("source"), c.getInt("limit"),
                    List(samples.length()) { sampleFrom(samples.getJSONArray(it)) },
                    if (c.has("limitAt")) c.getLong("limitAt") else null,
                    c.optLong("systemEta", -1),
                )
            },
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
                    CapacityEstimate(e.getLong("at"), e.getInt("gainPercent"), e.getDouble("gainMah"), e.getDouble("capacity"))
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
    private const val MIN_GAP_MS = 3_000L
    private const val DELTA_MIN_MS = 15_000L

    @Synchronized
    fun sample(context: Context) {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val data = ChargeStore.get(context)
        if (plugged == 0) {
            data.current?.let { finish(context, it) }
            return
        }
        val now = System.currentTimeMillis()
        val last = data.current?.samples?.lastOrNull()
        if (last != null && now - last.t < MIN_GAP_MS) return

        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 /
            intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
        val manager = context.getSystemService(BatteryManager::class.java)
        val counter = manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).coerceAtLeast(0)
        val delta = last?.takeIf { now - it.t >= DELTA_MIN_MS && it.counterUah > 0 && counter > 0 }
            ?.let { ChargeMath.currentFromCounter(it.counterUah, it.t, counter, now) }
        val ma = ChargeMath.currentMa(
            manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
            status == BatteryManager.BATTERY_STATUS_CHARGING,
            delta,
        )
        val voltRaw = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val volt = if (voltRaw > 100) voltRaw / 1000.0 else voltRaw.toDouble()
        val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
        val limit = AppSettings.chargeLimit(context)
        val systemEta = runCatching { manager.computeChargeTimeRemaining() }.getOrDefault(-1L)
        val sample = ChargeSample(now, level, ma, volt, temp, counter)
        ChargeStore.update(context, persist = data.current == null) { d ->
            val log = d.current ?: ChargeLog(now, level, counter, sourceKind(plugged), limit)
            val reached = log.limitAt ?: now.takeIf { limitReached(true, status, level, limit) }
            d.copy(
                current = log.copy(
                    samples = ChargeMath.capSamples(log.samples + sample),
                    limitAt = reached,
                    limit = limit,
                    systemEtaMs = systemEta,
                ),
            )
        }
    }

    /** The cable is out: keep the totals, drop the samples. */
    private fun finish(context: Context, log: ChargeLog) {
        ChargeStore.update(context, persist = true) { d ->
            val result = ChargeMath.summarize(log)
            d.copy(
                current = null,
                last = result?.first ?: d.last,
                estimates = result?.second?.let { (d.estimates + it).takeLast(50) } ?: d.estimates,
            )
        }
    }
}
