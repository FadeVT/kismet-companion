package com.fadevt.kismetcompanion.export

import com.fadevt.kismetcompanion.WigleStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class WigleStatsFetcher {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    sealed class Result {
        data class Ok(val stats: WigleStats) : Result()
        data class Http(val code: Int, val body: String) : Result()
        data class Error(val message: String) : Result()
    }

    suspend fun fetch(apiName: String, apiToken: String): Result = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(URL)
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
                    return@runCatching Result.Http(response.code, "success=false: ${body.take(200)}")
                }
                val stats = root.optJSONObject("statistics") ?: JSONObject()
                Result.Ok(
                    WigleStats(
                        user = root.optString("user", ""),
                        rank = root.optLong("rank", 0),
                        prevRank = stats.optLong("prevRank", 0),
                        monthRank = root.optLong("monthRank", 0),
                        prevMonthRank = stats.optLong("prevMonthRank", 0),
                        discoveredWiFi = stats.optLong("discoveredWiFi", 0),
                        discoveredWiFiGPS = stats.optLong("discoveredWiFiGPS", 0),
                        totalWiFiLocations = stats.optLong("totalWiFiLocations", 0),
                        eventMonthCount = stats.optLong("eventMonthCount", 0),
                        eventPrevMonthCount = stats.optLong("eventPrevMonthCount", 0),
                        firstTransactionId = stats.optString("first").takeIf { it.isNotBlank() },
                        lastTransactionId = stats.optString("last").takeIf { it.isNotBlank() },
                    )
                )
            }
        }.getOrElse { t ->
            Result.Error(t.message ?: t.javaClass.simpleName)
        }
    }

    companion object {
        private const val URL = "https://api.wigle.net/api/v2/stats/user"
    }
}
