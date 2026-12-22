package com.purveyor.ops.security

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Granularity
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.tasks.await
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

data class GeoFix(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Float,
    val isFromMockProvider: Boolean,
    val capturedElapsedRealtimeMs: Long = 0L,
)

enum class LocationPermissionState {
    GRANTED_FINE,
    GRANTED_COARSE,
    DENIED,
}

sealed interface LocationResult {
    data class Success(val fix: GeoFix) : LocationResult
    data class PermissionDenied(val state: LocationPermissionState) : LocationResult
    data class Unavailable(val reason: String) : LocationResult
}

interface LocationProvider {
    fun checkPermissionState(): LocationPermissionState
    suspend fun getCurrentFix(): LocationResult
}

/**
 * Fetches fresh GPS coordinates, accuracy, and mock-provider status via
 * [FusedLocationProviderClient] (with a freshness-checked [LocationManager] fallback),
 * cleanly handling runtime permission states and rejecting stale cached fixes.
 */
class LocationTracker(
    private val context: Context,
    private val fusedClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context.applicationContext),
) : LocationProvider {

    override fun checkPermissionState(): LocationPermissionState {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (fine) return LocationPermissionState.GRANTED_FINE

        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (coarse) return LocationPermissionState.GRANTED_COARSE

        return LocationPermissionState.DENIED
    }

    @SuppressLint("MissingPermission")
    override suspend fun getCurrentFix(): LocationResult {
        val permState = checkPermissionState()
        if (permState == LocationPermissionState.DENIED) {
            return LocationResult.PermissionDenied(permState)
        }

        return try {
            val priority = if (permState == LocationPermissionState.GRANTED_FINE) {
                Priority.PRIORITY_HIGH_ACCURACY
            } else {
                Priority.PRIORITY_BALANCED_POWER_ACCURACY
            }
            val granularity = if (permState == LocationPermissionState.GRANTED_FINE) {
                Granularity.GRANULARITY_FINE
            } else {
                Granularity.GRANULARITY_PERMISSION_LEVEL
            }
            val request = CurrentLocationRequest.Builder()
                .setPriority(priority)
                .setGranularity(granularity)
                .setMaxUpdateAgeMillis(MAX_CURRENT_LOCATION_AGE_MS)
                .setDurationMillis(CURRENT_LOCATION_TIMEOUT_MS)
                .build()

            val tokenSource = CancellationTokenSource()
            val liveLocation: Location? = try {
                fusedClient.getCurrentLocation(request, tokenSource.token).await()
            } finally {
                tokenSource.cancel()
            }

            if (liveLocation != null && isFreshFix(liveLocation)) {
                return LocationResult.Success(liveLocation.toGeoFix())
            }

            val fallbackCandidates = mutableListOf<Location>()
            runCatching { fusedClient.lastLocation.await() }.getOrNull()?.let { fallbackCandidates.add(it) }
            val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (lm != null) {
                for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                    runCatching { lm.getLastKnownLocation(provider) }.getOrNull()?.let { fallbackCandidates.add(it) }
                }
            }

            val freshFallback = fallbackCandidates
                .filter { isFreshFix(it) }
                .minWithOrNull(
                    compareBy<Location>(
                        { if (it.accuracy > 0f) it.accuracy else Float.MAX_VALUE },
                        { fixAgeMillis(it) },
                    ),
                )

            when {
                freshFallback != null -> LocationResult.Success(freshFallback.toGeoFix())
                fallbackCandidates.isNotEmpty() -> LocationResult.Unavailable(
                    "Only a stale cached GPS location was available. Enable High Accuracy Location, wait a moment for a fresh satellite lock, and retry.",
                )
                else -> LocationResult.Unavailable(
                    "Location provider returned no GPS fix. Ensure Location Services are turned on and retry.",
                )
            }
        } catch (se: SecurityException) {
            LocationResult.PermissionDenied(LocationPermissionState.DENIED)
        } catch (exc: Exception) {
            LocationResult.Unavailable(exc.message ?: "Unable to fetch device location")
        }
    }

    private fun fixAgeMillis(location: Location): Long {
        val elapsedNanos = location.elapsedRealtimeNanos
        if (elapsedNanos <= 0L) return Long.MAX_VALUE
        val ageNanos = SystemClock.elapsedRealtimeNanos() - elapsedNanos
        return if (ageNanos < 0L) 0L else ageNanos / 1_000_000L
    }

    private fun isFreshFix(location: Location): Boolean {
        val ageMs = fixAgeMillis(location)
        return ageMs in 0L..MAX_FALLBACK_FIX_AGE_MS
    }

    companion object {
        private const val MAX_CURRENT_LOCATION_AGE_MS = 15_000L
        private const val CURRENT_LOCATION_TIMEOUT_MS = 10_000L
        private const val MAX_FALLBACK_FIX_AGE_MS = 120_000L

        fun Location.toGeoFix(): GeoFix {
            val mock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                isMock
            } else {
                @Suppress("DEPRECATION")
                isFromMockProvider
            }
            return GeoFix(
                lat = latitude,
                lng = longitude,
                accuracyMeters = accuracy,
                isFromMockProvider = mock,
                capturedElapsedRealtimeMs = elapsedRealtimeNanos / 1_000_000L,
            )
        }
    }
}

data class ClientGeofenceCheck(
    val distanceMeters: Double,
    val effectiveDistanceMeters: Double,
    val withinGeofence: Boolean,
    val isMockLocation: Boolean,
    val accuracyExceeded: Boolean,
)

/**
 * Mirrors backend Haversine geofence formula for immediate on-device UX feedback
 * (backend remains the enforcement authority).
 */
object GeofenceCalculator {
    private const val EARTH_RADIUS_M = 6_371_000.0
    const val DEFAULT_MAX_ACCURACY_M = 500.0

    fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLambda = Math.toRadians(lng2 - lng1)

        val a = sin(dPhi / 2.0) * sin(dPhi / 2.0) +
            cos(phi1) * cos(phi2) * sin(dLambda / 2.0) * sin(dLambda / 2.0)
        val c = 2.0 * atan2(sqrt(a), sqrt(max(0.0, 1.0 - a)))
        return EARTH_RADIUS_M * c
    }

    fun evaluate(
        fix: GeoFix,
        siteLat: Double,
        siteLng: Double,
        geofenceRadiusMeters: Double,
        maxAccuracyMeters: Double = DEFAULT_MAX_ACCURACY_M,
    ): ClientGeofenceCheck {
        val distance = haversineMeters(fix.lat, fix.lng, siteLat, siteLng)
        val effective = max(0.0, distance - fix.accuracyMeters.toDouble())
        val accuracyExceeded = fix.accuracyMeters.toDouble() > maxAccuracyMeters
        val within = !fix.isFromMockProvider && !accuracyExceeded && effective <= geofenceRadiusMeters
        return ClientGeofenceCheck(
            distanceMeters = distance,
            effectiveDistanceMeters = effective,
            withinGeofence = within,
            isMockLocation = fix.isFromMockProvider,
            accuracyExceeded = accuracyExceeded,
        )
    }
}
