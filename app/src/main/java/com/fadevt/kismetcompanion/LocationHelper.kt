package com.fadevt.kismetcompanion

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class LocationHelper(private val context: Context) {

    private val client: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    private val _location = MutableStateFlow<Location?>(null)
    val location: StateFlow<Location?> = _location.asStateFlow()

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { loc ->
                _location.value = loc
                DevLog.event(
                    "gps_fix",
                    "lat" to loc.latitude,
                    "lon" to loc.longitude,
                    "acc_m" to (if (loc.hasAccuracy()) loc.accuracy else "null"),
                    "alt_m" to (if (loc.hasAltitude()) loc.altitude else "null"),
                    "speed_mps" to (if (loc.hasSpeed()) loc.speed else "null"),
                    "bearing" to (if (loc.hasBearing()) loc.bearing else "null"),
                    "provider" to (loc.provider ?: "null"),
                    "fix_time" to loc.time,
                )
            }
        }
    }

    fun hasPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (!hasPermission()) {
            DevLog.event("gps_start_skip", "reason" to "no_permission")
            return
        }
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
            .setMinUpdateIntervalMillis(500L)
            .build()
        client.requestLocationUpdates(request, callback, Looper.getMainLooper())
        DevLog.event("gps_start", "interval_ms" to 1000, "min_interval_ms" to 500)
    }

    fun stop() {
        client.removeLocationUpdates(callback)
        DevLog.event("gps_stop")
    }
}
