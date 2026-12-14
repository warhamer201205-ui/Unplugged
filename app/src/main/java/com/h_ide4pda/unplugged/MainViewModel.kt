package com.h_ide4pda.unplugged

import android.app.Application
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import android.content.SharedPreferences
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [canOpen]: the UID has exactly one package, so the system "App info" screen can be opened. */
data class AppRow(
    val usage: AppUsage, val name: String, val packageName: String?, val icon: ImageBitmap?,
    val canOpen: Boolean = false,
)

data class Data(val stats: Stats, val apps: List<AppRow>)

data class AppDrain(val name: String, val icon: ImageBitmap?, val spend: Spend)

data class DrainView(
    val events: List<TimelineEvent>,
    val conditions: Map<Condition, Spend>,
    val apps: List<AppDrain>,
    val period: DrainPeriod = DrainPeriod.SESSION,
)

private fun buildDrain(context: Context, start: Long, period: DrainPeriod): DrainView {
    val battery = readBattery(context)
    val now = System.currentTimeMillis()
    val current = TimelineEvent(
        now, battery.level, battery.chargeUah, context.getSystemService(PowerManager::class.java).isInteractive,
        currentNet(context), !battery.charging,
    )
    val events = Timeline.window(TimelineStore.load(context), start, current)
    val usage = mutableListOf<UsageEvent>()
    val query = context.getSystemService(UsageStatsManager::class.java).queryEvents(start - Timeline.LOOKBACK_MS, now)
    val e = UsageEvents.Event()
    while (query.hasNextEvent()) {
        query.getNextEvent(e)
        if (e.eventType in Timeline.USAGE_TYPES) usage += UsageEvent(e.timeStamp, e.eventType, e.packageName.orEmpty())
    }
    val pm = context.packageManager
    val apps = Timeline.forApps(events, Timeline.foreground(usage, start, now))
        .filter { it.value.ms >= 60_000 }.entries.sortedByDescending { it.value.mah }.take(30)
        .map { (pkg, spend) ->
            runCatching {
                val info = pm.getApplicationInfo(pkg, 0)
                AppDrain(pm.getApplicationLabel(info).toString(), pm.getApplicationIcon(info).toBitmap(96, 96).asImageBitmap(), spend)
            }.getOrDefault(AppDrain(pkg, null, spend))
        }
    return DrainView(events, Timeline.byCondition(events), apps, period)
}

