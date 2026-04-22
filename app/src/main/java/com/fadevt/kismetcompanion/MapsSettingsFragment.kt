package com.fadevt.kismetcompanion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import com.fadevt.kismetcompanion.databinding.FragmentMapsSettingsBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.osmdroid.tileprovider.cachemanager.CacheManager
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.views.MapView

/**
 * Settings sub-page for offline map caching. Uses osmdroid's CacheManager to
 * pre-download tiles for a bounding box pulled from whatever viewport the Map
 * page last showed. Works offline afterward.
 */
class MapsSettingsFragment : Fragment() {

    private var _binding: FragmentMapsSettingsBinding? = null
    private val binding get() = _binding!!

    // A dedicated MapView just for the CacheManager's tile-provider context.
    // It's never attached to any view — just needed to construct a CacheManager.
    private var scratchMap: MapView? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentMapsSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.mapsCacheButton.setOnClickListener { cacheCurrentViewport() }
        binding.mapsClearButton.setOnClickListener { confirmClear() }
        refreshStatus()
    }

    private fun refreshStatus() {
        val dir = org.osmdroid.config.Configuration.getInstance().osmdroidTileCache
        val (count, bytes) = walkCache(dir)
        binding.mapsStatus.text = if (count == 0L) {
            getString(R.string.maps_cache_empty)
        } else {
            getString(R.string.maps_cache_status, formatCount(count), formatBytes(bytes))
        }
    }

    private fun cacheCurrentViewport() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val north = prefs.getFloat("pref_map_last_north", Float.NaN)
        val south = prefs.getFloat("pref_map_last_south", Float.NaN)
        val east = prefs.getFloat("pref_map_last_east", Float.NaN)
        val west = prefs.getFloat("pref_map_last_west", Float.NaN)
        if (north.isNaN() || south.isNaN() || east.isNaN() || west.isNaN()) {
            Toast.makeText(requireContext(), R.string.maps_no_viewport, Toast.LENGTH_LONG).show()
            return
        }
        val bbox = BoundingBox(
            north.toDouble(), east.toDouble(), south.toDouble(), west.toDouble()
        )

        val map = scratchMap ?: MapView(requireContext()).also {
            it.setTileSource(TileSourceFactory.MAPNIK)
            scratchMap = it
        }
        val cacheManager = CacheManager(map)

        val zoomMin = 10
        val zoomMax = 16
        val total = cacheManager.possibleTilesInArea(bbox, zoomMin, zoomMax)
        binding.mapsCacheProgress.visibility = View.VISIBLE
        binding.mapsCacheProgress.progress = 0
        binding.mapsCacheResult.text = getString(
            R.string.maps_cache_starting, formatCount(total), zoomMin, zoomMax
        )

        cacheManager.downloadAreaAsync(
            requireContext(),
            bbox,
            zoomMin,
            zoomMax,
            object : CacheManager.CacheManagerCallback {
                override fun onTaskComplete() {
                    if (_binding == null) return
                    binding.mapsCacheProgress.progress = 100
                    binding.mapsCacheResult.text = getString(
                        R.string.maps_cache_done,
                        total,
                        formatBytes(
                            walkCache(org.osmdroid.config.Configuration.getInstance().osmdroidTileCache).second
                        ),
                    )
                    refreshStatus()
                }

                override fun onTaskFailed(errors: Int) {
                    if (_binding == null) return
                    binding.mapsCacheResult.text = getString(
                        R.string.maps_cache_failed, "$errors tile errors"
                    )
                }

                override fun updateProgress(progress: Int, currentZoomLevel: Int, zoomMin: Int, zoomMax: Int) {
                    if (_binding == null) return
                    val pct = if (total > 0) ((progress * 100) / total).coerceIn(0, 100) else 0
                    binding.mapsCacheProgress.progress = pct
                    binding.mapsCacheResult.text = getString(
                        R.string.maps_cache_progress, progress, total, pct
                    )
                }

                override fun downloadStarted() { /* no-op */ }

                override fun setPossibleTilesInArea(total: Int) { /* already captured */ }
            }
        )
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.maps_clear_confirm_title)
            .setMessage(R.string.maps_clear_confirm_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.maps_clear_cache) { _, _ ->
                clearTileCache()
            }
            .show()
    }

    private fun clearTileCache() {
        val dir = org.osmdroid.config.Configuration.getInstance().osmdroidTileCache
        dir?.let { deleteRecursive(it) }
        Toast.makeText(requireContext(), R.string.maps_cleared, Toast.LENGTH_SHORT).show()
        refreshStatus()
    }

    private fun walkCache(dir: java.io.File?): Pair<Long, Long> {
        if (dir == null || !dir.exists()) return 0L to 0L
        var count = 0L
        var bytes = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) {
                count += 1
                bytes += f.length()
            }
        }
        return count to bytes
    }

    private fun deleteRecursive(f: java.io.File) {
        if (f.isDirectory) f.listFiles()?.forEach { deleteRecursive(it) }
        f.delete()
    }

    private fun formatCount(n: Long): String = java.text.NumberFormat.getIntegerInstance().format(n)
    private fun formatCount(n: Int): String = formatCount(n.toLong())

    private fun formatBytes(n: Long): String {
        val kb = n / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1 -> "%.1f GB".format(gb)
            mb >= 1 -> "%.1f MB".format(mb)
            kb >= 1 -> "%.1f KB".format(kb)
            else -> "$n B"
        }
    }

    override fun onDestroyView() {
        scratchMap?.onDetach()
        scratchMap = null
        super.onDestroyView()
        _binding = null
    }
}
