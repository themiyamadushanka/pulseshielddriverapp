package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

const val JA_ELA_LAT = 7.0811
const val JA_ELA_LNG = 79.9068
const val DEFAULT_LAT = JA_ELA_LAT
const val DEFAULT_LNG = JA_ELA_LNG

enum class AmbulanceStatus {
    FREE,
    IN_TRIP,
    OFFLINE;

    companion object {
        fun fromRaw(raw: String?): AmbulanceStatus = when {
            raw.equals("FREE", ignoreCase = true) -> FREE
            raw.equals("IN_TRIP", ignoreCase = true) || raw.equals("ON_TRIP", ignoreCase = true) -> IN_TRIP
            raw.equals("OFFLINE", ignoreCase = true) -> OFFLINE
            else -> OFFLINE
        }
    }
}

enum class PatientStatus {
    PENDING,
    DISPATCHED,
    EN_ROUTE,
    ARRIVED,
    COMPLETED;

    companion object {
        fun fromRaw(raw: String?): PatientStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DISPATCHED
    }
}

@Keep
@IgnoreExtraProperties
data class GpsCoordinate(
    val lat: Double = DEFAULT_LAT,
    val lng: Double = DEFAULT_LNG
)

@Keep
@IgnoreExtraProperties
data class AssignedMission(
    val patientId: String = "",
    val patientName: String = "Unknown Patient",
    val emergencyType: String = "Medical Emergency",
    val notes: String? = null,
    val severity: String? = null,
    val lat: Double = DEFAULT_LAT,
    val lng: Double = DEFAULT_LNG,
    val assignedAt: Timestamp? = null
) {
    val gps: GpsCoordinate
        get() = GpsCoordinate(lat = lat, lng = lng)
}

@Keep
@IgnoreExtraProperties
data class AmbulanceUnit(
    @DocumentId val id: String = "",
    val unitId: String = "1990-A1",
    val userId: String = "",
    val driverName: String = "1990 Driver",
    val status: String = AmbulanceStatus.FREE.name,
    val lat: Double = DEFAULT_LAT,
    val lng: Double = DEFAULT_LNG,
    val activePatientId: String? = null,
    val hasUnreadDispatch: Boolean = false,
    val assignedMission: AssignedMission? = null,
    @ServerTimestamp val lastUpdated: Timestamp? = null
) {
    val parsedStatus: AmbulanceStatus
        get() = if (assignedMission != null) AmbulanceStatus.IN_TRIP else AmbulanceStatus.fromRaw(status)

    val effectiveUnitId: String
        get() = unitId.ifBlank { id.ifBlank { "1990-A1" } }

    val gps: GpsCoordinate
        get() = GpsCoordinate(lat = lat, lng = lng)

    val hasActiveMission: Boolean
        get() = assignedMission != null
}

@Keep
@IgnoreExtraProperties
data class PatientRecord(
    @DocumentId val id: String = "",
    val patientName: String? = null,
    val emergencyType: String? = null,
    val notes: String? = null,
    val severity: String? = null,
    val lat: Double? = null,
    val lng: Double? = null,
    val status: String = PatientStatus.DISPATCHED.name,
    @ServerTimestamp val completedAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val parsedStatus: PatientStatus
        get() = PatientStatus.fromRaw(status)
}

object GeoUtils {
    private const val EARTH_RADIUS_KM = 6371.0

    fun haversineKm(a: GpsCoordinate, b: GpsCoordinate): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLng / 2).pow(2)
        return 2 * EARTH_RADIUS_KM * atan2(sqrt(h), sqrt(1 - h))
    }

    fun estimateEtaMinutes(distanceKm: Double): Int {
        // Emergency siren average urban speed in Sri Lanka (~35 km/h)
        val mins = ((distanceKm / 35.0) * 60.0).roundToInt()
        return mins.coerceAtLeast(2)
    }

    fun formatDistanceKm(distanceKm: Double): String =
        if (distanceKm < 1.0) "${(distanceKm * 1000).roundToInt()} m"
        else String.format(java.util.Locale.US, "%.1f km", distanceKm)
}