private data class Label(val name: String, val packageName: String?, val icon: ImageBitmap?, val canOpen: Boolean = false)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", 0)
    private val labels = HashMap<Int, Label>()

    var access by mutableStateOf(hasAccess(app))
        private set
    var data by mutableStateOf<Data?>(null)
        private set
    var battery by mutableStateOf(readBattery(app))
        private set
    var history by mutableStateOf(History())
        private set
    var error by mutableStateOf<DumpError?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var unit by mutableStateOf(Units.entries.firstOrNull { it.name == prefs.getString("unit", null) } ?: Units.MAH)
        private set
    var ratedMah by mutableIntStateOf(prefs.getInt("rated", 0))
        private set

    var statusIcon by mutableStateOf(AppSettings.statusIcon(app))
        private set
    var notifyEnabled by mutableStateOf(AppSettings.notifyEnabled(app))
        private set

    var limit by mutableStateOf(AppSettings.limit(app))
        private set
    val chargeLimit get() = limit.percent

    // The service and the recorder change the limit too. Held in a field: the prefs keep it weakly.
    private val limitListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        limit = AppSettings.limit(getApplication())
    }

    init {
        AppSettings.registerListener(app, limitListener)
    }

    override fun onCleared() = AppSettings.unregisterListener(getApplication(), limitListener)
    var pendingAt by mutableStateOf<Long?>(null)
        private set
    var drain by mutableStateOf<DrainView?>(null)
        private set

    /** "Where the charge went": from the start of the shown session to now. */
    fun loadDrain(period: DrainPeriod) {
        val context = getApplication<Application>()
        val start = period.start(System.currentTimeMillis(), data?.stats?.startClock?.let(::clockMs))
        drain = null
        viewModelScope.launch {
            drain = withContext(Dispatchers.IO) {
                runCatching { buildDrain(context, start, period) }
                    .getOrDefault(DrainView(emptyList(), emptyMap(), emptyList(), period))
            }
        }
    }

    /** Called on every ACTION_BATTERY_CHANGED while the screen is open. */
    fun pollBattery() {
        battery = readBattery(getApplication())
    }

    /** Null goes back to the learned limit. */
    fun setManualLimit(value: Int?) = AppSettings.setManualLimit(getApplication(), value)

    private fun syncSession() {
        pendingAt = SessionStore.get(getApplication()).pending?.atMs
    }

    /** "From the last charge to the limit": the stored snapshot becomes the start. */
    fun restartFromLimit() {
        SessionStore.edit(getApplication()) { it.applyPending() }
        refresh()
    }

    /** "From this moment": a snapshot now. */
    fun restartNow() {
        val context = getApplication<Application>()
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val raw = readStats().stats
                    SessionStore.edit(context) { it.startNow(raw, System.currentTimeMillis(), readBattery(context).level) }
                }
            }
            refresh()
        }
    }

    fun restoreSystem() {
        SessionStore.edit(getApplication()) { it.copy(active = null) }
        refresh()
    }

    fun chooseStatusIcon(value: StatusIcon) {
        statusIcon = value
        AppSettings.setStatusIcon(getApplication(), value)
    }

    fun setNotify(value: Boolean) {
        notifyEnabled = value
        AppSettings.setNotifyEnabled(getApplication(), value)
        NotificationService.sync(getApplication())
    }

    fun chooseUnit(value: Units) {
        unit = value
        prefs.edit().putString("unit", value.name).apply()
    }

    fun saveRated(value: Int) {
        ratedMah = value
        prefs.edit().putInt("rated", value).apply()
    }

    fun checkAccess() {
        val now = hasAccess(getApplication())
        if (now != access) {
            access = now
            NotificationService.sync(getApplication())
        }
    }

    fun refresh() {
        val context = getApplication<Application>()
        checkAccess()
        battery = readBattery(context)
        if (!access || loading) return
        loading = true
        viewModelScope.launch {
            var raw = ""
            try {
                val (newData, newHistory) = withContext(Dispatchers.IO) {
                    val reading = readStats()
                    raw = reading.raw
                    val history = HistoryStore.record(context, reading.stats, readBattery(context))
                    // Own session: show current minus the snapshot; drop it if the system reset.
                    SessionStore.edit(context) { it.validFor(reading.stats) }
                    val stats = SessionStore.get(context).shown(reading.stats)
                    Data(stats, stats.apps.map(::describe)) to history
                }
                data = newData
                syncSession()
                history = newHistory
                error = null
            } catch (e: Exception) {
                error = e as? DumpError ?: DumpError(e.message ?: e.javaClass.simpleName, raw)
                history = withContext(Dispatchers.IO) { HistoryStore.load(context) }
            } finally {
                loading = false
            }
        }
    }

    private fun describe(usage: AppUsage): AppRow {
        val label = labels.getOrPut(usage.uid) { lookup(usage.uid) }
        return AppRow(usage, label.name, label.packageName, label.icon, label.canOpen)
    }

    private fun lookup(uid: Int): Label {
        val context = getApplication<Application>()
        if (uid == SYSTEM_UID) return Label(context.getString(R.string.system_processes), null, null)
        val pm = context.packageManager
        val packages = pm.getPackagesForUid(uid)?.sorted().orEmpty()
        val first = packages.firstOrNull() ?: return Label("UID $uid", null, null)
        return runCatching {
            val info = pm.getApplicationInfo(first, 0)
            var name = pm.getApplicationLabel(info).toString()
            if (packages.size > 1) name = context.getString(R.string.and_more, name, packages.size - 1)
            Label(name, first, pm.getApplicationIcon(info).toBitmap(120, 120).asImageBitmap(), packages.size == 1)
        }.getOrDefault(Label(first, first, null))
    }
}
