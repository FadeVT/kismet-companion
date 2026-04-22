package com.fadevt.kismetcompanion.export

import com.fadevt.kismetcompanion.UploadTransaction
import com.fadevt.kismetcompanion.UploadsPage
import com.fadevt.kismetcompanion.UploadsQueueDepths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Pulls paginated upload history from WiGLE.
 *
 * URL: `GET https://api.wigle.net/api/v2/file/transactions?pagestart=X&pageend=Y`
 * Auth: Basic (same API Name + Token we use everywhere else).
 */
class WigleUploadsFetcher {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    sealed class Result {
        data class Ok(val page: UploadsPage) : Result()
        data class Http(val code: Int, val body: String) : Result()
        data class Error(val message: String) : Result()
    }

    suspend fun fetch(
        apiName: String,
        apiToken: String,
        pageStart: Long,
        pageEnd: Long,
    ): Result = withContext(Dispatchers.IO) {
        runCatching {
            val url = "$URL?pagestart=$pageStart&pageend=$pageEnd"
            val request = Request.Builder()
                .url(url)
                .header("Authorization", Credentials.basic(apiName, apiToken))
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@runCatching Result.Http(response.code, body.take(200))
                }
                val root = JSONObject(body)
                if (!root.optBoolean("success", false)) {
                    return@runCatching Result.Http(
                        response.code,
                        "success=false: ${body.take(200)}",
                    )
                }
                Result.Ok(parsePage(root))
            }
        }.getOrElse { t ->
            Result.Error(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun parsePage(root: JSONObject): UploadsPage {
        val queue = UploadsQueueDepths(
            processing = root.optLong("processingQueueDepth", 0),
            trilateration = root.optLong("trilaterationQueueDepth", 0),
            geo = root.optLong("geoQueueDepth", 0),
        )
        val results: JSONArray = root.optJSONArray("results") ?: JSONArray()
        val items = (0 until results.length()).map { parseItem(results.getJSONObject(it)) }
        return UploadsPage(items = items, queue = queue)
    }

    private fun parseItem(o: JSONObject): UploadTransaction {
        val status = UploadTransaction.Status.fromCode(o.optString("status", "?"))
        return UploadTransaction(
            transid = o.optString("transid", ""),
            fileName = o.optString("fileName", ""),
            fileSize = o.optLong("fileSize", 0),
            status = status,
            humanReadableStatus = humanize(status),
            percentDone = o.optInt("percentDone", 0),
            wait = o.optLong("wait", 0),

            totalWifi = o.optLong("total", 0),
            totalWifiGps = o.optLong("totalGps", 0),
            newWifi = o.optLong("discovered", 0),
            newWifiGps = o.optLong("discoveredGps", 0),

            totalBt = o.optLong("btTotal", 0),
            totalBtGps = o.optLong("btTotalGps", 0),
            newBt = o.optLong("btDiscovered", 0),
            newBtGps = o.optLong("btDiscoveredGps", 0),

            totalCell = o.optLong("genTotal", 0),
            totalCellGps = o.optLong("genTotalGps", 0),
            newCell = o.optLong("genDiscovered", 0),
            newCellGps = o.optLong("genDiscoveredGps", 0),
        )
    }

    private fun humanize(s: UploadTransaction.Status): String = when (s) {
        UploadTransaction.Status.QUEUED -> "Queued"
        UploadTransaction.Status.PARSING -> "Parsing"
        UploadTransaction.Status.TRILATERATING -> "Trilaterating"
        UploadTransaction.Status.STATS -> "Stats"
        UploadTransaction.Status.SUCCESS -> "Completed"
        UploadTransaction.Status.FAILED -> "Failed"
        UploadTransaction.Status.ARCHIVE -> "Archiving"
        UploadTransaction.Status.CATALOG -> "Cataloging"
        UploadTransaction.Status.GEOINDEX -> "Geo-indexing"
        UploadTransaction.Status.UNKNOWN -> "Unknown"
    }

    companion object {
        private const val URL = "https://api.wigle.net/api/v2/file/transactions"
        const val PAGE_SIZE = 100
    }
}
