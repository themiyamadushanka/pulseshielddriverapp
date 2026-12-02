package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AssignedMission
import com.example.data.GeoUtils
import com.example.data.GpsCoordinate
import com.example.data.PatientStatus
import com.example.ui.components.CriticalGlassCard
import com.example.ui.components.PulsingLiveDot
import com.example.ui.theme.AmberDeep
import com.example.ui.theme.AmberInTrip
import com.example.ui.theme.AmberSoft
import com.example.ui.theme.AppleBlue
import com.example.ui.theme.AppleBlueSoft
import com.example.ui.theme.CriticalRed
import com.example.ui.theme.CriticalRedDeep
import com.example.ui.theme.EmeraldAvailable
import com.example.ui.theme.EmeraldDeep
import com.example.ui.theme.EmeraldSoft
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary

/**
 * High-visibility Red/Amber modal shown immediately when Admin assigns a new mission
 * (hasUnreadDispatch == true && assignedMission != null).
 * Repeating alarm sound & vibration stay active until the driver taps "Acknowledge & Start Mission".
 */
@Composable
fun IncomingDispatchAlertModal(
    mission: AssignedMission,
    driverGps: GpsCoordinate,
    isBusy: Boolean,
    onAcknowledge: () -> Unit,
    modifier: Modifier = Modifier
) {
    val distanceKm = remember(mission.lat, mission.lng, driverGps) {
        GeoUtils.haversineKm(driverGps, mission.gps)
    }
    val etaMin = remember(distanceKm) { GeoUtils.estimateEtaMinutes(distanceKm) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(Color(0x991D1D1F))
            .padding(horizontal = 18.dp)
            .testTag("incoming_dispatch_modal")
    ) {
        CriticalGlassCard(
            shape = RoundedCornerShape(30.dp),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(22.dp)
            ) {
                // Header Badge Row
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = CriticalRed
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NotificationsActive,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.badge_new_dispatch),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.ExtraBold
                                ),
                                color = Color.White
                            )
                        }
                    }

                    if (!mission.severity.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = AmberSoft,
                            border = BorderStroke(1.dp, AmberInTrip)
                        ) {
                            Text(
                                text = mission.severity.uppercase(),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = AmberDeep,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                // Patient Name / Bus ID & Emergency Type
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = mission.patientName,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = InkPrimary
                    )
                    Text(
                        text = mission.emergencyType,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = CriticalRedDeep
                    )
                }

                // Distance & ETA Stat Pills
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text(
                                text = "Distance",
                                style = MaterialTheme.typography.labelSmall,
                                color = InkSecondary
                            )
                            Text(
                                text = GeoUtils.formatDistanceKm(distanceKm),
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.ExtraBold
                                ),
                                color = AppleBlue
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White.copy(alpha = 0.92f),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text(
                                text = "Est. ETA",
                                style = MaterialTheme.typography.labelSmall,
                                color = InkSecondary
                            )
                            Text(
                                text = "$etaMin min",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.ExtraBold
                                ),
                                color = AmberDeep
                            )
                        }
                    }
                }

                if (!mission.notes.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.White.copy(alpha = 0.88f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = CriticalRed,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = mission.notes,
                                style = MaterialTheme.typography.bodyMedium,
                                color = InkPrimary,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Acknowledge CTA -> stops alarm/vibration & unlocks active mission drawer
                Button(
                    onClick = onAcknowledge,
                    enabled = !isBusy,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CriticalRed,
                        contentColor = Color.White
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .testTag("acknowledge_dispatch_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.cta_acknowledge_mission),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
            }
        }
    }
}

/**
 * Persistent Active Mission Bottom Card — stays visible continuously as long as
 * assignedMission exists on ambulances/{unitId}, across app restarts or Google Maps switches.
 */
