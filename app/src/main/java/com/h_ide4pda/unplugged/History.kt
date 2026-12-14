package com.h_ide4pda.unplugged

data class Snapshot(
    val time: Long,
    val level: Int,
    val chargeUah: Long,
    val charging: Boolean,
    val session: String,
    val amountUpper: Int,
)

/** [sessionMax] and [firstTime] are kept apart so trimming snapshots never loses cycles. */
data class History(
    val snapshots: List<Snapshot> = emptyList(),
    val sessionMax: Map<String, Int> = emptyMap(),
    val firstTime: Long? = null,
) {
    fun add(s: Snapshot): History {
        // A shifted start clock is the same session: it is renamed, not counted twice.
        val last = snapshots.lastOrNull()
        val old = last?.takeIf {
            it.session != s.session && s.amountUpper >= it.amountUpper &&
                sameStart(it.session.toLongOrNull(), s.session.toLongOrNull())
        }?.session
        val list = if (old == null) snapshots else snapshots.map { if (it.session == old) it.copy(session = s.session) else it }
        val max = if (old == null) sessionMax else sessionMax - old
        val before = maxOf(sessionMax[s.session] ?: 0, old?.let { sessionMax[it] } ?: 0)
        return History(
            (list + s).takeLast(LIMIT),
            max + (s.session to maxOf(before, s.amountUpper)),
            firstTime ?: s.time,
        )
    }

    /** Sessions stored as local clock strings get epoch keys, in the current time zone. */
    fun withEpochKeys(): History {
        val max = HashMap<String, Int>()
        sessionMax.forEach { (key, value) -> sessionKey(key).let { max[it] = maxOf(max[it] ?: 0, value) } }
        return History(snapshots.map { it.copy(session = sessionKey(it.session)) }, max, firstTime)
    }

    val cycles: Double get() = sessionMax.values.sum() / 100.0

    /**
     * The part of a session before the first sign of charging. Android keeps the old start time
     * while the phone is on the charger, so later snapshots of the same session are cut off.
     */
    private fun discharge(list: List<Snapshot>): List<Snapshot> {
        val result = ArrayList<Snapshot>()
        for (s in list.sortedBy { it.time }) {
            if (s.charging || (result.isNotEmpty() && s.level > result.last().level)) break
            result.add(s)
        }
        return result
    }

    /** Capacity estimates in mAh, oldest first. */
    fun estimates(): List<Double> = snapshots.groupBy { it.session }.values
        .map(::discharge)
        .filter { it.size >= 2 }
        .sortedBy { it.first().time }
        .mapNotNull {
            val drop = it.first().level - it.last().level
            val used = it.first().chargeUah - it.last().chargeUah
            val valid = it.first().chargeUah > 0 && it.last().chargeUah > 0 && used > 0
            if (drop >= 50 && valid) used.toDouble() / drop * 100 / 1000 else null
        }

    /** Median of the last three estimates; null until there are three. */
    fun capacity(): Double? = estimates().takeLast(3).takeIf { it.size == 3 }?.sorted()?.get(1)

    /** Time of the first snapshot of the current session. */
    fun currentStart(): Long? {
        val last = snapshots.lastOrNull() ?: return null
        return snapshots.filter { it.session == last.session }.minOf { it.time }
    }

    fun currentDrop(): Int {
        val last = snapshots.lastOrNull() ?: return 0
        val part = discharge(snapshots.filter { it.session == last.session })
        if (part.size < 2) return 0
        return (part.first().level - part.last().level).coerceAtLeast(0)
    }

    companion object { const val LIMIT = 2000 }
}
