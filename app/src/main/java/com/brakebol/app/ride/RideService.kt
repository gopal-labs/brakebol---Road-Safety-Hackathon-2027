package com.brakebol.app.ride

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.brakebol.app.MainActivity
import com.brakebol.app.R
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.roundToInt

/** Foreground service (type location) that keeps GPS, speech and sensors alive while a ride is active. */
@AndroidEntryPoint
class RideService : LifecycleService() {
    @Inject lateinit var manager: RideSessionManager

    companion object {
        const val CHANNEL = "ride"
        const val NOTIFICATION_ID = 42
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        ensureChannel()
        val n = build(manager.state.value)
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, n,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        } catch (e: Exception) { // e.g. location permission revoked between tap and start
            timber.log.Timber.w(e, "startForeground failed"); stopSelf(); return START_NOT_STICKY
        }
        if (!manager.state.value.active) { stopSelf(); return START_NOT_STICKY }
        lifecycleScope.launch {
            manager.state.map { s -> Triple(s.phase, s.next?.hazard?.id to ((s.next?.distanceM ?: 0.0) / 50).roundToInt(), s.speedKmh.roundToInt() / 5) }
                .distinctUntilChanged()
                .collect {
                    val s = manager.state.value
                    if (!s.active) {
                        ServiceCompat.stopForeground(this@RideService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build(s))
                }
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_ride), NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while BrakeBol is watching the road ahead"
                setShowBadge(false)
            })
        }
    }

    private fun build(s: RideState): Notification {
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("open_riding", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = (if (s.simulated) "SIMULATED demo ride" else "Ride in progress") + " · ${s.speedKmh.roundToInt()} km/h"
        val text = when {
            s.phase == RidePhase.PREPARING -> s.preparingText
            s.next != null -> "Next: ${s.next.hazard.type.english} in ${(s.next.distanceM / 10).roundToInt() * 10} m"
            else -> "No hazard ahead · Hindi alerts are on"
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_brakebol)
            .setContentTitle(title).setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .build()
    }
}
