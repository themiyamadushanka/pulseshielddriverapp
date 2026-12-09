package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AmbulanceStatus
import com.example.data.AmbulanceUnit
import com.example.data.AssignedMission
import com.example.data.DriverPreferences
import com.example.data.GpsCoordinate
import com.example.data.PatientStatus
import com.example.ui.components.GlassSurfaceCard
import com.example.ui.components.IosSegmentedControl
import com.example.ui.components.PulsingLiveDot
import com.example.ui.components.SegmentItem
import com.example.ui.theme.AmberDeep
import com.example.ui.theme.AmberInTrip
import com.example.ui.theme.AmberSoft
import com.example.ui.theme.AppleBlue
import com.example.ui.theme.AppleBlueSoft
import com.example.ui.theme.CriticalRed
import com.example.ui.theme.EmeraldAvailable
import com.example.ui.theme.EmeraldDeep
import com.example.ui.theme.EmeraldSoft
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.OfflineSlate
import com.example.ui.theme.OfflineSlateSoft

@Composable
fun DriverOverlay(
    myUnit: AmbulanceUnit?,
    activeMission: AssignedMission?,
    hasUnreadDispatch: Boolean,
    unitId: String,
    defaultPersonalUnitId: String,
    driverName: String,
    displayGps: GpsCoordinate?,
    hasLocationPerm: Boolean,
    hasNotificationPerm: Boolean,
    isBackgroundDutyActive: Boolean,
    isLiveGpsActive: Boolean,
    isSimulatedGpsMode: Boolean,
    isGuestMode: Boolean,
    patientStatus: PatientStatus,
    isBusy: Boolean,
    showInitialProfileSetup: Boolean,
    onDismissInitialProfileSetup: () -> Unit,
    onStatusChange: (AmbulanceStatus) -> Unit,
    onToggleSimulateGps: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onUpdateIdentity: (String, String) -> Unit,
    onAcknowledgeDispatch: () -> Unit,
    onEnRoute: (String) -> Unit,
    onArrivedAtPatient: (String) -> Unit,
    onCompleteTrip: (String) -> Unit,
    onTriggerDemoDispatch: () -> Unit,
    onSignOutClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasActiveMission = activeMission != null
    val currentStatus = if (hasActiveMission) {
        AmbulanceStatus.IN_TRIP
    } else {
        myUnit?.parsedStatus ?: AmbulanceStatus.FREE
    }

    var showEditIdentityDialog by remember { mutableStateOf(false) }
    var isFirstSetupDialog by remember { mutableStateOf(false) }
    var draftUnit by remember(unitId) { mutableStateOf(unitId) }
    var draftDriver by remember(driverName) { mutableStateOf(driverName) }

    LaunchedEffect(showInitialProfileSetup) {
        if (showInitialProfileSetup && !showEditIdentityDialog) {
            draftUnit = unitId
            draftDriver = driverName
            isFirstSetupDialog = true
            showEditIdentityDialog = true
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Floating Top Driver Status Glass Card
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 10.dp, start = 14.dp, end = 14.dp)
        ) {
            GlassSurfaceCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .testTag("driver_telemetry_bar")
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    // Row 1: Editable Unit ID Badge + Action Icons (Live GPS | Sim GPS | Sign Out)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = AppleBlueSoft,
                                modifier = Modifier
                                    .clickable {
                                        draftUnit = unitId
                                        draftDriver = driverName
                                        isFirstSetupDialog = false
                                        showEditIdentityDialog = true
                                    }
                                    .testTag("edit_unit_badge")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.LocalHospital,
                                        contentDescription = null,
                                        tint = AppleBlue,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = unitId,
                                        style = MaterialTheme.typography.titleSmall.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = AppleBlue,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.Edit,
                                        contentDescription = stringResource(R.string.desc_edit_unit),
                                        tint = AppleBlue.copy(alpha = 0.72f),
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }

                            if (isGuestMode) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = AmberSoft,
                                    modifier = Modifier.testTag("guest_demo_badge")
                                ) {
                                    Text(
                                        text = stringResource(R.string.badge_guest_demo),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = AmberDeep,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        // Action Icons: Live GPS | Simulate GPS Toggle | Sign Out
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = onRequestLocationPermission,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("enable_real_gps_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.GpsFixed,
                                    contentDescription = stringResource(R.string.desc_real_gps),
                                    tint = if (!isSimulatedGpsMode && isLiveGpsActive) EmeraldAvailable else AppleBlue,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(
                                onClick = onToggleSimulateGps,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("simulate_gps_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Explore,
                                    contentDescription = stringResource(R.string.desc_simulate_gps),
                                    tint = if (isSimulatedGpsMode) AmberInTrip else InkPrimary,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                            IconButton(
                                onClick = onSignOutClick,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("sign_out_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.Logout,
                                    contentDescription = stringResource(R.string.desc_sign_out),
                                    tint = InkPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    // Row 2: Driver Name (tap to edit details) + Full Untruncated GPS Telemetry Pill
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    draftUnit = unitId
                                    draftDriver = driverName
                                    isFirstSetupDialog = false
                                    showEditIdentityDialog = true
                                }
                                .padding(vertical = 2.dp)
                                .testTag("edit_driver_name_row")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Person,
                                contentDescription = null,
                                tint = InkSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = driverName,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = InkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = stringResource(R.string.cta_edit_profile),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = AppleBlue,
                                maxLines = 1,
                                softWrap = false
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        // GPS Live / Acquiring / Allow GPS / Sim GPS / GPS Off Indicator Pill
                        val gpsBroadcasting = currentStatus != AmbulanceStatus.OFFLINE
                        val pillBg = when {
                            !gpsBroadcasting -> OfflineSlateSoft
                            isSimulatedGpsMode -> AmberSoft
                            !hasLocationPerm -> CriticalRed.copy(alpha = 0.14f)
                            isLiveGpsActive -> EmeraldSoft
                            else -> AppleBlueSoft
                        }
                        val pillFg = when {
                            !gpsBroadcasting -> OfflineSlate
                            isSimulatedGpsMode -> AmberDeep
                            !hasLocationPerm -> CriticalRed
                            isLiveGpsActive -> EmeraldDeep
                            else -> AppleBlue
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = pillBg,
                            modifier = Modifier
                                .clickable { onRequestLocationPermission() }
                                .testTag("gps_status_pill")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                if (gpsBroadcasting && (isLiveGpsActive || isSimulatedGpsMode)) {
                                    PulsingLiveDot(
                                        color = if (isSimulatedGpsMode) AmberInTrip else EmeraldAvailable
                                    )
                                }
                                Text(
                                    text = when {
                                        !gpsBroadcasting -> stringResource(R.string.status_gps_paused)
                                        isSimulatedGpsMode -> stringResource(R.string.status_gps_sim)
                                        !hasLocationPerm -> stringResource(R.string.status_gps_denied)
                                        isLiveGpsActive -> stringResource(R.string.status_gps_live)
                                        else -> stringResource(R.string.status_gps_searching)
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = pillFg,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    // 3-State Availability Toggle: FREE (Emerald) | IN_TRIP (Amber) | OFFLINE (Slate)
                    IosSegmentedControl(
                        items = listOf(
                            SegmentItem(
                                value = AmbulanceStatus.FREE,
                                label = stringResource(R.string.status_free),
                                activeColor = EmeraldAvailable,
                                testTag = "status_toggle_free"
                            ),
                            SegmentItem(
                                value = AmbulanceStatus.IN_TRIP,
                                label = stringResource(R.string.status_in_trip),
                                activeColor = AmberInTrip,
                                testTag = "status_toggle_in_trip"
                            ),
                            SegmentItem(
                                value = AmbulanceStatus.OFFLINE,
                                label = stringResource(R.string.status_offline),
                                activeColor = OfflineSlate,
                                testTag = "status_toggle_offline"
                            )
                        ),
                        selected = currentStatus,
                        lockedToSelected = hasActiveMission,
                        onSelect = onStatusChange
                    )

                    if (hasActiveMission) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = AmberDeep,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = stringResource(R.string.hint_mission_locked),
                                style = MaterialTheme.typography.labelSmall,
                                color = AmberDeep
                            )
                        }
                    }
                }
            }

            // Helpful interactive pill when Simulate GPS tap-to-move mode is active
            if (isSimulatedGpsMode) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = AmberSoft,
                    border = BorderStroke(1.dp, AmberInTrip),
                    shadowElevation = 6.dp,
                    modifier = Modifier.testTag("sim_gps_banner")
                ) {
                    Text(
                        text = stringResource(R.string.hint_sim_gps_tap),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = AmberDeep,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Bottom Floating Drawer: Persistent Active Mission Card OR Standby Dispatch Card
        if (activeMission != null) {
            PersistentMissionBottomCard(
                mission = activeMission,
                patientStatus = patientStatus,
                driverGps = displayGps ?: activeMission.gps,
                isBusy = isBusy,
                onEnRoute = { onEnRoute(activeMission.patientId) },
                onArrivedAtPatient = { onArrivedAtPatient(activeMission.patientId) },
                onCompleteTrip = { onCompleteTrip(activeMission.patientId) },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        } else {
            GlassSurfaceCard(
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .widthIn(max = 540.dp)
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .testTag("driver_standby_card")
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when (currentStatus) {
                                    AmbulanceStatus.FREE -> stringResource(R.string.driver_standby_free)
                                    AmbulanceStatus.IN_TRIP -> stringResource(R.string.driver_standby_trip)
                                    AmbulanceStatus.OFFLINE -> stringResource(R.string.driver_standby_offline)
                                },
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = InkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            val subtitleText = when {
                                displayGps != null -> String.format(
                                    java.util.Locale.US,
                                    "%s • %.5f, %.5f",
                                    driverName,
                                    displayGps.lat,
                                    displayGps.lng
                                )
                                !hasLocationPerm -> stringResource(R.string.hint_allow_real_gps)
                                else -> stringResource(R.string.hint_waiting_real_gps)
                            }
                            Text(
                                text = subtitleText,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (displayGps == null && !hasLocationPerm) CriticalRed else InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        Surface(
                            shape = RoundedCornerShape(50),
                            color = when (currentStatus) {
                                AmbulanceStatus.FREE -> EmeraldAvailable
                                AmbulanceStatus.IN_TRIP -> AmberInTrip
                                AmbulanceStatus.OFFLINE -> OfflineSlate
                            }
                        ) {
                            Text(
                                text = when (currentStatus) {
                                    AmbulanceStatus.FREE -> stringResource(R.string.pill_ready)
                                    AmbulanceStatus.IN_TRIP -> stringResource(R.string.pill_busy)
                                    AmbulanceStatus.OFFLINE -> stringResource(R.string.pill_paused)
                                },
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                            )
                        }
                    }

                    // Background dispatch listening status row when online in live cloud mode
                    if (!isGuestMode && currentStatus != AmbulanceStatus.OFFLINE) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (!hasNotificationPerm) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = AmberSoft,
                                    border = BorderStroke(1.dp, AmberInTrip.copy(alpha = 0.55f)),
                                    modifier = Modifier
                                        .clickable { onRequestNotificationPermission() }
                                        .testTag("enable_bg_alerts_pill")
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.NotificationsActive,
                                            contentDescription = null,
                                            tint = AmberDeep,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.status_bg_enable_alerts),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = AmberDeep,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            } else if (isBackgroundDutyActive) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = EmeraldSoft,
                                    modifier = Modifier.testTag("bg_duty_active_pill")
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        PulsingLiveDot(color = EmeraldAvailable)
                                        Text(
                                            text = stringResource(R.string.status_bg_active),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = EmeraldDeep,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Guest Demo Mode quick-test chip (never shown in live cloud mode)
                    if (isGuestMode) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = CriticalRed.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, CriticalRed.copy(alpha = 0.4f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isBusy) { onTriggerDemoDispatch() }
                                .testTag("guest_test_dispatch_button")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NotificationsActive,
                                    contentDescription = null,
                                    tint = CriticalRed,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.cta_test_dispatch),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = CriticalRed
                                )
                            }
                        }
                    }
                }
            }
        }

        // High-Visibility Red/Amber Incoming Patient Dispatch Alert Modal (blocks until Acknowledged)
        if (hasUnreadDispatch && activeMission != null) {
            IncomingDispatchAlertModal(
                mission = activeMission,
                driverGps = displayGps ?: activeMission.gps,
                isBusy = isBusy,
                onAcknowledge = onAcknowledgeDispatch
            )
        }
    }

    // Post-Login Driver Profile & Unit Details Dialog
    if (showEditIdentityDialog) {
        val unitSuggestions = remember(defaultPersonalUnitId) {
            (listOf(defaultPersonalUnitId) + DriverPreferences.PRESET_UNITS).distinct().take(4)
        }
        AlertDialog(
            onDismissRequest = {
                showEditIdentityDialog = false
                if (isFirstSetupDialog) onDismissInitialProfileSetup()
            },
            title = {
                Text(
                    text = if (isFirstSetupDialog) {
                        stringResource(R.string.dialog_setup_profile_title)
                    } else {
                        stringResource(R.string.dialog_edit_identity_title)
                    }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (isFirstSetupDialog) {
                        Text(
                            text = stringResource(R.string.dialog_setup_profile_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = InkSecondary
                        )
                    }
                    OutlinedTextField(
                        value = draftDriver,
                        onValueChange = { draftDriver = it.take(60) },
                        label = { Text(stringResource(R.string.label_driver_name)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dialog_driver_name_input")
                    )
                    OutlinedTextField(
                        value = draftUnit,
                        onValueChange = { draftUnit = it.uppercase().take(24) },
                        enabled = !hasActiveMission,
                        label = { Text(stringResource(R.string.label_unit_callsign)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dialog_unit_input")
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        unitSuggestions.forEach { preset ->
                            FilterChip(
                                selected = draftUnit.equals(preset, ignoreCase = true),
                                onClick = { if (!hasActiveMission) draftUnit = preset },
                                enabled = !hasActiveMission,
                                label = {
                                    Text(
                                        text = preset.removePrefix("1990-"),
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AppleBlueSoft,
                                    selectedLabelColor = AppleBlue
                                ),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateIdentity(draftUnit, draftDriver)
                        showEditIdentityDialog = false
                    },
                    modifier = Modifier.testTag("dialog_identity_save")
                ) {
                    Text(stringResource(R.string.cta_save), color = AppleBlue)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showEditIdentityDialog = false
                        if (isFirstSetupDialog) onDismissInitialProfileSetup()
                    }
                ) {
                    Text(
                        text = if (isFirstSetupDialog) {
                            stringResource(R.string.cta_skip)
                        } else {
                            stringResource(R.string.cta_cancel)
                        }
                    )
                }
            }
        )
    }
}
