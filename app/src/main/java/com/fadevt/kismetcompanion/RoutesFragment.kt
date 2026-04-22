package com.fadevt.kismetcompanion

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fadevt.kismetcompanion.databinding.FragmentRoutesBinding
import com.fadevt.kismetcompanion.databinding.ItemRouteBinding
import com.fadevt.kismetcompanion.db.SessionEntity
import com.fadevt.kismetcompanion.export.GpxExporter
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RoutesFragment : Fragment() {

    private var _binding: FragmentRoutesBinding? = null
    private val binding get() = _binding!!

    private val app get() = requireActivity().application as KismetCompanionApp
    private val adapter = RouteAdapter()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentRoutesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.routesRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.routesRecycler.adapter = adapter

        adapter.onExport = ::exportRoute
        adapter.onDelete = ::confirmDelete
        adapter.onOpenOnMap = { row ->
            (requireActivity() as? MainActivity)?.showMapWithRoute(row.session.id)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.database.sessionDao().observeAll().collectLatest { sessions ->
                    val enriched = withContext(Dispatchers.IO) {
                        sessions.map { s ->
                            val points = app.database.routePointDao().forSession(s.id)
                            val meters = GeoDistance.trackLengthMeters(points)
                            RouteRow(
                                session = s,
                                pointCount = points.size,
                                distanceMeters = meters,
                                active = s.endedAt == null,
                            )
                        }
                    }
                    adapter.submit(enriched)
                    binding.routesEmpty.visibility =
                        if (enriched.isEmpty()) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun exportRoute(row: RouteRow) {
        viewLifecycleOwner.lifecycleScope.launch {
            val ctx = requireContext()
            val exporter = GpxExporter(ctx, app.database)
            runCatching { exporter.exportSession(row.session.id) }
                .onSuccess { file ->
                    val uri = FileProvider.getUriForFile(
                        ctx, "${ctx.packageName}.fileprovider", file,
                    )
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/gpx+xml"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(send, file.name))
                }
                .onFailure { t ->
                    val msg = if (t is IllegalStateException && t.message == "no route points") {
                        getString(R.string.routes_export_empty)
                    } else {
                        getString(R.string.routes_export_failed, t.message ?: t.javaClass.simpleName)
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }
        }
    }

    private fun confirmDelete(row: RouteRow) {
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.routes_delete_confirm_title)
            .setMessage(getString(R.string.routes_delete_confirm_msg, row.session.id))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.routes_delete_confirm_ok) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    app.networkRepo.deleteSession(row.session.id)
                    Toast.makeText(
                        requireContext(), R.string.routes_deleted_toast, Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .show()
        // Paint the destructive action red.
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(
            androidx.core.content.ContextCompat.getColor(requireContext(), R.color.status_error)
        )
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

data class RouteRow(
    val session: SessionEntity,
    val pointCount: Int,
    val distanceMeters: Double,
    val active: Boolean,
)

class RouteAdapter : RecyclerView.Adapter<RouteAdapter.VH>() {

    private val rows = mutableListOf<RouteRow>()
    private val titleFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    private val integerFmt = java.text.NumberFormat.getIntegerInstance()

    var onExport: (RouteRow) -> Unit = {}
    var onDelete: (RouteRow) -> Unit = {}
    var onOpenOnMap: (RouteRow) -> Unit = {}

    class VH(val binding: ItemRouteBinding) : RecyclerView.ViewHolder(binding.root)

    fun submit(list: List<RouteRow>) {
        rows.clear()
        rows.addAll(list)
        notifyDataSetChanged()
    }

    override fun getItemCount() = rows.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemRouteBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = rows[position]
        val b = holder.binding
        val ctx = holder.itemView.context

        b.routeTitle.text = titleFmt.format(Date(row.session.startedAt * 1000))

        b.routeState.text = if (row.active) ctx.getString(R.string.routes_row_active) else ""

        val duration = durationFmt(row.session)
        val distance = GeoDistance.formatDistanceImperial(row.distanceMeters)
        b.routeSummary.text = ctx.getString(
            R.string.routes_row_summary,
            distance,
            duration,
            row.pointCount,
        )

        b.routeExport.setOnClickListener { onExport(row) }
        b.routeDelete.setOnClickListener { onDelete(row) }
        // Tap anywhere else on the card → open the map showing this route.
        b.root.setOnClickListener { onOpenOnMap(row) }
    }

    private fun durationFmt(s: SessionEntity): String {
        val endedAt = s.endedAt ?: (System.currentTimeMillis() / 1000)
        val secs = (endedAt - s.startedAt).coerceAtLeast(0)
        val h = secs / 3600
        val m = (secs % 3600) / 60
        val sec = secs % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}
