package com.example.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.GpsCoordinate
import com.example.data.JA_ELA_LAT
import com.example.data.JA_ELA_LNG
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

private const val TAG = "LocationTracker"

object LocationTracker {

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun isLocationEnabled(context: Context): Boolean {
        val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return runCatching {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun observeDeviceLocation(context: Context): Flow<GpsCoordinate> = callbackFlow {
        if (!hasLocationPermission(context)) {
            close()
            return@callbackFlow
        }

        val appCtx = context.applicationContext
        val fusedClient = LocationServices.getFusedLocationProviderClient(appCtx)
        val locationManager = appCtx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val cancellationTokenSource = CancellationTokenSource()

        fun emitLocation(loc: Location?) {
            if (loc != null && loc.latitude in -90.0..90.0 && loc.longitude in -180.0..180.0) {
                trySend(GpsCoordinate(lat = loc.latitude, lng = loc.longitude))
            }
        }

        // 1. Immediate fresh high-accuracy fix via FusedLocationProviderClient.getCurrentLocation
        val currentReq = CurrentLocationRequest.Builder()
            .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
            .setMaxUpdateAgeMillis(10_000L)
            .build()
        runCatching {
            fusedClient.getCurrentLocation(currentReq, cancellationTokenSource.token)
                .addOnSuccessListener { loc -> emitLocation(loc) }
        }

        // 2. Also grab cached lastLocation right away if available
        runCatching {
            fusedClient.lastLocation.addOnSuccessListener { loc -> emitLocation(loc) }
        }

        // 3. Continuous high-accuracy updates every 3-4 seconds
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 4_000L)
            .setMinUpdateIntervalMillis(3_000L)
            .setWaitForAccurateLocation(false)
            .build()

        val fusedCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                emitLocation(result.lastLocation)
            }
        }

        runCatching {
            fusedClient.requestLocationUpdates(request, fusedCallback, Looper.getMainLooper())
        }.onFailure { err ->
            Log.w(TAG, "Fused location updates failed: ${err.message}")
        }

        // 4. Native LocationManager fallback (GPS + Network) for devices/emulators where GMS lags
        val nativeListener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                emitLocation(location)
            }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }

        if (locationManager != null) {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).forEach { provider ->
                runCatching {
                    if (locationManager.isProviderEnabled(provider)) {
                        emitLocation(locationManager.getLastKnownLocation(provider))
                        locationManager.requestLocationUpdates(
                            provider,
                            3_000L,
                            2f,
                            nativeListener,
                            Looper.getMainLooper()
                        )
                    }
                }
            }
        }

        awaitClose {
            cancellationTokenSource.cancel()
            runCatching { fusedClient.removeLocationUpdates(fusedCallback) }
            runCatching { locationManager?.removeUpdates(nativeListener) }
        }
    }

    // Explicit indoor test fallback coordinate (only used when driver taps Simulate GPS)
    fun defaultSimulatedCoordinate(): GpsCoordinate =
        GpsCoordinate(lat = JA_ELA_LAT, lng = JA_ELA_LNG)
}
