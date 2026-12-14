package com.h_ide4pda.unplugged

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/*
 * Gluing of charges and their history. One charge may consist of several connections (segments):
 * a short break with almost no discharge does not start a new one.
 */

const val GLUE_MS = 10 * 60_000L
const val GLUE_DROP_PERCENT = 2
/** A shorter connection does not name the source of the charge. */
const val SOURCE_MIN_MS = 30_000L

/** A connection continues the previous charge: at most 10 min later and at most 2% lower. */
fun canResume(unpluggedAt: Long, unpluggedLevel: Int, now: Long, level: Int) =
    now - unpluggedAt in 0..GLUE_MS && unpluggedLevel - level <= GLUE_DROP_PERCENT

data class Segment(
    val startAt: Long,
    val endAt: Long,
    val startLevel: Int,
    val endLevel: Int,
    val startCounterUah: Long,
    val endCounterUah: Long,
    val source: String,
)

/** One minute of a finished charge. */
data class ChartPoint(
    val t: Long,
    val watts: Double,
    val tempC: Double,
    val level: Int,
    /** Share of the time with the screen on, 0..1. */
    val screen: Double,
    /** The line is not connected to the previous point: there was a break. */
    val breakBefore: Boolean = false,
)

data class ChargeRecord(
    val startAt: Long,
    val endAt: Long,
    val startLevel: Int,
    val endLevel: Int,
    val gainPercent: Int,
    val gainMah: Double,
    val avgW: Double,
    val peakW: Double,
    val maxTempC: Double,
    val capacityMah: Double?,
    val segments: List<Segment>,
    val points: List<ChartPoint>,
    val limitAt: Long? = null,
    val reachedLevel: Int? = null,
    val fullAt: Long? = null,
) {
    val connectedMs get() = segments.sumOf { it.endAt - it.startAt }
}

object Glue {
    /** Gain in % and µAh summed over the segments; what was lost in a break is not subtracted. */
    fun gain(segments: List<Segment>): Pair<Int, Long> =
        segments.sumOf { it.endLevel - it.startLevel } to segments.sumOf {
            if (it.startCounterUah > 0 && it.endCounterUah > 0) it.endCounterUah - it.startCounterUah else 0L
        }

    fun breakMs(segments: List<Segment>): Long = segments.zipWithNext { a, b -> b.startAt - a.endAt }.sum()

    /**
     * Sources in order, without repeats in a row. Connections under 30 s (a cable that first reads
     * as mains, say) are left out; if all are that short, the longest one names the source.
     */
    fun sources(segments: List<Segment>): List<String> {
        val long = segments.filter { it.endAt - it.startAt >= SOURCE_MIN_MS }
            .ifEmpty { listOfNotNull(segments.maxByOrNull { it.endAt - it.startAt }) }
        return long.map { it.source }.fold(emptyList()) { acc, s -> if (acc.lastOrNull() == s) acc else acc + s }
    }

    /** Whole minutes of break to show; null when there was no break of at least a minute. */
    fun shownBreakMin(segments: List<Segment>): Int? =
        if (segments.size < 2) null else (breakMs(segments) / 60_000).toInt().takeIf { it >= 1 }

    fun breakBetween(segments: List<Segment>, before: Long, after: Long) =
        segments.drop(1).any { it.startAt > before && it.startAt <= after }

    /** The samples of the running connection: rates must not look across a break. */
    fun currentSamples(log: ChargeLog): List<ChargeSample> {
        val from = log.parts.lastOrNull()?.startAt ?: return log.samples
        return log.samples.filter { it.t >= from }
    }

    /** An unfinished charge that was evidently unplugged while nothing was watching. */
    fun isStale(log: ChargeLog, now: Long, level: Int): Boolean {
        val last = log.samples.lastOrNull() ?: return false
        return now - last.t > GLUE_MS && last.level - level > GLUE_DROP_PERCENT
    }

