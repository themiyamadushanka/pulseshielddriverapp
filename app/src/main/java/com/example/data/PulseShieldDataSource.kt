package com.example.data

import com.google.firebase.Timestamp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

interface PulseShieldDataSource {
    val isLocalGuestMode: Boolean

    fun observeMyUnit(unitId: String): Flow<AmbulanceUnit?>
    fun observePatient(patientId: String): Flow<PatientRecord?>
    fun observeAssignedMissionFallback(unitId: String): Flow<PatientRecord?>

    suspend fun findMyExistingUnit(): Result<AmbulanceUnit?>

    suspend fun registerOrSyncMyUnit(
        unitId: String,
        driverName: String,
        defaultStatus: AmbulanceStatus,
        gps: GpsCoordinate
    ): Result<Unit>

    suspend fun updateMyStatus(
        unitId: String,
        driverName: String,
        status: AmbulanceStatus,
        gps: GpsCoordinate
    ): Result<Unit>

    suspend fun updateMyGps(
        unitId: String,
        driverName: String,
        status: AmbulanceStatus,
        gps: GpsCoordinate,
        activePatientId: String? = null
    ): Result<Unit>

    suspend fun updateDriverIdentity(
        previousUnitId: String,
        newUnitId: String,
        driverName: String,
        status: AmbulanceStatus,
        gps: GpsCoordinate?
    ): Result<Unit>

    suspend fun acknowledgeDispatch(
        unitId: String,
        mission: AssignedMission? = null,
        dispatchDocId: String? = null
    ): Result<Unit>

    suspend fun updatePatientStatus(
        patientId: String,
        status: PatientStatus,
        dispatchDocId: String? = null
    ): Result<Unit>

    suspend fun completeTrip(
        unitId: String,
        patientId: String,
        dispatchDocId: String? = null
    ): Result<Unit>

    /** Local Demo Mode helper so guest drivers can preview an incoming dispatch without Admin site. */
    suspend fun triggerLocalDemoDispatch(unitId: String, currentGps: GpsCoordinate): Result<Unit>
}

/**
 * Purely local in-memory data source for Guest Driver Demo Mode.
 * Never executes any Firestore read or write while unauthenticated.
 */
