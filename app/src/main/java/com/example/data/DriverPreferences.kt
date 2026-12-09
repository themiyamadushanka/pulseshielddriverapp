package com.example.data

import android.content.Context
import java.util.zip.CRC32

/**
 * Persists driver Unit ID, Driver Name, profile setup state, and acknowledged mission ID
 * strictly scoped per authenticated Firebase UID so switching Google accounts on the same device
 * never reuses another driver's Unit ID or triggers Firestore ownership collisions.
 */
object DriverPreferences {
    private const val PREFS_NAME = "suwaseriya_1990_driver_prefs"
    private const val KEY_GUEST_SESSION = "guest_session"
    private const val KEY_UNIT_PREFIX = "unit_id_"
    private const val KEY_DRIVER_PREFIX = "driver_name_"
    private const val KEY_ACK_PREFIX = "acknowledged_mission_id_"
    private const val KEY_PROFILE_SETUP_PREFIX = "profile_setup_done_"

    private const val CALLSIGN_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

    val PRESET_UNITS = listOf("1990-A1", "1990-A2", "1990-B4", "1990-C2")

    /**
     * Generates a clean, deterministic, unique 1990 callsign per driver UID (e.g. 1990-K7M4)
     * so any newly signed-up driver can immediately register in Firestore without colliding
     * with another driver's ambulance document.
     */
    fun defaultUnitIdForUser(uid: String): String {
        val cleanUid = uid.trim()
        if (cleanUid.isBlank() || cleanUid == "guest_driver_local") {
            return "1990-DEMO"
        }
        val crc = CRC32().apply { update(cleanUid.toByteArray(Charsets.UTF_8)) }.value
        val chars = CharArray(4)
        var v = crc
        for (i in 3 downTo 0) {
            chars[i] = CALLSIGN_ALPHABET[(v % CALLSIGN_ALPHABET.length).toInt()]
            v /= CALLSIGN_ALPHABET.length
        }
        return "1990-${String(chars)}"
    }

    fun loadUnitId(context: Context, uid: String): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString("$KEY_UNIT_PREFIX$uid", null)
        return if (!saved.isNullOrBlank()) {
            sanitizeUnitId(saved, fallback = defaultUnitIdForUser(uid))
        } else {
            defaultUnitIdForUser(uid)
        }
    }

    fun saveUnitId(context: Context, uid: String, unitId: String): String {
        val clean = sanitizeUnitId(unitId, fallback = defaultUnitIdForUser(uid))
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString("$KEY_UNIT_PREFIX$uid", clean).apply()
        return clean
    }

    fun loadDriverName(context: Context, uid: String, fallbackDisplayName: String? = null): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString("$KEY_DRIVER_PREFIX$uid", null)?.trim()
        if (!saved.isNullOrBlank()) return saved
        return fallbackDisplayName?.trim()?.take(80)?.takeIf { it.isNotBlank() } ?: "1990 Driver"
    }

    fun saveDriverName(context: Context, uid: String, driverName: String): String {
        val clean = driverName.trim().take(80)
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString("$KEY_DRIVER_PREFIX$uid", clean).apply()
        return clean
    }

    fun hasCompletedProfileSetup(context: Context, uid: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("$KEY_PROFILE_SETUP_PREFIX$uid", false)
    }

    fun markProfileSetupCompleted(context: Context, uid: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("$KEY_PROFILE_SETUP_PREFIX$uid", true).apply()
    }

    fun loadGuestSession(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_GUEST_SESSION, false)
    }

    fun saveGuestSession(context: Context, isGuest: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_GUEST_SESSION, isGuest).apply()
    }

    fun loadAcknowledgedMissionId(context: Context, uid: String): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString("$KEY_ACK_PREFIX$uid", null)?.takeIf { it.isNotBlank() }
    }

    fun saveAcknowledgedMissionId(context: Context, uid: String, missionId: String?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val key = "$KEY_ACK_PREFIX$uid"
        if (missionId.isNullOrBlank()) {
            prefs.edit().remove(key).apply()
        } else {
            prefs.edit().putString(key, missionId.trim()).apply()
        }
    }

    fun sanitizeUnitId(raw: String, fallback: String = "1990-A1"): String {
        val cleaned = raw.trim().uppercase()
            .replace(Regex("[^A-Z0-9_\\-]"), "")
            .take(32)
        return if (cleaned.length >= 2) cleaned else fallback
    }
}
