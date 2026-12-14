package com.h_ide4pda.unplugged

/** Pure Kotlin parser of `dumpsys batterystats --charged`. Unknown lines are ignored. */

const val SYSTEM_UID = -1
const val UNALLOCATED_UID = -2

data class AppUsage(
    val uid: Int,
    val totalMah: Double = 0.0,
    val onMah: Double = 0.0,
    val offMah: Double = 0.0,
    val components: Map<String, Double> = emptyMap(),
    val fgMs: Long? = null,
    val bgMs: Long? = null,
    val fgsMs: Long? = null,
    val cachedMs: Long? = null,
    val mobileRx: Long? = null,
    val mobileTx: Long? = null,
    val wifiRx: Long? = null,
    val wifiTx: Long? = null,
    val radioMs: Long? = null,
    val radioPercent: Double? = null,
    val wakeups: Long? = null,
    /** Times the mobile radio was switched on ("Mobile radio active: … 242x"). */
    val radioCount: Long? = null,
    /** Bluetooth scan, total and in background, from "Bluetooth Scan (… realtime)". */
    val btScanMs: Long? = null,
    val btScanBgMs: Long? = null,
    val gpsMs: Long? = null,
    /** Sum of partial wake locks and the longest ones by name. */
    val wakelockMs: Long? = null,
    val wakelockTop: Map<String, Long> = emptyMap(),
    /** "Wakeup alarm" count: how often the app's alarms woke the phone. */
    val alarmWakeups: Long? = null,
    /** dumpsys gave no screen on/off lines for this app; only the screen component counts as "on". */
    val noSplit: Boolean = false,
    /** Components from the "(on battery, screen on)" and "screen off/doze" lines. */
    val componentsOn: Map<String, Double> = emptyMap(),
    val componentsOff: Map<String, Double> = emptyMap(),
)

/** CPU time (user + kernel) of one process of a UID below 10000, from its "Proc" lines. */
data class Proc(val uid: Int, val name: String, val cpuMs: Long)

data class Stats(
    val startClock: String,
    val onBatteryMs: Long,
    val screenOnMs: Long,
    val screenOffMs: Long,
    val dischargeMah: Double,
    val screenOnDischargeMah: Double,
    val screenOffDischargeMah: Double,
    val amountUpper: Int,
    val amountScreenOn: Int,
    val amountScreenOff: Int,
    val capacityMah: Double?,
    val computedDrainMah: Double,
    val apps: List<AppUsage>,
    /** Per component of the Global block: the part dumpsys did not hand out to any UID. */
    val globalRest: Map<String, Double> = emptyMap(),
    /** Set for own sessions only; the system statistics do not know it. */
    val startLevel: Int? = null,
    val procs: List<Proc> = emptyList(),
    /** The UIDs merged into "System processes": total and CPU drain of each, mAh. */
    val systemUids: Map<Int, Double> = emptyMap(),
    val systemCpu: Map<Int, Double> = emptyMap(),
    /**
     * The activity fields of the apps are known. False for a stored snapshot made before they existed:
     * subtracting it would count them from the start of the system statistics.
     */
    val hasActivity: Boolean = true,
    /**
     * [startClock] as absolute time, converted when read, in the zone it was printed in. Snapshots are
     * compared by this, so a flight to another time zone is not a reset.
     */
    val startEpochMs: Long? = clockMs(startClock),
)