class LocalGuestDataSource(
    private val guestUserId: String
) : PulseShieldDataSource {

    override val isLocalGuestMode: Boolean = true

    private val units = MutableStateFlow<Map<String, AmbulanceUnit>>(emptyMap())
    private val patients = MutableStateFlow<Map<String, PatientRecord>>(emptyMap())

    override fun observeMyUnit(unitId: String): Flow<AmbulanceUnit?> =
        units.map { it[DriverPreferences.sanitizeUnitId(unitId)] }

    override fun observePatient(patientId: String): Flow<PatientRecord?> =
        patients.map { it[patientId] }

    override fun observeAssignedMissionFallback(unitId: String): Flow<PatientRecord?> =
        flowOf(null)

    override suspend fun findMyExistingUnit(): Result<AmbulanceUnit?> =
        Result.success(units.value.values.firstOrNull())

    override suspend fun registerOrSyncMyUnit(
        unitId: String,
        driverName: String,
        defaultStatus: AmbulanceStatus,
        gps: GpsCoordinate
    ): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val cleanDriver = driverName.trim().take(80).ifBlank { "Guest Driver" }
        val now = Timestamp.now()
        units.update { current ->
            val existing = current[cleanUnit]
            val updated = if (existing != null) {
                existing.copy(
                    driverName = cleanDriver,
                    lat = gps.lat,
                    lng = gps.lng,
                    status = if (existing.hasActiveMission) AmbulanceStatus.IN_TRIP.name else existing.status,
                    lastUpdated = now
                )
            } else {
                AmbulanceUnit(
                    id = cleanUnit,
                    unitId = cleanUnit,
                    userId = guestUserId,
                    driverName = cleanDriver,
                    status = defaultStatus.name,
                    lat = gps.lat,
                    lng = gps.lng,
                    activePatientId = null,
                    hasUnreadDispatch = false,
                    assignedMission = null,
                    lastUpdated = now
                )
            }
            current + (cleanUnit to updated)
        }
        return Result.success(Unit)
    }

    override suspend fun updateMyStatus(
        unitId: String,
        driverName: String,
        status: AmbulanceStatus,
        gps: GpsCoordinate
    ): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val now = Timestamp.now()
        val existing = units.value[cleanUnit]
        if (existing?.hasActiveMission == true && status != AmbulanceStatus.IN_TRIP) {
            return Result.failure(IllegalStateException("Complete the active mission before changing status."))
        }
        units.update { current ->
            val target = current[cleanUnit]
            val updated = target?.copy(
                driverName = driverName.trim().take(80).ifBlank { target.driverName },
                status = status.name,
                lat = gps.lat,
                lng = gps.lng,
                lastUpdated = now
            ) ?: AmbulanceUnit(
                id = cleanUnit,
                unitId = cleanUnit,
                userId = guestUserId,
                driverName = driverName.trim().take(80).ifBlank { "Guest Driver" },
                status = status.name,
                lat = gps.lat,
                lng = gps.lng,
                lastUpdated = now
            )
            current + (cleanUnit to updated)
        }
        return Result.success(Unit)
    }

    override suspend fun updateMyGps(
        unitId: String,
        driverName: String,
        status: AmbulanceStatus,
        gps: GpsCoordinate,
        activePatientId: String?
    ): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val now = Timestamp.now()
        units.update { current ->
            val target = current[cleanUnit]
            val updated = target?.copy(
                lat = gps.lat,
                lng = gps.lng,
                lastUpdated = now
            ) ?: AmbulanceUnit(
                id = cleanUnit,
                unitId = cleanUnit,
                userId = guestUserId,
                driverName = driverName.trim().take(80).ifBlank { "Guest Driver" },
                status = status.name,
                lat = gps.lat,
                lng = gps.lng,
                lastUpdated = now
            )
            current + (cleanUnit to updated)
        }
        return Result.success(Unit)
    }

    override suspend fun updateDriverIdentity(
        previousUnitId: String,
        newUnitId: String,
        driverName: String,
        status: AmbulanceStatus,
        gps: GpsCoordinate?
    ): Result<Unit> {
        val cleanPrev = DriverPreferences.sanitizeUnitId(previousUnitId)
        val cleanNext = DriverPreferences.sanitizeUnitId(newUnitId)
        val cleanDriver = driverName.trim().take(80).ifBlank { "Guest Driver" }
        val now = Timestamp.now()
        val effectiveGps = gps ?: GpsCoordinate(DEFAULT_LAT, DEFAULT_LNG)

        units.update { current ->
            val prev = current[cleanPrev]
            val mutable = current.toMutableMap()
            if (cleanPrev != cleanNext && prev != null && !prev.hasActiveMission) {
                mutable[cleanPrev] = prev.copy(status = AmbulanceStatus.OFFLINE.name, lastUpdated = now)
            }
            val existingNext = mutable[cleanNext]
            mutable[cleanNext] = existingNext?.copy(
                driverName = cleanDriver,
                lat = gps?.lat ?: existingNext.lat,
                lng = gps?.lng ?: existingNext.lng,
                lastUpdated = now
            ) ?: AmbulanceUnit(
                id = cleanNext,
                unitId = cleanNext,
                userId = guestUserId,
                driverName = cleanDriver,
                status = status.name,
                lat = effectiveGps.lat,
                lng = effectiveGps.lng,
                lastUpdated = now
            )
            mutable
        }
        return Result.success(Unit)
    }

    override suspend fun acknowledgeDispatch(
        unitId: String,
        mission: AssignedMission?,
        dispatchDocId: String?
    ): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val now = Timestamp.now()
        units.update { current ->
            val target = current[cleanUnit] ?: return@update current
            current + (cleanUnit to target.copy(
                hasUnreadDispatch = false,
                status = AmbulanceStatus.IN_TRIP.name,
                lastUpdated = now
            ))
        }
        return Result.success(Unit)
    }

    override suspend fun updatePatientStatus(
        patientId: String,
        status: PatientStatus,
        dispatchDocId: String?
    ): Result<Unit> {
        val now = Timestamp.now()
        patients.update { current ->
            val target = current[patientId] ?: PatientRecord(id = patientId)
            current + (patientId to target.copy(
                status = status.name,
                updatedAt = now
            ))
        }
        return Result.success(Unit)
    }

    override suspend fun completeTrip(
        unitId: String,
        patientId: String,
        dispatchDocId: String?
    ): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val now = Timestamp.now()
        patients.update { current ->
            val target = current[patientId] ?: PatientRecord(id = patientId)
            current + (patientId to target.copy(
                status = PatientStatus.COMPLETED.name,
                completedAt = now,
                updatedAt = now
            ))
        }
        units.update { current ->
            val target = current[cleanUnit] ?: return@update current
            current + (cleanUnit to target.copy(
                status = AmbulanceStatus.FREE.name,
                activePatientId = null,
                dispatchId = null,
                assignedMission = null,
                hasUnreadDispatch = false,
                lastUpdated = now
            ))
        }
        return Result.success(Unit)
    }

    override suspend fun triggerLocalDemoDispatch(
        unitId: String,
        currentGps: GpsCoordinate
    ): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val now = Timestamp.now()
        val patientId = "demo_pat_${System.currentTimeMillis() % 100000}"
        val patientLat = currentGps.lat - 0.0115
        val patientLng = currentGps.lng - 0.0142
        val mission = AssignedMission(
            patientId = patientId,
            patientName = "Bus WP-ND-4821 • Amal Silva",
            emergencyType = "Highway Collision • Trauma",
            notes = "High-impact collision near Ja-Ela Interchange. 2 passengers injured, C-spine kit advised.",
            severity = "CRITICAL",
            lat = patientLat,
            lng = patientLng,
            assignedAt = now
        )
        patients.update {
            it + (patientId to PatientRecord(
                id = patientId,
                patientName = mission.patientName,
                emergencyType = mission.emergencyType,
                notes = mission.notes,
                severity = mission.severity,
                lat = patientLat,
                lng = patientLng,
                status = PatientStatus.DISPATCHED.name,
                updatedAt = now
            ))
        }
        units.update { current ->
            val target = current[cleanUnit] ?: AmbulanceUnit(
                id = cleanUnit,
                unitId = cleanUnit,
                userId = guestUserId,
                driverName = "Guest Driver",
                lat = currentGps.lat,
                lng = currentGps.lng
            )
            current + (cleanUnit to target.copy(
                status = AmbulanceStatus.IN_TRIP.name,
                activePatientId = patientId,
                hasUnreadDispatch = true,
                assignedMission = mission,
                lastUpdated = now
            ))
        }
        return Result.success(Unit)
    }
}
