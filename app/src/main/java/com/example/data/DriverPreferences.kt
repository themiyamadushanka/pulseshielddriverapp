package com.example.data

import android.content.Context

/**
 * Persists driver Unit ID and Driver Name locally (Android equivalent of localStorage)
 * so restarting or refreshing the app keeps the driver logged into the same ambulance unit.
 */
object DriverPreferences {
    private const val PREFS_NAME = "suwaseriya_1990_driver_prefs"
    private const val KEY_UNIT_ID = "unit_id"
    private const val KEY_DRIVER_NAME = "driver_name"
    private const val KEY_GUEST_SESSION = "guest_session"

    val PRESET_UNITS = listOf("1990-A1", "1990-A2", "1990-B4", "1990-C2")

    fun loadUnitId(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_UNIT_ID, "1990-A1") ?: "1990-A1"
        return sanitizeUnitId(saved)
    }

    fun saveUnitId(context: Context, unitId: String): String {
        val clean = sanitizeUnitId(unitId)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_UNIT_ID, clean).apply()
        return clean
    }

    fun loadDriverName(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_DRIVER_NAME, "")?.trim().orEmpty()
    }

    fun saveDriverName(context: Context, driverName: String): String {
        val clean = driverName.trim().take(80)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_DRIVER_NAME, clean).apply()
        return clean
    }

    fun loadGuestSession(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_GUEST_SESSION, false)
    }

    fun saveGuestSession(context: Context, isGuest: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_GUEST_SESSION, isGuest).apply()
    }

    fun sanitizeUnitId(raw: String): String {
        val cleaned = raw.trim().uppercase()
            .replace(Regex("[^A-Z0-9_\\-]"), "")
            .take(32)
        return if (cleaned.length >= 2) cleaned else "1990-A1"
    }
}
