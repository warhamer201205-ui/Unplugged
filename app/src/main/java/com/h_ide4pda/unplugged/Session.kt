package com.h_ide4pda.unplugged

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Own discharge sessions. vivo does not reset batterystats when charging to its limit, so the
 * start of a session is decided here: when the limit is reached a snapshot of all counters is
 * stored, and the app shows "current − snapshot".
 */

enum class ChargeSource { GRID, PC }

enum class Decision { AUTO, ASK }

const val STATUS_FULL = 5
const val AUTO_GAIN_PERCENT = 20
val CHARGE_LIMITS = listOf(80, 85, 90, 95, 100)

private const val PLUGGED_USB = 2

/** USB is a computer; mains, wireless and dock are the charger. */
fun sourceOf(plugged: Int) = if (plugged == PLUGGED_USB) ChargeSource.PC else ChargeSource.GRID

/** The limit counts as reached once per connection: cable in, and the battery full or at the limit. */
fun limitReached(plugged: Boolean, status: Int, level: Int, limit: Int) =
    plugged && (status == STATUS_FULL || level >= limit)

fun decide(source: ChargeSource, gain: Int) =
    if (source == ChargeSource.GRID && gain >= AUTO_GAIN_PERCENT) Decision.AUTO else Decision.ASK

/** Everything the app shows, taken at one moment. */
data class SessionSnap(
    val stats: Stats,
    val atMs: Long,
    val level: Int,
    val source: ChargeSource?,
    val gain: Int,
)

/** [startedAtMs] and [startLevel] stay empty until the cable is pulled; then the snapshot time is shown. */
data class Active(val snap: SessionSnap, val startedAtMs: Long? = null, val startLevel: Int? = null)

data class ChargeState(
    val connected: Boolean = false,
    val connectLevel: Int = 0,
    val source: ChargeSource = ChargeSource.GRID,
    val limitReached: Boolean = false,
    val unplugAtMs: Long? = null,
    val unplugLevel: Int? = null,
    /** Gain of the earlier connections of the same (glued) charge. */
    val carriedGain: Int = 0,
    /** The limit was already handled in this charge: no second question or reset. */
    val decided: Boolean = false,
    /** The limit was reached in this charge; the snapshot may still be missing (then it is retried). */
    val reached: Boolean = false,
) {
    fun gain(level: Int) = carriedGain + level - connectLevel
}

data class SessionState(
    val active: Active? = null,
    val pending: SessionSnap? = null,
    val charge: ChargeState = ChargeState(),
) {
    /** A new charge drops the old question and its snapshot; a continued one keeps them. */
    fun connect(level: Int, source: ChargeSource, now: Long = System.currentTimeMillis()): SessionState {
        val at = charge.unplugAtMs
        val was = charge.unplugLevel
        if (at == null || was == null || !canResume(at, was, now, level)) {
            return copy(charge = ChargeState(connected = true, connectLevel = level, source = source), pending = null)
        }
        return copy(
            charge = ChargeState(
                connected = true, connectLevel = level, source = source,
                limitReached = charge.decided, carriedGain = charge.gain(was), decided = charge.decided,
            ),
        )
    }

    fun disconnect(now: Long, level: Int) = copy(
        charge = charge.copy(
            connected = false, limitReached = false, unplugAtMs = now, unplugLevel = level,
            decided = charge.decided || (charge.limitReached && charge.gain(level) > 0),
        ),
        active = active?.let { if (it.startedAtMs == null) it.copy(startedAtMs = now, startLevel = level) else it },
    )

    /** "Yes": works after the cable is out too, the snapshot is already stored. */
    fun applyPending(): SessionState {
        val snap = pending ?: return this
        val unplugged = !charge.connected
        return copy(
            pending = null,
            active = Active(
                snap,
                startedAtMs = if (unplugged) charge.unplugAtMs else null,
                startLevel = if (unplugged) charge.unplugLevel else null,
            ),
        )
    }

    /** "From this moment". */
    fun startNow(raw: Stats, now: Long, level: Int) =
        copy(active = Active(SessionSnap(raw, now, level, null, 0), now, level))

    /** The system reset its statistics: our snapshots no longer match. */
    fun validFor(raw: Stats) = check(raw).first

    /**
     * [validFor] with what was done, for the log. A kept snapshot takes over a shifted start clock,
     * so that the shifts of several reboots do not add up.
     */
    fun check(raw: Stats): Pair<SessionState, List<String>> {
        val logs = mutableListOf<String>()
        fun keep(name: String, snap: SessionSnap): SessionSnap? {
            resetReason(snap.stats, raw)?.let {
                logs += "$name snapshot removed, the system statistics were reset: $it"
                return null
            }
            // The same moment printed in another time zone is not a shift.
            if (startEpoch(snap.stats) == startEpoch(raw)) return snap
            logs += "$name snapshot kept, start clock shifted ${snap.stats.startClock} -> ${raw.startClock}"
            return snap.copy(stats = snap.stats.copy(startClock = raw.startClock, startEpochMs = startEpoch(raw)))
        }
        val newActive = active?.let { a -> keep("active", a.snap)?.let { a.copy(snap = it) } }
        val newPending = pending?.let { keep("pending", it) }
        return copy(active = newActive, pending = newPending) to logs
    }

    fun shown(raw: Stats): Stats {
        val a = active ?: return raw
        val at = a.startedAtMs ?: a.snap.atMs
        val level = a.startLevel ?: a.snap.level
        return raw.minus(a.snap.stats).copy(startClock = clockString(at), startEpochMs = at, startLevel = level)
    }
}

