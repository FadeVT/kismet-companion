package com.fadevt.kismetcompanion

import android.util.Log
import com.fadevt.kismetcompanion.data.FilterRepository
import com.fadevt.kismetcompanion.data.NetworkRepository
import com.fadevt.kismetcompanion.data.SessionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Owns the active scan session and the periodic poll that feeds the local DB.
 *
 * Each tick: ask Kismet for APs heard in the last [WINDOW_SECONDS] seconds,
 * snapshot the phone's current location, and let the repository persist the
 * pair. Phone GPS is the sole location authority — Kismet's GPS is ignored.
 */
class KismetScanner(
    private val client: KismetClient,
    private val sessions: SessionRepository,
    private val networks: NetworkRepository,
    private val filters: FilterRepository,
    private val locationHelper: LocationHelper,
    private val onAlert: (KismetAp) -> Unit = {},
    private val pollConfigProvider: () -> PollConfig = { PollConfig.DEFAULT },
) {

    data class PollConfig(val intervalMs: Long, val windowSeconds: Int) {
        companion object {
            val DEFAULT = PollConfig(intervalMs = 200L, windowSeconds = 2)
        }
    }
    private val _sessionId = MutableStateFlow<Long?>(null)
    val sessionId: StateFlow<Long?> = _sessionId.asStateFlow()

    private val _lastTick = MutableStateFlow(ScanTick(0, 0, 0L))
    val lastTick: StateFlow<ScanTick> = _lastTick.asStateFlow()

    data class ScanTick(val visibleAps: Int, val visibleClients: Int, val atElapsedMs: Long)

    private var scope: CoroutineScope? = null
    private var startJob: Job? = null

    fun start(endpoint: KismetEndpoint) {
        stop()
        if (!endpoint.isConfigured) return

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        this.scope = scope

        startJob = scope.launch {
            // Defer session creation until Kismet actually answers. Without
            // this gate every app launch leaves a session row in the DB even
            // if Kismet was never reachable for the entire run, which clutters
            // the Routes list with empty entries.
            DevLog.event("session_pending", "host" to endpoint.host)
            client.status.first { it is KismetStatus.Connected }

            val sid = sessions.start(endpoint.host)
            _sessionId.value = sid
            DevLog.event("session_start", "session" to sid, "host" to endpoint.host)
            launch { recordRoute(sid) }
            pollLoop(endpoint, sid)
        }
    }

    /**
     * Track the phone's GPS as a breadcrumb trail. Dedup with a simple
     * movement-or-time threshold so we're not writing a row every 500 ms
     * when stationary, but also not missing slow urban creeps.
     *
     * Only records while the Kismet client is in the Connected state — if
     * we're not hearing from Kismet, we're not actually capturing, so the
     * route shouldn't accrue either. On disconnect we reset the baseline so
     * reconnecting doesn't draw a straight line across the gap.
     */
    private suspend fun recordRoute(sessionId: Long) {
        var last: android.location.Location? = null
        locationHelper.location.collect { loc ->
            if (client.status.value !is KismetStatus.Connected) {
                if (last != null) {
                    DevLog.event("route_skip", "reason" to "not_connected", "session" to sessionId)
                }
                last = null
                return@collect
            }
            if (loc == null) return@collect
            val l = last
            val movedMeters = l?.distanceTo(loc) ?: 0f
            val ageMs = l?.let { loc.time - it.time } ?: 0L
            val movedEnough = when {
                l == null -> true
                l.distanceTo(loc) > 2f -> true
                loc.time - l.time > 3_000 -> true
                else -> false
            }
            if (!movedEnough) {
                DevLog.event(
                    "route_skip",
                    "reason" to "not_moved",
                    "session" to sessionId,
                    "moved_m" to movedMeters,
                    "age_ms" to ageMs,
                )
                return@collect
            }
            runCatching { networks.recordRoutePoint(sessionId, loc) }
            DevLog.event(
                "route_point",
                "session" to sessionId,
                "lat" to loc.latitude,
                "lon" to loc.longitude,
                "moved_m" to movedMeters,
                "age_ms" to ageMs,
                "acc_m" to (if (loc.hasAccuracy()) loc.accuracy else "null"),
                "speed_mps" to (if (loc.hasSpeed()) loc.speed else "null"),
            )
            last = loc
        }
    }

    fun stop() {
        val sid = _sessionId.value
        val activeScope = scope
        scope = null
        _sessionId.value = null
        startJob = null

        if (sid != null) {
            runBlocking {
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { sessions.end(sid) }
                }
            }
            DevLog.event("session_end", "session" to sid)
        }
        activeScope?.cancel()
    }

    private suspend fun pollLoop(endpoint: KismetEndpoint, sessionId: Long) {
        while (coroutineContext.isActive) {
            val cfg = pollConfigProvider()
            val tickStartMs = System.currentTimeMillis()
            runCatching {
                val rawAps = client.fetchApsInRange(endpoint, windowSeconds = cfg.windowSeconds)
                val rawClients = client.fetchClientsInRange(endpoint, windowSeconds = cfg.windowSeconds)
                val fetchMs = System.currentTimeMillis() - tickStartMs
                val index = filters.snapshot()

                val keptAps = rawAps.filterNot { ap ->
                    val ssid = ap.ssid.takeIf { it.isNotBlank() && it != "<hidden>" }
                    if (index.isAlerted(ap.bssid, ssid)) onAlert(ap)
                    index.isBlocked(ap.bssid, ssid)
                }
                val keptClients = rawClients.filterNot { c ->
                    val ssid = c.ssid.takeIf { it.isNotBlank() && it != "<hidden>" }
                    index.isBlocked(c.bssid, ssid)
                }

                _lastTick.value = ScanTick(
                    visibleAps = keptAps.size,
                    visibleClients = keptClients.size,
                    atElapsedMs = android.os.SystemClock.elapsedRealtime(),
                )

                val phoneLoc = locationHelper.location.value
                if (keptAps.isNotEmpty()) {
                    networks.recordBatch(
                        sessionId = sessionId,
                        sourceServer = endpoint.host,
                        aps = keptAps,
                        phoneLocation = phoneLoc,
                        type = "ap",
                    )
                }
                if (keptClients.isNotEmpty()) {
                    networks.recordBatch(
                        sessionId = sessionId,
                        sourceServer = endpoint.host,
                        aps = keptClients,
                        phoneLocation = phoneLoc,
                        type = "client",
                    )
                }
                DevLog.event(
                    "scanner_tick",
                    "session" to sessionId,
                    "aps_raw" to rawAps.size,
                    "aps_kept" to keptAps.size,
                    "clients_raw" to rawClients.size,
                    "clients_kept" to keptClients.size,
                    "fetch_ms" to fetchMs,
                    "interval_ms" to cfg.intervalMs,
                    "gps_lat" to (phoneLoc?.latitude ?: "null"),
                    "gps_lon" to (phoneLoc?.longitude ?: "null"),
                    "gps_age_ms" to (if (phoneLoc == null) -1L else System.currentTimeMillis() - phoneLoc.time),
                )
            }.onFailure {
                Log.w(TAG, "scanner poll failed: ${it.message}")
                DevLog.event(
                    "scanner_tick_fail",
                    "session" to sessionId,
                    "error" to (it.message ?: it.javaClass.simpleName),
                )
            }
            delay(cfg.intervalMs)
        }
    }

    companion object {
        private const val TAG = "KismetScanner"
    }
}
