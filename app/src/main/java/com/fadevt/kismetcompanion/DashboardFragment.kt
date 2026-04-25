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
                            binding.gpsPill.text = getString(R.string.gps_pill_fail)
                            binding.gpsPill.backgroundTintList = tint(R.color.status_error)
                        } else {
                            binding.gpsText.text = getString(R.string.gps_fix, loc.latitude, loc.longitude)
                            binding.gpsPill.text = getString(R.string.gps_pill_ok)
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
            }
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