/** One line per stored snapshot: what it says, what the system says and what becomes of it. */
fun startReport(state: SessionState, raw: Stats): List<String> {
    val system = "system startClock=${raw.startClock} (${startEpoch(raw)})"
    fun line(name: String, snap: Stats) =
        "$name snapshot startClock=${snap.startClock} (${startEpoch(snap)}), $system: " +
            (resetReason(snap, raw)?.let { "reset, $it" } ?: "kept")
    return listOfNotNull(
        state.active?.let { line("active", it.snap.stats) },
        state.pending?.let { line("pending", it.stats) },
    ).ifEmpty { listOf("no session, $system") }
}

fun clockString(ms: Long): String = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US).format(Date(ms))

/** Current minus snapshot. Negative values become 0; a UID missing from the snapshot counts from zero. */
fun Stats.minus(s: Stats): Stats {
    fun d(a: Double, b: Double) = (a - b).coerceAtLeast(0.0)
    fun l(a: Long, b: Long) = (a - b).coerceAtLeast(0L)
    fun nl(a: Long?, b: Long?): Long? = a?.let { l(it, b ?: 0L) }
    val before = s.apps.associateBy { it.uid }
    val onBattery = l(onBatteryMs, s.onBatteryMs)
    val rest = LinkedHashMap<String, Double>()
    globalRest.forEach { (k, v) -> d(v, s.globalRest[k] ?: 0.0).let { if (it > 0) rest[k] = it } }
    return copy(
        onBatteryMs = onBattery,
        screenOnMs = l(screenOnMs, s.screenOnMs),
        screenOffMs = l(screenOffMs, s.screenOffMs),
        dischargeMah = d(dischargeMah, s.dischargeMah),
        screenOnDischargeMah = d(screenOnDischargeMah, s.screenOnDischargeMah),
        screenOffDischargeMah = d(screenOffDischargeMah, s.screenOffDischargeMah),
        amountUpper = (amountUpper - s.amountUpper).coerceAtLeast(0),
        amountScreenOn = (amountScreenOn - s.amountScreenOn).coerceAtLeast(0),
        amountScreenOff = (amountScreenOff - s.amountScreenOff).coerceAtLeast(0),
        computedDrainMah = d(computedDrainMah, s.computedDrainMah),
        apps = apps.map { a ->
            val b = before[a.uid]
            val radio = nl(a.radioMs, b?.radioMs)
            // A snapshot without the activity fields cannot be subtracted: hide them instead of lying.
            val act = s.hasActivity
            fun an(x: Long?, y: Long?): Long? = if (act) nl(x, y) else null
            a.copy(
                totalMah = d(a.totalMah, b?.totalMah ?: 0.0),
                onMah = d(a.onMah, b?.onMah ?: 0.0),
                offMah = d(a.offMah, b?.offMah ?: 0.0),
                components = a.components.mapValues { (k, v) -> d(v, b?.components?.get(k) ?: 0.0) },
                componentsOn = a.componentsOn.mapValues { (k, v) -> d(v, b?.componentsOn?.get(k) ?: 0.0) },
                componentsOff = a.componentsOff.mapValues { (k, v) -> d(v, b?.componentsOff?.get(k) ?: 0.0) },
                fgMs = nl(a.fgMs, b?.fgMs),
                bgMs = nl(a.bgMs, b?.bgMs),
                fgsMs = nl(a.fgsMs, b?.fgsMs),
                cachedMs = nl(a.cachedMs, b?.cachedMs),
                mobileRx = nl(a.mobileRx, b?.mobileRx),
                mobileTx = nl(a.mobileTx, b?.mobileTx),
                wifiRx = nl(a.wifiRx, b?.wifiRx),
                wifiTx = nl(a.wifiTx, b?.wifiTx),
                radioMs = radio,
                // The share of time is relative to the session length, so it is recounted.
                radioPercent = radio?.let { if (onBattery > 0) it * 100.0 / onBattery else null },
                wakeups = nl(a.wakeups, b?.wakeups),
                radioCount = an(a.radioCount, b?.radioCount),
                btScanMs = an(a.btScanMs, b?.btScanMs),
                btScanBgMs = an(a.btScanBgMs, b?.btScanBgMs),
                gpsMs = an(a.gpsMs, b?.gpsMs),
                wakelockMs = an(a.wakelockMs, b?.wakelockMs),
                wakelockTop = if (!act) emptyMap() else a.wakelockTop.mapValues { (k, v) -> l(v, b?.wakelockTop?.get(k) ?: 0L) }
                    .filterValues { it > 0 },
                alarmWakeups = an(a.alarmWakeups, b?.alarmWakeups),
            )
        },
        globalRest = rest,
        procs = s.procs.associate { (it.uid to it.name) to it.cpuMs }.let { old ->
            procs.map { it.copy(cpuMs = l(it.cpuMs, old[it.uid to it.name] ?: 0L)) }.filter { it.cpuMs > 0 }
        },
        systemUids = systemUids.mapValues { (k, v) -> d(v, s.systemUids[k] ?: 0.0) },
        systemCpu = systemCpu.mapValues { (k, v) -> d(v, s.systemCpu[k] ?: 0.0) },
    )
}

