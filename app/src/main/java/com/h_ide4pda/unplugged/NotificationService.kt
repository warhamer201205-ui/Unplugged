package com.h_ide4pda.unplugged

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Persistent quiet notification. Nothing runs while the screen is off: no timers, no alarms.
 * Updates come from ACTION_BATTERY_CHANGED (only when the percentage or the plug state changes),
 * from the screen turning on, and once a minute while the screen is on.
 * The heavy `dumpsys batterystats` is read at most once every [STALE_MS]; screen time in
 * between is counted here from the screen on/off broadcasts.
 */
class NotificationService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var power: PowerManager
    private lateinit var manager: NotificationManager

    // All of the state below is only touched on the handler thread.
    private var stats: Stats? = null
    private var readAt = 0L
    private var reading = false
    private var failed = false
    private var baseScreenMs = 0L
    private var screenSince: Long? = null
    private var wasCharging: Boolean? = null
    private var lastLevel = -1
    private var running = false
    private var snapshotting = false
    private var lastStatus = -1
    private var retryAfter = 0L

    @Volatile private var last: Notification? = null
    private var net = NET_NONE

    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = onNet(netType(caps))
        override fun onLost(network: Network) = onNet(NET_NONE)
    }

    private fun onNet(type: Int) {
        if (type == net) return
        net = type
        if (wasCharging == false) recordEvent(true)
    }

    /** One event of the discharge timeline. */
    private fun recordEvent(onBattery: Boolean, screen: Boolean = power.isInteractive) {
        val b = readBattery(this)
        TimelineStore.add(this, TimelineEvent(System.currentTimeMillis(), b.level, b.chargeUah, screen, net, onBattery))
    }

    /** Older events go, but never those of the current session. */
    private fun keepFrom(): Long {
        val active = SessionStore.get(this).active
        val session = active?.let { it.startedAtMs ?: it.snap.atMs } ?: stats?.startClock?.let(::clockMs)
        return minOf(System.currentTimeMillis() - Timeline.KEEP_MS, session ?: Long.MAX_VALUE)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!power.isInteractive) return
            maybeRead(false)
            update()
            handler.postDelayed(this, TICK_MS)
        }
    }

    /** Samples while a cable is connected: every 5 s with the screen on, every 30 s with it off. No wakelock. */
    private val chargeTick = object : Runnable {
        override fun run() {
            if (wasCharging != true) return
            ChargeRecorder.sample(this@NotificationService)
            pollSession()
            update()
            handler.postDelayed(this, if (power.isInteractive) CHARGE_SCREEN_ON_MS else CHARGE_SCREEN_OFF_MS)
        }
    }

    private fun restartChargeTicks() {
        handler.removeCallbacks(chargeTick)
        if (wasCharging == true) handler.post(chargeTick)
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> handler.post { update() } }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> onScreen(true)
                Intent.ACTION_SCREEN_OFF -> onScreen(false)
                Intent.ACTION_BATTERY_CHANGED -> onBattery(intent)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        alive = true
        Log.i(TAG, "service started")
        SessionStore.reportStart = "service"
        power = getSystemService(PowerManager::class.java)
        manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.notif_channel_desc)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(SESSION_CHANNEL, getString(R.string.session_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                description = getString(R.string.session_channel_desc)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            },
        )
        thread = HandlerThread("unplugged-notification", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every startForegroundService() call must be answered with startForeground().
        val notification = last ?: build(getString(R.string.notif_loading), null, Icon.createWithResource(this, R.drawable.ic_stat_unplugged))
        startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!running) {
            running = true
            handler.post {
                if (power.isInteractive) screenSince = SystemClock.elapsedRealtime()
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_BATTERY_CHANGED)
                }
                registerReceiver(receiver, filter, null, handler, RECEIVER_NOT_EXPORTED)
                net = currentNet(this)
                runCatching {
                    getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(netCallback, handler)
                }
                AppSettings.registerListener(this, prefsListener)
                if (power.isInteractive) handler.postDelayed(tick, TICK_MS)
                maybeRead(true)
                update()
            }
        } else {
            handler.post { update() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCallback) }
        AppSettings.unregisterListener(this, prefsListener)
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        // An import replaces the files next, so nothing may still be writing them.
        runCatching { thread.join(2_000) }
        alive = false
        super.onDestroy()
    }

    private fun onScreen(on: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (on) {
            if (screenSince == null) screenSince = now
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, TICK_MS)
            maybeRead(false)
        } else {
            screenSince?.let { baseScreenMs += now - it }
            screenSince = null
            handler.removeCallbacks(tick)
        }
        if (wasCharging == false) recordEvent(true, on)
        restartChargeTicks()
        update()
    }

    private fun onBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 /
            intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val plugType = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, 0)
        val charging = plugType != 0
        val plugChanged = wasCharging != null && wasCharging != charging
        val levelChanged = level != lastLevel
        val firstEvent = wasCharging == null
        val statusChanged = status != lastStatus
        wasCharging = charging
        lastLevel = level
        lastStatus = status
        trackCharging(level, plugType, status)
        when {
            plugChanged && charging -> recordEvent(false)
            plugChanged && !charging -> {
                TimelineStore.prune(this, keepFrom())
                recordEvent(true)
            }
            !charging && (firstEvent || levelChanged) -> recordEvent(true)
        }
        if (plugChanged || firstEvent) restartChargeTicks()
        if (!charging) {
            handler.removeCallbacks(chargeTick)
            ChargeRecorder.sample(this)
        }
        if (!levelChanged && !plugChanged && !statusChanged) return
        // Unplugging starts a new session: read it right away.
        maybeRead(plugChanged && !charging)
        update()
    }

    private fun maybeRead(force: Boolean) {
        if (reading || !hasAccess(this)) return
        val now = SystemClock.elapsedRealtime()
        if (!force && stats != null && now - readAt < STALE_MS) return
        reading = true
        thread(name = "unplugged-dumpsys") {
            val result = runCatching { readStats().stats }
            handler.post {
                reading = false
                readAt = SystemClock.elapsedRealtime()
                result.onSuccess {
                    stats = it
                    SessionStore.validate(this, it)
                    failed = false
                    baseScreenMs = it.screenOnMs
                    screenSince = if (power.isInteractive) readAt else null
                }.onFailure { failed = true }
                update()
            }
        }
    }

    private fun update() {
        val now = SystemClock.elapsedRealtime()
        val battery = readBattery(this)
        val s = stats
        val style = AppSettings.statusIcon(this)
        val static = Icon.createWithResource(this, R.drawable.ic_stat_unplugged)
        val notification = when {
            battery.charging -> chargingNotification(battery, style, static)
            s == null -> build(
                getString(if (failed) R.string.notif_error else R.string.notif_loading), null, static,
            )
            else -> {
                // Own session: every number is current minus the snapshot.
                val session = SessionStore.get(this)
                val shown = session.shown(s)
                val screenMs = session.shown(s.copy(screenOnMs = baseScreenMs + (screenSince?.let { now - it } ?: 0L))).screenOnMs
                val hours = Calc.forecastHours(battery.level, shown, shown.capacityMah ?: capacityFor(this, null))
                val rate = Calc.rate(shown.amountScreenOn, shown.screenOnDischargeMah, shown.screenOnMs)
                val perHour = Calc.perHour(
                    shown.screenOnDischargeMah, shown.amountScreenOn.toDouble(), shown.screenOnMs,
                    shown.capacityMah ?: capacityFor(this, null),
                )
                val text = if (hours == null || rate == null || perHour == null) getString(R.string.notif_text_no_data)
                else getString(
                    R.string.notif_text,
                    duration(this, (hours * 3_600_000).toLong()),
                    Calc.rateText(perHour),
                )
                val icon = when (style) {
                    StatusIcon.STATIC -> static
                    StatusIcon.SCREEN_TIME -> textIcon(screenText(screenMs))
                    StatusIcon.REMAINING -> textIcon(remainingText(hours))
                    StatusIcon.CURRENT -> textIcon(current(battery))
                    StatusIcon.POWER -> static
                }
                build(
                    getString(R.string.notif_title, duration(this, screenMs), startTime(this, shown.startClock)),
                    text,
                    icon,
                )
            }
        }
        last = notification
        manager.notify(ID, notification)
    }

    private fun build(title: String, text: String?, icon: Icon, progress: Pair<Int, Int>? = null): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(text)
            .apply { if (progress != null && text != null) style = Notification.BigTextStyle().bigText(text) }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .apply { if (progress != null) setProgress(progress.second, progress.first, false) }
            .build()
    }

    /**
     * "Зарядка 23 W · 64% → 80% через ≈ 12 мин" / "+1 290 мА·ч · 34 °C", progress toward the limit.
     * Rebuilt on every sample (5 s with the screen on, 30 s with it off).
     */
    private fun chargingNotification(battery: BatteryInfo, style: StatusIcon, static: Icon): Notification {
        val limit = AppSettings.chargeLimit(this)
        val log = ChargeStore.get(this).current
        val last = log?.samples?.lastOrNull()
        val watts = log?.let { ChargeMath.smoothedW(it.samples) } ?: 0.0
        val gain = log?.let { Glue.gain(it.parts).second }?.takeIf { it != 0L }?.let { it / 1000.0 }
        val ended = log?.let { endText(this, it) }
        val reached = ended != null || battery.level >= limit
        val title = if (reached) ended ?: getString(R.string.notif_charged_to, limit) else {
            val eta = log?.let { ChargeMath.eta(it, limit, capacityFor(this, stats?.capacityMah)) }
            val power = if (watts > 0) getString(R.string.notif_charging_w, num(watts)) else getString(R.string.notif_charging_plain)
            if (eta != null) getString(R.string.notif_charging_eta, power, battery.level, limit, eta.toInt().coerceAtLeast(1))
            else getString(R.string.notif_charging_noeta, power, battery.level, limit)
        }
        val idle = if (reached && log != null) idleText(this, log.samples) else null
        val text = idle ?: listOfNotNull(
            gain?.let { getString(R.string.notif_charging_gain, num(it, 0)) },
            last?.let { getString(R.string.notif_charging_temp, num(it.tempC)) },
        ).joinToString(" · ").ifEmpty { null }
        val icon = when {
            style == StatusIcon.POWER && watts >= 0.5 && !reached -> textIcon(getString(R.string.icon_w, watts.toInt()))
            style == StatusIcon.CURRENT -> textIcon(current(battery))
            else -> static
        }
        return build(title, text, icon, (if (reached) limit else battery.level.coerceAtMost(limit)) to limit)
    }

    /**
     * Charge tracking: the steps are decided by [SessionFlow]; this only reads the battery, reads
     * the statistics when asked and saves the result. A snapshot that fails is retried.
     */
    private fun trackCharging(level: Int, plugType: Int, status: Int) {
        if (plugType != 0 && !SessionStore.get(this).charge.connected) refreshSystemLimit(this)
        val canRead = !snapshotting && hasAccess(this) && SystemClock.elapsedRealtime() >= retryAfter
        val limit = AppSettings.limit(this)
        var step: Step? = null
        SessionStore.edit(this) { s ->
            SessionFlow.onBattery(s, BatteryNow(level, plugType, status), limit, System.currentTimeMillis(), canRead)
                .also { step = it }.state
        }
        val done = step ?: return
        done.logs.forEach { Log.i(TAG, it) }
        if (done.cancelQuestion) manager.cancel(QUESTION_ID)
        done.request?.let(::snapshot)
    }

    /** The same from the sticky battery state: for retries and the charge tick. */
    private fun pollSession() {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 /
            intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        trackCharging(level, intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0), intent.getIntExtra(BatteryManager.EXTRA_STATUS, 0))
    }

    private fun snapshot(req: SnapshotRequest) {
        snapshotting = true
        Log.i(TAG, "snapshot: reading batterystats (${if (req.atUnplug) "after unplug" else "cable in"}, ${req.level}%)")
        thread(name = "unplugged-snapshot") {
            val result = runCatching { readStats().stats }
            handler.post {
                snapshotting = false
                result.onSuccess { saveSnapshot(req, it) }.onFailure { retrySnapshot("read failed: ${it.message?.take(120)}") }
            }
        }
    }

    private fun retrySnapshot(why: String) {
        retryAfter = SystemClock.elapsedRealtime() + RETRY_MS
        Log.w(TAG, "snapshot $why; the charge stays unhandled, retry in ${RETRY_MS / 1000} s")
        handler.postDelayed({ pollSession() }, RETRY_MS)
    }

    private fun saveSnapshot(req: SnapshotRequest, stats: Stats) {
        var step: Step? = null
        var changed = false
        val after = SessionStore.edit(this) { s ->
            SessionFlow.onSnapshot(s, req, stats, System.currentTimeMillis()).also {
                step = it
                changed = it.state != s
            }.state
        }
        val done = step ?: return
        // The step only counts when the file really holds it.
        if (changed && (after.pending != done.state.pending || after.active != done.state.active)) {
            retrySnapshot("was not saved (session.json write failed)")
            return
        }
        done.logs.forEach { Log.i(TAG, it) }
        if (!changed) return
        done.ask?.let { postQuestion(it.level, it.source, it.gain) }
    }

    private fun postQuestion(level: Int, source: ChargeSource, gain: Int) {
        fun action(name: String, code: Int) = PendingIntent.getBroadcast(
            this, code, Intent(this, SessionActionReceiver::class.java).setAction(name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val detail = getString(
            if (source == ChargeSource.PC) R.string.session_from_pc else R.string.session_from_grid, gain,
        )
        val no = null as Icon?
        manager.notify(
            QUESTION_ID,
            Notification.Builder(this, SESSION_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_unplugged)
                .setContentTitle(getString(R.string.session_question, level))
                .setContentText(detail)
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(no, getString(R.string.yes), action(ACTION_SESSION_YES, 1)).build())
                .addAction(Notification.Action.Builder(no, getString(R.string.no), action(ACTION_SESSION_NO, 2)).build())
                .build(),
        )
    }

    /** "2:15", from ten hours "12ч". */
    private fun screenText(ms: Long): String {
        val minutes = ms / 60_000
        return if (minutes >= 600) getString(R.string.icon_h, (minutes / 60).toInt())
        else "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}"
    }

    /** "12ч" / "45м"; "–" when there is no forecast. */
    private fun remainingText(hours: Double?): String = when {
        hours == null -> "–"
        hours >= 1 -> getString(R.string.icon_h, hours.toInt().coerceAtMost(99))
        else -> getString(R.string.icon_m, (hours * 60).toInt())
    }

    /** CURRENT_NOW is in µA on most devices; a small value is taken as already being mA. */
    private fun current(battery: BatteryInfo): String {
        val value = abs(battery.currentUa)
        return (if (value >= 10_000) value / 1000 else value).toString()
    }

    /** White text on a transparent square; the system tints it. */
    private fun textIcon(text: String): Icon {
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = 84f
        }
        val width = paint.measureText(text)
        if (width > size) paint.textSize = paint.textSize * size / width
        val baseline = size / 2f - (paint.descent() + paint.ascent()) / 2
        Canvas(bitmap).drawText(text, size / 2f, baseline, paint)
        return Icon.createWithBitmap(bitmap)
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "status"
        private const val TICK_MS = 60_000L
        private const val STALE_MS = 20 * 60_000L
        private const val RETRY_MS = 30_000L
        private const val TAG = "Unplugged"
        private const val CHARGE_SCREEN_ON_MS = 5_000L
        private const val CHARGE_SCREEN_OFF_MS = 30_000L
        private const val SESSION_CHANNEL = "session"
        const val QUESTION_ID = 2

        /** True between onCreate and the end of onDestroy. */
        @Volatile
        var alive = false
            private set

        fun pause(context: Context) {
            context.stopService(Intent(context.applicationContext, NotificationService::class.java))
        }

        /** Starts or stops the service according to the settings and the access state. */
        fun sync(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, NotificationService::class.java)
            if (AppSettings.notifyEnabled(app) && hasAccess(app)) {
                runCatching { app.startForegroundService(intent) }
            } else {
                app.stopService(intent)
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            NotificationService.sync(context)
        }
    }
}

const val ACTION_SESSION_YES = "com.h_ide4pda.unplugged.SESSION_YES"
const val ACTION_SESSION_NO = "com.h_ide4pda.unplugged.SESSION_NO"

/** The two buttons of the question. Only touches the stored session, so it is quick. */
class SessionActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_SESSION_YES -> SessionStore.edit(context) { it.applyPending() }
            ACTION_SESSION_NO -> SessionStore.edit(context) { it.copy(pending = null) }
            else -> return
        }
        context.getSystemService(NotificationManager::class.java).cancel(NotificationService.QUESTION_ID)
    }
}
