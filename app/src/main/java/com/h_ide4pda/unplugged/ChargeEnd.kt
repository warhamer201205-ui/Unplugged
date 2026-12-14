package com.h_ide4pda.unplugged

/* When the charge reached the limit and when the battery stopped taking current. */

const val END_HOLD_MS = 60_000L

enum class EndState { CHARGING, TOPPING_UP, REACHED, DONE }

object ChargeEnd {
    /**
     * The moment the current fell, once the smoothed current has stayed at 50 mA or less for
     * [END_HOLD_MS] after [limitAt]; null until then.
     */
    fun endedAt(samples: List<ChargeSample>, limitAt: Long): Long? {
        val after = samples.filter { it.t >= limitAt }
        if (after.isEmpty()) return null
        var first = after.size
        while (first > 0 && ChargeMath.smoothedNetMa(after.subList(0, first)) <= ChargeMath.IDLE_MA) first--
        if (first == after.size) return null
        // The average lags behind: go back to the first low reading itself.
        while (first > 0 && after[first - 1].netMa <= ChargeMath.IDLE_MA) first--
        return after[first].t.takeIf { after.last().t - it >= END_HOLD_MS }
    }

    /**
     * Marks the log after a new sample. A changed limit, or a new connection below the limit,
     * starts the marks over.
     */
    fun track(log: ChargeLog, previous: ChargeLog?, status: Int): ChargeLog {
        val last = log.samples.lastOrNull() ?: return log
        val now = limitReached(true, status, last.level, log.limit)
        val restart = previous != null && !now &&
            (previous.limit != log.limit || previous.parts.size != log.parts.size)
        var out = if (restart) log.copy(limitAt = null, reachedLevel = null, fullAt = null) else log
        if (out.limitAt == null && now) out = out.copy(limitAt = last.t, reachedLevel = minOf(last.level, out.limit))
        val reached = out.limitAt
        if (reached != null && out.fullAt == null) out = out.copy(fullAt = endedAt(Glue.currentSamples(out), reached))
        return out
    }

    fun state(log: ChargeLog): EndState = when {
        log.limitAt == null -> EndState.CHARGING
        log.fullAt != null -> EndState.DONE
        ChargeMath.smoothedNetMa(log.samples) > ChargeMath.IDLE_MA -> EndState.TOPPING_UP
        else -> EndState.REACHED
    }

    /** Whole minutes of charging after the limit; 0 when there was none or the end was not seen. */
    fun toppingMin(limitAt: Long?, fullAt: Long?): Int =
        if (limitAt == null || fullAt == null) 0 else ((fullAt - limitAt) / 60_000).toInt()
}

/** The headline after the limit; null while still charging towards it. */
fun endText(context: android.content.Context, log: ChargeLog): String? {
    val at = log.limitAt ?: return null
    val level = log.reachedLevel ?: log.limit
    return when (ChargeEnd.state(log)) {
        EndState.DONE -> context.getString(R.string.charged_to_at, level, clock(context, log.fullAt ?: at))
        EndState.TOPPING_UP -> context.getString(R.string.reached_topping, level, clock(context, at))
        else -> context.getString(R.string.reached_at, level, clock(context, at))
    }
}
