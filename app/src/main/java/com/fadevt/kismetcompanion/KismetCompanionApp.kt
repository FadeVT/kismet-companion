package com.fadevt.kismetcompanion

import android.app.Application
import androidx.preference.PreferenceManager
import com.fadevt.kismetcompanion.data.FilterRepository
import com.fadevt.kismetcompanion.data.KismetServerRepository
import com.fadevt.kismetcompanion.data.NetworkRepository
import com.fadevt.kismetcompanion.data.SessionRepository
import com.fadevt.kismetcompanion.db.AppDatabase
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration

class KismetCompanionApp : Application() {

    val database by lazy { AppDatabase.get(this) }
    val sessionRepo by lazy { SessionRepository(database) }
    val networkRepo by lazy { NetworkRepository(database) }
    val filterRepo by lazy { FilterRepository(database) }
    val serverRepo by lazy { KismetServerRepository(database) }

    // Long-lived scanning stack — lives for the whole process, not the Activity.
    // Swiping away and returning no longer restarts the session.
    val kismetClient by lazy { KismetClient() }
    val locationHelper by lazy { LocationHelper(this) }
    val alertNotifier by lazy { AlertNotifier(this) }
    val scanner by lazy {
        KismetScanner(
            client = kismetClient,
            sessions = sessionRepo,
            networks = networkRepo,
            filters = filterRepo,
            locationHelper = locationHelper,
            onAlert = alertNotifier::notify,
            pollConfigProvider = ::currentPollConfig,
            captureModeProvider = ::currentCaptureMode,
        )
    }

    private fun currentPollConfig(): KismetScanner.PollConfig {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val hz = prefs.getString("pref_poll_rate_hz", "5")?.toIntOrNull()?.coerceIn(1, 10) ?: 5
        val intervalMs = 1000L / hz
        // 10s window gives every visible device ~50 polls of overlap at 5 Hz —
        // dramatically reduces miss rate from short-window classification lag in
        // Kismet's REST view (highway-speed flybys with 1-2 packets per AP). The
        // tradeoff is a bigger response per poll and more redundant observation
        // rows in the DB; both are acceptable on the hardware in play.
        return KismetScanner.PollConfig(intervalMs = intervalMs, windowSeconds = 10)
    }

    private fun currentCaptureMode(): KismetScanner.CaptureMode {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        return when (prefs.getString("pref_capture_mode", "logging")) {
            "passive" -> KismetScanner.CaptureMode.Passive
            else -> KismetScanner.CaptureMode.Logging
        }
    }

    private var currentEndpoint: KismetEndpoint? = null

    override fun onCreate() {
        super.onCreate()
        DevLog.init(this)
        ThemeApplier.applyFromPrefs(this)
        val osmPrefs = PreferenceManager.getDefaultSharedPreferences(this)
        Configuration.getInstance().apply {
            load(this@KismetCompanionApp, osmPrefs)
            userAgentValue = packageName
        }
        startHeartbeat()
        startScanningIfConfigured()
    }

    /**
     * Fires a periodic status line to the dev log so there's ground-truth
     * evidence of liveness even when nothing else is happening. Values pull
     * from the currently running scanner / client / location helper.
     */
    private fun startHeartbeat() {
        kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            while (true) {
                val nowMs = System.currentTimeMillis()
                val loc = locationHelper.location.value
                val gpsAgeMs = if (loc == null) -1L else nowMs - loc.time
                val tick = scanner.lastTick.value
                val tickAgeMs = if (tick.atElapsedMs == 0L) -1L
                    else android.os.SystemClock.elapsedRealtime() - tick.atElapsedMs
                val status = when (kismetClient.status.value) {
                    is KismetStatus.Connected -> "connected"
                    is KismetStatus.Connecting -> "connecting"
                    is KismetStatus.Disconnected -> "disconnected"
                    is KismetStatus.Error -> "error"
                }
                DevLog.event(
                    "heartbeat",
                    "kismet_status" to status,
                    "session" to (scanner.sessionId.value ?: -1L),
                    "gps_age_ms" to gpsAgeMs,
                    "gps_lat" to (loc?.latitude ?: "null"),
                    "gps_lon" to (loc?.longitude ?: "null"),
                    "gps_acc_m" to (loc?.takeIf { it.hasAccuracy() }?.accuracy ?: "null"),
                    "gps_speed_mps" to (loc?.takeIf { it.hasSpeed() }?.speed ?: "null"),
                    "visible_aps" to tick.visibleAps,
                    "visible_clients" to tick.visibleClients,
                    "tick_age_ms" to tickAgeMs,
                )
                kotlinx.coroutines.delay(10_000)
            }
        }
    }

    /**
     * Idempotent: start or restart the scanner only if the endpoint actually
     * changed, so config changes and returning from Settings don't churn
     * sessions. Call this from MainActivity.onStart.
     */
    fun startScanningIfConfigured() {
        val endpoint = KismetSettings.load(this)
        DevLog.event(
            "scanning_check",
            "host" to endpoint.host,
            "port" to endpoint.port,
            "tls" to endpoint.useTls,
            "key_len" to endpoint.apiKey.length,
            "configured" to endpoint.isConfigured,
            "same_as_last" to (endpoint == currentEndpoint),
        )
        if (!endpoint.isConfigured) {
            DevLog.event("scanning_skip", "reason" to "endpoint_not_configured")
            return
        }
        if (endpoint == currentEndpoint) {
            DevLog.event("scanning_skip", "reason" to "endpoint_unchanged")
            return
        }
        currentEndpoint = endpoint
        DevLog.event(
            "scanning_start",
            "host" to endpoint.host,
            "port" to endpoint.port,
            "tls" to endpoint.useTls,
        )
        kismetClient.connect(endpoint)
        scanner.start(endpoint)
    }

    /**
     * Force a fresh scanner session regardless of endpoint equality — used
     * after the capture DB is wiped so a new session row is created.
     */
    fun forceRestartScanning() {
        DevLog.event("scanning_force_restart")
        currentEndpoint = null
        startScanningIfConfigured()
    }
}
