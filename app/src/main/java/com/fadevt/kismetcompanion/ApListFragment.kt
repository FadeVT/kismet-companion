package com.fadevt.kismetcompanion

import android.os.Bundle
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import android.widget.Toast
import com.fadevt.kismetcompanion.data.FilterKinds
import com.fadevt.kismetcompanion.data.FilterPatternTypes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.Flow
import com.fadevt.kismetcompanion.databinding.FragmentApListBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ApListFragment : Fragment() {

    private var _binding: FragmentApListBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: ApAdapter
    private val integerFmt: java.text.NumberFormat = java.text.NumberFormat.getIntegerInstance()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentApListBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        adapter = ApAdapter(onLongPress = ::showApActionMenu)
        binding.apRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.apRecycler.adapter = adapter
        binding.apRecycler.addItemDecoration(
            DividerItemDecoration(requireContext(), DividerItemDecoration.VERTICAL)
        )

        val host = requireActivity() as MainActivity
        val app = requireActivity().application as com.fadevt.kismetcompanion.KismetCompanionApp
        var lastUpdate = 0L

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    while (isActive) {
                        val endpoint = KismetSettings.load(requireContext())
                        if (endpoint.isConfigured) {
                            val fetched = runCatching {
                                host.kismetClient.fetchApsInRange(endpoint, windowSeconds = 30)
                            }.getOrNull()?.devices ?: emptyList()
                            val index = app.filterRepo.snapshot()
                            val visible = fetched.filterNot { ap ->
                                val ssid = ap.ssid.takeIf { it.isNotBlank() && it != "<hidden>" }
                                index.isHidden(ap.bssid, ssid) || index.isBlocked(ap.bssid, ssid)
                            }
                            adapter.submitList(visible)
                            binding.apCount.text = getString(R.string.ap_count_format, visible.size)
                            lastUpdate = SystemClock.elapsedRealtime()
                        }
                        delay(5_000)
                    }
                }
                launch {
                    // Compact header: new-this-session (left) + "new / db" (right)
                    val newFlow: Flow<Int> = host.scanner.sessionId.flatMapLatest { sid ->
                        if (sid == null) flowOf(0)
                        else {
                            val startedAt = app.database.sessionDao().byId(sid)?.startedAt
                            if (startedAt == null) flowOf(0)
                            else app.networkRepo.observeNewToWigleCountSinceByType(startedAt, "ap")
                        }
                    }
                    val dbFlow = app.networkRepo.observeCountByType("ap")
                    combine(newFlow, dbFlow) { new, db ->
                        new to db
                    }.collect { (new, db) ->
                        binding.hdrNewWifi.text = new.toString()
                        binding.hdrNewOverDb.text = "${integerFmt.format(new)} / ${integerFmt.format(db)}"
                    }
                }
                launch {
                    while (isActive) {
                        if (lastUpdate > 0) {
                            val sec = ((SystemClock.elapsedRealtime() - lastUpdate) / 1000).toInt()
                            binding.apUpdated.text = getString(R.string.ap_updated_format, sec)
                        }
                        delay(1_000)
                    }
                }
            }
        }
    }

    private fun showApActionMenu(ap: KismetAp) {
        val ctx = requireContext()
        val app = requireActivity().application as KismetCompanionApp
        val labelSsid = ap.ssid.takeIf { it.isNotBlank() && it != "<hidden>" }
        val header = labelSsid?.let { "$it  •  ${ap.bssid}" } ?: ap.bssid

        val options = arrayOf(
            getString(R.string.ap_menu_hide),
            getString(R.string.ap_menu_block),
            getString(R.string.ap_menu_alert),
        )

        MaterialAlertDialogBuilder(ctx)
            .setTitle(header)
            .setItems(options) { _, which ->
                val kind = when (which) {
                    0 -> FilterKinds.HIDE
                    1 -> FilterKinds.BLOCK
                    else -> FilterKinds.ALERT
                }
                viewLifecycleOwner.lifecycleScope.launch {
                    app.filterRepo.add(kind, FilterPatternTypes.BSSID, ap.bssid)
                    val msg = when (kind) {
                        FilterKinds.HIDE -> getString(R.string.ap_menu_hidden_toast, ap.bssid)
                        FilterKinds.BLOCK -> getString(R.string.ap_menu_blocked_toast, ap.bssid)
                        else -> getString(R.string.ap_menu_alerted_toast, ap.bssid)
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.ap_menu_cancel, null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
