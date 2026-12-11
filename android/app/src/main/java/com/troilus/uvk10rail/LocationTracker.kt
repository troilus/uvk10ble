package com.troilus.uvk10rail

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Phone location for the RAIL map.  Uses the platform LocationManager (GPS +
 * network) rather than Play Services so it also works on phones without GMS.
 * The map converts the WGS-84 fix to GCJ-02 for the Amap tiles.
 */
class LocationTracker(private val context: Context) {

    data class Fix(
        val lat: Double,
        val lon: Double,
        val accuracy: Float,
        val timeMs: Long
    )

    private val manager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val _fix = MutableStateFlow<Fix?>(null)
    val fix: StateFlow<Fix?> = _fix

    private var listener: LocationListener? = null
    private var started = false

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    fun start() {
        if (started || !hasPermission()) return
        started = true
        val l = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                publish(location)
            }
        }
        listener = l
        for (provider in listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER
        )) {
            try {
                val last = manager.getLastKnownLocation(provider)
                if (last != null) {
                    val current = _fix.value
                    if (current == null || last.time > current.timeMs) publish(last)
                }
                if (manager.isProviderEnabled(provider)) {
                    manager.requestLocationUpdates(
                        provider, 3000L, 5f, l, Looper.getMainLooper()
                    )
                }
            } catch (_: Exception) {
                /* provider missing, no permission for it, or radio off */
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            listener?.let { manager.removeUpdates(it) }
        } catch (_: Exception) {
        }
        listener = null
    }

    private fun publish(location: Location) {
        _fix.value = Fix(
            lat = location.latitude,
            lon = location.longitude,
            accuracy = if (location.hasAccuracy()) location.accuracy else 0f,
            timeMs = location.time
        )
    }
}