object StatsJson {
    fun toJson(s: Stats) = JSONObject().apply {
        put("startClock", s.startClock)
        putOpt("startEpoch", s.startEpochMs)
        put("onBatteryMs", s.onBatteryMs)
        put("screenOnMs", s.screenOnMs)
        put("screenOffMs", s.screenOffMs)
        put("dischargeMah", s.dischargeMah)
        put("screenOnDischargeMah", s.screenOnDischargeMah)
        put("screenOffDischargeMah", s.screenOffDischargeMah)
        put("amountUpper", s.amountUpper)
        put("amountScreenOn", s.amountScreenOn)
        put("amountScreenOff", s.amountScreenOff)
        putOpt("capacityMah", s.capacityMah)
        put("computedDrainMah", s.computedDrainMah)
        putOpt("startLevel", s.startLevel)
        put("globalRest", JSONObject(s.globalRest as Map<*, *>))
        put("apps", org.json.JSONArray(s.apps.map(::appJson)))
        put("procs", org.json.JSONArray(s.procs.map { org.json.JSONArray(listOf(it.uid, it.name, it.cpuMs)) }))
        put("sysUids", JSONObject(s.systemUids.mapKeys { it.key.toString() } as Map<*, *>))
        put("act", s.hasActivity)
        put("sysCpu", JSONObject(s.systemCpu.mapKeys { it.key.toString() } as Map<*, *>))
    }

    private fun appJson(a: AppUsage) = JSONObject().apply {
        put("uid", a.uid)
        put("total", a.totalMah)
        put("on", a.onMah)
        put("off", a.offMah)
        put("noSplit", a.noSplit)
        put("components", JSONObject(a.components as Map<*, *>))
        putOpt("fg", a.fgMs)
        putOpt("bg", a.bgMs)
        putOpt("fgs", a.fgsMs)
        putOpt("cached", a.cachedMs)
        putOpt("mrx", a.mobileRx)
        putOpt("mtx", a.mobileTx)
        putOpt("wrx", a.wifiRx)
        putOpt("wtx", a.wifiTx)
        putOpt("radio", a.radioMs)
        putOpt("radioPct", a.radioPercent)
        putOpt("wakeups", a.wakeups)
        putOpt("radioN", a.radioCount)
        putOpt("bt", a.btScanMs)
        putOpt("btBg", a.btScanBgMs)
        putOpt("gps", a.gpsMs)
        putOpt("wl", a.wakelockMs)
        if (a.wakelockTop.isNotEmpty()) put("wlTop", JSONObject(a.wakelockTop as Map<*, *>))
        putOpt("alarms", a.alarmWakeups)
        if (a.componentsOn.isNotEmpty()) put("con", JSONObject(a.componentsOn as Map<*, *>))
        if (a.componentsOff.isNotEmpty()) put("coff", JSONObject(a.componentsOff as Map<*, *>))
    }

