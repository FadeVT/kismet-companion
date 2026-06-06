package com.fadevt.kismetcompanion

import android.content.Context
import androidx.preference.PreferenceManager
import com.fadevt.kismetcompanion.db.AppDatabase
import com.fadevt.kismetcompanion.db.FilterEntity
import com.fadevt.kismetcompanion.db.KismetServerEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Self-contained JSON backup of every user-configured piece of state:
 * SharedPreferences, saved Kismet servers, and Hide/Block/Alert filter rules.
 *
 * Capture data (observations, networks, sessions, route_points, wigle_*) is
 * deliberately excluded — that's what the wiglecsv export is for. This is
 * settings only: enough to land on a fresh install of the app and have the
 * user's environment reconstructed.
 *
 * Background-image source URI is preserved as part of preferences. The actual
 * image bytes are not embedded — if the URI is still resolvable on the importing
 * device the picture comes back, otherwise the user re-picks.
 *
 * API keys (Kismet + WiGLE token) ride along in plaintext — backups are the
 * user's responsibility to store privately.
 */
object SettingsBackup {
    const val SCHEMA_VERSION = 1

    data class ImportSummary(val preferences: Int, val servers: Int, val filters: Int)

    suspend fun export(ctx: Context, db: AppDatabase): String = withContext(Dispatchers.IO) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val prefsObj = JSONObject()
        for ((key, value) in prefs.all) {
            val entry = encodePref(value) ?: continue
            prefsObj.put(key, entry)
        }

        val serversArr = JSONArray()
        db.kismetServerDao().all().forEach { s ->
            serversArr.put(JSONObject().apply {
                put("label", s.label)
                put("host", s.host)
                put("port", s.port)
                put("useTls", s.useTls)
                put("apiKey", s.apiKey)
                put("createdAt", s.createdAt)
            })
        }

        val filtersArr = JSONArray()
        db.filterDao().all().forEach { f ->
            filtersArr.put(JSONObject().apply {
                put("kind", f.kind)
                put("patternType", f.patternType)
                put("pattern", f.pattern)
                put("createdAt", f.createdAt)
            })
        }

        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        JSONObject().apply {
            put("schema", "kismet-companion-settings")
            put("version", SCHEMA_VERSION)
            put("appVersion", BuildConfig.VERSION_NAME)
            put("appVersionCode", BuildConfig.VERSION_CODE)
            put("exportedAt", isoFmt.format(Date()))
            put("preferences", prefsObj)
            put("kismetServers", serversArr)
            put("filters", filtersArr)
        }.toString(2)
    }

    suspend fun import(ctx: Context, db: AppDatabase, json: String): ImportSummary = withContext(Dispatchers.IO) {
        val root = JSONObject(json)
        val v = root.optInt("version", 0)
        require(v == SCHEMA_VERSION) {
            "Unsupported backup version $v (this build expects $SCHEMA_VERSION)"
        }

        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val prefsObj = root.optJSONObject("preferences") ?: JSONObject()
        // Wipe first so keys absent from the backup don't linger from the
        // pre-import state. Settings semantics, not merge.
        val editor = prefs.edit().clear()
        var prefCount = 0
        prefsObj.keys().forEach { key ->
            val entry = prefsObj.optJSONObject(key) ?: return@forEach
            if (applyPref(editor, key, entry)) prefCount++
        }
        editor.commit()

        val serversArr = root.optJSONArray("kismetServers") ?: JSONArray()
        db.kismetServerDao().deleteAll()
        var serverCount = 0
        for (i in 0 until serversArr.length()) {
            val s = serversArr.optJSONObject(i) ?: continue
            db.kismetServerDao().insert(
                KismetServerEntity(
                    label = s.optString("label"),
                    host = s.optString("host"),
                    port = s.optInt("port"),
                    useTls = s.optBoolean("useTls"),
                    apiKey = s.optString("apiKey"),
                    createdAt = s.optLong("createdAt", System.currentTimeMillis() / 1000),
                )
            )
            serverCount++
        }

        val filtersArr = root.optJSONArray("filters") ?: JSONArray()
        db.filterDao().deleteAll()
        var filterCount = 0
        for (i in 0 until filtersArr.length()) {
            val f = filtersArr.optJSONObject(i) ?: continue
            db.filterDao().insert(
                FilterEntity(
                    kind = f.optString("kind"),
                    patternType = f.optString("patternType"),
                    pattern = f.optString("pattern"),
                    createdAt = f.optLong("createdAt", System.currentTimeMillis() / 1000),
                )
            )
            filterCount++
        }

        ImportSummary(prefCount, serverCount, filterCount)
    }

    private fun encodePref(value: Any?): JSONObject? {
        val entry = JSONObject()
        when (value) {
            is String -> { entry.put("type", "string"); entry.put("value", value) }
            is Boolean -> { entry.put("type", "bool"); entry.put("value", value) }
            is Int -> { entry.put("type", "int"); entry.put("value", value) }
            is Long -> { entry.put("type", "long"); entry.put("value", value) }
            is Float -> { entry.put("type", "float"); entry.put("value", value.toDouble()) }
            is Set<*> -> {
                entry.put("type", "stringSet")
                val arr = JSONArray()
                value.forEach { if (it is String) arr.put(it) }
                entry.put("value", arr)
            }
            else -> return null
        }
        return entry
    }

    private fun applyPref(
        editor: android.content.SharedPreferences.Editor,
        key: String,
        entry: JSONObject,
    ): Boolean {
        return try {
            when (entry.optString("type")) {
                "string" -> editor.putString(key, entry.optString("value"))
                "bool" -> editor.putBoolean(key, entry.optBoolean("value"))
                "int" -> editor.putInt(key, entry.optInt("value"))
                "long" -> editor.putLong(key, entry.optLong("value"))
                "float" -> editor.putFloat(key, entry.optDouble("value").toFloat())
                "stringSet" -> {
                    val arr = entry.optJSONArray("value") ?: JSONArray()
                    val set = HashSet<String>(arr.length())
                    for (i in 0 until arr.length()) set.add(arr.optString(i))
                    editor.putStringSet(key, set)
                }
                else -> return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }
}
