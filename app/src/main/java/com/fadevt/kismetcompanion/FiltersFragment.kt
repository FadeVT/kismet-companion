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
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.fadevt.kismetcompanion.data.FilterKinds
import com.fadevt.kismetcompanion.data.FilterPatternTypes
import com.fadevt.kismetcompanion.databinding.DialogAddFilterBinding
import com.fadevt.kismetcompanion.databinding.FragmentFiltersBinding
import com.fadevt.kismetcompanion.databinding.ItemFilterBinding
import com.fadevt.kismetcompanion.db.FilterEntity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

class FiltersFragment : Fragment() {

    private var _binding: FragmentFiltersBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: FilterAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFiltersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val app = requireActivity().application as KismetCompanionApp

        adapter = FilterAdapter { filter ->
            viewLifecycleOwner.lifecycleScope.launch { app.filterRepo.delete(filter.id) }
        }
        binding.filterRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.filterRecycler.adapter = adapter

        binding.addFilterFab.setOnClickListener { showAddDialog(app) }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.filterRepo.observeAll().collect { filters ->
                    adapter.submitList(filters)
                    binding.filterEmpty.visibility = if (filters.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun showAddDialog(app: KismetCompanionApp) {
        val b = DialogAddFilterBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.filter_add)
            .setView(b.root)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pattern = b.patternInput.text?.toString()?.trim().orEmpty()
                if (pattern.isEmpty()) {
                    Toast.makeText(requireContext(), R.string.filter_pattern_required, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val kind = when (b.kindGroup.checkedRadioButtonId) {
                    R.id.kindBlock -> FilterKinds.BLOCK
                    R.id.kindAlert -> FilterKinds.ALERT
                    else -> FilterKinds.HIDE
                }
                val type = when (b.typeGroup.checkedRadioButtonId) {
                    R.id.typeBssid -> FilterPatternTypes.BSSID
                    R.id.typeOui -> FilterPatternTypes.OUI
                    else -> FilterPatternTypes.SSID
                }
                viewLifecycleOwner.lifecycleScope.launch {
                    app.filterRepo.add(kind, type, pattern)
                    Toast.makeText(requireContext(), R.string.filter_added_toast, Toast.LENGTH_SHORT).show()
                }
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class FilterAdapter(
        val onDelete: (FilterEntity) -> Unit,
    ) : ListAdapter<FilterEntity, FilterAdapter.VH>(DIFF) {

        class VH(val binding: ItemFilterBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return VH(ItemFilterBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val f = getItem(position)
            holder.binding.filterKind.text = f.kind.replaceFirstChar { it.uppercase() }
            holder.binding.filterType.text = f.patternType
            holder.binding.filterPattern.text = f.pattern
            holder.binding.filterDelete.setOnClickListener { onDelete(f) }
        }

        companion object {
            private val DIFF = object : DiffUtil.ItemCallback<FilterEntity>() {
                override fun areItemsTheSame(o: FilterEntity, n: FilterEntity) = o.id == n.id
                override fun areContentsTheSame(o: FilterEntity, n: FilterEntity) = o == n
            }
        }
    }
}
