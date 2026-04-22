package com.fadevt.kismetcompanion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.fadevt.kismetcompanion.databinding.FragmentDataSourcesBinding
import com.fadevt.kismetcompanion.databinding.ItemDataSourceBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DataSourcesFragment : Fragment() {

    private var _binding: FragmentDataSourcesBinding? = null
    private val binding get() = _binding!!

    private val app get() = requireActivity().application as KismetCompanionApp
    private val integerFmt = java.text.NumberFormat.getIntegerInstance()

    private var lastPacketTotal: Long = -1
    private var lastPacketAtMs: Long = 0

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentDataSourcesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    refresh()
                    delay(2_000)
                }
            }
        }
    }

    private suspend fun refresh() {
        val endpoint = KismetSettings.load(requireContext())
        if (!endpoint.isConfigured) {
            binding.dsErrorText.visibility = View.VISIBLE
            binding.dsErrorText.text = getString(R.string.ds_error_unconfigured)
            return
        }

        val sources = runCatching { app.kismetClient.fetchDataSources(endpoint) }.getOrNull()
        if (sources == null) {
            binding.dsErrorText.visibility = View.VISIBLE
            binding.dsErrorText.text = getString(R.string.ds_error_fetch)
            return
        }
        binding.dsErrorText.visibility = View.GONE

        renderSources(sources)
        updatePacketRate(sources)
    }

    private fun renderSources(sources: List<KismetDataSource>) {
        val ctx = requireContext()
        val container = binding.dsSourcesContainer
        container.removeAllViews()
        if (sources.isEmpty()) {
            val placeholder = android.widget.TextView(ctx).apply {
                text = getString(R.string.ds_source_none)
                alpha = 0.7f
            }
            container.addView(placeholder)
            return
        }
        for (source in sources.sortedBy { it.interfaceName }) {
            val row = ItemDataSourceBinding.inflate(LayoutInflater.from(ctx), container, false)
            row.dsRowName.text = source.name.ifBlank { source.interfaceName }
            row.dsRowState.text = when {
                source.inError -> getString(R.string.ds_state_error)
                source.paused -> getString(R.string.ds_state_paused)
                source.running && source.hopping -> getString(R.string.ds_state_hopping)
                source.running -> getString(R.string.ds_state_running)
                else -> getString(R.string.ds_state_stopped)
            }
            val colorRes = when {
                source.inError -> R.color.status_error
                source.running -> R.color.status_ok
                else -> R.color.status_neutral
            }
            row.dsRowState.setTextColor(
                androidx.core.content.ContextCompat.getColor(ctx, colorRes)
            )
            row.dsRowHw.text = buildString {
                append(source.interfaceName)
                if (source.captureInterface.isNotBlank() &&
                    source.captureInterface != source.interfaceName
                ) {
                    append(" → ${source.captureInterface}")
                }
                if (source.hardware.isNotBlank()) append("  •  ${source.hardware}")
            }
            row.dsRowChannel.text = if (source.hopping) {
                getString(R.string.ds_channel_hopping_at, source.hopRate)
            } else if (source.channel.isNotBlank()) {
                getString(R.string.ds_channel_locked, source.channel)
            } else {
                getString(R.string.ds_channel_none)
            }
            row.dsRowHopList.text = if (source.hopping && source.hopChannels.isNotEmpty()) {
                source.hopChannels.joinToString(", ")
            } else {
                ""
            }
            row.dsRowHopList.visibility = if (row.dsRowHopList.text.isNullOrBlank()) {
                View.GONE
            } else {
                View.VISIBLE
            }
            row.dsRowPkts.text = getString(
                R.string.ds_packets_format,
                integerFmt.format(source.packets),
                integerFmt.format(source.errorPackets),
            )
            container.addView(row.root)
        }
    }

    private fun updatePacketRate(sources: List<KismetDataSource>) {
        val nowMs = System.currentTimeMillis()
        val total = sources.sumOf { it.packets }
        if (lastPacketTotal >= 0 && nowMs > lastPacketAtMs) {
            val elapsedSec = (nowMs - lastPacketAtMs) / 1000.0
            if (elapsedSec > 0) {
                val rate = ((total - lastPacketTotal) / elapsedSec).coerceAtLeast(0.0)
                binding.dsPacketsPerSec.text = getString(R.string.ds_pps_format, rate.toInt())
            }
        }
        lastPacketTotal = total
        lastPacketAtMs = nowMs
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
