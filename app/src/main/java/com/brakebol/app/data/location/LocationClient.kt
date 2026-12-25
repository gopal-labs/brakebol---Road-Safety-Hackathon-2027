package com.brakebol.app.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.Priority
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Location for rides and the Map tab: Google Play services' FusedLocationProviderClient when available
 * (better fixes, less battery), plain Android LocationManager GPS on phones without Play services.
 */
@Singleton
class LocationClient @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val fused: FusedLocationProviderClient,
) {
    val usesPlayServices: Boolean by lazy {
        runCatching { GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx) == ConnectionResult.SUCCESS }
            .getOrDefault(false)
    }

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasFinePermission(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** One fresh fix (or a recent last-known one). Null without permission or within [timeoutMs]. */
    @SuppressLint("MissingPermission")
    suspend fun current(timeoutMs: Long = 8_000): Location? {
        if (!hasPermission()) return null
        return withTimeoutOrNull(timeoutMs) {
            if (usesPlayServices) {
                runCatching {
                    fused.getCurrentLocation(
                        CurrentLocationRequest.Builder().setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                            .setMaxUpdateAgeMillis(60_000).setDurationMillis(timeoutMs).build(), null,
                    ).await() ?: fused.lastLocation.await()
                }.onFailure { Timber.w(it, "fused current location failed") }.getOrNull()
            } else {
                val lm = ctx.getSystemService(LocationManager::class.java)
                runCatching {
                    lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                }.getOrNull()
            }
        } ?: lastKnown()
    }

    @SuppressLint("MissingPermission")
    suspend fun lastKnown(): Location? {
        if (!hasPermission()) return null
        return if (usesPlayServices) runCatching { fused.lastLocation.await() }.getOrNull()
        else runCatching { ctx.getSystemService(LocationManager::class.java).getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
    }

    /** Continuous 1 Hz high-accuracy fixes for a ride. */
    @SuppressLint("MissingPermission")
    fun rideUpdates(intervalMs: Long = 1000): Flow<Location> = callbackFlow {
        if (!hasFinePermission()) { close(SecurityException("Location permission missing")); return@callbackFlow }
        if (usesPlayServices) {
            val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
                .setMinUpdateIntervalMillis(intervalMs / 2).setWaitForAccurateLocation(false).build()
            val cb = object : LocationCallback() {
                override fun onLocationResult(r: LocationResult) { r.locations.forEach { trySend(it) } }
            }
            fused.requestLocationUpdates(req, cb, Looper.getMainLooper())
            awaitClose { fused.removeLocationUpdates(cb) }
        } else {
            val lm = ctx.getSystemService(LocationManager::class.java)
            val l = LocationListener { trySend(it) }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMs, 0f, l, Looper.getMainLooper())
            awaitClose { lm.removeUpdates(l) }
        }
    }
}
