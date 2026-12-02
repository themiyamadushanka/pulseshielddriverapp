package com.example.data

import android.content.Context
import com.example.R
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class PulseShieldRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) : PulseShieldDataSource {

    override val isLocalGuestMode: Boolean = false

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        check(!uid.isNullOrBlank()) { "User must be signed in with Google before accessing Firestore." }
        return uid
    }

    override fun observeMyUnit(unitId: String): Flow<AmbulanceUnit?> = flow {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val uid = requireUserId()
        val path = "ambulances/$cleanUnit"
        emitAll(
            db.collection("ambulances").document(cleanUnit)
                .snapshots()
                .map { snap -> snap.toAmbulanceUnitSafe() }
                .catch { error ->
                    val firestoreError = unwrapFirestoreError(error)
                    if (firestoreError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(firestoreError ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    override fun observePatient(patientId: String): Flow<PatientRecord?> = flow {
        require(patientId.isNotBlank()) { "patientId must not be blank" }
        val uid = requireUserId()
        val path = "patients/$patientId"
        emitAll(
            db.collection("patients").document(patientId)
                .snapshots()
                .map { snap -> snap.toPatientRecordSafe() }
                .catch { error ->
                    val firestoreError = unwrapFirestoreError(error)
                    if (firestoreError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(firestoreError ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    override suspend fun registerOrSyncMyUnit(
        unitId: String,
        driverName: String,
        defaultStatus: AmbulanceStatus,
        gps: GpsCoordinate
    ): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Not signed in"))
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val cleanDriver = driverName.trim().take(80).ifBlank { "1990 Driver" }
        val safeGps = clampGps(gps)
        val path = "ambulances/$cleanUnit"

        return try {
            val docRef = db.collection("ambulances").document(cleanUnit)
            val snap = docRef.get().await()
            if (snap.exists()) {
                val existing = snap.toAmbulanceUnitSafe()
                // CRITICAL PERSISTENCE RULE: Never wipe an active assignedMission or flip status away from IN_TRIP!
                val updates = mutableMapOf<String, Any?>(
                    "driverName" to cleanDriver,
                    "lat" to safeGps.lat,
                    "lng" to safeGps.lng,
                    "lastUpdated" to FieldValue.serverTimestamp()
                )
                if (existing?.assignedMission != null) {
                    updates["status"] = AmbulanceStatus.IN_TRIP.name
                }
                docRef.update(updates).await()
            } else {
                docRef.set(
                    mapOf(
                        "unitId" to cleanUnit,
                        "userId" to uid,
                        "driverName" to cleanDriver,
                        "status" to defaultStatus.name,
                        "lat" to safeGps.lat,
                        "lng" to safeGps.lng,
                        "activePatientId" to null,
                        "hasUnreadDispatch" to false,
                        "assignedMission" to null,
                        "lastUpdated" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateMyStatus(
        unitId: String,
        driverName: String,
        status: AmbulanceStatus,
        gps: GpsCoordinate
    ): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Not signed in"))
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val cleanDriver = driverName.trim().take(80).ifBlank { "1990 Driver" }
        val safeGps = clampGps(gps)
        val path = "ambulances/$cleanUnit"

        return try {
            val docRef = db.collection("ambulances").document(cleanUnit)
            val snap = docRef.get().await()
            if (snap.exists()) {
                val existing = snap.toAmbulanceUnitSafe()
                if (existing?.assignedMission != null && status != AmbulanceStatus.IN_TRIP) {
                    return Result.failure(
                        IllegalStateException("Complete the active mission before changing status.")
                    )
                }
                docRef.update(
                    mapOf(
                        "driverName" to cleanDriver,
                        "status" to status.name,
                        "lat" to safeGps.lat,
                        "lng" to safeGps.lng,
                        "lastUpdated" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "unitId" to cleanUnit,
                        "userId" to uid,
                        "driverName" to cleanDriver,
                        "status" to status.name,
                        "lat" to safeGps.lat,
                        "lng" to safeGps.lng,
                        "activePatientId" to null,
                        "hasUnreadDispatch" to false,
                        "assignedMission" to null,
                        "lastUpdated" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateMyGps(
        unitId: String,
        driverName: String,
        status: AmbulanceStatus,
        gps: GpsCoordinate
    ): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Not signed in"))
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val cleanDriver = driverName.trim().take(80).ifBlank { "1990 Driver" }
        val safeGps = clampGps(gps)
        val path = "ambulances/$cleanUnit"

        return try {
            val docRef = db.collection("ambulances").document(cleanUnit)
            val snap = docRef.get().await()
            if (snap.exists()) {
                docRef.update(
                    mapOf(
                        "driverName" to cleanDriver,
                        "lat" to safeGps.lat,
                        "lng" to safeGps.lng,
                        "lastUpdated" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                docRef.set(
                    mapOf(
                        "unitId" to cleanUnit,
                        "userId" to uid,
                        "driverName" to cleanDriver,
                        "status" to status.name,
                        "lat" to safeGps.lat,
                        "lng" to safeGps.lng,
                        "activePatientId" to null,
                        "hasUnreadDispatch" to false,
                        "assignedMission" to null,
                        "lastUpdated" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updateDriverIdentity(
        previousUnitId: String,
        newUnitId: String,
        driverName: String,
        status: AmbulanceStatus,
        gps: GpsCoordinate
    ): Result<Unit> {
        val cleanPrev = DriverPreferences.sanitizeUnitId(previousUnitId)
        val cleanNext = DriverPreferences.sanitizeUnitId(newUnitId)
        if (cleanPrev != cleanNext) {
            // Mark previous unit OFFLINE best-effort if it has no active mission
            runCatching {
                val prevRef = db.collection("ambulances").document(cleanPrev)
                val prevSnap = prevRef.get().await()
                val prevUnit = prevSnap.toAmbulanceUnitSafe()
                if (prevSnap.exists() && prevUnit?.assignedMission == null) {
                    prevRef.update(
                        mapOf(
                            "status" to AmbulanceStatus.OFFLINE.name,
                            "lastUpdated" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
            }
        }
        return registerOrSyncMyUnit(
            unitId = cleanNext,
            driverName = driverName,
            defaultStatus = status,
            gps = gps
        )
    }

    override suspend fun acknowledgeDispatch(unitId: String): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val path = "ambulances/$cleanUnit"
        return try {
            requireUserId()
            db.collection("ambulances").document(cleanUnit)
                .update(
                    mapOf(
                        "hasUnreadDispatch" to false,
                        "status" to AmbulanceStatus.IN_TRIP.name,
                        "lastUpdated" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun updatePatientStatus(
        patientId: String,
        status: PatientStatus
    ): Result<Unit> {
        val path = "patients/$patientId"
        return try {
            requireUserId()
            require(patientId.isNotBlank()) { "patientId must not be blank" }
            db.collection("patients").document(patientId)
                .update(
                    mapOf(
                        "status" to status.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun completeTrip(
        unitId: String,
        patientId: String
    ): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val path = "ambulances/$cleanUnit"
        return try {
            requireUserId()
            val batch = db.batch()
            val ambulanceRef = db.collection("ambulances").document(cleanUnit)

            if (patientId.isNotBlank()) {
                val patientRef = db.collection("patients").document(patientId)
                val patientSnap = runCatching { patientRef.get().await() }.getOrNull()
                if (patientSnap?.exists() == true) {
                    batch.update(
                        patientRef,
                        mapOf(
                            "status" to PatientStatus.COMPLETED.name,
                            "completedAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }

            batch.update(
                ambulanceRef,
                mapOf(
                    "status" to AmbulanceStatus.FREE.name,
                    "activePatientId" to null,
                    "assignedMission" to null,
                    "hasUnreadDispatch" to false,
                    "lastUpdated" to FieldValue.serverTimestamp()
                )
            )
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    override suspend fun triggerLocalDemoDispatch(
        unitId: String,
        currentGps: GpsCoordinate
    ): Result<Unit> = Result.failure(UnsupportedOperationException("Demo dispatch is only available in Guest Mode."))

    private fun clampGps(gps: GpsCoordinate): GpsCoordinate =
        GpsCoordinate(
            lat = gps.lat.coerceIn(-90.0, 90.0),
            lng = gps.lng.coerceIn(-180.0, 180.0)
        )

    private fun unwrapFirestoreError(error: Throwable): FirebaseFirestoreException? =
        generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()

    /**
     * Crash-safe manual deserializer for ambulances/{unitId} so slight cross-platform type
     * differences from the Next.js Admin Website (e.g., assignedAt as ISO string or Long,
     * lat/lng as Int or Double) never crash snapshot parsing.
     */
    private fun DocumentSnapshot.toAmbulanceUnitSafe(): AmbulanceUnit? {
        if (!exists()) return null
        val data = getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return null
        val rawMission = data["assignedMission"] as? Map<*, *>
        val mission = rawMission?.let { m ->
            val pId = (m["patientId"] as? String).orEmpty()
            val pLat = (m["lat"] as? Number)?.toDouble()
            val pLng = (m["lng"] as? Number)?.toDouble()
            if (pId.isNotBlank() && pLat != null && pLng != null) {
                AssignedMission(
                    patientId = pId,
                    patientName = (m["patientName"] as? String)?.takeIf { it.isNotBlank() } ?: "Assigned Patient",
                    emergencyType = (m["emergencyType"] as? String)?.takeIf { it.isNotBlank() } ?: "Emergency Dispatch",
                    notes = (m["notes"] as? String)?.takeIf { it.isNotBlank() },
                    severity = (m["severity"] as? String)?.takeIf { it.isNotBlank() },
                    lat = pLat,
                    lng = pLng,
                    assignedAt = m["assignedAt"] as? Timestamp
                )
            } else {
                null
            }
        }
        return AmbulanceUnit(
            id = id,
            unitId = (data["unitId"] as? String)?.takeIf { it.isNotBlank() } ?: id,
            userId = (data["userId"] as? String).orEmpty(),
            driverName = (data["driverName"] as? String)?.takeIf { it.isNotBlank() } ?: "1990 Driver",
            status = (data["status"] as? String) ?: AmbulanceStatus.FREE.name,
            lat = (data["lat"] as? Number)?.toDouble() ?: DEFAULT_LAT,
            lng = (data["lng"] as? Number)?.toDouble() ?: DEFAULT_LNG,
            activePatientId = (data["activePatientId"] as? String)?.takeIf { it.isNotBlank() },
            hasUnreadDispatch = (data["hasUnreadDispatch"] as? Boolean) ?: false,
            assignedMission = mission,
            lastUpdated = data["lastUpdated"] as? Timestamp
        )
    }

    private fun DocumentSnapshot.toPatientRecordSafe(): PatientRecord? {
        if (!exists()) return null
        val data = getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return null
        return PatientRecord(
            id = id,
            patientName = data["patientName"] as? String,
            emergencyType = data["emergencyType"] as? String,
            notes = data["notes"] as? String,
            severity = data["severity"] as? String,
            lat = (data["lat"] as? Number)?.toDouble(),
            lng = (data["lng"] as? Number)?.toDouble(),
            status = (data["status"] as? String) ?: PatientStatus.DISPATCHED.name,
            completedAt = data["completedAt"] as? Timestamp,
            updatedAt = data["updatedAt"] as? Timestamp
        )
    }
}
