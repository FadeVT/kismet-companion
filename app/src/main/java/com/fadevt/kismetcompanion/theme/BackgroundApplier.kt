package com.fadevt.kismetcompanion.theme

import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.util.Log
import androidx.preference.PreferenceManager

/**
 * Reads the user's background prefs and applies the result as the given
 * Activity's window background. When an image is chosen, a 45% black scrim is
 * layered on top so text + icons stay legible.
 */
object BackgroundApplier {

    private const val TAG = "BackgroundApplier"
    private const val SCRIM_ARGB = 0x73000000.toInt() // ~45% black

    fun apply(activity: Activity) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
        val mode = prefs.getString("pref_bg_mode", "system") ?: "system"

        when (mode) {
            "color" -> {
                val hex = prefs.getString("pref_bg_color", "#000000") ?: "#000000"
                val color = runCatching { Color.parseColor(hex) }.getOrDefault(Color.BLACK)
                activity.window.setBackgroundDrawable(ColorDrawable(color))
            }
            "image" -> {
                val uriStr = prefs.getString("pref_bg_image_uri", null)
                val layered = if (uriStr != null) loadImageLayered(activity, Uri.parse(uriStr)) else null
                if (layered != null) {
                    activity.window.setBackgroundDrawable(layered)
                } else {
                    restoreDefault(activity)
                }
            }
            else -> restoreDefault(activity)
        }
    }

    private fun loadImageLayered(activity: Activity, uri: Uri): LayerDrawable? {
        return try {
            val bitmap = activity.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it)
            } ?: return null
            val base = BitmapDrawable(activity.resources, bitmap).apply {
                gravity = android.view.Gravity.FILL
            }
            val scrim = ColorDrawable(SCRIM_ARGB)
            LayerDrawable(arrayOf(base, scrim))
        } catch (e: Exception) {
            Log.w(TAG, "failed to load bg image: ${e.message}")
            null
        }
    }

    private fun restoreDefault(activity: Activity) {
        val typed = activity.theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowBackground))
        val resId = typed.getResourceId(0, 0)
        typed.recycle()
        if (resId != 0) {
            activity.window.setBackgroundDrawableResource(resId)
        }
    }
}
