package com.fadevt.kismetcompanion

import android.content.Context
import androidx.preference.PreferenceManager

data class KismetEndpoint(
    val host: String,
    val port: Int,
    val useTls: Boolean,
    val apiKey: String,
) {
    val httpBase: String get() = "${if (useTls) "https" else "http"}://$host:$port"
    val wsBase: String get() = "${if (useTls) "wss" else "ws"}://$host:$port"
    val isConfigured: Boolean get() = host.isNotBlank() && apiKey.isNotBlank()
}

object KismetSettings {
    fun load(context: Context): KismetEndpoint {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val host = prefs.getString("pref_host", "warpig.local").orEmpty()
        val port = prefs.getString("pref_port", "2501")?.toIntOrNull() ?: 2501
        val tls = prefs.getBoolean("pref_use_tls", false)
        val key = prefs.getString("pref_api_key", "").orEmpty()
        return KismetEndpoint(host = host, port = port, useTls = tls, apiKey = key)
    }
}
