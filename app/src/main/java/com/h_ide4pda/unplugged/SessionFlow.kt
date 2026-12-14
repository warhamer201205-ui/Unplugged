package com.h_ide4pda.unplugged

/*
 * The discharge-session logic of a connection as pure steps, so that it can be tested: the service
 * only feeds it battery events and snapshots and does what a step asks for.
 *
 * The rule that was broken before 0.1.12: "limit handled" (limitReached, decided) is set only
 * together with a saved snapshot. If the snapshot cannot be taken the charge stays "reached but not
 * handled", it is tried again while the cable is in, and once more right after the cable is pulled.
 */

/** What the service saw on ACTION_BATTERY_CHANGED. */
data class BatteryNow(val level: Int, val plugType: Int, val status: Int) {
    val plugged get() = plugType != 0
}

/** A snapshot of all counters is wanted; [atUnplug]: the cable is already out. */
data class SnapshotRequest(val level: Int, val source: ChargeSource, val gain: Int, val atUnplug: Boolean)

data class Step(
    val state: SessionState,
    val logs: List<String> = emptyList(),
    val request: SnapshotRequest? = null,
    /** Set when the snapshot waits for the user's answer. */
    val ask: SnapshotRequest? = null,
    val cancelQuestion: Boolean = false,
)

object SessionFlow {
    /** After this the snapshot of a charge that missed it is not taken any more. */
    const val AFTER_UNPLUG_MS = 30 * 60_000L

    fun onBattery(state: SessionState, b: BatteryNow, limit: ChargeLimit, now: Long, canRead: Boolean): Step {
        var s = state
        val logs = mutableListOf<String>()
        var cancel = false
        if (b.plugged && !s.charge.connected) {
            val at = s.charge.unplugAtMs
            val was = s.charge.unplugLevel
            val continues = at != null && was != null && canResume(at, was, now, b.level)
            s = s.connect(b.level, sourceOf(b.plugType), now)
            cancel = s.pending == null
            logs += "plugged in: ${s.charge.source} (plug ${b.plugType}) at ${b.level}%, " +
                if (continues) "continues the charge (carried ${s.charge.carriedGain}%, handled=${s.charge.decided})" else "new charge"
        } else if (!b.plugged && s.charge.connected) {
            val before = s.charge
            s = s.disconnect(now, b.level)
            val handled = if (before.limitReached) "handled" else if (before.reached) "reached, NOT handled" else "not reached"
            logs += "unplugged at ${b.level}% after ${before.source}: limit $handled, decided=${s.charge.decided}"
        }
        val c = s.charge
        var request: SnapshotRequest? = null
        if (b.plugged) {
            if (!c.limitReached && limitReached(true, b.status, b.level, limit.percent)) {
                var next = c
                if (!c.reached) {
                    logs += "limit reached at ${b.level}%: limit ${limit.percent}% (${limit.source.name.lowercase()}), status ${b.status}"
                    next = next.copy(reached = true)
                }
                val gain = next.gain(b.level)
                if (gain <= 0) {
                    next = next.copy(limitReached = true)
                    logs += "decision: nothing, plugged in at the limit (gain $gain%)"
                } else if (canRead) {
                    request = SnapshotRequest(b.level, next.source, gain, false)
                }
                s = s.copy(charge = next)
            }
        } else if (!c.connected && c.reached && !c.decided) {
            val at = c.unplugAtMs
            val level = c.unplugLevel
            if (at != null && level != null && now - at <= AFTER_UNPLUG_MS && c.gain(level) > 0 && canRead) {
                logs += "no snapshot was saved before unplug: taking it now"
                request = SnapshotRequest(level, c.source, c.gain(level), true)
            }
        }
        return Step(s, logs, request, cancelQuestion = cancel)
    }

    /** A snapshot arrived: it is stored first, only then the charge counts as handled. */
    fun onSnapshot(state: SessionState, req: SnapshotRequest, stats: Stats, now: Long): Step {
        val connected = state.charge.connected
        if (req.atUnplug && connected) {
            return Step(state, listOf("snapshot dropped: the cable is in again"))
        }
        val logs = mutableListOf<String>()
        val snap = SessionSnap(stats, now, req.level, req.source, req.gain)
        var s = state.copy(
            pending = snap,
            charge = state.charge.copy(decided = true, limitReached = connected),
        )
        logs += "snapshot saved at ${req.level}% (system statistics since ${stats.startClock})"
        if (decide(req.source, req.gain) == Decision.AUTO) {
            s = s.applyPending()
            logs += "decision: auto reset, ${req.source} and +${req.gain}% >= $AUTO_GAIN_PERCENT%; snapshot applied" +
                if (connected) "" else ", started at the unplug time"
            return Step(s, logs)
        }
        logs += "decision: ask, ${req.source} and +${req.gain}% (auto needs GRID and >= $AUTO_GAIN_PERCENT%)"
        return Step(s, logs, ask = req)
    }
}
