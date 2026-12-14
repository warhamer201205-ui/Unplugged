package com.h_ide4pda.unplugged

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.util.AtomicFile
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

val PERMISSIONS = listOf(Manifest.permission.DUMP, Manifest.permission.PACKAGE_USAGE_STATS)

fun hasAccess(context: Context) = PERMISSIONS.all {
    context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
}

class DumpError(message: String, val output: String) : Exception(message)

data class Reading(val stats: Stats, val raw: String)

fun readStats(): Reading {
    var output = ""
    try {
        val process = ProcessBuilder("dumpsys", "batterystats", "--charged").redirectErrorStream(true).start()
        val buffer = StringBuffer()
        val reader = thread {
            runCatching { process.inputStream.bufferedReader().forEachLine { buffer.appendLine(it) } }
        }
        val finished = process.waitFor(30, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        reader.join(3_000)
        output = buffer.toString()
        check(finished) { "dumpsys timeout" }
        check(!output.take(500).contains("Permission Denial")) { output.take(200).trim() }
        return Reading(Parser.parse(output), output)
    } catch (e: Exception) {
        throw DumpError(e.message ?: e.javaClass.simpleName, output)
    }
}

data class BatteryInfo(
    val level: Int,
    val charging: Boolean,
    val chargeUah: Long,
    val cycles: Int?,
    val health: Int,
    val currentUa: Long,
)

fun readBattery(context: Context): BatteryInfo {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    fun extra(name: String, default: Int) = intent?.getIntExtra(name, default) ?: default
    val manager = context.getSystemService(BatteryManager::class.java)
    val cycles = if (Build.VERSION.SDK_INT >= 34) extra(BatteryManager.EXTRA_CYCLE_COUNT, -1) else -1
    return BatteryInfo(
        level = extra(BatteryManager.EXTRA_LEVEL, 0) * 100 / extra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1),
        charging = extra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
        chargeUah = manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER),
        cycles = cycles.takeIf { it > 0 },
        health = extra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN),
        currentUa = manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
    )
}

object HistoryStore {
    private fun file(context: Context) = AtomicFile(File(context.filesDir, "history.json"))

    @Synchronized
    fun load(context: Context): History = runCatching {
        val json = JSONObject(String(file(context).readFully()))
        val array = json.getJSONArray("snapshots")
        val max = json.getJSONObject("sessionMax")
        History(
            snapshots = List(array.length()) { i ->
                val o = array.getJSONObject(i)
                Snapshot(
                    o.getLong("time"), o.getInt("level"), o.getLong("charge"),
                    o.getBoolean("charging"), o.getString("session"), o.getInt("amount"),
                )
            },
            sessionMax = max.keys().asSequence().associateWith { max.getInt(it) },
            firstTime = json.optLong("firstTime").takeIf { it > 0 },
        ).withEpochKeys()
    }.getOrDefault(History())

    @Synchronized
    fun record(context: Context, stats: Stats, battery: BatteryInfo): History {
        val history = load(context).add(
            Snapshot(
                System.currentTimeMillis(), battery.level, battery.chargeUah,
                battery.charging, startEpoch(stats)?.toString() ?: stats.startClock, stats.amountUpper,
            ),
        )
        val json = JSONObject()
            .put("snapshots", JSONArray(history.snapshots.map {
                JSONObject().put("time", it.time).put("level", it.level).put("charge", it.chargeUah)
                    .put("charging", it.charging).put("session", it.session).put("amount", it.amountUpper)
            }))
            .put("sessionMax", JSONObject(history.sessionMax))
            .put("firstTime", history.firstTime ?: 0)
        val target = file(context)
        val stream = target.startWrite()
        try {
            stream.write(json.toString().toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
        }
        return history
    }
}

class SnapshotWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (hasAccess(applicationContext)) {
            runCatching {
                HistoryStore.record(applicationContext, readStats().stats, readBattery(applicationContext))
            }
        }
        Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "snapshot",
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SnapshotWorker>(3, TimeUnit.HOURS).build(),
            )
        }
    }
}
