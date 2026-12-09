package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.auth.authStateFlow
import com.example.data.DriverPreferences
import com.example.firebase.configureAppCheck
import com.example.service.AppForegroundTracker
import com.example.service.DispatchNotificationHelper
import com.example.service.DriverDutyService
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.PulseShieldHomeScreen
import com.example.ui.theme.PulseShieldTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.auth

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before any UI or ViewModels
        configureAppCheck(this, intent)
        handleDispatchNotificationIntent(intent)

        enableEdgeToEdge()

        setContent {
            PulseShieldTheme {
                PulseShieldRootApp()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppForegroundTracker.onAppForegrounded()
        DispatchNotificationHelper.cancelUrgentDispatchNotification(applicationContext)
    }

    override fun onStop() {
        super.onStop()
        AppForegroundTracker.onAppBackgrounded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDispatchNotificationIntent(intent)
    }

    private fun handleDispatchNotificationIntent(intent: Intent?) {
        val autoAcceptPatientId = intent?.getStringExtra(
            DispatchNotificationHelper.EXTRA_AUTO_ACCEPT_PATIENT_ID
        )
        if (!autoAcceptPatientId.isNullOrBlank()) {
            AppForegroundTracker.requestAutoAccept(autoAcceptPatientId)
            DispatchNotificationHelper.cancelUrgentDispatchNotification(applicationContext)
            intent.removeExtra(DispatchNotificationHelper.EXTRA_AUTO_ACCEPT_PATIENT_ID)
        }
    }
}

@Composable
private fun PulseShieldRootApp() {
    val context = LocalContext.current
    val auth = Firebase.auth
    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)

    var isGuestSession by remember { mutableStateOf(DriverPreferences.loadGuestSession(context)) }

    val user = currentUser
    LaunchedEffect(user) {
        if (user != null) {
            isGuestSession = false
            DriverPreferences.saveGuestSession(context, false)
        } else {
            DriverDutyService.stop(context)
        }
    }

    when {
        user != null -> {
            val uid = user.uid
            val fallbackName = user.displayName?.takeIf { it.isNotBlank() }
                ?: user.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
                ?: "1990 Driver"
            val initialUnitId = remember(uid) { DriverPreferences.loadUnitId(context, uid) }
            val initialDriverName = remember(uid) {
                DriverPreferences.loadDriverName(context, uid, fallbackName)
            }
            val shouldPromptProfile = remember(uid) {
                !DriverPreferences.hasCompletedProfileSetup(context, uid)
            }

            key(uid) {
                PulseShieldHomeScreen(
                    currentUserId = uid,
                    initialUnitId = initialUnitId,
                    initialDriverName = initialDriverName,
                    isGuestMode = false,
                    promptProfileSetupInitially = shouldPromptProfile,
                    onSignedOut = {}
                )
            }
        }
        isGuestSession -> {
            val guestUid = "guest_driver_local"
            val initialGuestUnit = remember(guestUid) { DriverPreferences.loadUnitId(context, guestUid) }
            val initialGuestName = remember(guestUid) {
                DriverPreferences.loadDriverName(context, guestUid, "Guest Driver")
            }
            key("guest_driver_session") {
                PulseShieldHomeScreen(
                    currentUserId = guestUid,
                    initialUnitId = initialGuestUnit,
                    initialDriverName = initialGuestName,
                    isGuestMode = true,
                    promptProfileSetupInitially = false,
                    onSignedOut = {
                        isGuestSession = false
                        DriverPreferences.saveGuestSession(context, false)
                    }
                )
            }
        }
        else -> {
            LoginScreen(
                onAuthSuccess = {
                    isGuestSession = false
                    DriverPreferences.saveGuestSession(context, false)
                },
                onContinueAsGuest = {
                    isGuestSession = true
                    DriverPreferences.saveGuestSession(context, true)
                }
            )
        }
    }
}
