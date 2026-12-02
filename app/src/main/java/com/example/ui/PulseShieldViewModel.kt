package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AmbulanceStatus
import com.example.data.AmbulanceUnit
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
    initialUnitId: String,
    initialDriverName: String,
    val isGuestMode: Boolean = false
) : ViewModel() {

    private val _unitId = MutableStateFlow(DriverPreferences.sanitizeUnitId(initialUnitId))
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

    private var hasReceivedFirstRealFix = false
    private var hasSyncedUnitOnce = false
    private var lastGpsBroadcastMillis = 0L

    val myUnitState: StateFlow<StreamState<AmbulanceUnit?>> =
        _unitId
            .flatMapLatest { id ->
                repository.observeMyUnit(id)
                    .map<AmbulanceUnit?, StreamState<AmbulanceUnit?>> { StreamState.Success(it) }
                    .catch { error ->
                        val firestoreError = unwrapFirestoreError(error)
                        if (firestoreError == null && error is CancellationException) throw error
                        val root = firestoreError ?: error
                        Log.w(TAG, "Error observing unit $id", root)
                        emit(StreamState.Error(root.message ?: "Failed to sync ambulance telemetry"))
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
                unit?.assignedMission?.patientId ?: unit?.activePatientId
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
        val status = currentUnit?.parsedStatus ?: AmbulanceStatus.FREE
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
                    gps = gps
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
        val status = currentUnit?.parsedStatus ?: AmbulanceStatus.FREE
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
                    gps = coord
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
        if (currentUnit?.hasActiveMission == true && newStatus != AmbulanceStatus.IN_TRIP) {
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
        val cleanUnit = DriverPreferences.sanitizeUnitId(newUnitId)
        val cleanDriver = newDriverName.trim().take(80).ifBlank { _driverName.value }

        if (currentUnit?.hasActiveMission == true && cleanUnit != _unitId.value) {
            _actionMessage.value = "Finish the active mission before switching units."
            return
        }

        val prevUnit = _unitId.value
        val currentStatus = currentUnit?.parsedStatus ?: AmbulanceStatus.FREE
        _unitId.value = cleanUnit
        _driverName.value = cleanDriver
        hasSyncedUnitOnce = false

        val effectiveGps = _localGps.value ?: currentUnit?.gps ?: return
        viewModelScope.launch {
            val res = repository.updateDriverIdentity(
                previousUnitId = prevUnit,
                newUnitId = cleanUnit,
                driverName = cleanDriver,
                status = currentStatus,
                gps = effectiveGps
            )
            if (res.isSuccess) {
                hasSyncedUnitOnce = true
                _actionMessage.value = "Unit $cleanUnit • $cleanDriver saved"
            } else {
                _actionMessage.value = res.exceptionOrNull()?.localizedMessage
                    ?: "Could not update driver identity."
            }
        }
    }

    fun acknowledgeDispatch() {
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.acknowledgeDispatch(_unitId.value)
            _isBusy.value = false
            if (res.isSuccess) {
                val mission = (myUnitState.value as? StreamState.Success)?.data?.assignedMission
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
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.updatePatientStatus(patientId, PatientStatus.EN_ROUTE)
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
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.updatePatientStatus(patientId, PatientStatus.ARRIVED)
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
        viewModelScope.launch {
            _isBusy.value = true
            val res = repository.completeTrip(
                unitId = _unitId.value,
                patientId = patientId
            )
            _isBusy.value = false
            if (res.isSuccess) {
                _localPatientStatus.value = null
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

    private fun unwrapFirestoreError(error: Throwable): FirebaseFirestoreException? =
        generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
}
