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
import com.google.firebase.firestore.GeoPoint
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

private const val ADMIN_EMAIL = "themiyamadushanka370@gmail.com"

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

    private fun isCurrentUserAdmin(): Boolean {
        val user = auth.currentUser ?: return false
        return user.isEmailVerified && user.email.equals(ADMIN_EMAIL, ignoreCase = true)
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

        val patientFlow = db.collection("patients").document(patientId)
            .snapshots()
            .map { snap -> snap.toPatientRecordSafe(sourceCollection = "patients") }
            .catch { error ->
                val firestoreError = unwrapFirestoreError(error)
                if (firestoreError == null && error is CancellationException) throw error
                if (auth.currentUser?.uid == uid) {
                    handleFirestoreError(firestoreError ?: error, OperationType.GET, "patients/$patientId")
                }
                emit(null)
            }

        val dispatchFlow = db.collection("dispatches").document(patientId)
            .snapshots()
            .map { snap -> snap.toPatientRecordSafe(sourceCollection = "dispatches") }
            .catch { error ->
                val firestoreError = unwrapFirestoreError(error)
                if (firestoreError == null && error is CancellationException) throw error
                emit(null)
            }

        emitAll(
            combine(patientFlow, dispatchFlow) { patient, dispatch ->
                patient ?: dispatch
            }
        )
    }

    /**
     * Fallback real-time mission detector in case Module 2 writes the dispatch to
     * patients/{id} or dispatches/{id} without embedding assignedMission on ambulances/{unitId}.
     * Always aligns queries strictly with Firestore security rules.
     */
    override fun observeAssignedMissionFallback(unitId: String): Flow<PatientRecord?> = flow {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val uid = requireUserId()

        val queries = mutableListOf<Pair<String, Query>>(
            "patients" to db.collection("patients").whereEqualTo("assignedDriverUid", uid),
            "dispatches" to db.collection("dispatches").whereEqualTo("assignedDriverUid", uid)
        )

        if (isCurrentUserAdmin()) {
            queries += listOf(
                "patients" to db.collection("patients").whereEqualTo("assignedUnitId", cleanUnit),
                "patients" to db.collection("patients").whereEqualTo("assignedAmbulanceId", cleanUnit),
                "patients" to db.collection("patients").whereEqualTo("ambulanceId", cleanUnit),
                "patients" to db.collection("patients").whereEqualTo("unitId", cleanUnit),
                "dispatches" to db.collection("dispatches").whereEqualTo("unitId", cleanUnit),
                "dispatches" to db.collection("dispatches").whereEqualTo("assignedUnitId", cleanUnit),
                "dispatches" to db.collection("dispatches").whereEqualTo("ambulanceId", cleanUnit)
            )
        }

        val streams: List<Flow<List<PatientRecord>>> = queries.map { (collection, query) ->
            query.snapshots()
                .map { snap ->
                    snap.documents.mapNotNull { doc ->
                        doc.toPatientRecordSafe(sourceCollection = collection)
                    }
                }
                .catch { error ->
                    val firestoreError = unwrapFirestoreError(error)
                    if (firestoreError == null && error is CancellationException) throw error
                    emit(emptyList())
                }
        }

        emitAll(
            combine(streams) { lists ->
                lists.asSequence()
                    .flatMap { it.asSequence() }
                    .filter { record ->
                        val st = record.parsedStatus
                        st == PatientStatus.DISPATCHED ||
                            st == PatientStatus.EN_ROUTE ||
                            st == PatientStatus.ARRIVED
                    }
                    .sortedByDescending { it.updatedAt?.toDate()?.time ?: 0L }
                    .firstOrNull()
            }
        )
    }

    override suspend fun findMyExistingUnit(): Result<AmbulanceUnit?> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Not signed in"))
        return try {
            val snap = db.collection("ambulances")
                .whereEqualTo("userId", uid)
                .get()
                .await()
            val units = snap.documents.mapNotNull { it.toAmbulanceUnitSafe() }
            val preferred = units
                .sortedWith(
                    compareByDescending<AmbulanceUnit> { it.hasActiveMission }
                        .thenByDescending { it.parsedStatus != AmbulanceStatus.OFFLINE }
                        .thenByDescending { it.lastUpdated?.toDate()?.time ?: 0L }
                )
                .firstOrNull()
            Result.success(preferred)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "ambulances")
            Result.failure(e)
        }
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
                if (existing?.hasActiveMission == true) {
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
                if (existing?.hasActiveMission == true && status != AmbulanceStatus.IN_TRIP) {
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
        gps: GpsCoordinate,
        activePatientId: String?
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
                val updates = mutableMapOf<String, Any?>(
                    "driverName" to cleanDriver,
                    "lat" to safeGps.lat,
                    "lng" to safeGps.lng,
                    "lastUpdated" to FieldValue.serverTimestamp()
                )
                if (!activePatientId.isNullOrBlank() && snap.getString("activePatientId").isNullOrBlank()) {
                    updates["activePatientId"] = activePatientId
                }
                docRef.update(updates).await()
            } else {
                docRef.set(
                    mapOf(
                        "unitId" to cleanUnit,
                        "userId" to uid,
                        "driverName" to cleanDriver,
                        "status" to status.name,
                        "lat" to safeGps.lat,
                        "lng" to safeGps.lng,
                        "activePatientId" to activePatientId?.takeIf { it.isNotBlank() },
                        "hasUnreadDispatch" to false,
                        "assignedMission" to null,
                        "lastUpdated" to FieldValue.serverTimestamp()
                    )
                ).await()
            }

            // Mirror live ambulance coordinates onto the active patient document so Module 1
            // receives real-time ambulance tracking whether it watches ambulances/{unitId} or patients/{id}.
            if (!activePatientId.isNullOrBlank()) {
                runCatching {
                    val patRef = db.collection("patients").document(activePatientId)
                    if (patRef.get().await().exists()) {
                        patRef.update(
                            mapOf(
                                "ambulanceLat" to safeGps.lat,
                                "ambulanceLng" to safeGps.lng,
                                "ambulanceUpdatedAt" to FieldValue.serverTimestamp(),
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        ).await()
                    }
                }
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
        gps: GpsCoordinate?
    ): Result<Unit> {
        val uid = auth.currentUser?.uid
            ?: return Result.failure(IllegalStateException("Not signed in"))
        val cleanPrev = DriverPreferences.sanitizeUnitId(previousUnitId)
        val cleanNext = DriverPreferences.sanitizeUnitId(newUnitId)
        val cleanDriver = driverName.trim().take(80).ifBlank { "1990 Driver" }
        val nextPath = "ambulances/$cleanNext"

        return try {
            val nextRef = db.collection("ambulances").document(cleanNext)
            val nextSnap = try {
                nextRef.get().await()
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    return Result.failure(
                        IllegalStateException(
                            "Unit $cleanNext is already registered to another driver. Please pick another Unit ID."
                        )
                    )
                }
                throw e
            }

            if (nextSnap.exists()) {
                val existingNext = nextSnap.toAmbulanceUnitSafe()
                if (existingNext != null && existingNext.userId.isNotBlank() && existingNext.userId != uid && !isCurrentUserAdmin()) {
                    return Result.failure(
                        IllegalStateException(
                            "Unit $cleanNext is already registered to another driver. Please pick another Unit ID."
                        )
                    )
                }
                val updates = mutableMapOf<String, Any?>(
                    "driverName" to cleanDriver,
                    "lastUpdated" to FieldValue.serverTimestamp()
                )
                if (gps != null) {
                    val safeGps = clampGps(gps)
                    updates["lat"] = safeGps.lat
                    updates["lng"] = safeGps.lng
                }
                if (existingNext?.hasActiveMission == true) {
                    updates["status"] = AmbulanceStatus.IN_TRIP.name
                }
                nextRef.update(updates).await()
            } else if (gps != null) {
                val safeGps = clampGps(gps)
                nextRef.set(
                    mapOf(
                        "unitId" to cleanNext,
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

            if (cleanPrev != cleanNext) {
                // Mark previous unit OFFLINE best-effort if it belongs to us and has no active mission
                runCatching {
                    val prevRef = db.collection("ambulances").document(cleanPrev)
                    val prevSnap = prevRef.get().await()
                    val prevUnit = prevSnap.toAmbulanceUnitSafe()
                    if (prevSnap.exists() && prevUnit?.userId == uid && !prevUnit.hasActiveMission) {
                        prevRef.update(
                            mapOf(
                                "status" to AmbulanceStatus.OFFLINE.name,
                                "lastUpdated" to FieldValue.serverTimestamp()
                            )
                        ).await()
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, nextPath)
            Result.failure(e)
        }
    }

    override suspend fun acknowledgeDispatch(
        unitId: String,
        mission: AssignedMission?,
        dispatchDocId: String?
    ): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val path = "ambulances/$cleanUnit"
        return try {
            requireUserId()
            val updates = mutableMapOf<String, Any?>(
                "hasUnreadDispatch" to false,
                "status" to AmbulanceStatus.IN_TRIP.name,
                "lastUpdated" to FieldValue.serverTimestamp()
            )
            if (mission != null && mission.patientId.isNotBlank()) {
                updates["activePatientId"] = mission.patientId
            }
            db.collection("ambulances").document(cleanUnit)
                .update(updates)
                .await()

            if (!dispatchDocId.isNullOrBlank()) {
                runCatching {
                    val dispRef = db.collection("dispatches").document(dispatchDocId)
                    if (dispRef.get().await().exists()) {
                        dispRef.update(
                            mapOf(
                                "acknowledged" to true,
                                "hasUnreadDispatch" to false,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        ).await()
                    }
                }
            }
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
        status: PatientStatus,
        dispatchDocId: String?
    ): Result<Unit> {
        val path = "patients/$patientId"
        return try {
            requireUserId()
            require(patientId.isNotBlank()) { "patientId must not be blank" }
            var updatedAny = false

            val patientRef = db.collection("patients").document(patientId)
            val patientSnap = runCatching { patientRef.get().await() }.getOrNull()
            if (patientSnap?.exists() == true) {
                patientRef.update(
                    mapOf(
                        "status" to status.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                updatedAny = true
            }

            val resolvedDispatchId = dispatchDocId?.takeIf { it.isNotBlank() } ?: patientId
            val dispRef = db.collection("dispatches").document(resolvedDispatchId)
            val dispSnap = runCatching { dispRef.get().await() }.getOrNull()
            if (dispSnap?.exists() == true) {
                dispRef.update(
                    mapOf(
                        "status" to status.name,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                updatedAny = true
            }

            if (!updatedAny) {
                // Attempt direct update on patients/{patientId} if existence check was skipped
                patientRef.update(
                    mapOf(
                        "status" to status.name,
                        "updatedAt" to FieldValue.serverTimestamp()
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

    override suspend fun completeTrip(
        unitId: String,
        patientId: String,
        dispatchDocId: String?
    ): Result<Unit> {
        val cleanUnit = DriverPreferences.sanitizeUnitId(unitId)
        val path = "ambulances/$cleanUnit"
        return try {
            requireUserId()
            val batch = db.batch()
            val ambulanceRef = db.collection("ambulances").document(cleanUnit)
            val ambSnap = runCatching { ambulanceRef.get().await() }.getOrNull()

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

            val resolvedDispatchId = dispatchDocId?.takeIf { it.isNotBlank() }
                ?: ambSnap?.getString("dispatchId")?.takeIf { it.isNotBlank() }
                ?: patientId.takeIf { it.isNotBlank() }
            if (!resolvedDispatchId.isNullOrBlank()) {
                val dispRef = db.collection("dispatches").document(resolvedDispatchId)
                val dispSnap = runCatching { dispRef.get().await() }.getOrNull()
                if (dispSnap?.exists() == true) {
                    batch.update(
                        dispRef,
                        mapOf(
                            "status" to PatientStatus.COMPLETED.name,
                            "hasUnreadDispatch" to false,
                            "completedAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }

            val ambulanceReset = mutableMapOf<String, Any?>(
                "status" to AmbulanceStatus.FREE.name,
                "activePatientId" to null,
                "assignedMission" to null,
                "hasUnreadDispatch" to false,
                "lastUpdated" to FieldValue.serverTimestamp()
            )
            // Clear any alternate Module 2 dispatch pointers if present on the ambulance doc
            val optionalPointerKeys = listOf(
                "assignedPatientId", "currentPatientId", "patientId",
                "dispatchId", "mission", "currentMission", "dispatch"
            )
            for (key in optionalPointerKeys) {
                if (ambSnap?.contains(key) == true) {
                    ambulanceReset[key] = null
                }
            }

            batch.update(ambulanceRef, ambulanceReset)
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

    private fun Any?.asDoubleOrNull(): Double? = when (this) {
        is Number -> toDouble().takeIf { it.isFinite() }
        is String -> trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }

    private fun Map<*, *>.firstNonBlankString(vararg keys: String): String? {
        for (k in keys) {
            val v = (this[k] as? String)?.trim()
            if (!v.isNullOrBlank()) return v
        }
        return null
    }

    private fun Map<*, *>.extractCoords(): Pair<Double, Double>? {
        val directLat = (this["lat"] ?: this["latitude"] ?: this["patientLat"] ?: this["destinationLat"]).asDoubleOrNull()
        val directLng = (this["lng"] ?: this["longitude"] ?: this["patientLng"] ?: this["destinationLng"]).asDoubleOrNull()
        if (directLat != null && directLng != null && directLat in -90.0..90.0 && directLng in -180.0..180.0) {
            return directLat to directLng
        }
        val nestedKeys = listOf("location", "coords", "coordinates", "position", "gps", "patientLocation")
        for (nk in nestedKeys) {
            when (val nested = this[nk]) {
                is GeoPoint -> return nested.latitude to nested.longitude
                is Map<*, *> -> {
                    val nLat = (nested["lat"] ?: nested["latitude"] ?: nested["_latitude"]).asDoubleOrNull()
                    val nLng = (nested["lng"] ?: nested["longitude"] ?: nested["_longitude"]).asDoubleOrNull()
                    if (nLat != null && nLng != null && nLat in -90.0..90.0 && nLng in -180.0..180.0) {
                        return nLat to nLng
                    }
                }
            }
        }
        return null
    }

    /**
     * Crash-safe, multi-format deserializer for ambulances/{unitId} supporting both our native
     * schema and Module 2 Admin Dispatch field conventions.
     */
    private fun DocumentSnapshot.toAmbulanceUnitSafe(): AmbulanceUnit? {
        if (!exists()) return null
        val data = getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return null

        val unitLat = (data["lat"] ?: data["latitude"]).asDoubleOrNull() ?: DEFAULT_LAT
        val unitLng = (data["lng"] ?: data["longitude"]).asDoubleOrNull() ?: DEFAULT_LNG

        val topActivePatientId = data.firstNonBlankString(
            "activePatientId",
            "assignedPatientId",
            "currentPatientId",
            "patientId",
            "activeMissionId",
            "missionId"
        )
        val topDispatchId = data.firstNonBlankString("dispatchId")

        val rawMission = (data["assignedMission"]
            ?: data["mission"]
            ?: data["currentMission"]
            ?: data["activeMission"]
            ?: data["dispatch"]
            ?: data["currentDispatch"]
            ?: data["assignedPatient"]) as? Map<*, *>

        val missionFromMap = rawMission?.let { m ->
            val pId = m.firstNonBlankString("patientId", "id", "uid")
                ?: topActivePatientId
                ?: topDispatchId
                ?: "mission_$id"
            val coords = m.extractCoords()
            val pName = m.firstNonBlankString(
                "patientName", "name", "fullName", "callerName", "busNumber", "vehicleNumber", "title"
            ) ?: "Assigned Patient"
            val eType = m.firstNonBlankString(
                "emergencyType", "type", "category", "condition", "incidentType", "reason"
            ) ?: "Emergency Dispatch"
            val notes = m.firstNonBlankString(
                "notes", "description", "details", "symptoms", "address", "locationName"
            )
            val severity = m.firstNonBlankString("severity", "priority", "urgency")

            AssignedMission(
                patientId = pId,
                patientName = pName,
                emergencyType = eType,
                notes = notes,
                severity = severity,
                lat = coords?.first ?: unitLat,
                lng = coords?.second ?: unitLng,
                assignedAt = m["assignedAt"] as? Timestamp,
                hasExplicitCoords = coords != null,
                dispatchDocId = topDispatchId
            )
        }

        // Fallback: if Module 2 wrote flat patient fields directly onto ambulances/{unitId}
        val flatPatientLat = (data["patientLat"] ?: data["destinationLat"]).asDoubleOrNull()
        val flatPatientLng = (data["patientLng"] ?: data["destinationLng"]).asDoubleOrNull()
        val flatPatientName = data.firstNonBlankString("patientName")
        val flatEmergencyType = data.firstNonBlankString("emergencyType")
        val missionFromFlat = if (missionFromMap == null &&
            (flatPatientLat != null && flatPatientLng != null || flatPatientName != null || flatEmergencyType != null)
        ) {
            AssignedMission(
                patientId = topActivePatientId ?: topDispatchId ?: "dispatch_$id",
                patientName = flatPatientName ?: "Assigned Patient",
                emergencyType = flatEmergencyType ?: "Emergency Dispatch",
                notes = data.firstNonBlankString("notes", "address"),
                severity = data.firstNonBlankString("severity", "priority"),
                lat = flatPatientLat ?: unitLat,
                lng = flatPatientLng ?: unitLng,
                assignedAt = data["dispatchedAt"] as? Timestamp ?: data["assignedAt"] as? Timestamp,
                hasExplicitCoords = flatPatientLat != null && flatPatientLng != null,
                dispatchDocId = topDispatchId
            )
        } else {
            null
        }

        val resolvedMission = missionFromMap ?: missionFromFlat
        val resolvedActivePatientId = topActivePatientId ?: resolvedMission?.patientId ?: topDispatchId
        val unread = (data["hasUnreadDispatch"] as? Boolean)
            ?: (data["unreadDispatch"] as? Boolean)
            ?: (data["hasNewDispatch"] as? Boolean)
            ?: false

        return AmbulanceUnit(
            id = id,
            unitId = data.firstNonBlankString("unitId") ?: id,
            userId = data.firstNonBlankString("userId").orEmpty(),
            driverName = data.firstNonBlankString("driverName") ?: "1990 Driver",
            status = data.firstNonBlankString("status") ?: AmbulanceStatus.FREE.name,
            lat = unitLat,
            lng = unitLng,
            activePatientId = resolvedActivePatientId,
            dispatchId = topDispatchId,
            hasUnreadDispatch = unread,
            assignedMission = resolvedMission,
            lastUpdated = data["lastUpdated"] as? Timestamp
        )
    }

    private fun DocumentSnapshot.toPatientRecordSafe(sourceCollection: String = "patients"): PatientRecord? {
        if (!exists()) return null
        val data = getData(DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) ?: return null
        val coords = data.extractCoords()
        val address = data.firstNonBlankString("address", "locationName")
        val rawNotes = data.firstNonBlankString("notes", "description", "details", "symptoms")
        val combinedNotes = when {
            !rawNotes.isNullOrBlank() && !address.isNullOrBlank() && !rawNotes.contains(address, ignoreCase = true) ->
                "$rawNotes • $address"
            !rawNotes.isNullOrBlank() -> rawNotes
            else -> address
        }

        return PatientRecord(
            id = id,
            linkedPatientId = data.firstNonBlankString("patientId"),
            sourceCollection = sourceCollection,
            patientName = data.firstNonBlankString(
                "patientName", "name", "fullName", "callerName", "busNumber", "vehicleNumber", "title"
            ),
            emergencyType = data.firstNonBlankString(
                "emergencyType", "type", "category", "condition", "incidentType", "reason"
            ),
            notes = combinedNotes,
            severity = data.firstNonBlankString("severity", "priority", "urgency"),
            lat = coords?.first,
            lng = coords?.second,
            status = data.firstNonBlankString("status") ?: PatientStatus.DISPATCHED.name,
            hasUnreadDispatch = data["hasUnreadDispatch"] as? Boolean,
            acknowledged = data["acknowledged"] as? Boolean,
            completedAt = data["completedAt"] as? Timestamp,
            updatedAt = (data["updatedAt"] as? Timestamp)
                ?: (data["dispatchedAt"] as? Timestamp)
                ?: (data["assignedAt"] as? Timestamp)
                ?: (data["createdAt"] as? Timestamp)
        )
    }
}
