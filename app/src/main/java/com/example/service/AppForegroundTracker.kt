package com.example.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates foreground/background handoff and one-tap notification actions between
 * MainActivity, PulseShieldHomeScreen, and DriverDutyService so alarms and GPS listeners
 * never duplicate while the app is open, and seamlessly take over when minimized.
 */
object AppForegroundTracker {
    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private val _pendingAutoAcceptPatientId = MutableStateFlow<String?>(null)
    val pendingAutoAcceptPatientId: StateFlow<String?> = _pendingAutoAcceptPatientId.asStateFlow()

    fun onAppForegrounded() {
        _isAppInForeground.value = true
    }

    fun onAppBackgrounded() {
        _isAppInForeground.value = false
    }

    fun requestAutoAccept(patientId: String?) {
        if (!patientId.isNullOrBlank()) {
            _pendingAutoAcceptPatientId.value = patientId.trim()
        }
    }

    fun consumeAutoAccept(patientId: String? = null) {
        if (patientId == null || _pendingAutoAcceptPatientId.value == patientId) {
            _pendingAutoAcceptPatientId.value = null
        }
    }
}
