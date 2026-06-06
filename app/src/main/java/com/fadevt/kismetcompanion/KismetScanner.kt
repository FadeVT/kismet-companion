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
    private val captureModeProvider: () -> CaptureMode = { CaptureMode.Logging },
) {

    /**
     * Logging  — write observations + networks + route to the local DB. Default.
     * Passive  — poll Kismet for the live tick counters and visible-device list,
     *            but write nothing to the DB. The phone becomes a glass dashboard
     *            for the rig with no duplicate capture stream of its own. No
     *            session row is created in this mode and `sessionId` stays null.
     */
    enum class CaptureMode { Logging, Passive }

    data class PollConfig(val intervalMs: Long, val windowSeconds: Int) {
        companion object {
            val DEFAULT = PollConfig(intervalMs = 200L, windowSeconds = 10)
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
        val mode = captureModeProvider()

        startJob = scope.launch {
            // Defer session creation until Kismet actually answers. Without
            // this gate every app launch leaves a session row in the DB even
            // if Kismet was never reachable for the entire run, which clutters
            // the Routes list with empty entries.
            DevLog.event("session_pending", "host" to endpoint.host, "mode" to mode.name)
            client.status.first { it is KismetStatus.Connected }

            val sid: Long? = if (mode == CaptureMode.Logging) {
                val s = sessions.start(endpoint.host)
                _sessionId.value = s
                DevLog.event("session_start", "session" to s, "host" to endpoint.host, "mode" to "logging")
                launch { recordRoute(s) }
                s
            } else {
                DevLog.event("session_start", "session" to "passive", "host" to endpoint.host, "mode" to "passive")
                null
            }
            pollLoop(endpoint, sid, mode)
        }
    }

    /**
     * Pick a location source for this observation, with cross-validation.
     *
     * Phone GPS is preferred when its last fix is fresh — `phone.time` is the
     * GPS-reported timestamp of the fix, so checking `now - phone.time` tells
     * us whether the phone is still actively tracking or has gone stale (a
     * dropped flow leaves the StateFlow value pinned to the last fix
     * indefinitely).
     *
     * Kismet GPS is the *fallback* when the phone is stale (tunnel, indoor,
     * dropout) — but only if Kismet's coordinates have actually moved within
     * the last [KISMET_MOVE_FRESH_MS]. A stuck Kismet fix is worse than no
     * fix at all (it pins every observation to the same lat/lon), so we
     * disqualify it explicitly. The 2026-04-26 road test exposed exactly this
     * mode: Kismet REST kept returning `fix=3` with fresh `time_sec` while
     * the underlying u-blox was emitting locked coordinates from a marginal
     * 3-sat solution.
     *
     * If neither source qualifies, return null — observations get recorded
     * with no location field, which is preferable to stamping with stale data.
     */
    private fun bestLocation(): Pair<android.location.Location?, String> {
        val now = System.currentTimeMillis()
        val phone = locationHelper.location.value
        val phoneAgeMs = if (phone == null) Long.MAX_VALUE else now - phone.time
        if (phone != null && phoneAgeMs in 0..PHONE_FRESH_MS) {
            return phone to "phone"
        }

        val snap = client.gps.value
        val kismetMoveAge = client.kismetMoveAgeMs.value
        val kismetUsable = snap.fix >= 2 &&
                           snap.lat != null && snap.lon != null &&
                           kismetMoveAge in 0..KISMET_MOVE_FRESH_MS
        if (kismetUsable) {
            val loc = android.location.Location("kismet").apply {
                latitude = snap.lat!!
                longitude = snap.lon!!
                time = now
            }
            return loc to "kismet"
        }

        return null to "none"
    }

    /**
     * Track location as a breadcrumb trail. Dedup with a simple movement-or-
     * time threshold so we're not writing a row every poll when stationary,
     * but also not missing slow urban creeps.
     *
     * Source is whichever bestLocation() picks — phone preferred when fresh,
     * Kismet only as a fallback when its coords are actively moving. We tick
     * on the phone GPS flow as a heartbeat (~1 Hz) and resample bestLocation()
     * each tick.
     *
     * Only records while the Kismet client is in the Connected state — if we
     * can't hear from Kismet, we're not capturing, so the route shouldn't
     * accrue either. On disconnect we reset the baseline so reconnecting
     * doesn't draw a straight line across the gap.
     */
    private suspend fun recordRoute(sessionId: Long) {
        var last: android.location.Location? = null
        locationHelper.location.collect { _ ->
            if (client.status.value !is KismetStatus.Connected) {
                if (last != null) {
                    DevLog.event("route_skip", "reason" to "not_connected", "session" to sessionId)
                }
                last = null
                return@collect
            }
            val (loc, source) = bestLocation()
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
                    "gps_source" to source,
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
                "gps_source" to source,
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

    private suspend fun pollLoop(endpoint: KismetEndpoint, sessionId: Long?, mode: CaptureMode) {
        while (coroutineContext.isActive) {
            val cfg = pollConfigProvider()
            val tickStartMs = System.currentTimeMillis()
            runCatching {
                val apsResult = client.fetchApsInRange(endpoint, windowSeconds = cfg.windowSeconds)
                val clientsResult = client.fetchClientsInRange(endpoint, windowSeconds = cfg.windowSeconds)
                val fetchMs = System.currentTimeMillis() - tickStartMs
                val index = filters.snapshot()

                val keptAps = apsResult.devices.filterNot { ap ->
                    val ssid = ap.ssid.takeIf { it.isNotBlank() && it != "<hidden>" }
                    if (index.isAlerted(ap.bssid, ssid)) onAlert(ap)
                    index.isBlocked(ap.bssid, ssid)
                }
                val keptClients = clientsResult.devices.filterNot { c ->
                    val ssid = c.ssid.takeIf { it.isNotBlank() && it != "<hidden>" }
                    index.isBlocked(c.bssid, ssid)
                }

                _lastTick.value = ScanTick(
                    visibleAps = keptAps.size,
                    visibleClients = keptClients.size,
                    atElapsedMs = android.os.SystemClock.elapsedRealtime(),
                )

                val (loc, locSource) = bestLocation()
                if (mode == CaptureMode.Logging && sessionId != null) {
                    if (keptAps.isNotEmpty()) {
                        networks.recordBatch(
                            sessionId = sessionId,
                            sourceServer = endpoint.host,
                            aps = keptAps,
                            phoneLocation = loc,
                            type = "ap",
                        )
                    }
                    if (keptClients.isNotEmpty()) {
                        networks.recordBatch(
                            sessionId = sessionId,
                            sourceServer = endpoint.host,
                            aps = keptClients,
                            phoneLocation = loc,
                            type = "client",
                        )
                    }
                }
                DevLog.event(
                    "scanner_tick",
                    "mode" to mode.name,
                    "session" to (sessionId ?: -1L),
                    "aps_raw" to apsResult.rawCount,
                    "aps_kept" to keptAps.size,
                    "clients_raw" to clientsResult.rawCount,
                    "clients_kept" to keptClients.size,
                    "ap_view" to apsResult.view,
                    "ap_bytes" to apsResult.bodyBytes,
                    "client_bytes" to clientsResult.bodyBytes,
                    "ap_http" to apsResult.httpCode,
                    "fetch_ms" to fetchMs,
                    "window_s" to cfg.windowSeconds,
                    "interval_ms" to cfg.intervalMs,
                    "gps_lat" to (loc?.latitude ?: "null"),
                    "gps_lon" to (loc?.longitude ?: "null"),
                    "gps_age_ms" to (if (loc == null) -1L else System.currentTimeMillis() - loc.time),
                    "gps_source" to locSource,
                )
            }.onFailure {
                Log.w(TAG, "scanner poll failed: ${it.message}")
                DevLog.event(
                    "scanner_tick_fail",
                    "mode" to mode.name,
                    "session" to (sessionId ?: -1L),
                    "error" to (it.message ?: it.javaClass.simpleName),
                )
            }
            delay(cfg.intervalMs)
        }
    }

    companion object {
        private const val TAG = "KismetScanner"
        // Phone fix considered fresh if its GPS-stamped time is within this
        // window. 15s clears typical highway-speed GPS update cadence (1 Hz)
        // while still rejecting a fix that hasn't refreshed in a tunnel.
        private const val PHONE_FRESH_MS = 15_000L
        // Kismet GPS considered fresh if its lat/lon has shifted >5m within
        // this window (per KismetClient's move tracker). Same 15s window —
        // matches phone freshness so we treat both sources symmetrically.
        private const val KISMET_MOVE_FRESH_MS = 15_000L
    }
}
