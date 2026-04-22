package com.fadevt.kismetcompanion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.fadevt.kismetcompanion.data.FilterIndex
import com.fadevt.kismetcompanion.data.FilterKinds
import com.fadevt.kismetcompanion.data.FilterPatternTypes
import com.fadevt.kismetcompanion.data.FilterRepository
import com.fadevt.kismetcompanion.databinding.FragmentMapBinding
import com.fadevt.kismetcompanion.databinding.SheetApDetailBinding
import com.fadevt.kismetcompanion.db.NetworkEntity
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline

@Suppress("OPT_IN_USAGE")
class MapFragment : Fragment() {

    private var _binding: FragmentMapBinding? = null
    private val binding get() = _binding!!

    private var followMe = true
    private val markersByBssid = HashMap<String, Marker>()
    private var routeOverlay: Polyline? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMapBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val map = binding.mapView
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.controller.setZoom(17.0)
        map.controller.setCenter(GeoPoint(0.0, 0.0))

        binding.followFab.setOnClickListener {
            followMe = !followMe
            updateFollowFab()
        }
        updateFollowFab()

        val host = requireActivity() as MainActivity
        val app = requireActivity().application as KismetCompanionApp

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { observeNetworks(app, host) }
                launch { observeLocation(host) }
                launch { observeHeader(app, host) }
            }
        }

        // If we were opened from a Routes-page tap, draw that session's route
        // as a polyline overlay. It sits on top of whatever the live view is
        // already showing; no mode switch, just an extra layer.
        val routeSessionId = arguments?.getLong(ARG_ROUTE_SESSION_ID, -1L)
            ?.takeIf { it > 0L }
        DevLog.event(
            "route_overlay_request",
            "has_args" to (arguments != null),
            "session" to (routeSessionId ?: -1L),
        )
        if (routeSessionId != null) {
            viewLifecycleOwner.lifecycleScope.launch { drawRouteOverlay(app, routeSessionId) }
        }
    }

    private suspend fun drawRouteOverlay(app: KismetCompanionApp, sessionId: Long) {
        val points = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            app.database.routePointDao().forSession(sessionId)
        }
        DevLog.event("route_overlay_points", "session" to sessionId, "count" to points.size)
        if (points.isEmpty()) {
            android.widget.Toast.makeText(
                requireContext(),
                "No route points in session $sessionId",
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return
        }
        val geo = points.map { GeoPoint(it.lat, it.lon) }

        // Remove any previous route overlay.
        routeOverlay?.let { binding.mapView.overlays.remove(it) }

        val line = Polyline(binding.mapView).apply {
            setPoints(geo)
            outlinePaint.style = android.graphics.Paint.Style.STROKE
            outlinePaint.color = androidx.core.content.ContextCompat.getColor(
                requireContext(), R.color.route_track
            )
            outlinePaint.strokeWidth = 12f
        }
        routeOverlay = line
        // Append (drawn on top). Markers get added elsewhere; dots are small
        // enough that they won't visually hide the line underneath in practice.
        binding.mapView.overlays.add(line)

        // Zoom to fit the route, and stop following live GPS so the route stays centered.
        followMe = false
        updateFollowFab()
        val lats = points.map { it.lat }
        val lons = points.map { it.lon }
        val bbox = BoundingBox(lats.max(), lons.max(), lats.min(), lons.min())
        DevLog.event(
            "route_overlay_zoom",
            "session" to sessionId,
            "north" to bbox.latNorth,
            "south" to bbox.latSouth,
            "east" to bbox.lonEast,
            "west" to bbox.lonWest,
        )
        binding.mapView.post {
            runCatching {
                binding.mapView.zoomToBoundingBox(bbox, false, 80)
            }.onFailure {
                DevLog.event("route_overlay_zoom_fail", "err" to (it.message ?: ""))
            }
        }
        binding.mapView.invalidate()
    }

    private suspend fun observeHeader(app: KismetCompanionApp, host: MainActivity) {
        val integerFmt = java.text.NumberFormat.getIntegerInstance()
        val newFlow = host.scanner.sessionId.flatMapLatest { sid ->
            if (sid == null) flowOf(0)
            else {
                val startedAt = app.database.sessionDao().byId(sid)?.startedAt
                if (startedAt == null) flowOf(0)
                else app.networkRepo.observeNewToWigleCountSinceByType(startedAt, "ap")
            }
        }
        val dbFlow = app.networkRepo.observeCountByType("ap")
        combine(newFlow, dbFlow) { new, db -> new to db }.collect { (new, db) ->
            binding.hdrNewWifi.text = integerFmt.format(new)
            binding.hdrNewOverDb.text = "${integerFmt.format(new)} / ${integerFmt.format(db)}"
        }
    }

    private suspend fun observeNetworks(app: KismetCompanionApp, host: MainActivity) {
        host.scanner.sessionId
            .flatMapLatest { sid ->
                if (sid == null) flowOf(emptyList<NetworkEntity>() to FilterIndex.EMPTY)
                else combine(
                    app.networkRepo.observeLocatedInSession(sid),
                    app.filterRepo.observeIndex(),
                ) { list, index -> list to index }
            }
            .collect { (networks, index) ->
                val visible = networks.filterNot { index.isHidden(it.bssid, it.ssid) }
                renderNetworks(visible, app.filterRepo)
            }
    }

    private suspend fun observeLocation(host: MainActivity) {
        host.locationHelper.location.collect { loc ->
            if (loc != null && followMe) {
                binding.mapView.controller.animateTo(GeoPoint(loc.latitude, loc.longitude))
            }
        }
    }

    private fun renderNetworks(networks: List<NetworkEntity>, filterRepo: FilterRepository) {
        val map = binding.mapView
        val seen = HashSet<String>(networks.size)

        for (n in networks) {
            val lat = n.bestLat ?: continue
            val lon = n.bestLon ?: continue
            seen.add(n.bssid)

            val marker = markersByBssid.getOrPut(n.bssid) {
                Marker(map).also { m ->
                    // Small centered dot, not a tall pin hanging off a baseline.
                    m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    map.overlays.add(m)
                }
            }
            marker.position = GeoPoint(lat, lon)
            marker.title = n.ssid ?: n.bssid
            marker.icon = tintedMarker(n.bestSignalDbm)
            marker.setOnMarkerClickListener { _, _ ->
                showDetail(n, filterRepo)
                true
            }
        }

        val toRemove = markersByBssid.keys - seen
        for (bssid in toRemove) {
            val m = markersByBssid.remove(bssid) ?: continue
            map.overlays.remove(m)
        }

        map.invalidate()
    }

    private fun tintedMarker(signalDbm: Int?): android.graphics.drawable.Drawable {
        val ctx = requireContext()
        val base = ContextCompat.getDrawable(ctx, R.drawable.ic_ap_dot)!!.mutate()
        val colorRes = when {
            signalDbm == null -> R.color.status_neutral
            signalDbm >= -60 -> R.color.status_ok
            signalDbm >= -75 -> R.color.signal_medium
            else -> R.color.status_error
        }
        DrawableCompat.setTint(base, ContextCompat.getColor(ctx, colorRes))
        return base
    }

    private fun updateFollowFab() {
        val tintRes = if (followMe) R.color.status_ok else R.color.status_neutral
        binding.followFab.backgroundTintList =
            android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(requireContext(), tintRes)
            )
    }

    private fun showDetail(n: NetworkEntity, filterRepo: FilterRepository) {
        val ctx = requireContext()
        val sheet = BottomSheetDialog(ctx)
        val sb = SheetApDetailBinding.inflate(layoutInflater)

        val displaySsid = n.ssid?.takeIf { it.isNotBlank() } ?: "<hidden>"
        sb.sheetSsid.text = displaySsid
        sb.sheetBssid.text = n.bssid
        sb.sheetManuf.text = n.manuf?.takeIf { it.isNotBlank() } ?: "Unknown vendor"
        sb.sheetSignal.text = n.bestSignalDbm?.let { "Best signal: $it dBm" } ?: "Best signal: —"
        val freqMhz = if (n.frequencyKhz > 0) " (${n.frequencyKhz / 1000} MHz)" else ""
        sb.sheetChannel.text = "Channel: ${n.channel.orEmpty()}$freqMhz"
        sb.sheetCrypt.text = "Crypt: ${n.crypt.orEmpty()}"

        val now = System.currentTimeMillis() / 1000
        val ageSec = (now - n.lastSeen).coerceAtLeast(0)
        val ageStr = when {
            ageSec < 60 -> "${ageSec}s"
            ageSec < 3600 -> "${ageSec / 60}m"
            else -> "${ageSec / 3600}h"
        }
        sb.sheetSeen.text = getString(R.string.ap_seen_format, ageStr)
        sb.sheetLatLon.text = "%.5f, %.5f".format(n.bestLat, n.bestLon)

        // If SSID isn't broadcast, we can't meaningfully match on it — disable SSID buttons.
        val hasSsid = !n.ssid.isNullOrBlank()
        listOf(sb.hideSsid, sb.blockSsid, sb.alertSsid).forEach { it.isEnabled = hasSsid }

        fun addRule(kind: String, type: String, pattern: String) {
            viewLifecycleOwner.lifecycleScope.launch {
                filterRepo.add(kind, type, pattern)
                Toast.makeText(ctx, R.string.filter_added_toast, Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }
        }

        val ssid = n.ssid.orEmpty()
        val bssid = n.bssid
        sb.hideSsid.setOnClickListener { addRule(FilterKinds.HIDE, FilterPatternTypes.SSID, ssid) }
        sb.blockSsid.setOnClickListener { addRule(FilterKinds.BLOCK, FilterPatternTypes.SSID, ssid) }
        sb.alertSsid.setOnClickListener { addRule(FilterKinds.ALERT, FilterPatternTypes.SSID, ssid) }
        sb.hideBssid.setOnClickListener { addRule(FilterKinds.HIDE, FilterPatternTypes.BSSID, bssid) }
        sb.blockBssid.setOnClickListener { addRule(FilterKinds.BLOCK, FilterPatternTypes.BSSID, bssid) }
        sb.alertBssid.setOnClickListener { addRule(FilterKinds.ALERT, FilterPatternTypes.BSSID, bssid) }
        sb.hideOui.setOnClickListener { addRule(FilterKinds.HIDE, FilterPatternTypes.OUI, bssid) }
        sb.blockOui.setOnClickListener { addRule(FilterKinds.BLOCK, FilterPatternTypes.OUI, bssid) }
        sb.alertOui.setOnClickListener { addRule(FilterKinds.ALERT, FilterPatternTypes.OUI, bssid) }

        sheet.setContentView(sb.root)
        sheet.show()
    }

    override fun onResume() {
        super.onResume()
        binding.mapView.onResume()
    }

    override fun onPause() {
        // Stash the current viewport so Settings → Maps can pre-cache it.
        val map = binding.mapView
        val bbox = map.boundingBox
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
            .edit()
            .putFloat("pref_map_last_north", bbox.latNorth.toFloat())
            .putFloat("pref_map_last_south", bbox.latSouth.toFloat())
            .putFloat("pref_map_last_east", bbox.lonEast.toFloat())
            .putFloat("pref_map_last_west", bbox.lonWest.toFloat())
            .putFloat("pref_map_last_zoom", map.zoomLevelDouble.toFloat())
            .apply()
        binding.mapView.onPause()
        super.onPause()
    }

    override fun onDestroyView() {
        markersByBssid.clear()
        routeOverlay = null
        binding.mapView.overlays.clear()
        binding.mapView.onDetach()
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val ARG_ROUTE_SESSION_ID = "route_session_id"
    }
}
