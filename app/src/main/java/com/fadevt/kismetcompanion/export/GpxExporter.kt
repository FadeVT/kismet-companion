package com.fadevt.kismetcompanion.export

import android.content.Context
import com.fadevt.kismetcompanion.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class GpxExporter(
    private val context: Context,
    private val db: AppDatabase,
) {
    private val isoUtc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    private val nameStamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    /**
     * Writes a GPX 1.1 `<trk>` for the given session's route points and returns
     * the written file. Throws if there are no points.
     */
    suspend fun exportSession(sessionId: Long): File = withContext(Dispatchers.IO) {
        val points = db.routePointDao().forSession(sessionId)
        if (points.isEmpty()) throw IllegalStateException("no route points")

        val session = db.sessionDao().byId(sessionId)
        val start = session?.startedAt?.let { Date(it * 1000) } ?: Date()
        val stamp = nameStamp.format(start)
        val file = File(context.cacheDir, "kismet-companion-route-$stamp.gpx")

        file.bufferedWriter().use { out ->
            out.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            out.appendLine(
                """<gpx version="1.1" creator="Kismet Companion" xmlns="http://www.topografix.com/GPX/1/1">"""
            )
            out.appendLine("  <trk>")
            out.appendLine("    <name>Session $sessionId — ${isoUtc.format(start)}</name>")
            out.appendLine("    <trkseg>")
            for (p in points) {
                out.appendLine("""      <trkpt lat="${p.lat}" lon="${p.lon}">""")
                p.altitude?.let { out.appendLine("        <ele>${"%.2f".format(it)}</ele>") }
                out.appendLine("        <time>${isoUtc.format(Date(p.ts * 1000))}</time>")
                p.accuracy?.let {
                    // Kept as <hdop>-ish metadata; GPX doesn't have a dedicated
                    // "horizontal accuracy (m)" field, so this is a rough proxy.
                    out.appendLine("        <hdop>${"%.1f".format(it / 5.0)}</hdop>")
                }
                out.appendLine("      </trkpt>")
            }
            out.appendLine("    </trkseg>")
            out.appendLine("  </trk>")
            out.appendLine("</gpx>")
        }
        file
    }
}