@Composable
fun PersistentMissionBottomCard(
    mission: AssignedMission,
    patientStatus: PatientStatus,
    driverGps: GpsCoordinate,
    isBusy: Boolean,
    onEnRoute: () -> Unit,
    onArrivedAtPatient: () -> Unit,
    onCompleteTrip: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var showConfirmComplete by remember { mutableStateOf(false) }

    val distanceKm = remember(mission.lat, mission.lng, driverGps) {
        GeoUtils.haversineKm(driverGps, mission.gps)
    }
    val etaMin = remember(distanceKm) { GeoUtils.estimateEtaMinutes(distanceKm) }

    val isEnRoute = patientStatus == PatientStatus.EN_ROUTE
    val isArrived = patientStatus == PatientStatus.ARRIVED

    CriticalGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 560.dp)
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("persistent_mission_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Top Status + Severity Row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                val (badgeBg, badgeDot, badgeText, badgeLabel) = when (patientStatus) {
                    PatientStatus.ARRIVED -> Quad(
                        EmeraldSoft,
                        EmeraldAvailable,
                        EmeraldDeep,
                        stringResource(R.string.badge_mission_arrived)
                    )
                    PatientStatus.EN_ROUTE -> Quad(
                        AmberSoft,
                        AmberInTrip,
                        AmberDeep,
                        stringResource(R.string.badge_mission_en_route)
                    )
                    else -> Quad(
                        CriticalRed.copy(alpha = 0.14f),
                        CriticalRed,
                        CriticalRedDeep,
                        stringResource(R.string.badge_mission_active)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(50),
                    color = badgeBg
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                    ) {
                        PulsingLiveDot(color = badgeDot)
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = badgeText
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!mission.severity.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = CriticalRed
                        ) {
                            Text(
                                text = mission.severity.uppercase(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold
                                ),
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = AppleBlueSoft
                    ) {
                        Text(
                            text = "${GeoUtils.formatDistanceKm(distanceKm)} • ${etaMin}m",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold
                            ),
                            color = AppleBlue,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Patient Name / Bus ID, Emergency Type & Coordinates
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .background(CriticalRed.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalHospital,
                        contentDescription = null,
                        tint = CriticalRed,
                        modifier = Modifier.size(26.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = mission.patientName,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold
                        ),
                        color = InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = mission.emergencyType,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = CriticalRedDeep,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = String.format(
                            java.util.Locale.US,
                            "%.5f, %.5f",
                            mission.lat,
                            mission.lng
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = InkSecondary
                    )
                }
            }

            // Notes (if present)
            if (!mission.notes.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = mission.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = InkPrimary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            // 1-Tap Google Maps Turn-by-Turn Navigation CTA
            Button(
                onClick = {
                    val uri = Uri.parse(
                        "https://www.google.com/maps/dir/?api=1&destination=${mission.lat},${mission.lng}&travelmode=driving"
                    )
                    val mapIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(mapIntent) }
                },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AppleBlue,
                    contentColor = Color.White
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .testTag("open_google_maps_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Navigation,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.cta_open_google_maps),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold
                    )
                )
            }

            // Trip Progress Row 1: En Route | Arrived at Patient
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = onEnRoute,
                    enabled = !isBusy && !isEnRoute && !isArrived,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(
                        1.2.dp,
                        if (isEnRoute) AmberInTrip else Color(0x331D1D1F)
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isEnRoute) AmberSoft else Color.White.copy(alpha = 0.85f),
                        contentColor = if (isEnRoute) AmberDeep else InkPrimary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("btn_en_route")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DirectionsCar,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.cta_en_route),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        maxLines = 1
                    )
                }

                OutlinedButton(
                    onClick = onArrivedAtPatient,
                    enabled = !isBusy && !isArrived,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(
                        1.2.dp,
                        if (isArrived) EmeraldAvailable else AppleBlue
                    ),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isArrived) EmeraldSoft else Color.White.copy(alpha = 0.85f),
                        contentColor = if (isArrived) EmeraldDeep else AppleBlue
                    ),
                    modifier = Modifier
                        .weight(1.25f)
                        .heightIn(min = 48.dp)
                        .testTag("btn_arrived_at_patient")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Place,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = stringResource(R.string.cta_arrived_patient),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Trip Progress Row 2: Complete Trip / End Mission (with confirmation dialog)
            Button(
                onClick = { showConfirmComplete = true },
                enabled = !isBusy,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EmeraldAvailable,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("btn_complete_trip")
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.cta_complete_trip),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.Bold
                    )
                )
            }
        }
    }

    if (showConfirmComplete) {
        AlertDialog(
            onDismissRequest = { showConfirmComplete = false },
            title = { Text(stringResource(R.string.dialog_complete_title)) },
            text = { Text(stringResource(R.string.dialog_complete_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmComplete = false
                        onCompleteTrip()
                    },
                    modifier = Modifier.testTag("confirm_complete_trip_button")
                ) {
                    Text(
                        text = stringResource(R.string.cta_confirm_end_mission),
                        color = EmeraldDeep,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmComplete = false }) {
                    Text(stringResource(R.string.cta_cancel))
                }
            }
        )
    }
}

private data class Quad<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
)
