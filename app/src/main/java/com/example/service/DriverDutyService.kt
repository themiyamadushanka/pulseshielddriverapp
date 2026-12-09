package com.example.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.data.AmbulanceStatus
import com.example.data.AmbulanceUnit
import com.example.data.AssignedMission
import com.example.data.DriverPreferences
import com.example.data.GpsCoordinate
import com.example.data.PatientRecord
import com.example.data.PatientStatus
import com.example.data.PulseShieldRepository
import com.example.util.DispatchAlertSound
import com.example.util.LocationTracker
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val TAG = "DriverDutyService"
private const val BG_GPS_THROTTLE_MS = 5_000L

/**
 * Android Foreground Service that keeps an online 1990 ambulance driver's Firestore dispatch
 * listener and live GPS sync active while the app is minimized or the screen is off.
 *
 * When Module 2 assigns this ambulance while the app is in the background, this service
 * immediately fires a high-priority emergency heads-up notification + alarm/vibration so the
 * driver notices and can accept the hire with one tap. Automatically stops when Offline.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverDutyService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repository: PulseShieldRepository

    private var dispatchMonitorJob: Job? = null
    private var backgroundGpsJob: Job? = null
    private var backgroundAlarmJob: Job? = null

    private var activeUid: String? = null
    private var activeUnitId: String = "1990-A1"
    private var activeDriverName: String = "1990 Driver"
    private var isSimulatedGpsMode: Boolean = false
    private var hadLocationPerm: Boolean = false
    private var currentStatus: AmbulanceStatus = AmbulanceStatus.FREE
    private var activeMissionCache: AssignedMission? = null
    private var lastKnownGps: GpsCoordinate? = null
    private var lastAlertedMissionKey: String? = null
    private var lastBgGpsSyncMillis: Long = 0L

    override fun onCreate() {
        super.onCreate()
        repository = PulseShieldRepository(applicationContext)
        DispatchNotificationHelper.ensureChannelsCreated(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdownService()
                return START_NOT_STICKY
            }
            ACTION_GO_OFFLINE -> {
                handleGoOfflineAction()
                return START_NOT_STICKY
            }
        }

        val currentAuthUid = Firebase.auth.currentUser?.uid
        val incomingUid = intent?.getStringExtra(EXTRA_UID)?.takeIf { it.isNotBlank() }
            ?: currentAuthUid
        if (incomingUid.isNullOrBlank() || currentAuthUid == null || incomingUid != currentAuthUid) {
            shutdownService()
            return START_NOT_STICKY
        }

        val incomingUnitId = intent?.getStringExtra(EXTRA_UNIT_ID)?.takeIf { it.isNotBlank() }
            ?: DriverPreferences.loadUnitId(applicationContext, incomingUid)
        val incomingDriverName = intent?.getStringExtra(EXTRA_DRIVER_NAME)?.takeIf { it.isNotBlank() }
            ?: DriverPreferences.loadDriverName(applicationContext, incomingUid)
        val incomingSimGps = intent?.getBooleanExtra(EXTRA_SIMULATED_GPS, false) ?: isSimulatedGpsMode
        val incomingStatus = intent?.getStringExtra(EXTRA_STATUS)
            ?.let { raw -> runCatching { AmbulanceStatus.valueOf(raw) }.getOrNull() }
            ?: currentStatus

        if (incomingStatus == AmbulanceStatus.OFFLINE && activeMissionCache == null) {
            shutdownService()
            return START_NOT_STICKY
        }

        val hasLocNow = LocationTracker.hasLocationPermission(applicationContext)
        val configChanged = activeUid != incomingUid ||
            activeUnitId != incomingUnitId ||
            isSimulatedGpsMode != incomingSimGps ||
            hadLocationPerm != hasLocNow ||
            dispatchMonitorJob == null

        activeUid = incomingUid
        activeUnitId = DriverPreferences.sanitizeUnitId(
            incomingUnitId,
            fallback = DriverPreferences.defaultUnitIdForUser(incomingUid)
        )
        activeDriverName = incomingDriverName.trim().take(80).ifBlank { "1990 Driver" }
        isSimulatedGpsMode = incomingSimGps
        hadLocationPerm = hasLocNow
        currentStatus = incomingStatus

        val started = startForegroundCompat(
            unitId = activeUnitId,
            status = currentStatus,
            mission = activeMissionCache
        )
        if (!started) {
            shutdownService()
            return START_NOT_STICKY
        }

        _isRunning.value = true

        if (configChanged) {
            startDispatchMonitoring(incomingUid, activeUnitId)
            startBackgroundGpsLoop()
        } else {
            updateDutyNotification()
        }

        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service timeout reached for type=$fgsType; stopping gracefully.")
        shutdownService()
    }

    override fun onDestroy() {
        stopBackgroundAlarm()
        DispatchNotificationHelper.cancelUrgentDispatchNotification(applicationContext)
        dispatchMonitorJob?.cancel()
        backgroundGpsJob?.cancel()
        serviceScope.cancel()
        _isRunning.value = false
        super.onDestroy()
    }

    private fun startForegroundCompat(
        unitId: String,
        status: AmbulanceStatus,
        mission: AssignedMission?
    ): Boolean {
        val notification = DispatchNotificationHelper.buildDutyNotification(
            context = applicationContext,
            unitId = unitId,
            status = status,
            activeMission = mission
        )
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (LocationTracker.hasLocationPermission(applicationContext)) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            }
        } else {
            0
        }

        return try {
            ServiceCompat.startForeground(
                this,
                DispatchNotificationHelper.NOTIFICATION_ID_DUTY,
                notification,
                fgsType
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to enter foreground service state: ${e.message}", e)
            false
        }
    }

    private fun updateDutyNotification() {
        val notification = DispatchNotificationHelper.buildDutyNotification(
            context = applicationContext,
            unitId = activeUnitId,
            status = currentStatus,
            activeMission = activeMissionCache
        )
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        runCatching {
            manager?.notify(DispatchNotificationHelper.NOTIFICATION_ID_DUTY, notification)
        }
    }

    private fun startDispatchMonitoring(uid: String, unitId: String) {
        dispatchMonitorJob?.cancel()
        lastAlertedMissionKey = null

        dispatchMonitorJob = serviceScope.launch {
            val unitFlow = repository.observeMyUnit(unitId)
                .catch { err ->
                    if (err is CancellationException) throw err
                    Log.w(TAG, "Background unit stream error for $unitId: ${err.message}")
                    emit(null)
                }

            val activePatientFlow = unitFlow
                .map { unit -> unit?.assignedMission?.patientId ?: unit?.activePatientId ?: unit?.dispatchId }
                .distinctUntilChanged()
                .flatMapLatest { patientId ->
                    if (patientId.isNullOrBlank()) {
                        flowOf(null)
                    } else {
                        repository.observePatient(patientId)
                            .catch { err ->
                                if (err is CancellationException) throw err
                                emit(null)
                            }
                    }
                }

            val fallbackFlow = repository.observeAssignedMissionFallback(unitId)
                .catch { err ->
                    if (err is CancellationException) throw err
                    emit(null)
                }

            combine(
                unitFlow,
                activePatientFlow,
                fallbackFlow,
                AppForegroundTracker.isAppInForeground
            ) { unit, activePatient, fallbackRecord, isInForeground ->
                BackgroundSnapshot(
                    unit = unit,
                    activePatient = activePatient,
                    fallbackRecord = fallbackRecord,
                    isInForeground = isInForeground
                )
            }.collect { snap ->
                if (Firebase.auth.currentUser?.uid != uid) {
                    shutdownService()
                    return@collect
                }

                val unit = snap.unit
                if (unit != null) {
                    lastKnownGps = lastKnownGps ?: unit.gps
                }

                val prevMissionId = activeMissionCache?.patientId
                val resolvedMission = resolveMission(
                    unit = unit,
                    activePatient = snap.activePatient,
                    fallbackRecord = snap.fallbackRecord,
                    fallbackCoord = lastKnownGps ?: unit?.gps ?: LocationTracker.defaultSimulatedCoordinate()
                )
                activeMissionCache = resolvedMission

                val nextStatus = if (resolvedMission != null) {
                    AmbulanceStatus.IN_TRIP
                } else {
                    unit?.parsedStatus ?: currentStatus
                }

                // If the driver went OFFLINE on another device or in the app (with no active mission), stop service
                if (unit != null && nextStatus == AmbulanceStatus.OFFLINE && resolvedMission == null) {
                    shutdownService()
                    return@collect
                }

                if (nextStatus != currentStatus || resolvedMission?.patientId != prevMissionId) {
                    currentStatus = nextStatus
                    updateDutyNotification()
                } else {
                    currentStatus = nextStatus
                }

                val effectivePatientStatus = snap.activePatient?.parsedStatus
                    ?: snap.fallbackRecord?.parsedStatus
                    ?: PatientStatus.DISPATCHED
                val ackedId = DriverPreferences.loadAcknowledgedMissionId(applicationContext, uid)

                val hasUnreadDispatch = resolvedMission != null && (
                    unit?.hasUnreadDispatch == true ||
                        (ackedId != resolvedMission.patientId &&
                            (effectivePatientStatus == PatientStatus.DISPATCHED ||
                                effectivePatientStatus == PatientStatus.PENDING))
                    )

                if (hasUnreadDispatch && resolvedMission != null && !snap.isInForeground) {
                    val alertKey = "${resolvedMission.patientId}:${resolvedMission.emergencyType}:${resolvedMission.patientName}"
                    if (lastAlertedMissionKey != alertKey) {
                        lastAlertedMissionKey = alertKey
                        wakeCpuBriefly()
                        DispatchNotificationHelper.showUrgentDispatchNotification(
                            context = applicationContext,
                            unitId = unitId,
                            mission = resolvedMission
                        )
                    }
                    startBackgroundAlarm()
                } else {
                    stopBackgroundAlarm()
                    if (!hasUnreadDispatch || snap.isInForeground) {
                        DispatchNotificationHelper.cancelUrgentDispatchNotification(applicationContext)
                    }
                    if (!hasUnreadDispatch) {
                        lastAlertedMissionKey = null
                    }
                }
            }
        }
    }

    private fun startBackgroundGpsLoop() {
        backgroundGpsJob?.cancel()
        if (isSimulatedGpsMode || !LocationTracker.hasLocationPermission(applicationContext)) {
            return
        }

        backgroundGpsJob = serviceScope.launch {
            AppForegroundTracker.isAppInForeground
                .flatMapLatest { isInForeground ->
                    // Let PulseShieldHomeScreen own GPS collection while in foreground;
                    // seamlessly take over GPS sync whenever app moves to background.
                    if (isInForeground) {
                        flowOf(null)
                    } else {
                        LocationTracker.observeDeviceLocation(applicationContext)
                    }
                }
                .collect { gps ->
                    if (gps == null) return@collect
                    lastKnownGps = gps
                    if (currentStatus == AmbulanceStatus.OFFLINE) return@collect

                    val now = System.currentTimeMillis()
                    if (now - lastBgGpsSyncMillis < BG_GPS_THROTTLE_MS) return@collect
                    lastBgGpsSyncMillis = now

                    repository.updateMyGps(
                        unitId = activeUnitId,
                        driverName = activeDriverName,
                        status = currentStatus,
                        gps = gps,
                        activePatientId = activeMissionCache?.patientId
                    )
                }
        }
    }

    private fun startBackgroundAlarm() {
        if (backgroundAlarmJob?.isActive == true) return
        backgroundAlarmJob = serviceScope.launch {
            DispatchAlertSound.playRepeatingDispatchAlarm(applicationContext)
        }
    }

    private fun stopBackgroundAlarm() {
        backgroundAlarmJob?.cancel()
        backgroundAlarmJob = null
    }

    private fun wakeCpuBriefly() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "PulseShield1990:DispatchAlertWakeLock"
            )
            wakeLock.setReferenceCounted(false)
            wakeLock.acquire(12_000L)
        }
    }

    private fun handleGoOfflineAction() {
        if (activeMissionCache != null) {
            updateDutyNotification()
            return
        }
        val uid = activeUid ?: Firebase.auth.currentUser?.uid
        val unitId = activeUnitId
        val driverName = activeDriverName
        val gps = lastKnownGps
        serviceScope.launch {
            if (!uid.isNullOrBlank() && gps != null) {
                repository.updateMyStatus(
                    unitId = unitId,
                    driverName = driverName,
                    status = AmbulanceStatus.OFFLINE,
                    gps = gps
                )
            }
            shutdownService()
        }
    }

    private fun shutdownService() {
        stopBackgroundAlarm()
        DispatchNotificationHelper.cancelUrgentDispatchNotification(applicationContext)
        _isRunning.value = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun resolveMission(
        unit: AmbulanceUnit?,
        activePatient: PatientRecord?,
        fallbackRecord: PatientRecord?,
        fallbackCoord: GpsCoordinate
    ): AssignedMission? {
        val embedded = unit?.assignedMission
        if (embedded != null) {
            val matchingPatient = activePatient?.takeIf {
                it.id == embedded.patientId || it.effectivePatientId == embedded.patientId
            } ?: fallbackRecord?.takeIf {
                it.id == embedded.patientId || it.effectivePatientId == embedded.patientId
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
            return embedded.copy(
                patientName = resolvedName,
                emergencyType = resolvedType,
                notes = embedded.notes ?: matchingPatient?.notes,
                severity = embedded.severity ?: matchingPatient?.severity,
                lat = if (embedded.hasExplicitCoords) embedded.lat else (matchingPatient?.lat ?: embedded.lat),
                lng = if (embedded.hasExplicitCoords) embedded.lng else (matchingPatient?.lng ?: embedded.lng),
                hasExplicitCoords = embedded.hasExplicitCoords || (matchingPatient?.lat != null && matchingPatient.lng != null),
                dispatchDocId = embedded.dispatchDocId ?: unit.dispatchId ?: matchingPatient?.takeIf { it.isDispatchDoc }?.id
            )
        }

        val pointerId = unit?.activePatientId ?: unit?.dispatchId
        if (!pointerId.isNullOrBlank()) {
            val rec = activePatient ?: fallbackRecord
            if (rec != null && rec.parsedStatus == PatientStatus.COMPLETED && unit?.hasUnreadDispatch != true) {
                return null
            }
            return rec?.toAssignedMission(fallbackCoord, unit?.dispatchId) ?: AssignedMission(
                patientId = pointerId,
                patientName = "Incoming Patient",
                emergencyType = "1990 Emergency Dispatch",
                lat = fallbackCoord.lat,
                lng = fallbackCoord.lng,
                hasExplicitCoords = false,
                dispatchDocId = unit?.dispatchId
            )
        }

        if (fallbackRecord != null && fallbackRecord.parsedStatus != PatientStatus.COMPLETED) {
            return fallbackRecord.toAssignedMission(fallbackCoord, unit?.dispatchId)
        }

        return null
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

    private data class BackgroundSnapshot(
        val unit: AmbulanceUnit?,
        val activePatient: PatientRecord?,
        val fallbackRecord: PatientRecord?,
        val isInForeground: Boolean
    )

    companion object {
        const val ACTION_START_OR_UPDATE = "com.pulseshield.dispatch1990.ACTION_START_OR_UPDATE"
        const val ACTION_STOP = "com.pulseshield.dispatch1990.ACTION_STOP"
        const val ACTION_GO_OFFLINE = "com.pulseshield.dispatch1990.ACTION_GO_OFFLINE"

        private const val EXTRA_UID = "extra_uid"
        private const val EXTRA_UNIT_ID = "extra_unit_id"
        private const val EXTRA_DRIVER_NAME = "extra_driver_name"
        private const val EXTRA_SIMULATED_GPS = "extra_simulated_gps"
        private const val EXTRA_STATUS = "extra_status"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun startOrUpdate(
            context: Context,
            uid: String,
            unitId: String,
            driverName: String,
            isSimulatedGpsMode: Boolean,
            status: AmbulanceStatus
        ) {
            val intent = Intent(context.applicationContext, DriverDutyService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_UID, uid)
                putExtra(EXTRA_UNIT_ID, unitId)
                putExtra(EXTRA_DRIVER_NAME, driverName)
                putExtra(EXTRA_SIMULATED_GPS, isSimulatedGpsMode)
                putExtra(EXTRA_STATUS, status.name)
            }
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }.onFailure { err ->
                Log.w(TAG, "Unable to start DriverDutyService: ${err.message}")
            }
        }

        fun stop(context: Context) {
            DispatchNotificationHelper.cancelUrgentDispatchNotification(context.applicationContext)
            if (!_isRunning.value) return
            val intent = Intent(context.applicationContext, DriverDutyService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.applicationContext.stopService(intent)
            }.onFailure {
                runCatching { context.applicationContext.startService(intent) }
            }
            _isRunning.value = false
        }
    }
}
