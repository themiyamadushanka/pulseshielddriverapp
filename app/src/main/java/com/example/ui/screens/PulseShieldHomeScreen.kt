package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.auth.signOutGoogle
import com.example.data.AmbulanceStatus
import com.example.data.DriverPreferences
import com.example.data.LocalGuestDataSource
import com.example.data.PulseShieldDataSource
import com.example.data.PulseShieldRepository
import com.example.service.AppForegroundTracker
import com.example.service.DispatchNotificationHelper
import com.example.service.DriverDutyService
import com.example.ui.PulseShieldViewModel
import com.example.ui.StreamState
import com.example.ui.components.CartoLightMap
import com.example.ui.theme.InkPrimary
import com.example.util.DispatchAlertSound
import com.example.util.LocationTracker
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.delay

@Composable
fun PulseShieldHomeScreen(
    currentUserId: String,
    initialUnitId: String,
    initialDriverName: String,
    isGuestMode: Boolean,
    promptProfileSetupInitially: Boolean,
    onSignedOut: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: PulseShieldViewModel = viewModel(
        key = if (isGuestMode) "guest_driver_session" else currentUserId,
        factory = viewModelFactory {
            initializer {
                val dataSource: PulseShieldDataSource = if (isGuestMode) {
                    LocalGuestDataSource(guestUserId = currentUserId)
                } else {
                    val app = checkNotNull(this[APPLICATION_KEY]) {
                        "APPLICATION_KEY missing from CreationExtras"
                    }
                    val databaseId = app.getString(R.string.firestore_database_id)
                    PulseShieldRepository(FirebaseFirestore.getInstance(databaseId))
                }
                PulseShieldViewModel(
                    repository = dataSource,
                    currentUserId = currentUserId,
                    initialUnitId = initialUnitId,
                    initialDriverName = initialDriverName,
                    isGuestMode = isGuestMode,
                    initialAcknowledgedMissionId = DriverPreferences.loadAcknowledgedMissionId(context, currentUserId),
                    onAcknowledgedMissionPersisted = { ackId ->
                        DriverPreferences.saveAcknowledgedMissionId(context, currentUserId, ackId)
                    },
                    onIdentityPersisted = { savedUnit, savedDriver ->
                        DriverPreferences.saveUnitId(context, currentUserId, savedUnit)
                        DriverPreferences.saveDriverName(context, currentUserId, savedDriver)
                    }
                )
            }
        }
    )

    val unitId by viewModel.unitId.collectAsStateWithLifecycle()
    val driverName by viewModel.driverName.collectAsStateWithLifecycle()
    val myUnitState by viewModel.myUnitState.collectAsStateWithLifecycle()
    val assignedMission by viewModel.resolvedMissionState.collectAsStateWithLifecycle()
    val hasUnreadDispatch by viewModel.hasUnreadDispatchState.collectAsStateWithLifecycle()
    val effectivePatientStatus by viewModel.effectivePatientStatusState.collectAsStateWithLifecycle()
    val hasExistingCloudUnit by viewModel.hasExistingCloudUnit.collectAsStateWithLifecycle()
    val localGps by viewModel.localGps.collectAsStateWithLifecycle()
    val isLiveGpsActive by viewModel.isLiveGpsActive.collectAsStateWithLifecycle()
    val isSimulatedGpsMode by viewModel.isSimulatedGpsMode.collectAsStateWithLifecycle()
    val actionMessage by viewModel.actionMessage.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val mapFocusTarget by viewModel.mapFocusTarget.collectAsStateWithLifecycle()

    val myUnit = (myUnitState as? StreamState.Success)?.data
    val currentStatus = if (assignedMission != null) {
        AmbulanceStatus.IN_TRIP
    } else {
        myUnit?.parsedStatus ?: AmbulanceStatus.FREE
    }

    // Show a welcoming one-time profile setup prompt for newly signed-up drivers
    var showInitialProfileSetup by remember(currentUserId) { mutableStateOf(false) }
    LaunchedEffect(hasExistingCloudUnit, promptProfileSetupInitially) {
        if (!isGuestMode && promptProfileSetupInitially) {
            when (hasExistingCloudUnit) {
                false -> showInitialProfileSetup = true
                true -> DriverPreferences.markProfileSetupCompleted(context, currentUserId)
                null -> Unit
            }
        }
    }

    // Runtime Location Permission Flow — automatically prompt once on launch for real GPS!
    var hasLocationPerm by remember {
        mutableStateOf(LocationTracker.hasLocationPermission(context))
    }
    var hasNotificationPerm by remember {
        mutableStateOf(DispatchNotificationHelper.hasNotificationPermission(context))
    }
    var hasPromptedLocationOnce by remember { mutableStateOf(false) }
    var hasPromptedNotifOnce by remember { mutableStateOf(false) }
    var gpsRefreshTrigger by remember { mutableIntStateOf(0) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPerm = granted || DispatchNotificationHelper.hasNotificationPermission(context)
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants.values.any { it }
        hasLocationPerm = granted
        if (granted) {
            gpsRefreshTrigger += 1
        }
        // Prompt POST_NOTIFICATIONS cleanly right after location dialog finishes (Android 13+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasNotificationPerm &&
            !hasPromptedNotifOnce
        ) {
            hasPromptedNotifOnce = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasLocationPerm = LocationTracker.hasLocationPermission(context)
                hasNotificationPerm = DispatchNotificationHelper.hasNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        val currentlyGranted = LocationTracker.hasLocationPermission(context)
        hasLocationPerm = currentlyGranted
        hasNotificationPerm = DispatchNotificationHelper.hasNotificationPermission(context)
        if (!currentlyGranted && !hasPromptedLocationOnce) {
            hasPromptedLocationOnce = true
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasNotificationPerm &&
            !hasPromptedNotifOnce
        ) {
            hasPromptedNotifOnce = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Background Foreground Service Lifecycle: runs automatically whenever online (FREE or IN_TRIP)
    // in live cloud mode, and stops cleanly when OFFLINE, guest mode, or signed out.
    val isBackgroundDutyActive by DriverDutyService.isRunning.collectAsStateWithLifecycle()
    val pendingAutoAcceptId by AppForegroundTracker.pendingAutoAcceptPatientId.collectAsStateWithLifecycle()

    LaunchedEffect(
        isGuestMode,
        currentUserId,
        unitId,
        driverName,
        currentStatus,
        isSimulatedGpsMode,
        hasLocationPerm,
        hasNotificationPerm
    ) {
        if (!isGuestMode && currentStatus != AmbulanceStatus.OFFLINE) {
            DriverDutyService.startOrUpdate(
                context = context,
                uid = currentUserId,
                unitId = unitId,
                driverName = driverName,
                isSimulatedGpsMode = isSimulatedGpsMode,
                status = currentStatus
            )
        } else {
            DriverDutyService.stop(context)
        }
    }

    // Handle one-tap "Accept & Start" directly from the urgent background dispatch notification
    LaunchedEffect(pendingAutoAcceptId, assignedMission?.patientId, hasUnreadDispatch) {
        val targetId = pendingAutoAcceptId
        val mission = assignedMission
        if (!targetId.isNullOrBlank() && mission != null && mission.patientId == targetId) {
            AppForegroundTracker.consumeAutoAccept(targetId)
            DispatchNotificationHelper.cancelUrgentDispatchNotification(context)
            if (hasUnreadDispatch) {
                viewModel.acknowledgeDispatch()
            }
        }
    }

    // Continuous Live GPS Sync ONLY while FREE or IN_TRIP and NOT in Simulated GPS Mode.
    // Switching to OFFLINE immediately cancels this collector and stops GPS updates!
    val shouldWatchLiveGps = hasLocationPerm &&
        !isSimulatedGpsMode &&
        currentStatus != AmbulanceStatus.OFFLINE

    LaunchedEffect(shouldWatchLiveGps, gpsRefreshTrigger) {
        if (shouldWatchLiveGps) {
            LocationTracker.observeDeviceLocation(context).collect { gps ->
                viewModel.onDeviceLocationUpdate(gps)
            }
        }
    }

    // Repeating Urgent Alarm Sound + Phone Vibration while hasUnreadDispatch == true in foreground.
    // Stops immediately when Acknowledge & Start Mission sets hasUnreadDispatch = false.
    LaunchedEffect(hasUnreadDispatch, assignedMission?.patientId) {
        if (hasUnreadDispatch) {
            DispatchAlertSound.playRepeatingDispatchAlarm(context)
        } else {
            DispatchNotificationHelper.cancelUrgentDispatchNotification(context)
        }
    }

    // Auto-dismiss transient toast banner
    LaunchedEffect(actionMessage) {
        if (actionMessage != null) {
            delay(3400L)
            viewModel.clearMessage()
        }
    }

    val streamError = (myUnitState as? StreamState.Error)?.message
    // Prioritize real device GPS (or explicit Sim GPS); never show a fake hardcoded coordinate
    val displayGps = localGps ?: myUnit?.gps
    val defaultPersonalUnitId = remember(currentUserId) {
        DriverPreferences.defaultUnitIdForUser(currentUserId)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Full-Screen Interactive Map with Driver Unit Pill, Pulsing Patient Pin, Polyline & Tap-to-Move
        CartoLightMap(
            unitId = unitId,
            ambulanceStatus = currentStatus,
            ambulanceGps = displayGps,
            assignedMission = assignedMission,
            focusTarget = mapFocusTarget,
            onFocusConsumed = viewModel::consumeMapFocus,
            isSimulatedGpsMode = isSimulatedGpsMode,
            onMapTap = viewModel::onMapTappedForSimulatedGps,
            controlsBottomPaddingDp = if (assignedMission != null) 340 else 150
        )

        // Standalone 1990 Ambulance Driver Floating Overlays (Zero Admin Controls)
        DriverOverlay(
            myUnit = myUnit,
            activeMission = assignedMission,
            hasUnreadDispatch = hasUnreadDispatch,
            unitId = unitId,
            defaultPersonalUnitId = defaultPersonalUnitId,
            driverName = driverName,
            displayGps = displayGps,
            hasLocationPerm = hasLocationPerm,
            hasNotificationPerm = hasNotificationPerm,
            isBackgroundDutyActive = isBackgroundDutyActive,
            isLiveGpsActive = isLiveGpsActive,
            isSimulatedGpsMode = isSimulatedGpsMode,
            isGuestMode = isGuestMode,
            patientStatus = effectivePatientStatus,
            isBusy = isBusy,
            showInitialProfileSetup = showInitialProfileSetup,
            onDismissInitialProfileSetup = {
                showInitialProfileSetup = false
                DriverPreferences.markProfileSetupCompleted(context, currentUserId)
            },
            onStatusChange = viewModel::setDriverStatus,
            onToggleSimulateGps = viewModel::toggleSimulateGpsMode,
            onRequestLocationPermission = {
                viewModel.focusOnRealLocation()
                val grantedNow = LocationTracker.hasLocationPermission(context)
                hasLocationPerm = grantedNow
                if (!grantedNow) {
                    locationPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                } else {
                    gpsRefreshTrigger += 1
                }
            },
            onRequestNotificationPermission = {
                val grantedNow = DispatchNotificationHelper.hasNotificationPermission(context)
                hasNotificationPerm = grantedNow
                if (!grantedNow && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    if (!hasPromptedNotifOnce) {
                        hasPromptedNotifOnce = true
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        runCatching {
                            val settingsIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            }
                            context.startActivity(settingsIntent)
                        }.onFailure {
                            runCatching {
                                val appSettings = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null)
                                )
                                context.startActivity(appSettings)
                            }
                        }
                    }
                }
            },
            onUpdateIdentity = { nextUnit, nextDriver ->
                showInitialProfileSetup = false
                DriverPreferences.markProfileSetupCompleted(context, currentUserId)
                viewModel.updateIdentity(nextUnit, nextDriver)
            },
            onAcknowledgeDispatch = {
                DispatchNotificationHelper.cancelUrgentDispatchNotification(context)
                viewModel.acknowledgeDispatch()
            },
            onEnRoute = viewModel::markEnRoute,
            onArrivedAtPatient = viewModel::markArrivedAtPatient,
            onCompleteTrip = viewModel::completeTrip,
            onTriggerDemoDispatch = viewModel::triggerLocalDemoDispatch,
            onSignOutClick = {
                DriverDutyService.stop(context)
                if (isGuestMode) {
                    onSignedOut()
                } else {
                    signOutGoogle(
                        credentialManager = credentialManager,
                        scope = scope,
                        onSignOutComplete = onSignedOut
                    )
                }
            }
        )

        // Floating iOS Toast Pill for feedback or stream errors
        val bannerText = actionMessage ?: streamError
        AnimatedVisibility(
            visible = !bannerText.isNullOrBlank(),
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 164.dp, start = 20.dp, end = 20.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = InkPrimary.copy(alpha = 0.92f),
                shadowElevation = 10.dp
            ) {
                Text(
                    text = bannerText.orEmpty(),
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
        }
    }
}
