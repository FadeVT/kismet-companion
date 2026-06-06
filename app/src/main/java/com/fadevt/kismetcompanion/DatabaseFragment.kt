package com.fadevt.kismetcompanion

import android.content.ContentValues
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.fadevt.kismetcompanion.databinding.FragmentDatabaseBinding
import com.fadevt.kismetcompanion.export.CsvExporter
import com.fadevt.kismetcompanion.export.WigleSynchronizer
import com.fadevt.kismetcompanion.export.WigleUploader
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DatabaseFragment : Fragment() {

    private var _binding: FragmentDatabaseBinding? = null
    private val binding get() = _binding!!

    private val app get() = requireActivity().application as KismetCompanionApp
    private val integerFmt: NumberFormat = NumberFormat.getIntegerInstance()

    private var uploadJob: Job? = null
    private var syncJob: Job? = null

    private val importLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) runImportSettings(uri) }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentDatabaseBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.refreshStats.setOnClickListener { refreshAll() }
        binding.uploadButton.setOnClickListener { startUpload() }
        binding.exportWigle.setOnClickListener { runExport() }
        binding.syncButton.setOnClickListener { startSync() }
        binding.zeroMarker.setOnClickListener { confirmZeroMarker() }
        binding.maxoutMarker.setOnClickListener { confirmMaxoutMarker() }
        binding.clearDatabase.setOnClickListener { confirmClear() }
        binding.exportSettings.setOnClickListener { runExportSettings() }
        binding.importSettings.setOnClickListener {
            importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        refreshAll()
    }

    private fun refreshAll() {
        refreshStats()
        refreshSyncStatus()
        refreshMarkers()
    }

    private fun refreshStats() {
        viewLifecycleOwner.lifecycleScope.launch {
            val db = app.database
            val sessions = db.sessionDao().count()
            val networks = db.networkDao().count()
            val observations = db.observationDao().count()
            val lastTs = db.observationDao().mostRecentTs()
            val lastStr = lastTs?.let {
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(it * 1000))
            } ?: "—"
            binding.statsText.text = buildString {
                append("sessions        : ${integerFmt.format(sessions)}\n")
                append("networks        : ${integerFmt.format(networks)}\n")
                append("observations    : ${integerFmt.format(observations)}\n")
                append("last observation: $lastStr")
            }
        }
    }

    private fun refreshSyncStatus() {
        viewLifecycleOwner.lifecycleScope.launch {
            val count = app.database.wigleDiscoveredDao().count()
            val lastAt = app.database.wigleDiscoveredDao().lastSyncedAt()
            binding.syncStatusText.text = if (lastAt == null || count == 0) {
                getString(R.string.db_sync_never)
            } else {
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                    .format(Date(lastAt * 1000))
                getString(R.string.db_sync_at, stamp, integerFmt.format(count))
            }
        }
    }

    private fun refreshMarkers() {
        viewLifecycleOwner.lifecycleScope.launch {
            val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
            val marker = prefs.getLong(PREF_MARKER, 0L)
            val maxId = app.database.observationDao().maxId()
            binding.markerText.text = getString(
                R.string.db_marker_line,
                integerFmt.format(marker),
                integerFmt.format(maxId),
            )
        }
    }

    private fun runExport() {
        val exporter = CsvExporter(requireContext(), app.database)
        binding.exportResult.text = getString(R.string.export_writing, "wiglecsv")
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching { exporter.exportWiglecsv(sinceId = 0L) }
                .onSuccess { res ->
                    val savedName = saveToDownloads(res.file)
                    binding.exportResult.text = if (savedName != null) {
                        "Saved to Download/$savedName  •  ${humanSize(res.file.length())}  •  ${integerFmt.format(res.rowCount)} rows"
                    } else {
                        // Fallback for pre-Q or insert failure: surface the cache path
                        // and offer the share sheet, same as the old behavior.
                        share(res.file)
                        getString(R.string.export_written, res.file.name, humanSize(res.file.length()))
                    }
                }
                .onFailure { t ->
                    binding.exportResult.text =
                        getString(R.string.export_failed, t.message ?: t.javaClass.simpleName)
                }
        }
    }

    /**
     * Copy the exported CSV from app cache into the public Downloads collection
     * via MediaStore so it's accessible over `adb pull /sdcard/Download/<name>`,
     * any file manager, and any third-party app — without depending on whatever
     * targets the share sheet happens to surface. Returns the saved display
     * name, or null on pre-Q (use share-sheet fallback).
     */
    private suspend fun saveToDownloads(src: File): String? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext null
        val resolver = requireContext().contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, src.name)
            put(MediaStore.Downloads.MIME_TYPE, "text/csv")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext null
        val ok = runCatching {
            resolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { it.copyTo(out) }
            } ?: throw IllegalStateException("openOutputStream returned null")
            val finish = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, finish, null, null)
        }.isSuccess
        if (!ok) {
            runCatching { resolver.delete(uri, null, null) }
            return@withContext null
        }
        src.name
    }

    private fun share(file: File) {
        val ctx = requireContext()
        val uri = FileProvider.getUriForFile(
            ctx, "${ctx.packageName}.fileprovider", file,
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, file.name))
    }

    private fun runExportSettings() {
        binding.settingsBackupResult.text = getString(R.string.export_writing, "settings")
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                val json = SettingsBackup.export(requireContext(), app.database)
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                val name = "kismet-companion-settings-$stamp.json"
                val saved = saveJsonToDownloads(name, json)
                    ?: throw IllegalStateException("Could not write to Downloads")
                saved to humanSize(json.toByteArray().size.toLong())
            }.onSuccess { (name, size) ->
                binding.settingsBackupResult.text =
                    getString(R.string.db_settings_export_ok, name, size)
            }.onFailure { t ->
                binding.settingsBackupResult.text =
                    getString(R.string.db_settings_export_failed, t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private fun runImportSettings(uri: android.net.Uri) {
        binding.settingsBackupResult.text = getString(R.string.export_writing, "import")
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                val json = withContext(Dispatchers.IO) {
                    requireContext().contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader().readText()
                    } ?: throw IllegalStateException("Could not read backup file")
                }
                val summary = SettingsBackup.import(requireContext(), app.database, json)
                // Apply theme/background changes from imported prefs immediately so
                // the user sees the result without restarting the app.
                ThemeApplier.applyFromPrefs(requireContext())
                summary
            }.onSuccess { s ->
                binding.settingsBackupResult.text =
                    getString(R.string.db_settings_import_ok, s.preferences, s.servers, s.filters)
            }.onFailure { t ->
                binding.settingsBackupResult.text =
                    getString(R.string.db_settings_import_failed, t.message ?: t.javaClass.simpleName)
            }
        }
    }

    private suspend fun saveJsonToDownloads(name: String, json: String): String? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext null
        val resolver = requireContext().contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext null
        val ok = runCatching {
            resolver.openOutputStream(uri)?.use { out -> out.write(json.toByteArray()) }
                ?: throw IllegalStateException("openOutputStream returned null")
            val finish = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, finish, null, null)
        }.isSuccess
        if (!ok) {
            runCatching { resolver.delete(uri, null, null) }
            return@withContext null
        }
        name
    }

    private fun startUpload() {
        if (uploadJob?.isActive == true) {
            Toast.makeText(requireContext(), R.string.wigle_upload_in_progress, Toast.LENGTH_SHORT).show()
            return
        }
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val apiName = prefs.getString("pref_wigle_api_name", "").orEmpty().trim()
        val apiToken = prefs.getString("pref_wigle_api_token", "").orEmpty().trim()
        if (apiName.isBlank() || apiToken.isBlank()) {
            Toast.makeText(requireContext(), R.string.wigle_no_creds, Toast.LENGTH_LONG).show()
            return
        }

        binding.uploadProgress.visibility = View.VISIBLE
        binding.uploadProgress.progress = 0
        binding.uploadResult.text = getString(R.string.wigle_upload_starting)

        uploadJob = viewLifecycleOwner.lifecycleScope.launch {
            val marker = prefs.getLong(PREF_MARKER, 0L)
            val startMs = System.currentTimeMillis()
            val outcome = runCatching {
                val res = withContext(Dispatchers.IO) {
                    CsvExporter(requireContext(), app.database).exportWiglecsv(sinceId = marker)
                }
                DevLog.event(
                    "wigle_export",
                    "since_id" to marker,
                    "rows" to res.rowCount,
                    "max_id" to res.maxObservationId,
                    "file_size" to res.file.length(),
                    "duration_ms" to (System.currentTimeMillis() - startMs),
                )
                if (res.rowCount == 0) {
                    return@runCatching UploadOutcome.NothingNew
                }
                val uploadStartMs = System.currentTimeMillis()
                val apiRes = WigleUploader().upload(
                    apiName = apiName,
                    apiToken = apiToken,
                    file = res.file,
                    donate = false,
                ) { sent, total ->
                    val pct = if (total > 0) ((sent * 100) / total).toInt().coerceIn(0, 100) else 0
                    binding.uploadProgress.post { binding.uploadProgress.progress = pct }
                }
                DevLog.event(
                    "wigle_upload",
                    "file_size" to res.file.length(),
                    "rows" to res.rowCount,
                    "duration_ms" to (System.currentTimeMillis() - uploadStartMs),
                    "http" to apiRes.httpCode,
                    "success" to apiRes.success,
                    "marker_before" to marker,
                    "marker_after" to if (apiRes.success) res.maxObservationId else marker,
                    "response_snippet" to apiRes.body.take(160),
                )
                UploadOutcome.Done(res, apiRes)
            }

            binding.uploadProgress.progress = 100
            outcome
                .onSuccess { oc ->
                    when (oc) {
                        is UploadOutcome.NothingNew -> {
                            binding.uploadResult.text = getString(R.string.db_upload_nothing_new)
                        }
                        is UploadOutcome.Done -> {
                            val r = oc.apiRes
                            if (r.success) {
                                // Advance the marker to the max observation id
                                // that actually went out in this upload.
                                prefs.edit()
                                    .putLong(PREF_MARKER, oc.exportRes.maxObservationId)
                                    .apply()
                                binding.uploadResult.text = getString(
                                    R.string.db_upload_result_success,
                                    oc.exportRes.rowCount,
                                    humanSize(oc.exportRes.file.length()),
                                )
                                Toast.makeText(
                                    requireContext(),
                                    R.string.wigle_upload_complete,
                                    Toast.LENGTH_SHORT,
                                ).show()
                                refreshMarkers()
                            } else {
                                binding.uploadResult.text = getString(
                                    R.string.wigle_upload_failed,
                                    r.httpCode,
                                    r.body.take(160),
                                )
                            }
                        }
                    }
                }
                .onFailure { t ->
                    binding.uploadResult.text = getString(
                        R.string.wigle_upload_error,
                        t.message ?: t.javaClass.simpleName,
                    )
                }

            binding.uploadProgress.postDelayed({
                if (_binding == null) return@postDelayed
                binding.uploadProgress.visibility = View.GONE
                binding.uploadProgress.progress = 0
            }, 1_500)
        }
    }

    private sealed class UploadOutcome {
        object NothingNew : UploadOutcome()
        data class Done(
            val exportRes: CsvExporter.WiglecsvResult,
            val apiRes: WigleUploader.Result,
        ) : UploadOutcome()
    }

    private fun startSync() {
        if (syncJob?.isActive == true) return
        val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
        val apiName = prefs.getString("pref_wigle_api_name", "").orEmpty().trim()
        val apiToken = prefs.getString("pref_wigle_api_token", "").orEmpty().trim()
        if (apiName.isBlank() || apiToken.isBlank()) {
            Toast.makeText(requireContext(), R.string.wigle_no_creds, Toast.LENGTH_LONG).show()
            return
        }

        binding.syncProgress.visibility = View.VISIBLE
        binding.syncProgress.progress = 0
        binding.syncStatusText.text = getString(R.string.db_sync_starting)

        syncJob = viewLifecycleOwner.lifecycleScope.launch {
            val startMs = System.currentTimeMillis()
            val outcome = runCatching {
                val res = WigleSynchronizer(app.database).sync(apiName, apiToken) { inserted, total ->
                    val pct = if (total > 0) ((inserted * 100) / total).toInt().coerceIn(0, 100) else 0
                    binding.syncProgress.post {
                        binding.syncProgress.progress = pct
                        binding.syncStatusText.text = getString(
                            R.string.db_sync_progress,
                            integerFmt.format(inserted),
                            integerFmt.format(total),
                        )
                    }
                }
                DevLog.event(
                    "wigle_sync",
                    "http" to res.httpCode,
                    "success" to res.success,
                    "total" to res.total,
                    "duration_ms" to (System.currentTimeMillis() - startMs),
                    "error" to (res.error ?: ""),
                )
                res
            }
            binding.syncProgress.progress = 100
            outcome
                .onSuccess { r ->
                    if (r.success) {
                        binding.syncStatusText.text = getString(
                            R.string.db_sync_complete, integerFmt.format(r.total)
                        )
                    } else {
                        binding.syncStatusText.text = getString(
                            R.string.db_sync_failed, r.httpCode, r.error ?: ""
                        )
                    }
                    refreshSyncStatus()
                }
                .onFailure { t ->
                    binding.syncStatusText.text =
                        getString(R.string.db_sync_error, t.message ?: t.javaClass.simpleName)
                }
            binding.syncProgress.postDelayed({
                if (_binding == null) return@postDelayed
                binding.syncProgress.visibility = View.GONE
                binding.syncProgress.progress = 0
            }, 1_500)
        }
    }

    private fun confirmZeroMarker() {
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.db_marker_zero_confirm_title)
            .setMessage(R.string.db_marker_zero_confirm_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.db_marker_zero) { _, _ ->
                PreferenceManager.getDefaultSharedPreferences(requireContext())
                    .edit().putLong(PREF_MARKER, 0L).apply()
                DevLog.event("db_action", "action" to "zero_marker")
                Toast.makeText(requireContext(), R.string.db_marker_done, Toast.LENGTH_SHORT).show()
                refreshMarkers()
            }
            .show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(
            androidx.core.content.ContextCompat.getColor(requireContext(), R.color.status_error)
        )
    }

    private fun confirmMaxoutMarker() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.db_marker_maxout_confirm_title)
            .setMessage(R.string.db_marker_maxout_confirm_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.db_marker_maxout) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val maxId = app.database.observationDao().maxId()
                    PreferenceManager.getDefaultSharedPreferences(requireContext())
                        .edit().putLong(PREF_MARKER, maxId).apply()
                    DevLog.event("db_action", "action" to "maxout_marker", "new_marker" to maxId)
                    Toast.makeText(requireContext(), R.string.db_marker_done, Toast.LENGTH_SHORT).show()
                    refreshMarkers()
                }
            }
            .show()
    }

    private fun confirmClear() {
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.export_clear_confirm_title)
            .setMessage(R.string.export_clear_confirm_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.export_clear_confirm_ok) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    DevLog.event("db_action", "action" to "clear_start")
                    app.scanner.stop()
                    app.networkRepo.clearCaptureData()
                    app.forceRestartScanning()
                    // Reset the upload marker too — otherwise a fresh DB plus a
                    // stale marker would cause the next upload to look empty.
                    PreferenceManager.getDefaultSharedPreferences(requireContext())
                        .edit().putLong(PREF_MARKER, 0L).apply()
                    DevLog.event("db_action", "action" to "clear_done")
                    Toast.makeText(
                        requireContext(), R.string.export_cleared_toast, Toast.LENGTH_SHORT
                    ).show()
                    refreshAll()
                }
            }
            .show()
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(
            androidx.core.content.ContextCompat.getColor(requireContext(), R.color.status_error)
        )
    }

    private fun humanSize(bytes: Long): String {
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1 -> "%.1f MB".format(mb)
            kb >= 1 -> "%.1f KB".format(kb)
            else -> "$bytes B"
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val PREF_MARKER = "pref_wigle_upload_marker"
    }
}
