package com.fadevt.kismetcompanion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.fadevt.kismetcompanion.databinding.FragmentWigleStatsBinding
import com.fadevt.kismetcompanion.export.WigleStatsFetcher
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class WigleStatsFragment : Fragment() {

    private var _binding: FragmentWigleStatsBinding? = null
    private val binding get() = _binding!!

    private val app get() = requireActivity().application as KismetCompanionApp
    private val integerFmt: NumberFormat = NumberFormat.getIntegerInstance()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentWigleStatsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.wsRefresh.setOnClickListener { refresh() }
        refresh()
    }

    private fun refresh() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val apiName = prefs.getString("pref_wigle_api_name", "").orEmpty().trim()
        val apiToken = prefs.getString("pref_wigle_api_token", "").orEmpty().trim()
        if (apiName.isBlank() || apiToken.isBlank()) {
            binding.wsStatus.text = getString(R.string.ws_status_no_creds)
            return
        }
        binding.wsStatus.text = getString(R.string.ws_status_loading)

        viewLifecycleOwner.lifecycleScope.launch {
            val result = WigleStatsFetcher().fetch(apiName, apiToken)
            when (result) {
                is WigleStatsFetcher.Result.Ok -> render(result.stats)
                is WigleStatsFetcher.Result.Http -> {
                    binding.wsStatus.text = getString(
                        R.string.ws_status_http, result.code, result.body
                    )
                }
                is WigleStatsFetcher.Result.Error -> {
                    binding.wsStatus.text = getString(R.string.ws_status_error, result.message)
                }
            }
        }
    }

    private fun render(s: WigleStats) {
        binding.wsUser.text = s.user.ifBlank { "—" }
        // WiGLE's own app: "Found" / "Discovered" = discoveredWiFiGPS (GPS-stamped
        // networks, the ones that count for your rank). discoveredWiFi is the
        // raw "total seen" count — named confusingly in their API.
        binding.wsFound.text = getString(R.string.ws_found, integerFmt.format(s.discoveredWiFiGPS))
        binding.wsUserRank.text = getString(
            R.string.ws_user_rank,
            integerFmt.format(s.rank),
            deltaString(s.prevRank, s.rank),
        )
        binding.wsMonthRank.text = getString(
            R.string.ws_month_rank,
            integerFmt.format(s.monthRank),
            deltaString(s.prevMonthRank, s.monthRank),
        )
        binding.wsDiscoveredWifi.text = integerFmt.format(s.discoveredWiFiGPS)
        binding.wsTotalSeenWifi.text = integerFmt.format(s.discoveredWiFi)
        binding.wsTotalSeenHint.visibility = View.GONE

        binding.wsFooter.text = getString(
            R.string.ws_footer_format,
            integerFmt.format(s.totalWiFiLocations),
            integerFmt.format(s.eventMonthCount),
            integerFmt.format(s.eventPrevMonthCount),
            s.firstTransactionId ?: "—",
            s.lastTransactionId ?: "—",
            integerFmt.format(s.prevRank),
            integerFmt.format(s.prevMonthRank),
        )

        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        binding.wsStatus.text = getString(R.string.ws_status_ok, stamp)
    }

    /**
     * WiGLE returns `rank` and `prevRank` with lower numbers = better. So
     * moving from prev=385 → current=357 is an upward move of 28. Positive
     * delta = climbed, render as green up-arrow.
     */
    private fun deltaString(prev: Long, current: Long): String {
        if (prev <= 0 || current <= 0) return getString(R.string.ws_delta_flat)
        val delta = prev - current
        return when {
            delta > 0 -> getString(R.string.ws_delta_up, integerFmt.format(delta))
            delta < 0 -> getString(R.string.ws_delta_down, integerFmt.format(-delta))
            else -> getString(R.string.ws_delta_flat)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