object Parser {
    private val DURATION = Regex("""(\d+)(ms|d|h|m|s)""")
    private val DURATION_PREFIX = Regex("""^(?:\d+(?:ms|d|h|m|s)\s*)+""")
    private val NUMBER = Regex("""\d+(?:[.,]\d+)?(?:[Ee]-?\d+)?""")
    private val UID_LINE = Regex("""^\s*UID (u\d+[a-z]+\d+|\d+):\s*(\S+)(.*)$""")
    private val NET_HEADER = Regex("""^ {2}(u\d+[a-z]+\d+|\d+):\s*$""")
    private val APP_UID = Regex("""u(\d+)a(\d+)""")
    private val STATE = Regex("""(?<![\w:])(fg|bg|fgs|cached): \S+(?: \(([^)]*)\))?""")
    private val COMPONENT = Regex("""(?<![\w:])([A-Za-z_]+(?::[A-Za-z_]+)*)=(\d+(?:\.\d+)?(?:[Ee]-?\d+)?)""")
    private val TRAFFIC = Regex("""(\d+(?:[.,]\d+)?)\s*([KMGT]?B) received, (\d+(?:[.,]\d+)?)\s*([KMGT]?B) sent""")
    private val CAPACITY = Regex("""Capacity: (\d+(?:\.\d+)?), Computed drain: (\d+(?:\.\d+)?)""")
    private val GLOBAL_LINE = Regex("""^([A-Za-z_]+): (\d+(?:\.\d+)?(?:[Ee]-?\d+)?) apps: (\d+(?:\.\d+)?(?:[Ee]-?\d+)?)""")
    private val PERCENT = Regex("""\((\d+(?:[.,]\d+)?)%\)""")
    private val WAKE_LOCK = Regex("""^Wake lock (.+?): ((?:\d+(?:ms|d|h|m|s)\s*)+)partial \(""")
    private val WAKE_ALARM = Regex("""^Wakeup alarm .*: (\d+) times?$""")
    private val RADIO_COUNT = Regex("""\)\s*(\d+)x\b""")
    const val WAKELOCK_KEEP = 20
    private val PROC = Regex("""^Proc (.+):$""")
    private val PROC_CPU = Regex("""^CPU: (.+?) usr \+ (.+?) krn""")

    /** "CPU: 22m 28s 710ms usr + 1h 16m 25s 630ms krn ; 0ms fg" → usr + krn in ms. */
    fun procCpuMs(line: String): Long? =
        PROC_CPU.find(line.trim())?.let { duration(it.groupValues[1]) + duration(it.groupValues[2]) }

    fun duration(text: String): Long = DURATION.findAll(text).sumOf {
        val n = it.groupValues[1].toLong()
        n * when (it.groupValues[2]) {
            "d" -> 86_400_000L
            "h" -> 3_600_000L
            "m" -> 60_000L
            "s" -> 1_000L
            else -> 1L
        }
    }

    private fun leadingDuration(text: String): Long =
        duration(DURATION_PREFIX.find(text.trim())?.value.orEmpty())

    private fun number(text: String): Double? =
        NUMBER.find(text)?.value?.replace(',', '.')?.toDoubleOrNull()

    /** App uid, or [SYSTEM_UID] for every uid below 10000. Isolated and other uids are skipped. */
    private fun uidOf(token: String): Int? {
        APP_UID.matchEntire(token)?.let {
            return it.groupValues[1].toInt() * 100_000 + 10_000 + it.groupValues[2].toInt()
        }
        val n = token.toIntOrNull() ?: return null
        return if (n < 10_000) SYSTEM_UID else n
    }

    private fun rawUid(token: String): Int? = APP_UID.matchEntire(token)?.let {
        it.groupValues[1].toInt() * 100_000 + 10_000 + it.groupValues[2].toInt()
    } ?: token.toIntOrNull()

