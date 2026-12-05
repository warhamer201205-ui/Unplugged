package com.h_ide4pda.unplugged

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppRow(val usage: AppUsage, val name: String, val packageName: String?, val icon: ImageBitmap?)

data class Data(val stats: Stats, val apps: List<AppRow>)

private data class Label(val name: String, val packageName: String?, val icon: ImageBitmap?)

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

    fun chooseUnit(value: Units) {
        unit = value
        prefs.edit().putString("unit", value.name).apply()
    }

    fun saveRated(value: Int) {
        ratedMah = value
        prefs.edit().putInt("rated", value).apply()
    }

    fun checkAccess() {
        access = hasAccess(getApplication())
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
                    val stats = reading.stats
                    val history = HistoryStore.record(context, stats, readBattery(context))
                    Data(stats, stats.apps.map(::describe)) to history
                }
                data = newData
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
        return AppRow(usage, label.name, label.packageName, label.icon)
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
            Label(name, first, pm.getApplicationIcon(info).toBitmap(120, 120).asImageBitmap())
        }.getOrDefault(Label(first, first, null))
    }
}
