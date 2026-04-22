package com.fadevt.kismetcompanion.export

import com.fadevt.kismetcompanion.db.AppDatabase
import com.fadevt.kismetcompanion.db.WigleDiscoveredEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit

/**
 * Downloads the set of BSSIDs the user has ever uploaded to WiGLE (across
 * all devices) and writes them into `wigle_discovered`. Endpoint shape from
 * WiGLE's own app (ObservationImporter.java):
 *
 *   GET /api/v2/network/mine → { success, count, results: ["mac", ...] }
 *
 * Payload is just strings, nothing else. For heavy users it's multi-MB so
 * we insert in batches rather than one transaction.
 */
class WigleSynchronizer(private val db: AppDatabase) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    data class Result(
        val success: Boolean,
        val httpCode: Int,
        val total: Int,
        val error: String?,
    )

    /**
     * @param onProgress called with (rowsInserted, total). `total` comes from
     *   WiGLE's `count` field and is non-zero from the first callback onward.
     */
    suspend fun sync(
        apiName: String,
        apiToken: String,
        onProgress: (Int, Int) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(URL)
            .header("Authorization", Credentials.basic(apiName, apiToken))
            .header("Accept", "application/json")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                return@withContext Result(
                    success = false,
                    httpCode = response.code,
                    total = 0,
                    error = response.body?.string()?.take(200) ?: "http ${response.code}",
                )
            }
            val body = response.body?.string()
                ?: return@withContext Result(false, response.code, 0, "empty body")

            // WiGLE's payload is a single JSON object; org.json loads the whole
            // thing into memory, which is fine for the sizes we're dealing with
            // (~15MB for an 845K-entry account). Streaming parse is a future
            // optimization if we hit a memory ceiling.
            val root = org.json.JSONObject(body)
            val ok = root.optBoolean("success", false)
            val total = root.optInt("count", 0)
            if (!ok) {
                return@withContext Result(false, response.code, total, "success=false")
            }
            val results: JSONArray = root.optJSONArray("results")
                ?: return@withContext Result(false, response.code, total, "no results array")

            val now = System.currentTimeMillis() / 1000
            val batch = ArrayList<WigleDiscoveredEntity>(BATCH_SIZE)
            var inserted = 0
            for (i in 0 until results.length()) {
                val bssid = results.optString(i).lowercase()
                if (bssid.isBlank()) continue
                batch.add(WigleDiscoveredEntity(bssid = bssid, syncedAt = now))
                if (batch.size >= BATCH_SIZE) {
                    db.wigleDiscoveredDao().insertAll(batch)
                    inserted += batch.size
                    batch.clear()
                    onProgress(inserted, total)
                }
            }
            if (batch.isNotEmpty()) {
                db.wigleDiscoveredDao().insertAll(batch)
                inserted += batch.size
                onProgress(inserted, total)
            }
            Result(true, response.code, inserted, null)
        }
    }

    companion object {
        private const val URL = "https://api.wigle.net/api/v2/network/mine"
        private const val BATCH_SIZE = 2_000
    }
}