    fun parse(text: String): Stats {
        val common = HashMap<String, String>()
        val keys = listOf(
            "Start clock time:", "Time on battery screen off:", "Time on battery:", "Screen on:",
            "Discharge:", "Screen off discharge:", "Screen on discharge:",
            "Amount discharged (upper bound):", "Amount discharged while screen on:",
            "Amount discharged while screen off:",
        )
        val apps = LinkedHashMap<Int, AppUsage>()
        var capacity: Double? = null
        var computed = 0.0
        var powerUid: Int? = null
        var netUid: Int? = null
        var inGlobal = false
        val globalRest = LinkedHashMap<String, Double>()
        val split = HashSet<Int>()
        var powerRaw: Int? = null
        var netRaw: Int? = null
        var procName: String? = null
        val procs = LinkedHashMap<Pair<Int, String>, Long>()
        val systemUids = LinkedHashMap<Int, Double>()
        val systemCpu = LinkedHashMap<Int, Double>()
        fun noteCpu(t: String) {
            val raw = powerRaw ?: return
            if (powerUid != SYSTEM_UID || t.startsWith("(")) return
            COMPONENT.findAll(t).firstOrNull { it.groupValues[1] == "cpu" }?.let {
                systemCpu[raw] = (systemCpu[raw] ?: 0.0) + (it.groupValues[2].toDoubleOrNull() ?: 0.0)
            }
        }
        for (line in text.lineSequence()) {
            val t = line.trim()
            keys.firstOrNull { t.startsWith(it) }?.let { common.putIfAbsent(it, t.substring(it.length).trim()) }
            if (capacity == null) CAPACITY.find(t)?.let {
                capacity = it.groupValues[1].toDouble()
                computed = it.groupValues[2].toDouble()
            }

            if (t == "Global") {
                inGlobal = true
                continue
            }
            if (inGlobal) {
                val m = GLOBAL_LINE.find(t)
                if (m != null) {
                    val rest = m.groupValues[2].toDouble() - m.groupValues[3].toDouble()
                    if (rest > 0) globalRest[m.groupValues[1]] = rest
                    continue
                }
                // The totals come first; the screen on/off breakdowns that follow are not needed.
                inGlobal = false
            }

            val uidLine = UID_LINE.find(line)
            if (uidLine != null) {
                netUid = null
                powerUid = uidOf(uidLine.groupValues[1])
                powerRaw = rawUid(uidLine.groupValues[1])
                val uid = powerUid ?: continue
                val total = uidLine.groupValues[2].toDoubleOrNull() ?: continue
                val rest = uidLine.groupValues[3]
                powerRaw?.takeIf { uid == SYSTEM_UID }?.let { systemUids[it] = (systemUids[it] ?: 0.0) + total }
                val times = STATE.findAll(rest).associate {
                    it.groupValues[1] to it.groups[2]?.value?.let(::duration)
                }
                val old = apps[uid] ?: AppUsage(uid)
                apps[uid] = old.copy(
                    totalMah = old.totalMah + total,
                    fgMs = add(old.fgMs, times["fg"]),
                    bgMs = add(old.bgMs, times["bg"]),
                    fgsMs = add(old.fgsMs, times["fgs"]),
                    cachedMs = add(old.cachedMs, times["cached"]),
                )
                // Components may share the UID line.
                COMPONENT.find(rest)?.let {
                    addComponents(apps, uid, rest.substring(it.range.first))
                    noteCpu(rest.substring(it.range.first))
                }
                continue
            }
            val current = powerUid
            if (current != null) {
                if (t.startsWith("(on battery, screen")) split += current
                if (t.startsWith("(") || COMPONENT.find(t)?.range?.first == 0) {
                    addComponents(apps, current, t)
                    noteCpu(t)
                    continue
                }
                powerUid = null
            }

            val header = NET_HEADER.find(line)
            if (header != null) {
                netUid = uidOf(header.groupValues[1])
                netRaw = rawUid(header.groupValues[1])
                procName = null
                continue
            }
            val net = netUid ?: continue
            if (t.isNotEmpty() && !line.startsWith("   ")) {
                netUid = null
                continue
            }
            if (net == SYSTEM_UID) {
                val proc = PROC.matchEntire(t)
                if (proc != null) {
                    procName = proc.groupValues[1]
                    continue
                }
                val ms = procCpuMs(t)
                val name = procName
                val raw = netRaw
                if (ms != null && name != null && raw != null) {
                    procs[raw to name] = (procs[raw to name] ?: 0L) + ms
                    procName = null
                    continue
                }
            }
            parseNetwork(apps, net, t)
        }

        val start = common["Start clock time:"] ?: error("Start clock time not found")
        val onBattery = common["Time on battery:"] ?: error("Time on battery not found")
        fun mah(key: String) = common[key]?.let(::number) ?: 0.0
        fun int(key: String) = mah(key).toInt()
        val onBatteryMs = leadingDuration(onBattery)
        val screenOnMs = common["Screen on:"]?.let(::leadingDuration) ?: 0L
        return Stats(
            startClock = start,
            onBatteryMs = onBatteryMs,
            screenOnMs = screenOnMs,
            screenOffMs = common["Time on battery screen off:"]?.let(::leadingDuration)
                ?: (onBatteryMs - screenOnMs).coerceAtLeast(0),
            dischargeMah = mah("Discharge:"),
            screenOnDischargeMah = mah("Screen on discharge:"),
            screenOffDischargeMah = mah("Screen off discharge:"),
            amountUpper = int("Amount discharged (upper bound):"),
            amountScreenOn = int("Amount discharged while screen on:"),
            amountScreenOff = int("Amount discharged while screen off:"),
            capacityMah = capacity,
            computedDrainMah = computed,
            apps = apps.values.map { app ->
                val it = app.copy(wakelockTop = app.wakelockTop.entries.sortedByDescending { e -> e.value }
                    .take(WAKELOCK_KEEP).associate { e -> e.key to e.value })
                if (it.uid in split || it.totalMah <= 0) it
                else it.copy(onMah = it.components["screen"] ?: 0.0, noSplit = true)
            },
            globalRest = globalRest,
            procs = procs.map { (k, v) -> Proc(k.first, k.second, v) },
            systemUids = systemUids,
            systemCpu = systemCpu,
        )
    }

