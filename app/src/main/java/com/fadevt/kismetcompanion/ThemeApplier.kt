package com.fadevt.kismetcompanion

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.preference.PreferenceManager

object ThemeApplier {
    fun applyFromPrefs(context: Context) {
        val mode = PreferenceManager.getDefaultSharedPreferences(context)
            .getString("pref_theme", "system") ?: "system"
        val value = when (mode) {
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            "dark" -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(value)
    }
}
