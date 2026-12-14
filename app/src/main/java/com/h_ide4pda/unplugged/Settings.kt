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

    private fun optional(context: Context, key: String) = prefs(context).getInt(key, 0).takeIf { it > 0 }

    private fun setOptional(context: Context, key: String, value: Int?) {
        if (optional(context, key) == value) return
        prefs(context).edit().apply { if (value == null) remove(key) else putInt(key, value) }.apply()
    }

    // "charge_limit" of 0.1.9 and earlier (default 80) is deliberately not read.
    fun manualLimit(context: Context) = optional(context, "limit_manual")

    fun setManualLimit(context: Context, value: Int?) = setOptional(context, "limit_manual", value)

    fun learnedLimit(context: Context) = optional(context, "limit_learned")

    fun setLearnedLimit(context: Context, value: Int?) = setOptional(context, "limit_learned", value)

    fun setSystemLimit(context: Context, value: Int?) = setOptional(context, "limit_system", value)

    fun limit(context: Context) =
        resolveLimit(optional(context, "limit_system"), manualLimit(context), learnedLimit(context))

    fun chargeLimit(context: Context) = limit(context).percent

    /** Changing any preference wakes the service, so this tells it the stored session changed. */
    fun bumpSession(context: Context) = prefs(context).edit().putLong("session_rev", System.nanoTime()).apply()

    /** The notification permission is asked for once, on the first launch. */
    fun askedForNotifications(context: Context) = prefs(context).getBoolean("asked_notifications", false)

    fun setAskedForNotifications(context: Context) =
        prefs(context).edit().putBoolean("asked_notifications", true).apply()
}
