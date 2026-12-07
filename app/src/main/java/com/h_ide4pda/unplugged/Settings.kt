package com.h_ide4pda.unplugged

import android.content.Context

/** What the small status bar icon of the persistent notification shows. */
enum class StatusIcon { STATIC, SCREEN_TIME, REMAINING, CURRENT, POWER }

object AppSettings {
    private fun prefs(context: Context) = context.getSharedPreferences("settings", 0)

    fun registerListener(context: Context, listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs(context).registerOnSharedPreferenceChangeListener(listener)

    fun unregisterListener(context: Context, listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)

    fun statusIcon(context: Context): StatusIcon =
        StatusIcon.entries.firstOrNull { it.name == prefs(context).getString("status_icon", null) } ?: StatusIcon.STATIC

    fun setStatusIcon(context: Context, value: StatusIcon) =
        prefs(context).edit().putString("status_icon", value.name).apply()

    fun notifyEnabled(context: Context) = prefs(context).getBoolean("notify", true)

    fun setNotifyEnabled(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean("notify", value).apply()

    /** Charge limit of the phone (vivo: 80). */
    fun chargeLimit(context: Context) = prefs(context).getInt("charge_limit", 80)

    fun setChargeLimit(context: Context, value: Int) = prefs(context).edit().putInt("charge_limit", value).apply()

    /** Changing any preference wakes the service, so this tells it the stored session changed. */
    fun bumpSession(context: Context) = prefs(context).edit().putLong("session_rev", System.nanoTime()).apply()

    /** The notification permission is asked for once, on the first launch. */
    fun askedForNotifications(context: Context) = prefs(context).getBoolean("asked_notifications", false)

    fun setAskedForNotifications(context: Context) =
        prefs(context).edit().putBoolean("asked_notifications", true).apply()
}