    /** Adds a sample: to the running charge, to a resumed one, or to a new one. */
    fun accept(data: ChargeData, s: ChargeSample, source: String, limit: Int): ChargeData {
        val resumed = data.paused?.takeIf { p ->
            val end = p.parts.lastOrNull()
            p.endedAt != null && end != null && canResume(p.endedAt, end.endLevel, s.t, s.level)
        }
        val base = data.current ?: resumed?.copy(endedAt = null)
            ?: ChargeLog(s.t, s.level, s.counterUah, source, limit)
        val parts = if (base.samples.isEmpty()) emptyList() else base.parts
        val open = parts.lastOrNull()
        val newSegment = open == null || (data.current == null) || open.source != source
        val segments = if (newSegment) {
            parts + Segment(s.t, s.t, s.level, s.level, s.counterUah, s.counterUah, source)
        } else {
            parts.dropLast(1) + open!!.copy(endAt = s.t, endLevel = s.level, endCounterUah = s.counterUah)
        }
        return data.copy(
            current = base.copy(
                source = source, limit = limit, segments = segments,
                samples = ChargeMath.capSamples(base.samples + s),
            ),
            paused = null,
        )
    }

    /** The cable is out. The samples stay for [GLUE_MS] in case the charge continues. */
    fun finish(data: ChargeData, now: Long): ChargeData {
        val log = data.current ?: return data
        val lastT = log.samples.lastOrNull()?.t ?: return data.copy(current = null)
        val endedAt = if (now - lastT > 120_000) lastT else now
        val result = ChargeMath.summarize(log)
        val others = data.estimates.filterNot { it.chargeId == log.connectedAt }
        return data.copy(
            current = null,
            paused = log.copy(endedAt = endedAt),
            last = result?.first ?: data.last,
            estimates = result?.second?.let { (others + it).takeLast(50) } ?: data.estimates,
        )
    }

    fun purge(data: ChargeData, now: Long): ChargeData {
        val ended = data.paused?.endedAt ?: return data
        return if (now - ended > GLUE_MS) data.copy(paused = null) else data
    }

    /** Thinned to one point a minute, time weighted (samples are denser with the screen on). */
    fun points(log: ChargeLog): List<ChartPoint> {
        val parts = log.parts
        val groups = LinkedHashMap<Pair<Int, Long>, MutableList<Int>>()
        log.samples.forEachIndexed { i, s ->
            val segment = parts.indexOfLast { it.startAt <= s.t }.coerceAtLeast(0)
            groups.getOrPut(segment to (s.t - log.connectedAt) / 60_000) { mutableListOf() }.add(i)
        }
        var previousSegment = -1
        return groups.map { (key, indices) ->
            val weights = indices.map { i ->
                val next = log.samples.getOrNull(i + 1)
                if (next == null || Glue.breakBetween(parts, log.samples[i].t, next.t)) 5_000.0
                else (next.t - log.samples[i].t).coerceIn(1L, 60_000L).toDouble()
            }
            val total = weights.sum()
            fun mean(value: (ChargeSample) -> Double) =
                indices.indices.sumOf { value(log.samples[indices[it]]) * weights[it] } / total
            val isBreak = previousSegment >= 0 && previousSegment != key.first
            previousSegment = key.first
            ChartPoint(
                log.samples[indices.first()].t,
                mean { ChargeMath.powerW(it.ma, it.volt) },
                mean { it.tempC },
                log.samples[indices.last()].level,
                mean { if (it.screenOn) 1.0 else 0.0 },
                isBreak,
            )
        }
    }

    /** Null for a charge (glued as a whole) that gained less than 1%. */
    fun record(log: ChargeLog): ChargeRecord? {
        if (log.samples.size < 2) return null
        val parts = log.parts
        val (percent, uah) = gain(parts)
        if (percent < 1) return null
        val (avg, peak) = ChargeMath.avgPeakW(log.samples)
        return ChargeRecord(
            log.connectedAt, parts.last().endAt, parts.first().startLevel, parts.last().endLevel,
            percent, uah / 1000.0, avg, peak, log.samples.maxOf { it.tempC },
            ChargeMath.estimateCapacityMah(uah, percent), parts, points(log),
            log.limitAt, log.reachedLevel, log.fullAt,
        )
    }

