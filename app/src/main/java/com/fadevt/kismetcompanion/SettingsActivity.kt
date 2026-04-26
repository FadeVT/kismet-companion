package com.fadevt.kismetcompanion

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import com.fadevt.kismetcompanion.data.KismetServerRepository
import com.fadevt.kismetcompanion.db.KismetServerEntity
import com.fadevt.kismetcompanion.theme.BackgroundApplier
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class SettingsActivity :
    AppCompatActivity(),
    PreferenceFragmentCompat.OnPreferenceStartScreenCallback {

    private var pickingImageFor: SettingsFragment? = null

    private val pickImage = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        val fragment = pickingImageFor
        pickingImageFor = null
        if (uri != null) {
            val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
            PreferenceManager.getDefaultSharedPreferences(this).edit()
                .putString("pref_bg_image_uri", uri.toString())
                .putString("pref_bg_mode", "image")
                .apply()
            Toast.makeText(this, R.string.prefs_bg_image_selected, Toast.LENGTH_SHORT).show()
            fragment?.refreshBackgroundSummary()
            BackgroundApplier.apply(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        BackgroundApplier.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.settingsToolbar)
        toolbar.setNavigationOnClickListener {
            if (supportFragmentManager.backStackEntryCount > 0) {
                supportFragmentManager.popBackStack()
            } else {
                finish()
            }
        }
        supportFragmentManager.addOnBackStackChangedListener {
            val count = supportFragmentManager.backStackEntryCount
            toolbar.title = if (count == 0) {
                getString(R.string.settings_title)
            } else {
                val tag = supportFragmentManager.getBackStackEntryAt(count - 1).name
                when (tag) {
                    "data_sources" -> getString(R.string.menu_data_sources)
                    "log_formats" -> getString(R.string.menu_log_formats)
                    "maps" -> getString(R.string.prefs_maps_title)
                    "about" -> getString(R.string.prefs_about_title)
                    "screen_general" -> getString(R.string.prefs_general_title)
                    "screen_kismet" -> getString(R.string.prefs_kismet_title)
                    "screen_server" -> getString(R.string.prefs_server_title)
                    "screen_wigle" -> getString(R.string.prefs_wigle_title)
                    else -> getString(R.string.settings_title)
                }
            }
        }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.settingsContainer, SettingsFragment())
                .commit()
        }
    }

    override fun onPreferenceStartScreen(
        caller: PreferenceFragmentCompat,
        pref: PreferenceScreen,
    ): Boolean {
        val frag = SettingsFragment().apply {
            arguments = Bundle().apply {
                putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pref.key)
            }
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.settingsContainer, frag, pref.key)
            .addToBackStack(pref.key)
            .commit()
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.settingsToolbar)
            .title = pref.title
        return true
    }

    fun requestPickImage(fragment: SettingsFragment) {
        pickingImageFor = fragment
        pickImage.launch(
            PickVisualMediaRequest(
                ActivityResultContracts.PickVisualMedia.ImageOnly
            )
        )
    }

    fun openFragment(fragment: androidx.fragment.app.Fragment, title: String, tag: String) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.settingsContainer, fragment, tag)
            .addToBackStack(tag)
            .commit()
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.settingsToolbar)
            .title = title
    }

    class SettingsFragment : PreferenceFragmentCompat() {

        private var prefsListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
        private val app get() = requireActivity().application as KismetCompanionApp

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.preferences, rootKey)

            findPreference<Preference>("pref_bg_pick_image")?.setOnPreferenceClickListener {
                (requireActivity() as? SettingsActivity)?.requestPickImage(this)
                true
            }

            findPreference<Preference>("pref_bg_clear_image")?.setOnPreferenceClickListener {
                PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                    .remove("pref_bg_image_uri")
                    .apply()
                Toast.makeText(requireContext(), R.string.prefs_bg_image_cleared, Toast.LENGTH_SHORT).show()
                BackgroundApplier.apply(requireActivity())
                true
            }

            findPreference<Preference>("pref_add_new_server")?.setOnPreferenceClickListener {
                showEditServerDialog(existing = null)
                true
            }

            findPreference<Preference>("pref_open_maps")?.setOnPreferenceClickListener {
                (requireActivity() as? SettingsActivity)?.openFragment(
                    MapsSettingsFragment(),
                    getString(R.string.prefs_maps_title),
                    "maps",
                )
                true
            }

            findPreference<Preference>("pref_open_about")?.setOnPreferenceClickListener {
                (requireActivity() as? SettingsActivity)?.openFragment(
                    AboutFragment(),
                    getString(R.string.prefs_about_title),
                    "about",
                )
                true
            }

            findPreference<Preference>("pref_open_data_sources")?.setOnPreferenceClickListener {
                (requireActivity() as? SettingsActivity)?.openFragment(
                    DataSourcesFragment(),
                    getString(R.string.menu_data_sources),
                    "data_sources",
                )
                true
            }

            findPreference<Preference>("pref_open_log_formats")?.setOnPreferenceClickListener {
                (requireActivity() as? SettingsActivity)?.openFragment(
                    LogFormatsFragment(),
                    getString(R.string.menu_log_formats),
                    "log_formats",
                )
                true
            }

            // Server sub-page: keep the Saved Servers category in sync with DB
            // and reflect the active connection in its own row.
            if (rootKey == "screen_server") {
                viewLifecycleOwnerSafeCollect()
                refreshActiveServerSummary()
            }

            val prefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                when (key) {
                    "pref_theme" -> ThemeApplier.applyFromPrefs(requireContext())
                    "pref_bg_mode", "pref_bg_color", "pref_bg_image_uri" -> {
                        BackgroundApplier.apply(requireActivity())
                    }
                }
            }
            PreferenceManager.getDefaultSharedPreferences(requireContext())
                .registerOnSharedPreferenceChangeListener(prefsListener)
            this.prefsListener = prefsListener
        }

        private fun viewLifecycleOwnerSafeCollect() {
            lifecycleScope.launch {
                app.serverRepo.observeAll().collect { servers -> rebuildSavedServers(servers) }
            }
        }

        private fun rebuildSavedServers(servers: List<KismetServerEntity>) {
            val category = findPreference<PreferenceCategory>("category_saved_servers") ?: return
            // Saved servers list up top; keep the "Add new server" action at the very bottom of the category.
            val keep = category.findPreference<Preference>("pref_add_new_server")
            category.removeAll()
            val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
            val activeHost = prefs.getString("pref_host", "").orEmpty()
            val activeKey = prefs.getString("pref_api_key", "").orEmpty()
            for (server in servers) {
                val isActive = server.host == activeHost && server.apiKey == activeKey
                val row = Preference(category.context).apply {
                    key = "saved_server_${server.id}"
                    title = if (isActive) "✓ ${server.label}" else server.label
                    summary = buildString {
                        append("${server.host}:${server.port}")
                        if (server.useTls) append("  •  TLS")
                        if (server.apiKey.isNotBlank()) append("  •  key set")
                    }
                    isIconSpaceReserved = false
                    setOnPreferenceClickListener {
                        showServerActionDialog(server)
                        true
                    }
                }
                category.addPreference(row)
            }
            keep?.let { category.addPreference(it) }
        }

        private fun refreshActiveServerSummary() {
            val pref = findPreference<Preference>("pref_active_server_summary") ?: return
            val prefs = PreferenceManager.getDefaultSharedPreferences(requireContext())
            val host = prefs.getString("pref_host", "").orEmpty().trim()
            val port = prefs.getString("pref_port", "2501")?.toIntOrNull() ?: 2501
            val tls = prefs.getBoolean("pref_use_tls", false)
            val key = prefs.getString("pref_api_key", "").orEmpty().trim()
            pref.summary = if (host.isBlank() || key.isBlank()) {
                getString(R.string.prefs_active_server_none)
            } else {
                // Find a matching saved server to render its label, otherwise "current".
                // DB lookup is cheap and this only runs when the screen opens.
                var label = "current"
                lifecycleScope.launch {
                    val servers = app.serverRepo.snapshot()
                    val match = servers.firstOrNull { it.host == host && it.apiKey == key }
                    if (match != null) label = match.label
                    val tlsSuffix = if (tls) getString(R.string.prefs_active_server_tls_suffix) else ""
                    pref.summary = getString(
                        R.string.prefs_active_server_summary_fmt,
                        label, host, port, tlsSuffix,
                    )
                }
                // initial synchronous placeholder
                val tlsSuffix = if (tls) getString(R.string.prefs_active_server_tls_suffix) else ""
                getString(R.string.prefs_active_server_summary_fmt, label, host, port, tlsSuffix)
            }
        }

        private fun showServerActionDialog(server: KismetServerEntity) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(server.label)
                .setItems(
                    arrayOf(
                        getString(R.string.prefs_server_action_load),
                        getString(R.string.prefs_server_action_edit),
                        getString(R.string.prefs_server_action_delete),
                    )
                ) { _, which ->
                    when (which) {
                        0 -> loadServer(server)
                        1 -> showEditServerDialog(existing = server)
                        2 -> deleteServer(server)
                    }
                }
                .setNegativeButton(R.string.prefs_server_action_cancel, null)
                .show()
        }

        private fun loadServer(server: KismetServerEntity) {
            PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                .putString("pref_host", server.host)
                .putString("pref_port", server.port.toString())
                .putBoolean("pref_use_tls", server.useTls)
                .putString("pref_api_key", server.apiKey)
                .apply()
            // Writing prefs alone doesn't kick the scanner — it's a long-lived
            // app-scope object that only re-reads endpoint config on
            // MainActivity.onStart. Force a restart explicitly so "Set active"
            // produces a visible reconnect attempt instead of silently
            // mutating prefs while the dashboard stays Disconnected.
            app.forceRestartScanning()
            refreshActiveServerSummary()
            lifecycleScope.launch {
                rebuildSavedServers(app.serverRepo.snapshot())
            }
            Toast.makeText(
                requireContext(),
                getString(R.string.prefs_server_loaded, server.label),
                Toast.LENGTH_SHORT
            ).show()
        }

        private fun deleteServer(server: KismetServerEntity) {
            lifecycleScope.launch {
                app.serverRepo.delete(server.id)
                Toast.makeText(
                    requireContext(),
                    getString(R.string.prefs_server_deleted, server.label),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        private fun showEditServerDialog(existing: KismetServerEntity?) {
            val ctx = requireContext()
            val view = layoutInflater.inflate(R.layout.dialog_edit_server, null)
            val labelEt = view.findViewById<TextInputEditText>(R.id.dlgLabel)
            val hostEt = view.findViewById<TextInputEditText>(R.id.dlgHost)
            val portEt = view.findViewById<TextInputEditText>(R.id.dlgPort)
            val apiKeyEt = view.findViewById<TextInputEditText>(R.id.dlgApiKey)
            val tlsSwitch = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.dlgUseTls)

            // Pre-populate from either the record being edited OR the current prefs
            // (for the first-time "Add" case, materializes live config into a bookmark).
            if (existing != null) {
                labelEt.setText(existing.label)
                hostEt.setText(existing.host)
                portEt.setText(existing.port.toString())
                apiKeyEt.setText(existing.apiKey)
                tlsSwitch.isChecked = existing.useTls
            } else {
                val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
                val h = prefs.getString("pref_host", "").orEmpty()
                val p = prefs.getString("pref_port", "2501").orEmpty()
                val k = prefs.getString("pref_api_key", "").orEmpty()
                val t = prefs.getBoolean("pref_use_tls", false)
                if (h.isNotBlank()) hostEt.setText(h)
                if (p.isNotBlank()) portEt.setText(p)
                if (k.isNotBlank()) apiKeyEt.setText(k)
                tlsSwitch.isChecked = t
            }

            val titleRes = if (existing == null) R.string.dlg_server_title_new else R.string.dlg_server_title_edit

            MaterialAlertDialogBuilder(ctx)
                .setTitle(titleRes)
                .setView(view)
                .setPositiveButton(R.string.dlg_server_save_and_activate) { _, _ ->
                    val label = labelEt.text?.toString()?.trim().orEmpty()
                    val host = hostEt.text?.toString()?.trim().orEmpty()
                    val port = portEt.text?.toString()?.trim()?.toIntOrNull() ?: 2501
                    val apiKey = apiKeyEt.text?.toString()?.trim().orEmpty()
                    val useTls = tlsSwitch.isChecked
                    if (label.isBlank() || host.isBlank() || apiKey.isBlank()) {
                        Toast.makeText(ctx, R.string.dlg_server_missing, Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    lifecycleScope.launch {
                        if (existing == null) {
                            app.serverRepo.save(label, host, port, useTls, apiKey)
                        } else {
                            app.serverRepo.update(existing.id, label, host, port, useTls, apiKey)
                        }
                        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                            .putString("pref_host", host)
                            .putString("pref_port", port.toString())
                            .putBoolean("pref_use_tls", useTls)
                            .putString("pref_api_key", apiKey)
                            .apply()
                        app.forceRestartScanning()
                        Toast.makeText(
                            ctx,
                            getString(R.string.prefs_server_saved, label),
                            Toast.LENGTH_SHORT
                        ).show()
                        refreshActiveServerSummary()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        override fun onDestroy() {
            prefsListener?.let {
                PreferenceManager.getDefaultSharedPreferences(requireContext())
                    .unregisterOnSharedPreferenceChangeListener(it)
            }
            super.onDestroy()
        }

        fun refreshBackgroundSummary() { /* no-op */ }
    }
}
