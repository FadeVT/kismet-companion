package com.fadevt.kismetcompanion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.fadevt.kismetcompanion.databinding.FragmentDashboardBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.text.NumberFormat
import kotlin.coroutines.coroutineContext

@Suppress("OPT_IN_USAGE")
class DashboardFragment : Fragment() {

    private var _binding: FragmentDashboardBinding? = null
    private val binding get() = _binding!!

    private val integerFmt: NumberFormat = NumberFormat.getIntegerInstance()

    private var lastPacketsTotal: Long = -1
    private var lastPacketsAtMs: Long = 0

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentDashboardBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val host = requireActivity() as MainActivity
        val app = requireActivity().application as KismetCompanionApp

        // Tap the Kismet pill to force a fresh connect attempt — useful when
        // you've just hopped onto warpig's WiFi and don't want to wait for
        // the 3-second retry cadence.
        binding.kismetGpsPill.setOnClickListener {
            DevLog.event("manual_reconnect_tapped")
            app.forceRestartScanning()
            android.widget.Toast.makeText(
                requireContext(),
                "Reconnecting to Kismet…",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    host.kismetClient.counts.collect { counts ->
                        updatePacketRate(counts)
                    }
                }
                launch {
                    // Run Total = distinct BSSIDs observed in the current app session.
                    // Previously this read Kismet's server-side cumulative device count,
                    // which persisted across our app restarts (Kismet keeps running).
                    host.scanner.sessionId
                        .flatMapLatest { sid ->
                            if (sid == null) flowOf(0)
                            else app.networkRepo.observeDistinctBssidInSession(sid)
                        }
                        .collect { binding.runTotal.text = integerFmt.format(it) }
                }
                launch {
                    host.locationHelper.location.collect { loc ->
                        if (loc == null) {
                            binding.gpsText.text = getString(R.string.gps_no_fix)
                            binding.gpsPill.text = getString(R.string.phone_pill_fail)
                            binding.gpsPill.backgroundTintList = tint(R.color.status_error)
                        } else {
                            binding.gpsText.text = getString(R.string.gps_fix, loc.latitude, loc.longitude)
                            binding.gpsPill.text = getString(R.string.phone_pill_ok)
                            binding.gpsPill.backgroundTintList = tint(R.color.status_ok)
                        }
                    }
                }
                launch {
                    // "New APs" = newly seen this session AND not in the user's
                    // WiGLE-discovered set. "New to WiGLE globally" across devices.
                    host.scanner.sessionId
                        .flatMapLatest { sid ->
                            if (sid == null) flowOf(0)
                            else {
                                val startedAt = app.database.sessionDao().byId(sid)?.startedAt
                                if (startedAt == null) flowOf(0)
                                else app.networkRepo.observeNewToWigleCountSinceByType(startedAt, "ap")
                            }
                        }
                        .collect { binding.newTotal.text = it.toString() }
                }
                launch {
                    host.scanner.lastTick.collect { tick ->
                        binding.statVisibleNets.text = integerFmt.format(tick.visibleAps)
                        binding.statVisibleClients.text = integerFmt.format(tick.visibleClients)
                    }
                }
                launch {
                    // "Nets since upload" — distinct BSSIDs in observations
                    // past the current upload marker. Re-emits whenever the
                    // marker pref changes so the count drops to 0 right after
                    // a successful upload without needing to re-enter the tab.
                    val prefs = androidx.preference.PreferenceManager
                        .getDefaultSharedPreferences(requireContext())
                    val markerFlow = kotlinx.coroutines.flow.callbackFlow {
                        trySend(prefs.getLong("pref_wigle_upload_marker", 0L))
                        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
                            if (key == "pref_wigle_upload_marker") {
                                trySend(p.getLong("pref_wigle_upload_marker", 0L))
                            }
                        }
                        prefs.registerOnSharedPreferenceChangeListener(listener)
                        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
                    }
                    markerFlow
                        .flatMapLatest { marker -> app.networkRepo.observeDistinctBssidSinceId(marker) }
                        .collect { binding.statNetsSinceUpload.text = integerFmt.format(it) }
                }
                launch {
                    app.networkRepo.observeCountByType("client").collect {
                        binding.statDbClients.text = integerFmt.format(it)
                    }
                }
                launch { tickRunDuration(app, host) }
                launch { tickDistance(app, host) }
                launch { tickDbSize(app) }
                launch { tickKismetGps(app, host) }
            }
        }
    }

    private enum class KismetGpsHealth { Idle, Ok, Warning, Failed }

    private var lastKismetGpsHealth: KismetGpsHealth = KismetGpsHealth.Idle

    /**
     * Last point at which Kismet's reported position changed by more than
     * MOVE_THRESHOLD_M. We compare new samples against this baseline instead
     * of treating every poll as "movement" — Kismet's REST API will happily
     * stream the same lat/lon for hours while bumping `time_sec`, so the only
     * meaningful liveness signal is whether the coordinates themselves have
     * changed. We also snapshot where the *phone* was when the baseline was
     * set so we can tell if the phone has driven away from a stuck Kismet.
     */
    private data class KismetTrack(
        val lat: Double,
        val lon: Double,
        val recordedAtMs: Long,
        val phoneAtRecord: android.location.Location?,
    )

    private var kismetTrack: KismetTrack? = null

    companion object {
        // Anything inside this radius is considered "no movement". Tuned to
        // swallow normal GPS jitter while still catching a stuck module that
        // emits the same fix repeatedly.
        private const val MOVE_THRESHOLD_M = 5f

        // Phone-vs-Kismet divergence thresholds. Tuned for highway-speed
        // wardriving — at 60 mph, 100m clears in under 4s, so a Kismet fix
        // that hasn't budged for 30s while the phone moved 100m is a clear
        // failure (this is exactly the 2026-04-26 home-coords-locked case).
        private const val DIVERGENT_PHONE_MOVED_M = 100f
        private const val DIVERGENT_KISMET_STUCK_SEC = 30L

        // Lower bar for warning: a moderately stuck Kismet with phone slowly
        // moving (cruising side streets) — yellow, not red.
        private const val WARNING_PHONE_MOVED_M = 50f
        private const val WARNING_KISMET_STUCK_SEC = 15L
    }

    /**
     * Watch the Kismet client's GPS snapshot + phone location. Drive the second
     * dashboard pill (Kismet) and fire a high-priority notification on the
     * transition into Failed.
     *
     * Failure is defined by *coordinate divergence*: Kismet's reported position
     * hasn't moved while the phone has driven away. Time-based staleness alone
     * isn't enough — Kismet returns fresh `time_sec` even when stuck — so we
     * have to compare actual coordinates and cross-check against phone movement
     * to avoid false alarms when both are legitimately stationary.
     */
    private suspend fun tickKismetGps(app: KismetCompanionApp, host: MainActivity) {
        while (coroutineContext.isActive) {
            val snap = host.kismetClient.gps.value
            val phone = host.locationHelper.location.value
            val connected = host.kismetClient.status.value is KismetStatus.Connected
            val now = System.currentTimeMillis()

            val (health, stuckSec, phoneMovedM) =
                computeKismetHealth(snap, phone, connected, now)
            applyKismetPill(health, snap, stuckSec, phoneMovedM)

            if (health == KismetGpsHealth.Failed && lastKismetGpsHealth != KismetGpsHealth.Failed) {
                app.alertNotifier.notifyKismetGpsFailed(
                    stuckSec.coerceAtMost(99_999),
                    snap.lat,
                    snap.lon,
                )
                DevLog.event(
                    "kismet_gps_failed",
                    "stuck_sec" to stuckSec,
                    "phone_moved_m" to phoneMovedM,
                    "fix" to snap.fix,
                    "last_lat" to (snap.lat ?: "null"),
                    "last_lon" to (snap.lon ?: "null"),
                )
            } else if (health == KismetGpsHealth.Ok && lastKismetGpsHealth == KismetGpsHealth.Failed) {
                app.alertNotifier.clearKismetGpsFailed()
                DevLog.event("kismet_gps_recovered", "stuck_sec" to stuckSec)
            }
            lastKismetGpsHealth = health

            delay(1_000)
        }
    }

    /**
     * Returns (health, kismetStuckSec, phoneMovedSinceM).
     *
     * Mutates [kismetTrack] in place: when we see Kismet's coordinates jump
     * more than MOVE_THRESHOLD_M, we treat that as legitimate motion and reset
     * the baseline (along with the phone position at that moment, so the
     * divergence delta is always relative to the last known-good Kismet fix).
     */
    private fun computeKismetHealth(
        snap: KismetGpsSnapshot,
        phone: android.location.Location?,
        connected: Boolean,
        now: Long,
    ): Triple<KismetGpsHealth, Long, Float> {
        if (!connected || snap.sampledAtMs == 0L) {
            kismetTrack = null
            return Triple(KismetGpsHealth.Idle, 0L, 0f)
        }
        val kLat = snap.lat
        val kLon = snap.lon
        if (kLat == null || kLon == null) {
            return Triple(KismetGpsHealth.Idle, 0L, 0f)
        }

        val tracked = kismetTrack
        if (tracked == null) {
            kismetTrack = KismetTrack(kLat, kLon, now, phone)
            val initial = if (snap.fix >= 2) KismetGpsHealth.Ok else KismetGpsHealth.Warning
            return Triple(initial, 0L, 0f)
        }

        val results = FloatArray(1)
        android.location.Location.distanceBetween(
            tracked.lat, tracked.lon, kLat, kLon, results,
        )
        val kismetMovedM = results[0]
        if (kismetMovedM > MOVE_THRESHOLD_M) {
            kismetTrack = KismetTrack(kLat, kLon, now, phone)
            val state = if (snap.fix >= 2) KismetGpsHealth.Ok else KismetGpsHealth.Warning
            return Triple(state, 0L, 0f)
        }

        val stuckSec = (now - tracked.recordedAtMs) / 1000
        val phoneMovedM = if (phone != null && tracked.phoneAtRecord != null) {
            phone.distanceTo(tracked.phoneAtRecord)
        } else 0f

        val health = when {
            stuckSec >= DIVERGENT_KISMET_STUCK_SEC && phoneMovedM > DIVERGENT_PHONE_MOVED_M ->
                KismetGpsHealth.Failed
            stuckSec >= WARNING_KISMET_STUCK_SEC && phoneMovedM > WARNING_PHONE_MOVED_M ->
                KismetGpsHealth.Warning
            snap.fix < 2 ->
                KismetGpsHealth.Warning
            else ->
                KismetGpsHealth.Ok
        }
        return Triple(health, stuckSec, phoneMovedM)
    }

    private fun applyKismetPill(
        health: KismetGpsHealth,
        snap: KismetGpsSnapshot,
        stuckSec: Long,
        phoneMovedM: Float,
    ) {
        val (textRes, colorRes) = when (health) {
            KismetGpsHealth.Idle    -> R.string.kismet_pill_idle to R.color.status_neutral
            KismetGpsHealth.Ok      -> R.string.kismet_pill_ok   to R.color.status_ok
            KismetGpsHealth.Warning -> R.string.kismet_pill_warn to R.color.status_warning
            KismetGpsHealth.Failed  -> R.string.kismet_pill_fail to R.color.status_error
        }
        binding.kismetGpsPill.text = getString(textRes)
        binding.kismetGpsPill.backgroundTintList = tint(colorRes)

        binding.kismetGpsText.text = when {
            health == KismetGpsHealth.Idle ->
                getString(R.string.kismet_gps_no_data)
            health == KismetGpsHealth.Failed ->
                getString(R.string.kismet_gps_drift, stuckSec.toInt(), phoneMovedM)
            health == KismetGpsHealth.Warning && phoneMovedM > WARNING_PHONE_MOVED_M ->
                getString(R.string.kismet_gps_drift, stuckSec.toInt(), phoneMovedM)
            health == KismetGpsHealth.Warning ->
                getString(R.string.kismet_gps_stale, stuckSec.toInt())
            snap.lat != null && snap.lon != null ->
                getString(R.string.kismet_gps_fix, snap.lat, snap.lon)
            else ->
                getString(R.string.kismet_gps_no_data)
        }
    }

    private suspend fun tickDbSize(app: KismetCompanionApp) {
        // Capture-side bytes only — sum pgsize across observations,
        // route_points, sessions, networks, wigle_uploads, and their indexes.
        // Excludes the wigle_discovered cache (read-only, doesn't grow during
        // scanning) so the number is the metric Arkasha was warning about:
        // how much capture data is sitting in the DB right now.
        while (coroutineContext.isActive) {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    app.database.openHelper.readableDatabase.query(
                        """
                        SELECT IFNULL(SUM(pgsize), 0) FROM dbstat
                        WHERE name IN
                              ('observations','route_points','sessions',
                               'networks','wigle_uploads')
                           OR name LIKE 'index_observations_%'
                           OR name LIKE 'index_route_points_%'
                           OR name LIKE 'index_networks_%'
                           OR name LIKE 'sqlite_autoindex_networks_%'
                        """.trimIndent()
                    ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
                }.getOrDefault(0L)
            }
            binding.statDbSize.text = formatMb(bytes)
            delay(5_000)
        }
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes / 1024.0 / 1024.0
        return "%.1f MB".format(mb)
    }

    private suspend fun tickDistance(app: KismetCompanionApp, host: MainActivity) {
        while (coroutineContext.isActive) {
            val sid = host.scanner.sessionId.value
            val text = if (sid == null) "—" else withContext(Dispatchers.IO) {
                val points = app.database.routePointDao().forSession(sid)
                GeoDistance.formatDistanceImperial(GeoDistance.trackLengthMeters(points))
            }
            binding.statDistance.text = text
            delay(5_000)
        }
    }

    private suspend fun tickRunDuration(app: KismetCompanionApp, host: MainActivity) {
        while (coroutineContext.isActive) {
            val sid = host.scanner.sessionId.value
            val startedAt = if (sid != null) app.database.sessionDao().byId(sid)?.startedAt else null
            binding.statRunDuration.text = if (startedAt == null) "—" else {
                val secs = System.currentTimeMillis() / 1000 - startedAt
                "%d:%02d:%02d".format(secs / 3600, (secs % 3600) / 60, secs % 60)
            }
            delay(1_000)
        }
    }

    private fun updatePacketRate(counts: KismetCounts) {
        val total = counts.packetsTotal
        val atMs = counts.sampledAtMs
        if (atMs == 0L) return
        if (lastPacketsTotal >= 0 && atMs > lastPacketsAtMs) {
            val elapsedSec = (atMs - lastPacketsAtMs) / 1000.0
            if (elapsedSec > 0) {
                val rate = ((total - lastPacketsTotal) / elapsedSec).coerceAtLeast(0.0)
                binding.statPacketsPerSec.text = integerFmt.format(rate.toInt())
            }
        }
        lastPacketsTotal = total
        lastPacketsAtMs = atMs
    }

    private fun tint(colorRes: Int) = android.content.res.ColorStateList.valueOf(
        ContextCompat.getColor(requireContext(), colorRes)
    )

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
