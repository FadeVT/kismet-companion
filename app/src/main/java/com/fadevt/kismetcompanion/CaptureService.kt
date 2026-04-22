package com.fadevt.kismetcompanion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Foreground service that keeps the capture stack alive when the app is
 * backgrounded or the screen is off. The scanner + Kismet client are owned by
 * the Application so they already survive activity destruction — this service
 * exists so Android doesn't suspend FusedLocationProvider callbacks during
 * doze, and so the user gets a persistent notification they can tap back into.
 */
class CaptureService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_radio)
            .setContentTitle(getString(R.string.capture_notif_title))
            .setContentText(getString(R.string.capture_notif_text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }

        // Partial wake lock: the foreground service signals "don't kill me,"
        // but the CPU can still suspend under doze. A partial wake lock keeps
        // it ticking so coroutines + GPS callbacks actually run.
        if (wakeLock == null) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "kismet_companion:capture",
            ).also { it.setReferenceCounted(false) }
        }
        if (wakeLock?.isHeld != true) {
            wakeLock?.acquire()
            DevLog.event("wake_lock", "action" to "acquire", "held" to (wakeLock?.isHeld ?: false))
        }

        // Location request owned by the service: binding it to the
        // foreground-service-location lifecycle is what Android actually honors
        // for doze-exemption. Activity-owned requests get throttled when the
        // activity backgrounds.
        val app = application as KismetCompanionApp
        app.locationHelper.start()
        app.startScanningIfConfigured()
        DevLog.event("service", "event" to "start_command", "wake_lock_held" to (wakeLock?.isHeld ?: false))

        return START_STICKY
    }

    override fun onDestroy() {
        (application as KismetCompanionApp).locationHelper.stop()
        wakeLock?.takeIf { it.isHeld }?.release()
        DevLog.event("wake_lock", "action" to "release")
        DevLog.event("service", "event" to "destroy")
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "capture_channel"
        const val NOTIF_ID = 42

        fun start(ctx: Context) {
            val intent = Intent(ctx, CaptureService::class.java)
            ContextCompat.startForegroundService(ctx, intent)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, CaptureService::class.java))
        }

        fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                ctx.getString(R.string.capture_notif_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = ctx.getString(R.string.capture_notif_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }
}
