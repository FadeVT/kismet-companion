package com.fadevt.kismetcompanion.export

import android.content.Context
import android.os.Build
import com.fadevt.kismetcompanion.BuildConfig
import com.fadevt.kismetcompanion.db.AppDatabase
import com.fadevt.kismetcompanion.db.NetworkEntity
import com.fadevt.kismetcompanion.db.ObservationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Writes CSV exports of the app's database to its cache dir. Callers share the
 * resulting [File] via [androidx.core.content.FileProvider].
 */
class CsvExporter(
    private val context: Context,
    private val db: AppDatabase,
) {
    private val isoUtc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }

    /** Raw `observations` table dump — for verifying the scanner is writing what we expect. */
    suspend fun exportObservations(): File = withContext(Dispatchers.IO) {
        val file = newFile("observations")
        file.bufferedWriter().use { out ->
            out.appendLine(
                "id,session_id,bssid,ts_iso,ts_epoch,signal_dbm,lat,lon,altitude,accuracy,source,source_server"
            )
            var sinceId = 0L
            while (true) {
                val batch = db.observationDao().batchAfter(sinceId, BATCH_SIZE)
                if (batch.isEmpty()) break
                for (o in batch) out.appendLine(o.toCsv())
                sinceId = batch.last().id
            }
        }
        file
    }

    /** Raw `networks` table dump — one row per BSSID with aggregated best/last GPS. */
    suspend fun exportNetworks(): File = withContext(Dispatchers.IO) {
        val file = newFile("networks")
        file.bufferedWriter().use { out ->
            out.appendLine(
                "bssid,ssid,manuf,crypt,channel,freq_khz,first_seen_iso,last_seen_iso," +
                    "last_lat,last_lon,best_lat,best_lon,best_signal_dbm,source_last"
            )
            var offset = 0
            while (true) {
                val page = db.networkDao().page(offset, BATCH_SIZE)
                if (page.isEmpty()) break
                for (n in page) out.appendLine(n.toCsv())
                offset += page.size
            }
        }
        file
    }

    /**
     * wiglecsv — one row per observation that has phone GPS, formatted to the
     * WiGLE upload spec. [sinceId] filters to observations with id > sinceId,
     * so uploads can advance a "highest uploaded" marker instead of resending
     * every observation every time. Pass 0 for a full dump.
     *
     * Also returns the max observation id actually written, so the caller can
     * advance its marker only on successful upload.
     */
    data class WiglecsvResult(val file: File, val maxObservationId: Long, val rowCount: Int)

    suspend fun exportWiglecsv(sinceId: Long = 0L): WiglecsvResult = withContext(Dispatchers.IO) {
        val file = newFile("wigle")
        var maxId = sinceId
        var rowCount = 0
        file.bufferedWriter().use { out ->
            val header = "WigleWifi-1.6" +
                ",appRelease=${BuildConfig.VERSION_NAME}" +
                ",model=${esc(Build.MODEL)}" +
                ",release=${esc(Build.VERSION.RELEASE)}" +
                ",device=${esc(Build.DEVICE)}" +
                ",display=${esc(Build.DISPLAY)}" +
                ",board=${esc(Build.BOARD)}" +
                ",brand=${esc(Build.BRAND)}" +
                ",star=Sol,body=3,subBody=0"
            out.appendLine(header)
            out.appendLine(
                "MAC,SSID,AuthMode,FirstSeen,Channel,Frequency,RSSI," +
                    "CurrentLatitude,CurrentLongitude,AltitudeMeters,AccuracyMeters,RCOIs,MfgrId,Type"
            )

            var cursor = sinceId
            while (true) {
                val batch = db.observationDao().batchAfter(cursor, BATCH_SIZE)
                if (batch.isEmpty()) break
                // Pull the network rows we need for this batch in bulk.
                val bssids = batch.map { it.bssid }.distinct()
                val networksByBssid = HashMap<String, NetworkEntity>(bssids.size)
                for (b in bssids) db.networkDao().byBssid(b)?.let { networksByBssid[b] = it }

                for (o in batch) {
                    val oLat = o.lat ?: continue
                    val oLon = o.lon ?: continue
                    val n = networksByBssid[o.bssid] ?: continue
                    // wiglecsv is AP-only. Clients in our DB are not access points
                    // and would pollute WiGLE's dataset if uploaded as WIFI rows.
                    if (n.type != "ap") continue
                    out.appendLine(wigleRow(o, n, oLat, oLon))
                    rowCount++
                }
                cursor = batch.last().id
                if (cursor > maxId) maxId = cursor
            }
        }
        WiglecsvResult(file = file, maxObservationId = maxId, rowCount = rowCount)
    }

    private fun ObservationEntity.toCsv(): String = buildString {
        append(id); comma()
        append(sessionId ?: ""); comma()
        append(esc(bssid)); comma()
        append(isoUtc.format(Date(ts * 1000))); comma()
        append(ts); comma()
        append(signalDbm ?: ""); comma()
        append(lat ?: ""); comma()
        append(lon ?: ""); comma()
        append(altitude ?: ""); comma()
        append(accuracy ?: ""); comma()
        append(esc(source)); comma()
        append(esc(sourceServer ?: ""))
    }

    private fun NetworkEntity.toCsv(): String = buildString {
        append(esc(bssid)); comma()
        append(esc(ssid ?: "")); comma()
        append(esc(manuf ?: "")); comma()
        append(esc(crypt ?: "")); comma()
        append(esc(channel ?: "")); comma()
        append(frequencyKhz); comma()
        append(isoUtc.format(Date(firstSeen * 1000))); comma()
        append(isoUtc.format(Date(lastSeen * 1000))); comma()
        append(lastLat ?: ""); comma()
        append(lastLon ?: ""); comma()
        append(bestLat ?: ""); comma()
        append(bestLon ?: ""); comma()
        append(bestSignalDbm ?: ""); comma()
        append(esc(sourceLast))
    }

    private fun wigleRow(
        o: ObservationEntity,
        n: NetworkEntity,
        lat: Double,
        lon: Double,
    ): String {
        val firstSeen = isoUtc.format(Date(n.firstSeen * 1000))
        val channel = n.channel.orEmpty()
        val freqMhz = if (n.frequencyKhz > 0) (n.frequencyKhz / 1000).toString() else ""
        val auth = wiglecsvAuth(n.crypt)
        return buildString {
            append(esc(n.bssid)); comma()
            append(esc(n.ssid ?: "")); comma()
            append(esc(auth)); comma()
            append(firstSeen); comma()
            append(channel); comma()
            append(freqMhz); comma()
            append(o.signalDbm ?: ""); comma()
            append(lat); comma()
            append(lon); comma()
            append(o.altitude ?: ""); comma()
            append(o.accuracy ?: ""); comma()
            append(""); comma()         // RCOIs — not tracked
            append(""); comma()         // MfgrId — BLE-only, not tracked
            append("WIFI")
        }
    }

    private fun wiglecsvAuth(crypt: String?): String {
        // WiGLE expects [ESS] on every infrastructure AP row. Open networks
        // already get [ESS]; encrypted networks get their crypto tokens first
        // then [ESS] appended if not already present.
        if (crypt.isNullOrBlank()) return "[ESS]"
        val parts = crypt.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
        val formatted = parts.joinToString("") { "[${it.uppercase()}]" }
        return if (formatted.contains("[ESS]")) formatted else "$formatted[ESS]"
    }

    private fun StringBuilder.comma() = append(',')

    private fun esc(s: String): String {
        if (s.isEmpty()) return ""
        val needsQuote = s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (!needsQuote) s else "\"" + s.replace("\"", "\"\"") + "\""
    }

    private fun newFile(kind: String): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return File(dir, "kismet-companion-$kind-$stamp.csv")
    }

    companion object {
        private const val BATCH_SIZE = 2_000
    }
}