    private fun JSONObject.long(key: String) = if (has(key)) getLong(key) else null

    private fun JSONObject.optDoubleMap(key: String): Map<String, Double> =
        optJSONObject(key)?.let { o -> o.keys().asSequence().associateWith { o.getDouble(it) } }.orEmpty()

    private fun JSONObject.intKeyMap(key: String): Map<Int, Double> = optDoubleMap(key).mapKeys { it.key.toInt() }

    private fun JSONObject.doubleMap(key: String): Map<String, Double> {
        val o = getJSONObject(key)
        return o.keys().asSequence().associateWith { o.getDouble(it) }
    }

    fun fromJson(o: JSONObject): Stats {
        val array = o.getJSONArray("apps")
        return Stats(
            startClock = o.getString("startClock"),
            // Stored by an earlier version as local time only: converted in the current zone.
            startEpochMs = if (o.has("startEpoch")) o.getLong("startEpoch") else clockMs(o.getString("startClock")),
            onBatteryMs = o.getLong("onBatteryMs"),
            screenOnMs = o.getLong("screenOnMs"),
            screenOffMs = o.getLong("screenOffMs"),
            dischargeMah = o.getDouble("dischargeMah"),
            screenOnDischargeMah = o.getDouble("screenOnDischargeMah"),
            screenOffDischargeMah = o.getDouble("screenOffDischargeMah"),
            amountUpper = o.getInt("amountUpper"),
            amountScreenOn = o.getInt("amountScreenOn"),
            amountScreenOff = o.getInt("amountScreenOff"),
            capacityMah = if (o.has("capacityMah")) o.getDouble("capacityMah") else null,
            computedDrainMah = o.getDouble("computedDrainMah"),
            startLevel = if (o.has("startLevel")) o.getInt("startLevel") else null,
            globalRest = o.doubleMap("globalRest"),
            apps = List(array.length()) { i ->
                val a = array.getJSONObject(i)
                AppUsage(
                    uid = a.getInt("uid"),
                    totalMah = a.getDouble("total"),
                    onMah = a.getDouble("on"),
                    offMah = a.getDouble("off"),
                    noSplit = a.optBoolean("noSplit"),
                    components = a.doubleMap("components"),
                    fgMs = a.long("fg"),
                    bgMs = a.long("bg"),
                    fgsMs = a.long("fgs"),
                    cachedMs = a.long("cached"),
                    mobileRx = a.long("mrx"),
                    mobileTx = a.long("mtx"),
                    wifiRx = a.long("wrx"),
                    wifiTx = a.long("wtx"),
                    radioMs = a.long("radio"),
                    radioPercent = if (a.has("radioPct")) a.getDouble("radioPct") else null,
                    wakeups = a.long("wakeups"),
                    radioCount = a.long("radioN"),
                    btScanMs = a.long("bt"),
                    btScanBgMs = a.long("btBg"),
                    gpsMs = a.long("gps"),
                    wakelockMs = a.long("wl"),
                    wakelockTop = a.optJSONObject("wlTop")?.let { o -> o.keys().asSequence().associateWith { o.getLong(it) } }.orEmpty(),
                    alarmWakeups = a.long("alarms"),
                    componentsOn = a.optDoubleMap("con"),
                    componentsOff = a.optDoubleMap("coff"),
                )
            },
            procs = o.optJSONArray("procs")?.let { p ->
                List(p.length()) { p.getJSONArray(it).let { r -> Proc(r.getInt(0), r.getString(1), r.getLong(2)) } }
            }.orEmpty(),
            systemUids = o.intKeyMap("sysUids"),
            systemCpu = o.intKeyMap("sysCpu"),
            // 0.1.13 stored the fields without a marker; the radio count or wake lock time shows they are there.
            hasActivity = o.optBoolean("act", (0 until array.length()).any {
                array.getJSONObject(it).let { a -> a.has("radioN") || a.has("wl") || a.has("bt") || a.has("alarms") }
            }),
        )
    }