    /** Newest first, one record per charge, 30 at most. */
    fun upsert(history: List<ChargeRecord>, record: ChargeRecord): List<ChargeRecord> =
        (listOf(record) + history.filterNot { it.startAt == record.startAt })
            .sortedByDescending { it.startAt }.take(30)
}

object HistoryJson {
    fun segment(s: Segment) = JSONArray(
        listOf(s.startAt, s.endAt, s.startLevel, s.endLevel, s.startCounterUah, s.endCounterUah, s.source),
    )

    fun segments(a: JSONArray?): List<Segment> = if (a == null) emptyList() else List(a.length()) {
        val s = a.getJSONArray(it)
        Segment(s.getLong(0), s.getLong(1), s.getInt(2), s.getInt(3), s.getLong(4), s.getLong(5), s.getString(6))
    }

    private fun round(v: Double) = Math.round(v * 100) / 100.0

    fun toJson(list: List<ChargeRecord>) = JSONArray(list.map { r ->
        JSONObject().apply {
            put("startAt", r.startAt)
            put("endAt", r.endAt)
            put("startLevel", r.startLevel)
            put("endLevel", r.endLevel)
            put("gainPercent", r.gainPercent)
            put("gainMah", r.gainMah)
            put("avgW", r.avgW)
            put("peakW", r.peakW)
            put("maxTemp", r.maxTempC)
            putOpt("capacity", r.capacityMah)
            putOpt("limitAt", r.limitAt)
            putOpt("reachedLevel", r.reachedLevel)
            putOpt("fullAt", r.fullAt)
            put("segments", JSONArray(r.segments.map(::segment)))
            put("points", JSONArray(r.points.map {
                JSONArray(listOf(it.t, round(it.watts), round(it.tempC), it.level, round(it.screen), if (it.breakBefore) 1 else 0))
            }))
        }
    })

    fun fromJson(a: JSONArray): List<ChargeRecord> = List(a.length()) { i ->
        val o = a.getJSONObject(i)
        val points = o.getJSONArray("points")
        ChargeRecord(
            o.getLong("startAt"), o.getLong("endAt"), o.getInt("startLevel"), o.getInt("endLevel"),
            o.getInt("gainPercent"), o.getDouble("gainMah"), o.getDouble("avgW"), o.getDouble("peakW"),
            o.getDouble("maxTemp"), if (o.has("capacity")) o.getDouble("capacity") else null,
            segments(o.getJSONArray("segments")),
            List(points.length()) {
                val p = points.getJSONArray(it)
                ChartPoint(p.getLong(0), p.getDouble(1), p.getDouble(2), p.getInt(3), p.getDouble(4), p.getInt(5) == 1)
            },
            if (o.has("limitAt")) o.getLong("limitAt") else null,
            if (o.has("reachedLevel")) o.getInt("reachedLevel") else null,
            if (o.has("fullAt")) o.getLong("fullAt") else null,
        )
    }
}

/** charges.json in filesDir: the last 30 charges. */
object ChargeHistoryStore {
    val state = mutableStateOf(emptyList<ChargeRecord>())
    private var loaded = false

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "charges.json"))

    @Synchronized
    fun get(context: Context): List<ChargeRecord> {
        if (!loaded) {
            state.value = runCatching { HistoryJson.fromJson(JSONArray(String(file(context).readFully()))) }
                .getOrDefault(emptyList())
            loaded = true
        }
        return state.value
    }

    @Synchronized
    fun save(context: Context, record: ChargeRecord) {
        val new = Glue.upsert(get(context), record)
        state.value = new
        val target = file(context)
        val stream = target.startWrite()
        try {
            stream.write(HistoryJson.toJson(new).toString().toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
        }
    }
}