    private fun add(a: Long?, b: Long?): Long? = if (a == null && b == null) null else (a ?: 0) + (b ?: 0)

    private fun addComponents(apps: MutableMap<Int, AppUsage>, uid: Int, t: String) {
        val app = apps[uid] ?: return
        val screenOn = t.startsWith("(on battery, screen on)")
        val screenOff = t.startsWith("(on battery, screen off")
        if (t.startsWith("(") && !screenOn && !screenOff) return
        val values = COMPONENT.findAll(t)
            .filter { ':' !in it.groupValues[1] }
            .map { it.groupValues[1] to (it.groupValues[2].toDoubleOrNull() ?: 0.0) }
            .toList()
        apps[uid] = when {
            screenOn -> app.copy(onMah = app.onMah + values.sumOf { it.second }, componentsOn = merge(app.componentsOn, values))
            screenOff -> app.copy(offMah = app.offMah + values.sumOf { it.second }, componentsOff = merge(app.componentsOff, values))
            else -> {
                val merged = LinkedHashMap(app.components)
                values.forEach { (k, v) -> merged[k] = (merged[k] ?: 0.0) + v }
                app.copy(components = merged)
            }
        }
    }

    private fun merge(a: Map<String, Double>, values: List<Pair<String, Double>>): Map<String, Double> {
        val merged = LinkedHashMap(a)
        values.forEach { (k, v) -> merged[k] = (merged[k] ?: 0.0) + v }
        return merged
    }

    private fun bytes(value: String, unit: String): Long {
        var result = value.replace(',', '.').toDouble()
        repeat("BKMGT".indexOf(unit[0])) { result *= 1024 }
        return result.toLong()
    }

    private fun parseNetwork(apps: MutableMap<Int, AppUsage>, uid: Int, t: String) {
        val app = apps[uid] ?: AppUsage(uid)
        apps[uid] = when {
            t.startsWith("Mobile network:") || t.startsWith("Wi-Fi network:") -> {
                val m = TRAFFIC.find(t) ?: return
                val rx = bytes(m.groupValues[1], m.groupValues[2])
                val tx = bytes(m.groupValues[3], m.groupValues[4])
                if (t.startsWith("Mobile")) {
                    app.copy(mobileRx = add(app.mobileRx, rx), mobileTx = add(app.mobileTx, tx))
                } else {
                    app.copy(wifiRx = add(app.wifiRx, rx), wifiTx = add(app.wifiTx, tx))
                }
            }
            t.startsWith("Mobile radio active:") -> {
                val percent = PERCENT.find(t)?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()
                app.copy(
                    radioCount = add(app.radioCount, RADIO_COUNT.find(t)?.groupValues?.get(1)?.toLongOrNull()),
                    radioMs = add(app.radioMs, leadingDuration(t.substringAfter(':'))),
                    radioPercent = percent?.let { (app.radioPercent ?: 0.0) + it } ?: app.radioPercent,
                )
            }
            t.startsWith("Mobile radio AP wakeups:") ->
                app.copy(wakeups = add(app.wakeups, number(t.substringAfter(':'))?.toLong()))
            t.startsWith("Bluetooth Scan (total actual realtime):") ->
                app.copy(btScanMs = add(app.btScanMs, leadingDuration(t.substringAfter(':'))))
            t.startsWith("Bluetooth Scan (background realtime):") ->
                app.copy(btScanBgMs = add(app.btScanBgMs, leadingDuration(t.substringAfter(':'))))
            t.startsWith("Sensor GPS:") ->
                app.copy(gpsMs = add(app.gpsMs, leadingDuration(t.substringAfter(':'))))
            t.startsWith("Wake lock ") -> {
                val m = WAKE_LOCK.find(t) ?: return
                val ms = duration(m.groupValues[2])
                val top = LinkedHashMap(app.wakelockTop)
                top[m.groupValues[1]] = (top[m.groupValues[1]] ?: 0L) + ms
                app.copy(wakelockMs = add(app.wakelockMs, ms), wakelockTop = top)
            }
            t.startsWith("Wakeup alarm ") -> {
                val n = WAKE_ALARM.find(t)?.groupValues?.get(1)?.toLongOrNull() ?: return
                app.copy(alarmWakeups = add(app.alarmWakeups, n))
            }
            else -> return
        }
    }
}
