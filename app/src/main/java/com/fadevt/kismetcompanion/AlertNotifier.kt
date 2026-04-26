package com.fadevt.kismetcompanion

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService

/**
 * Rate-limited notifier for AP matches against "alert" filters. Avoids spam
 * when a single AP is in range and gets re-polled every second.
 */
class AlertNotifier(private val context: Context) {

    private val manager = NotificationManagerCompat.from(context)
    private val recent = HashMap<String, Long>()

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val sys = context.getSystemService<NotificationManager>()
            sys?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "AP Alerts",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = "Notifies when a filter-matched AP is seen" }
            )
            sys?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SYSTEM_ID,
                    "System alerts",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Capture-rig health: Kismet GPS wedged, etc."
                }
            )
        }
    }

    fun notify(ap: KismetAp) {
        if (!hasPermission()) return
        val now = System.currentTimeMillis()
        val key = ap.bssid
        val last = recent[key] ?: 0L
        if (now - last < RATE_LIMIT_MS) return
        recent[key] = now

        val title = (ap.ssid.takeIf { it.isNotBlank() && it != "<hidden>" } ?: ap.bssid)
        val signal = ap.signalDbm?.let { " • $it dBm" } ?: ""
        val body = "${ap.bssid}$signal"

        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_wifi)
            .setContentTitle("Alert AP: $title")
            .setContentText(body)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .build()

        runCatching { manager.notify(ap.bssid.hashCode(), n) }
    }

    /**
     * Fire a one-shot Kismet-GPS-failed notification. Designed to be called
     * exactly once per Warning -> Failed transition; the caller is responsible
     * for state-tracking so we don't spam.
     */
    fun notifyKismetGpsFailed(staleSec: Long, lastLat: Double?, lastLon: Double?) {
        if (!hasPermission()) return
        val title = context.getString(R.string.kismet_gps_failed_title)
        val body = if (lastLat != null && lastLon != null) {
            context.getString(R.string.kismet_gps_failed_body, staleSec, lastLat, lastLon)
        } else {
            context.getString(R.string.kismet_gps_stale, staleSec.toInt())
        }
        val n = NotificationCompat.Builder(context, CHANNEL_SYSTEM_ID)
            .setSmallIcon(R.drawable.ic_wifi)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIF_ID_KISMET_GPS, n) }
    }

    /** Clear an outstanding Kismet-GPS-failed notification on recovery. */
    fun clearKismetGpsFailed() {
        runCatching { manager.cancel(NOTIF_ID_KISMET_GPS) }
    }

    private fun hasPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val CHANNEL_ID = "ap_alerts"
        private const val CHANNEL_SYSTEM_ID = "system_alerts"
        private const val RATE_LIMIT_MS = 60_000L
        private const val NOTIF_ID_KISMET_GPS = 9001
    }
}
