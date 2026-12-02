package com.example.ui.screens

import android.Manifest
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
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.auth.signOutGoogle
import com.example.data.AmbulanceStatus
import com.example.data.DriverPreferences
import com.example.data.LocalGuestDataSource
import com.example.data.PatientStatus
import com.example.data.PulseShieldDataSource
import com.example.data.PulseShieldRepository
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
    onIdentityPersisted: (String, String) -> Unit,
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
                    initialUnitId = initialUnitId,
                    initialDriverName = initialDriverName,
                    isGuestMode = isGuestMode
                )
            }
        }
    )

    val unitId by viewModel.unitId.collectAsStateWithLifecycle()
    val driverName by viewModel.driverName.collectAsStateWithLifecycle()
    val myUnitState by viewModel.myUnitState.collectAsStateWithLifecycle()
    val activePatient by viewModel.activePatientState.collectAsStateWithLifecycle()
    val localPatientStatus by viewModel.localPatientStatus.collectAsStateWithLifecycle()
    val localGps by viewModel.localGps.collectAsStateWithLifecycle()
    val isLiveGpsActive by viewModel.isLiveGpsActive.collectAsStateWithLifecycle()
    val isSimulatedGpsMode by viewModel.isSimulatedGpsMode.collectAsStateWithLifecycle()
    val actionMessage by viewModel.actionMessage.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val mapFocusTarget by viewModel.mapFocusTarget.collectAsStateWithLifecycle()

    val myUnit = (myUnitState as? StreamState.Success)?.data
    val currentStatus = myUnit?.parsedStatus ?: AmbulanceStatus.FREE
    val assignedMission = myUnit?.assignedMission
    val hasUnreadDispatch = myUnit?.hasUnreadDispatch == true && assignedMission != null
    val effectivePatientStatus = activePatient?.parsedStatus ?: localPatientStatus ?: PatientStatus.DISPATCHED

    // Runtime Location Permission Flow — automatically prompt once on launch for real GPS!
    var hasLocationPerm by remember {
        mutableStateOf(LocationTracker.hasLocationPermission(context))
    }
    var hasPromptedLocationOnce by remember { mutableStateOf(false) }
    var gpsRefreshTrigger by remember { mutableIntStateOf(0) }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants.values.any { it }
        hasLocationPerm = granted
        if (granted) {
            gpsRefreshTrigger += 1
        }
    }

    LaunchedEffect(Unit) {
        val currentlyGranted = LocationTracker.hasLocationPermission(context)
        hasLocationPerm = currentlyGranted
        if (!currentlyGranted && !hasPromptedLocationOnce) {
            hasPromptedLocationOnce = true
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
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

    // Repeating Urgent Alarm Sound + Phone Vibration while hasUnreadDispatch == true.
    // Stops immediately when Acknowledge & Start Mission sets hasUnreadDispatch = false.
    LaunchedEffect(hasUnreadDispatch, assignedMission?.patientId) {
        if (hasUnreadDispatch) {
            DispatchAlertSound.playRepeatingDispatchAlarm(context)
        }
    }

    // Auto-dismiss transient toast banner
    LaunchedEffect(actionMessage) {
        if (actionMessage != null) {
            delay(3200L)
            viewModel.clearMessage()
        }
    }

    val streamError = (myUnitState as? StreamState.Error)?.message
    // Prioritize real device GPS (or explicit Sim GPS); never show a fake hardcoded coordinate
    val displayGps = localGps ?: myUnit?.gps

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
            unitId = unitId,
            driverName = driverName,
            displayGps = displayGps,
            hasLocationPerm = hasLocationPerm,
            isLiveGpsActive = isLiveGpsActive,
            isSimulatedGpsMode = isSimulatedGpsMode,
            isGuestMode = isGuestMode,
            patientStatus = effectivePatientStatus,
            isBusy = isBusy,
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
            onUpdateIdentity = { nextUnit, nextDriver ->
                val savedUnit = DriverPreferences.saveUnitId(context, nextUnit)
                val savedDriver = DriverPreferences.saveDriverName(context, nextDriver)
                onIdentityPersisted(savedUnit, savedDriver)
                viewModel.updateIdentity(savedUnit, savedDriver)
            },
            onAcknowledgeDispatch = viewModel::acknowledgeDispatch,
            onEnRoute = viewModel::markEnRoute,
            onArrivedAtPatient = viewModel::markArrivedAtPatient,
            onCompleteTrip = viewModel::completeTrip,
            onTriggerDemoDispatch = viewModel::triggerLocalDemoDispatch,
            onSignOutClick = {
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
                .padding(top = 138.dp, start = 20.dp, end = 20.dp)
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
