package com.example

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

        enableEdgeToEdge()

        setContent {
            PulseShieldTheme {
                PulseShieldRootApp()
            }
        }
    }
}

@Composable
private fun PulseShieldRootApp() {
    val context = LocalContext.current
    val auth = Firebase.auth
    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)

    var unitId by remember { mutableStateOf(DriverPreferences.loadUnitId(context)) }
    var driverName by remember { mutableStateOf(DriverPreferences.loadDriverName(context)) }
    var isGuestSession by remember { mutableStateOf(DriverPreferences.loadGuestSession(context)) }

    val user = currentUser
    LaunchedEffect(user) {
        if (user != null) {
            isGuestSession = false
            DriverPreferences.saveGuestSession(context, false)
        }
    }

    when {
        user != null -> {
            val resolvedDriverName = driverName.ifBlank {
                user.displayName?.takeIf { it.isNotBlank() } ?: "1990 Driver"
            }
            key(user.uid) {
                PulseShieldHomeScreen(
                    currentUserId = user.uid,
                    initialUnitId = unitId,
                    initialDriverName = resolvedDriverName,
                    isGuestMode = false,
                    onIdentityPersisted = { nextUnit, nextDriver ->
                        unitId = nextUnit
                        driverName = nextDriver
                    },
                    onSignedOut = {}
                )
            }
        }
        isGuestSession -> {
            val resolvedGuestName = driverName.ifBlank { "Guest Driver" }
            key("guest_driver_session") {
                PulseShieldHomeScreen(
                    currentUserId = "guest_driver_local",
                    initialUnitId = unitId,
                    initialDriverName = resolvedGuestName,
                    isGuestMode = true,
                    onIdentityPersisted = { nextUnit, nextDriver ->
                        unitId = nextUnit
                        driverName = nextDriver
                    },
                    onSignedOut = {
                        isGuestSession = false
                        DriverPreferences.saveGuestSession(context, false)
                    }
                )
            }
        }
        else -> {
            LoginScreen(
                unitNumber = unitId,
                driverName = driverName,
                onUnitNumberChange = { next ->
                    unitId = next
                    DriverPreferences.saveUnitId(context, next)
                },
                onDriverNameChange = { next ->
                    driverName = next
                    DriverPreferences.saveDriverName(context, next)
                },
                onAuthSuccess = {
                    isGuestSession = false
                    DriverPreferences.saveGuestSession(context, false)
                },
                onContinueAsGuest = {
                    unitId = DriverPreferences.saveUnitId(context, unitId)
                    driverName = DriverPreferences.saveDriverName(context, driverName)
                    isGuestSession = true
                    DriverPreferences.saveGuestSession(context, true)
                }
            )
        }
    }
}
