package com.fadevt.kismetcompanion

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.MenuItem
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.PreferenceManager
import com.fadevt.kismetcompanion.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private val app get() = application as KismetCompanionApp

    companion object {
        private const val PREF_KEEP_SCREEN_ON = "pref_keep_screen_on"
    }
    val kismetClient get() = app.kismetClient
    val locationHelper get() = app.locationHelper
    val scanner get() = app.scanner

    private val requestLocation = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        ) {
            locationHelper.start()
        }
    }

    private val requestNotifications = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* silent — notifications are a nice-to-have */ }

    private val requestBackgroundLocation = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                this,
                R.string.run_in_background_needs_perm,
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        com.fadevt.kismetcompanion.theme.BackgroundApplier.apply(this)
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.drawerLayout.setStatusBarBackground(null)

        val toggle = ActionBarDrawerToggle(
            this,
            binding.drawerLayout,
            binding.toolbar,
            R.string.nav_open,
            R.string.nav_close,
        )
        binding.drawerLayout.addDrawerListener(toggle)
        toggle.syncState()

        binding.navView.setNavigationItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_dashboard -> {
                    showFragment(DashboardFragment(), R.string.app_name)
                    item.isChecked = true
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_map -> {
                    showFragment(MapFragment(), R.string.menu_map)
                    item.isChecked = true
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_routes -> {
                    showFragment(RoutesFragment(), R.string.menu_routes)
                    item.isChecked = true
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_aps -> {
                    showFragment(ApListFragment(), R.string.menu_aps)
                    item.isChecked = true
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_database -> {
                    showFragment(DatabaseFragment(), R.string.menu_database)
                    item.isChecked = true
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_uploads -> {
                    showFragment(UploadsFragment(), R.string.menu_uploads)
                    item.isChecked = true
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_wigle_stats -> {
                    showFragment(WigleStatsFragment(), R.string.menu_wigle_stats)
                    item.isChecked = true
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_filters -> {
                    showFragment(FiltersFragment(), R.string.menu_filters)
                    item.isChecked = true
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_reconnect -> {
                    DevLog.event("manual_reconnect_drawer")
                    app.forceRestartScanning()
                    Toast.makeText(
                        this,
                        R.string.reconnecting_toast,
                        Toast.LENGTH_SHORT,
                    ).show()
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_keep_screen_on -> {
                    toggleKeepScreenOn(item)
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_settings -> {
                    startActivity(Intent(this, SettingsActivity::class.java))
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    true
                }
                R.id.nav_exit -> {
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    exitApp()
                    true
                }
                else -> false
            }
        }

        // Restore persisted keep-screen-on state on launch.
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val keepOn = prefs.getBoolean(PREF_KEEP_SCREEN_ON, false)
        applyKeepScreenOn(keepOn)
        binding.navView.menu.findItem(R.id.nav_keep_screen_on)?.let {
            tintKeepScreenOnIcon(it, keepOn)
        }

        if (savedInstanceState == null) {
            showFragment(DashboardFragment(), R.string.app_name)
            binding.navView.setCheckedItem(R.id.nav_dashboard)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                kismetClient.status.collect { status ->
                    val (text, colorRes) = when (status) {
                        is KismetStatus.Disconnected ->
                            getString(R.string.status_disconnected) to R.color.status_neutral
                        is KismetStatus.Connecting ->
                            getString(R.string.status_connecting) to R.color.status_neutral
                        is KismetStatus.Connected ->
                            getString(R.string.status_connected) to R.color.status_ok
                        is KismetStatus.Error ->
                            getString(R.string.status_error, status.message) to R.color.status_error
                    }
                    binding.statusText.text = text
                    binding.statusText.setTextColor(
                        ContextCompat.getColor(this@MainActivity, colorRes)
                    )
                }
            }
        }
    }

    private fun showFragment(fragment: Fragment, titleRes: Int) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.contentContainer, fragment)
            .commit()
        binding.toolbar.setTitle(titleRes)
    }

    /**
     * Swap in the Map fragment with a session-id argument so it draws that
     * session's route as a polyline overlay on top of whatever it's already
     * showing. Triggered by tapping a route card in RoutesFragment.
     */
    fun showMapWithRoute(sessionId: Long) {
        val frag = MapFragment().apply {
            arguments = Bundle().apply { putLong(MapFragment.ARG_ROUTE_SESSION_ID, sessionId) }
        }
        showFragment(frag, R.string.menu_map)
        binding.navView.setCheckedItem(R.id.nav_map)
    }

    private fun toggleKeepScreenOn(item: MenuItem) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val next = !prefs.getBoolean(PREF_KEEP_SCREEN_ON, false)
        prefs.edit().putBoolean(PREF_KEEP_SCREEN_ON, next).apply()
        applyKeepScreenOn(next)
        tintKeepScreenOnIcon(item, next)
        Toast.makeText(
            this,
            if (next) R.string.keep_screen_on_enabled_toast
            else R.string.keep_screen_on_disabled_toast,
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun applyKeepScreenOn(on: Boolean) {
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun tintKeepScreenOnIcon(item: MenuItem, on: Boolean) = tintToggleIcon(item, on)

    private fun tintToggleIcon(item: MenuItem, on: Boolean) {
        if (on) {
            val green = ContextCompat.getColor(this, R.color.status_ok)
            item.iconTintList = ColorStateList.valueOf(green)
            val raw = item.title?.toString() ?: return
            item.title = SpannableString(raw).apply {
                setSpan(ForegroundColorSpan(green), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else {
            item.iconTintList = null  // let the drawer's default state list take over
            val raw = item.title?.toString() ?: return
            item.title = raw  // drop the span so default text color applies
        }
    }

    private fun hasBackgroundLocationPermission(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_BACKGROUND_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun exitApp() {
        CaptureService.stop(this)
        app.scanner.stop()
        app.kismetClient.disconnect()
        finishAndRemoveTask()
    }

    override fun onBackPressed() {
        if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onStart() {
        super.onStart()
        com.fadevt.kismetcompanion.theme.BackgroundApplier.apply(this)

        if (!locationHelper.hasPermission()) {
            requestLocation.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            )
        } else {
            locationHelper.start()
            // Background location is a second, separate prompt on Android Q+.
            // Ask once when we have fine location but not the "all the time" grant.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q &&
                !hasBackgroundLocationPermission()
            ) {
                requestBackgroundLocation.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val status = androidx.core.content.ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            )
            if (status != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        // Picks up newly-configured host/api key after returning from Settings.
        // Idempotent if the endpoint hasn't changed — won't restart the session.
        app.startScanningIfConfigured()

        // Always-on foreground service: survives screen-off and app backgrounding.
        // Exit from the drawer is the only way to stop it.
        if (locationHelper.hasPermission()) {
            CaptureService.start(this)
        }

        // OxygenOS is aggressive about doze even on foreground services.
        // Ask the system to exempt us, once, unless the user already granted it.
        requestBatteryOptimizationExemptionOnce()

        // Snapshot permission + doze state for post-drive forensics.
        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        DevLog.event(
            "permissions",
            "fine_location" to locationHelper.hasPermission(),
            "background_location" to hasBackgroundLocationPermission(),
            "battery_optimized" to (pm?.isIgnoringBatteryOptimizations(packageName) == false),
            "post_notifications" to (
                android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED
            ),
        )
    }

    private fun requestBatteryOptimizationExemptionOnce() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        if (prefs.getBoolean("pref_battopt_asked", false)) return
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            prefs.edit().putBoolean("pref_battopt_asked", true).apply()
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName"))
            )
            prefs.edit().putBoolean("pref_battopt_asked", true).apply()
        } catch (_: Throwable) {
            // Some OEMs hide the intent; fall back silently.
        }
    }
}