    private fun snapJson(s: SessionSnap) = JSONObject().apply {
        put("stats", toJson(s.stats))
        put("at", s.atMs)
        put("level", s.level)
        putOpt("source", s.source?.name)
        put("gain", s.gain)
    }

    private fun snapFrom(o: JSONObject) = SessionSnap(
        fromJson(o.getJSONObject("stats")),
        o.getLong("at"),
        o.getInt("level"),
        if (o.has("source")) ChargeSource.valueOf(o.getString("source")) else null,
        o.getInt("gain"),
    )

    fun stateToJson(s: SessionState) = JSONObject().apply {
        s.active?.let { a ->
            put("active", JSONObject().apply {
                put("snap", snapJson(a.snap))
                putOpt("startedAt", a.startedAtMs)
                putOpt("startLevel", a.startLevel)
            })
        }
        s.pending?.let { put("pending", snapJson(it)) }
        put("charge", JSONObject().apply {
            put("connected", s.charge.connected)
            put("connectLevel", s.charge.connectLevel)
            put("source", s.charge.source.name)
            put("limitReached", s.charge.limitReached)
            putOpt("unplugAt", s.charge.unplugAtMs)
            putOpt("unplugLevel", s.charge.unplugLevel)
            put("carried", s.charge.carriedGain)
            put("decided", s.charge.decided)
            put("reached", s.charge.reached)
        })
    }

    fun stateFromJson(o: JSONObject): SessionState {
        val c = o.getJSONObject("charge")
        return SessionState(
            active = if (o.has("active")) o.getJSONObject("active").let {
                Active(
                    snapFrom(it.getJSONObject("snap")),
                    it.long("startedAt"),
                    if (it.has("startLevel")) it.getInt("startLevel") else null,
                )
            } else null,
            pending = if (o.has("pending")) snapFrom(o.getJSONObject("pending")) else null,
            charge = ChargeState(
                c.getBoolean("connected"),
                c.getInt("connectLevel"),
                ChargeSource.valueOf(c.getString("source")),
                c.getBoolean("limitReached"),
                c.long("unplugAt"),
                if (c.has("unplugLevel")) c.getInt("unplugLevel") else null,
                c.optInt("carried"),
                c.optBoolean("decided"),
                c.optBoolean("reached"),
            ),
        )
    }
}

/** Survives restarts of the app and of the phone: one JSON file in filesDir. */
object SessionStore {
    private var cache: SessionState? = null

    /** Set when the app or the service starts: the next validation says what it saw, once. */
    @Volatile
    var reportStart: String? = null

    /** Drops or updates the snapshots against fresh system statistics; logged once it is stored. */
    fun validate(context: Context, raw: Stats) {
        var logs = emptyList<String>()
        var wanted: SessionState? = null
        reportStart?.let { who ->
            reportStart = null
            startReport(get(context), raw).forEach { android.util.Log.i("Unplugged", "$who: $it") }
        }
        val after = edit(context) { state -> state.check(raw).also { wanted = it.first; logs = it.second }.first }
        if (after == wanted) logs.forEach { android.util.Log.i("Unplugged", it) }
    }

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "session.json"))

    @Synchronized
    fun get(context: Context): SessionState = cache ?: runCatching {
        val text = String(file(context).readFully())
        val state = StatsJson.stateFromJson(JSONObject(text))
        if ((state.active != null || state.pending != null) && "\"startEpoch\"" !in text) write(context, state)
        state
    }.getOrDefault(SessionState()).also { cache = it }

    private fun write(context: Context, state: SessionState): Boolean {
        val target = file(context)
        val stream = target.startWrite()
        return try {
            stream.write(StatsJson.stateToJson(state).toString().toByteArray())
            target.finishWrite(stream)
            true
        } catch (e: Exception) {
            target.failWrite(stream)
            runCatching { android.util.Log.w("Unplugged", "session.json was not written: ${e.javaClass.simpleName} ${e.message}") }
            false
        }
    }

    @Synchronized
    fun edit(context: Context, change: (SessionState) -> SessionState): SessionState {
        val old = get(context)
        val new = change(old)
        if (new == old) return old
        if (!write(context, new)) return old
        cache = new
        AppSettings.bumpSession(context)
        return new
    }
}
