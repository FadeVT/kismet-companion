package com.fadevt.kismetcompanion

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.fadevt.kismetcompanion.databinding.FragmentLogFormatsBinding
import com.fadevt.kismetcompanion.databinding.ItemLogToggleBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LogFormatsFragment : Fragment() {

    private var _binding: FragmentLogFormatsBinding? = null
    private val binding get() = _binding!!

    private val app get() = requireActivity().application as KismetCompanionApp

    private var pendingClassAction: String? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentLogFormatsBinding.inflate(inflater, container, false)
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
            binding.lfErrorText.visibility = View.VISIBLE
            binding.lfErrorText.text = getString(R.string.ds_error_unconfigured)
            return
        }

        val drivers = runCatching { app.kismetClient.fetchLogDrivers(endpoint) }.getOrNull()
        val active = runCatching { app.kismetClient.fetchActiveLogs(endpoint) }.getOrNull()

        if (drivers == null || active == null) {
            binding.lfErrorText.visibility = View.VISIBLE
            binding.lfErrorText.text = getString(R.string.ds_error_fetch)
            return
        }
        binding.lfErrorText.visibility = View.GONE

        render(drivers, active)
    }

    private fun render(drivers: List<KismetLogDriver>, active: List<KismetActiveLog>) {
        val ctx = requireContext()
        val container = binding.lfContainer
        container.removeAllViews()
        val activeByClass = active.groupBy { it.logClass }
        for (driver in drivers.sortedBy { it.logClass }) {
            val row = ItemLogToggleBinding.inflate(LayoutInflater.from(ctx), container, false)
            val logsOfClass = activeByClass[driver.logClass].orEmpty()
            val isActive = logsOfClass.any { it.open }
            row.logRowClass.text = driver.logClass
            row.logRowSummary.text = when {
                isActive -> {
                    val path = logsOfClass.firstOrNull { it.open }?.path.orEmpty()
                    if (path.isNotBlank()) getString(R.string.ds_log_summary_active, path)
                    else getString(R.string.ds_log_summary_active_nopath)
                }
                else -> driver.description.ifBlank { driver.name }
            }
            row.logRowSwitch.setOnCheckedChangeListener(null)
            row.logRowSwitch.isChecked = isActive
            row.logRowSwitch.setOnCheckedChangeListener { _, checked ->
                if (pendingClassAction == driver.logClass) return@setOnCheckedChangeListener
                pendingClassAction = driver.logClass
                viewLifecycleOwner.lifecycleScope.launch {
                    val endpoint = KismetSettings.load(requireContext())
                    val ok = if (checked) {
                        app.kismetClient.startLog(endpoint, driver.logClass)
                    } else {
                        val uuid = logsOfClass.firstOrNull { it.open }?.uuid
                        if (uuid.isNullOrBlank()) false
                        else app.kismetClient.stopLog(endpoint, uuid)
                    }
                    pendingClassAction = null
                    if (!ok) {
                        Toast.makeText(
                            requireContext(),
                            getString(
                                if (checked) R.string.ds_log_start_failed else R.string.ds_log_stop_failed,
                                driver.logClass
                            ),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    refresh()
                }
            }
            container.addView(row.root)
        }
        if (drivers.isEmpty()) {
            val placeholder = android.widget.TextView(ctx).apply {
                text = getString(R.string.ds_log_none)
                alpha = 0.7f
            }
            container.addView(placeholder)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
