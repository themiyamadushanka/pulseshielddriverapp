package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AmbulanceStatus
import com.example.data.AmbulanceUnit
import com.example.data.AssignedMission
import com.example.data.DriverPreferences
import com.example.data.GpsCoordinate
import com.example.data.PatientRecord
import com.example.data.PatientStatus
import com.example.data.PulseShieldDataSource
import com.example.util.LocationTracker
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "DriverViewModel"
private const val GPS_THROTTLE_MS = 3_500L

sealed interface StreamState<out T> {
    data object Loading : StreamState<Nothing>
    data class Success<T>(val data: T) : StreamState<T>
    data class Error(val message: String) : StreamState<Nothing>
}

@OptIn(ExperimentalCoroutinesApi::class)
class PulseShieldViewModel(
    private val repository: PulseShieldDataSource,
    private val currentUserId: String,
    initialUnitId: String,
    initialDriverName: String,
    val isGuestMode: Boolean = false,
    initialAcknowledgedMissionId: String? = null,
    private val onAcknowledgedMissionPersisted: (String?) -> Unit = {},
    private val onIdentityPersisted: (String, String) -> Unit = { _, _ -> }
) : ViewModel() {

    private val defaultUniqueUnitId = DriverPreferences.defaultUnitIdForUser(currentUserId)

    private val _unitId = MutableStateFlow(
        DriverPreferences.sanitizeUnitId(initialUnitId, fallback = defaultUniqueUnitId)
    )
    val unitId: StateFlow<String> = _unitId.asStateFlow()

    private val _driverName = MutableStateFlow(initialDriverName.trim().ifBlank { "1990 Driver" })
    val driverName: StateFlow<String> = _driverName.asStateFlow()

    // Null until a real device GPS fix arrives (or driver explicitly activates Simulated GPS).
    // Never defaults to a fake hardcoded coordinate.
    private val _localGps = MutableStateFlow<GpsCoordinate?>(null)
    val localGps: StateFlow<GpsCoordinate?> = _localGps.asStateFlow()

    private val _isLiveGpsActive = MutableStateFlow(false)
    val isLiveGpsActive: StateFlow<Boolean> = _isLiveGpsActive.asStateFlow()

    private val _isSimulatedGpsMode = MutableStateFlow(false)
    val isSimulatedGpsMode: StateFlow<Boolean> = _isSimulatedGpsMode.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _mapFocusTarget = MutableStateFlow<GpsCoordinate?>(null)
    val mapFocusTarget: StateFlow<GpsCoordinate?> = _mapFocusTarget.asStateFlow()

    private val _localPatientStatus = MutableStateFlow<PatientStatus?>(null)
    private val _acknowledgedMissionId = MutableStateFlow(initialAcknowledgedMissionId)
    private val _pendingAckMissionId = MutableStateFlow<String?>(null)

    private val _hasExistingCloudUnit = MutableStateFlow<Boolean?>(null)
    val hasExistingCloudUnit: StateFlow<Boolean?> = _hasExistingCloudUnit.asStateFlow()

    private var hasReceivedFirstRealFix = false
    private var hasSyncedUnitOnce = false
    private var lastGpsBroadcastMillis = 0L

    init {
        if (!isGuestMode) {
            viewModelScope.launch {
                val res = repository.findMyExistingUnit()
                val existing = res.getOrNull()
                if (existing != null) {
                    val foundUnit = DriverPreferences.sanitizeUnitId(
                        existing.effectiveUnitId,
                        fallback = defaultUniqueUnitId
                    )
                    val foundName = existing.driverName.trim().take(80).ifBlank { _driverName.value }
                    _unitId.value = foundUnit
                    _driverName.value = foundName
                    onIdentityPersisted(foundUnit, foundName)
                    _hasExistingCloudUnit.value = true
                } else {
                    _hasExistingCloudUnit.value = false
                }
            }
        } else {
            _hasExistingCloudUnit.value = true
        }
    }

    val myUnitState: StateFlow<StreamState<AmbulanceUnit?>> =
        _unitId
            .flatMapLatest { id ->
                repository.observeMyUnit(id)
                    .map<AmbulanceUnit?, StreamState<AmbulanceUnit?>> { unit ->
                        // Clear optimistic ack gate once server confirms hasUnreadDispatch == false
                        if (unit?.hasUnreadDispatch != true && _pendingAckMissionId.value != null) {
                            _pendingAckMissionId.value = null
                        }
                        StreamState.Success(unit)
                    }
                    .catch { error ->
                        val firestoreError = unwrapFirestoreError(error)
                        if (firestoreError == null && error is CancellationException) throw error
                        val root = firestoreError ?: error
                        Log.w(TAG, "Error observing unit $id", root)
                        if (firestoreError?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED &&
                            id != defaultUniqueUnitId
                        ) {
                            _unitId.value = defaultUniqueUnitId
                            onIdentityPersisted(defaultUniqueUnitId, _driverName.value)
                            _actionMessage.value = "Unit $id belongs to another driver — switched to $defaultUniqueUnitId"
                            emit(StreamState.Loading)
                        } else {
                            emit(StreamState.Error(root.message ?: "Failed to sync ambulance telemetry"))
                        }
                    }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = StreamState.Loading
            )

    val activePatientState: StateFlow<PatientRecord?> =
        myUnitState
            .map { state ->
                val unit = (state as? StreamState.Success)?.data
                unit?.assignedMission?.patientId ?: unit?.activePatientId ?: unit?.dispatchId
            }
            .distinctUntilChanged()
            .flatMapLatest { patientId ->
                _localPatientStatus.value = null
                if (patientId.isNullOrBlank()) {
                    flowOf(null)
                } else {
                    repository.observePatient(patientId)
                        .catch { error ->
                            val firestoreError = unwrapFirestoreError(error)
                            if (firestoreError == null && error is CancellationException) throw error
                            Log.w(TAG, "Error observing patient $patientId", firestoreError ?: error)
                            emit(null)
                        }
                }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = null
            )

    private val fallbackAssignedRecordState: StateFlow<PatientRecord?> =
        _unitId
            .flatMapLatest { id ->
                repository.observeAssignedMissionFallback(id)
                    .catch { error ->
                        val firestoreError = unwrapFirestoreError(error)
                        if (firestoreError == null && error is CancellationException) throw error
                        Log.w(TAG, "Fallback assignment observer skipped for $id", firestoreError ?: error)
                        emit(null)
                    }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = null
            )

    /**
     * Unified active mission resolver: merges ambulances/{unitId}.assignedMission,
     * ambulances/{unitId}.activePatientId -> patients/{id}, and fallback live queries on
     * patients / dispatches so ANY Module 2 dispatch format triggers immediately on the driver app.
     */
    val resolvedMissionState: StateFlow<AssignedMission?> =
        combine(
            myUnitState,
            activePatientState,
            fallbackAssignedRecordState,
            _localGps
        ) { unitStream, activePatient, fallbackRecord, gps ->
            val unit = (unitStream as? StreamState.Success)?.data
            val fallbackCoord = gps ?: unit?.gps ?: LocationTracker.defaultSimulatedCoordinate()

            val embedded = unit?.assignedMission
            if (embedded != null) {
                val matchingPatient = activePatient?.takeIf {
                    it.id == embedded.patientId || it.effectivePatientId == embedded.patientId
                } ?: fallbackRecord?.takeIf {
                    it.id == embedded.patientId || it.effectivePatientId == embedded.patientId
                }
                val resolvedLat = when {
                    embedded.hasExplicitCoords -> embedded.lat
                    matchingPatient?.lat != null -> matchingPatient.lat
                    else -> embedded.lat
                }
                val resolvedLng = when {
                    embedded.hasExplicitCoords -> embedded.lng
                    matchingPatient?.lng != null -> matchingPatient.lng
                    else -> embedded.lng
                }
                val resolvedName = if (embedded.patientName == "Assigned Patient" && !matchingPatient?.patientName.isNullOrBlank()) {
                    matchingPatient!!.patientName!!
                } else {
                    embedded.patientName
                }
                val resolvedType = if (embedded.emergencyType == "Emergency Dispatch" && !matchingPatient?.emergencyType.isNullOrBlank()) {
                    matchingPatient!!.emergencyType!!
                } else {
                    embedded.emergencyType
                }
                val resolvedDispatchId = embedded.dispatchDocId
                    ?: unit.dispatchId
                    ?: matchingPatient?.takeIf { it.isDispatchDoc }?.id

                embedded.copy(
                    patientName = resolvedName,
                    emergencyType = resolvedType,
                    notes = embedded.notes ?: matchingPatient?.notes,
                    severity = embedded.severity ?: matchingPatient?.severity,
                    lat = resolvedLat,
                    lng = resolvedLng,
                    hasExplicitCoords = embedded.hasExplicitCoords || (matchingPatient?.lat != null && matchingPatient.lng != null),
                    dispatchDocId = resolvedDispatchId
                )
            } else {
                val pointerId = unit?.activePatientId ?: unit?.dispatchId
                if (!pointerId.isNullOrBlank()) {
                    val rec = activePatient ?: fallbackRecord
                    if (rec != null && rec.parsedStatus == PatientStatus.COMPLETED && unit?.hasUnreadDispatch != true) {
                        null
                    } else if (rec != null) {
                        rec.toAssignedMission(fallbackCoord, unit?.dispatchId)
                    } else {
                        AssignedMission(
                            patientId = pointerId,
                            patientName = "Incoming Patient",
                            emergencyType = "1990 Emergency Dispatch",
                            lat = fallbackCoord.lat,
                            lng = fallbackCoord.lng,
                            hasExplicitCoords = false,
                            dispatchDocId = unit?.dispatchId
                        )
                    }
                } else if (fallbackRecord != null && fallbackRecord.parsedStatus != PatientStatus.COMPLETED) {
                    fallbackRecord.toAssignedMission(fallbackCoord, unit?.dispatchId)
                } else {
                    null
                }
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = null
        )

    val effectivePatientStatusState: StateFlow<PatientStatus> =
        combine(
            activePatientState,
            fallbackAssignedRecordState,
            _localPatientStatus
        ) { activePatient, fallbackRecord, localStatus ->
            localStatus
                ?: activePatient?.parsedStatus
                ?: fallbackRecord?.parsedStatus
                ?: PatientStatus.DISPATCHED
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = PatientStatus.DISPATCHED
        )

    /**
     * Triggers the urgent Incoming Dispatch Alert Modal + repeating alarm whenever:
     * 1) ambulances/{unitId}.hasUnreadDispatch == true, OR
     * 2) A newly arrived Module 2 dispatch (status DISPATCHED/PENDING) has not yet been acknowledged
     *    by the driver — even if Module 2 did not explicitly set hasUnreadDispatch = true.
     */
    val hasUnreadDispatchState: StateFlow<Boolean> =
        combine(
            myUnitState,
            resolvedMissionState,
            effectivePatientStatusState,
            _acknowledgedMissionId,
            _pendingAckMissionId
        ) { unitStream, mission, patientStatus, ackedId, pendingAckId ->
            if (mission == null) return@combine false
            if (pendingAckId == mission.patientId) return@combine false

            val unit = (unitStream as? StreamState.Success)?.data
            if (unit?.hasUnreadDispatch == true) return@combine true

            val alreadyAcked = ackedId == mission.patientId
            if (alreadyAcked) return@combine false

            patientStatus == PatientStatus.DISPATCHED || patientStatus == PatientStatus.PENDING
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = false
        )

    val localPatientStatus: StateFlow<PatientStatus?> = _localPatientStatus.asStateFlow()

    fun clearMessage() {
        _actionMessage.value = null
    }

    fun consumeMapFocus() {
        _mapFocusTarget.value = null
    }

    /**
     * Called by FusedLocationProviderClient / LocationManager when a REAL device GPS fix arrives.
     * Immediately centers the map on the first real fix and syncs to Firestore (throttled ~3.5s).
     */
    fun onDeviceLocationUpdate(gps: GpsCoordinate) {
        if (_isSimulatedGpsMode.value) return
        val isFirstFix = !hasReceivedFirstRealFix
        hasReceivedFirstRealFix = true

        _localGps.value = gps
        _isLiveGpsActive.value = true

        if (isFirstFix) {
            _mapFocusTarget.value = gps
        }

        val currentUnit = (myUnitState.value as? StreamState.Success)?.data
        val status = if (resolvedMissionState.value != null) {
            AmbulanceStatus.IN_TRIP
        } else {
            currentUnit?.parsedStatus ?: AmbulanceStatus.FREE
        }
        if (status == AmbulanceStatus.OFFLINE) return

        val now = System.currentTimeMillis()
        if (!isFirstFix && now - lastGpsBroadcastMillis < GPS_THROTTLE_MS) return
        lastGpsBroadcastMillis = now

        viewModelScope.launch {
            val res = if (!hasSyncedUnitOnce) {
                hasSyncedUnitOnce = true
                repository.registerOrSyncMyUnit(
                    unitId = _unitId.value,
                    driverName = _driverName.value,
                    defaultStatus = status,
                    gps = gps
                )
            } else {
                repository.updateMyGps(
                    unitId = _unitId.value,
                    driverName = _driverName.value,
                    status = status,
                    gps = gps,
                    activePatientId = resolvedMissionState.value?.patientId
                )
            }
            if (res.isFailure) {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Failed to sync live GPS."
            }
        }
    }

    /**
     * Explicitly recenter on real GPS when the driver taps the Live GPS icon.
     */
    fun focusOnRealLocation() {
        if (_isSimulatedGpsMode.value) {
            _isSimulatedGpsMode.value = false
            hasReceivedFirstRealFix = false
        }
        val currentReal = _localGps.value
        if (currentReal != null) {
            _mapFocusTarget.value = currentReal
        }
    }

    /**
     * Explicit indoor demo fallback: only sets Ja-Ela when driver manually taps Simulate GPS.
     */
    fun toggleSimulateGpsMode() {
        val enabling = !_isSimulatedGpsMode.value
        _isSimulatedGpsMode.value = enabling
        if (enabling) {
            _isLiveGpsActive.value = false
            val startCoord = _localGps.value ?: LocationTracker.defaultSimulatedCoordinate()
            setSimulatedCoordinate(startCoord, focusMap = true)
            _actionMessage.value = "Sim GPS active. Tap map to move unit."
        } else {
            hasReceivedFirstRealFix = false
            _actionMessage.value = "Using real device GPS…"
        }
    }

    fun onMapTappedForSimulatedGps(tappedCoord: GpsCoordinate) {
        if (!_isSimulatedGpsMode.value) return
        setSimulatedCoordinate(tappedCoord, focusMap = false)
    }

    private fun setSimulatedCoordinate(coord: GpsCoordinate, focusMap: Boolean) {
        _localGps.value = coord
        if (focusMap) {
            _mapFocusTarget.value = coord
        }
        val currentUnit = (myUnitState.value as? StreamState.Success)?.data
        val status = if (resolvedMissionState.value != null) {
            AmbulanceStatus.IN_TRIP
        } else {
            currentUnit?.parsedStatus ?: AmbulanceStatus.FREE
        }
        if (status == AmbulanceStatus.OFFLINE) return

        lastGpsBroadcastMillis = System.currentTimeMillis()
        viewModelScope.launch {
            val res = if (!hasSyncedUnitOnce) {
                hasSyncedUnitOnce = true
                repository.registerOrSyncMyUnit(
                    unitId = _unitId.value,
                    driverName = _driverName.value,
                    defaultStatus = status,
                    gps = coord
                )
            } else {
                repository.updateMyGps(
                    unitId = _unitId.value,
                    driverName = _driverName.value,
                    status = status,
                    gps = coord,
                    activePatientId = resolvedMissionState.value?.patientId
                )
            }
            if (res.isFailure) {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Failed to broadcast simulated GPS."
            }
        }
    }

    fun setDriverStatus(newStatus: AmbulanceStatus) {
        val currentUnit = (myUnitState.value as? StreamState.Success)?.data
        if (resolvedMissionState.value != null && newStatus != AmbulanceStatus.IN_TRIP) {
            _actionMessage.value = "Active mission locked — complete trip first."
            return
        }
        val effectiveGps = _localGps.value ?: currentUnit?.gps
        if (effectiveGps == null) {
            _actionMessage.value = "Waiting for your real GPS location…"
            return
        }
        viewModelScope.launch {
            val res = repository.updateMyStatus(
                unitId = _unitId.value,
                driverName = _driverName.value,
                status = newStatus,
                gps = effectiveGps
            )
            if (res.isSuccess) {
                hasSyncedUnitOnce = true
                if (newStatus == AmbulanceStatus.OFFLINE) {
                    _isLiveGpsActive.value = false
                }
            } else {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Failed to update status."
            }
        }
    }

    fun updateIdentity(newUnitId: String, newDriverName: String) {
        val currentUnit = (myUnitState.value as? StreamState.Success)?.data
        val cleanUnit = DriverPreferences.sanitizeUnitId(newUnitId, fallback = defaultUniqueUnitId)
        val cleanDriver = newDriverName.trim().take(80).ifBlank { _driverName.value }

        if (resolvedMissionState.value != null && cleanUnit != _unitId.value) {
            _actionMessage.value = "Finish the active mission before switching units."
            return
        }

        val prevUnit = _unitId.value
        val currentStatus = currentUnit?.parsedStatus ?: AmbulanceStatus.FREE
        val effectiveGps = _localGps.value ?: currentUnit?.gps

        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.updateDriverIdentity(
                previousUnitId = prevUnit,
                newUnitId = cleanUnit,
                driverName = cleanDriver,
                status = currentStatus,
                gps = effectiveGps
            )
            _isBusy.value = false
            if (res.isSuccess) {
                _unitId.value = cleanUnit
                _driverName.value = cleanDriver
                hasSyncedUnitOnce = effectiveGps != null
                onIdentityPersisted(cleanUnit, cleanDriver)
                _actionMessage.value = "Saved: $cleanUnit • $cleanDriver"
            } else {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Could not update driver profile."
            }
        }
    }

    fun acknowledgeDispatch() {
        val mission = resolvedMissionState.value
        if (mission != null) {
            _acknowledgedMissionId.value = mission.patientId
            _pendingAckMissionId.value = mission.patientId
            onAcknowledgedMissionPersisted(mission.patientId)
        }
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.acknowledgeDispatch(
                unitId = _unitId.value,
                mission = mission,
                dispatchDocId = mission?.dispatchDocId
            )
            _isBusy.value = false
            if (res.isSuccess) {
                if (mission != null) {
                    _mapFocusTarget.value = mission.gps
                }
                _actionMessage.value = "Mission acknowledged — En route!"
            } else {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Could not acknowledge dispatch."
            }
        }
    }

    fun markEnRoute(patientId: String) {
        val dispatchDocId = resolvedMissionState.value?.dispatchDocId
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.updatePatientStatus(
                patientId = patientId,
                status = PatientStatus.EN_ROUTE,
                dispatchDocId = dispatchDocId
            )
            _isBusy.value = false
            if (res.isSuccess) {
                _localPatientStatus.value = PatientStatus.EN_ROUTE
                _actionMessage.value = "Status synced: En Route"
            } else {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Could not update En Route status."
            }
        }
    }

    fun markArrivedAtPatient(patientId: String) {
        val dispatchDocId = resolvedMissionState.value?.dispatchDocId
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.updatePatientStatus(
                patientId = patientId,
                status = PatientStatus.ARRIVED,
                dispatchDocId = dispatchDocId
            )
            _isBusy.value = false
            if (res.isSuccess) {
                _localPatientStatus.value = PatientStatus.ARRIVED
                _actionMessage.value = "Status synced: Arrived at Patient"
            } else {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Could not update Arrived status."
            }
        }
    }

    fun completeTrip(patientId: String) {
        val dispatchDocId = resolvedMissionState.value?.dispatchDocId
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.completeTrip(
                unitId = _unitId.value,
                patientId = patientId,
                dispatchDocId = dispatchDocId
            )
            _isBusy.value = false
            if (res.isSuccess) {
                _localPatientStatus.value = null
                _acknowledgedMissionId.value = null
                _pendingAckMissionId.value = null
                onAcknowledgedMissionPersisted(null)
                _localGps.value?.let { _mapFocusTarget.value = it }
                _actionMessage.value = "Mission completed. Unit is FREE."
            } else {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Could not complete mission."
            }
        }
    }

    fun triggerLocalDemoDispatch() {
        if (!isGuestMode) return
        val currentGps = _localGps.value ?: LocationTracker.defaultSimulatedCoordinate()
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.triggerLocalDemoDispatch(_unitId.value, currentGps)
            _isBusy.value = false
            if (res.isFailure) {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Could not simulate dispatch."
            }
        }
    }

    private fun PatientRecord.toAssignedMission(
        fallbackCoord: GpsCoordinate,
        unitDispatchId: String?
    ): AssignedMission = AssignedMission(
        patientId = effectivePatientId,
        patientName = patientName?.takeIf { it.isNotBlank() } ?: "Assigned Patient",
        emergencyType = emergencyType?.takeIf { it.isNotBlank() } ?: "1990 Emergency Dispatch",
        notes = notes?.takeIf { it.isNotBlank() },
        severity = severity?.takeIf { it.isNotBlank() },
        lat = lat ?: fallbackCoord.lat,
        lng = lng ?: fallbackCoord.lng,
        assignedAt = updatedAt,
        hasExplicitCoords = lat != null && lng != null,
        dispatchDocId = if (isDispatchDoc) id else unitDispatchId
    )

    private fun unwrapFirestoreError(error: Throwable): FirebaseFirestoreException? =
        generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
}
