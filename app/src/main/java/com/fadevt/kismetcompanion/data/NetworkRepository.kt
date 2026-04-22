package com.fadevt.kismetcompanion.data

import android.location.Location
import androidx.room.withTransaction
import com.fadevt.kismetcompanion.KismetAp
import com.fadevt.kismetcompanion.db.AppDatabase
import com.fadevt.kismetcompanion.db.NetworkEntity
import com.fadevt.kismetcompanion.db.ObservationEntity
import com.fadevt.kismetcompanion.db.RoutePointEntity
import kotlinx.coroutines.flow.Flow

class NetworkRepository(private val db: AppDatabase) {

    /**
     * Wipe all capture tables — observations, networks, route points, sessions.
     * Preserves filters (Hide/Block/Alert rules) and saved Kismet servers —
     * those are user configuration, not capture data.
     */
    suspend fun clearCaptureData() {
        db.withTransaction {
            db.observationDao().deleteAll()
            db.networkDao().deleteAll()
            db.routePointDao().deleteAll()
            db.sessionDao().deleteAll()
        }
    }

    suspend fun recordRoutePoint(sessionId: Long, loc: Location) {
        db.routePointDao().insert(
            RoutePointEntity(
                sessionId = sessionId,
                ts = System.currentTimeMillis() / 1000,
                lat = loc.latitude,
                lon = loc.longitude,
                altitude = if (loc.hasAltitude()) loc.altitude else null,
                accuracy = if (loc.hasAccuracy()) loc.accuracy else null,
            )
        )
    }

    suspend fun deleteSession(sessionId: Long) {
        db.withTransaction {
            db.observationDao().deleteForSession(sessionId)
            db.routePointDao().deleteForSession(sessionId)
            db.sessionDao().deleteById(sessionId)
            // Networks aren't per-session — they're cross-session aggregates,
            // so we leave them alone.
        }
    }

    fun observeLocatedInSession(sessionId: Long): Flow<List<NetworkEntity>> =
        db.networkDao().observeLocatedInSession(sessionId)

    fun observeNewCountSince(ts: Long): Flow<Int> =
        db.networkDao().observeCountSince(ts)

    fun observeCountByType(type: String): Flow<Int> =
        db.networkDao().observeCountByType(type)

    fun observeNewCountSinceByType(ts: Long, type: String): Flow<Int> =
        db.networkDao().observeCountSinceByType(ts, type)

    fun observeNewToWigleCountSinceByType(ts: Long, type: String): Flow<Int> =
        db.networkDao().observeNewToWigleCountSinceByType(ts, type)

    fun observeDistinctBssidInSession(sessionId: Long): Flow<Int> =
        db.observationDao().observeDistinctBssidInSession(sessionId)

    fun observeDistinctBssidSinceId(sinceId: Long): Flow<Int> =
        db.observationDao().observeDistinctBssidSinceId(sinceId)

    /**
     * Persist a batch of AP observations from a single Kismet poll tick.
     *
     * Phone GPS is the sole location authority — Kismet's geopoint is intentionally
     * ignored. Each observation row is stamped with [phoneLocation] (or null if the
     * phone has no fix), and the network's last/best GPS only advances when the
     * phone has a fix at this tick.
     */
    suspend fun recordBatch(
        sessionId: Long?,
        sourceServer: String?,
        aps: List<KismetAp>,
        phoneLocation: Location?,
        type: String = "ap",
    ) {
        if (aps.isEmpty()) return
        val now = System.currentTimeMillis() / 1000
        val source = "kismet"
        val pLat = phoneLocation?.latitude
        val pLon = phoneLocation?.longitude
        val pAlt = phoneLocation?.takeIf { it.hasAltitude() }?.altitude
        val pAcc = phoneLocation?.takeIf { it.hasAccuracy() }?.accuracy

        db.withTransaction {
            val networkDao = db.networkDao()
            val obsDao = db.observationDao()

            val networks = ArrayList<NetworkEntity>(aps.size)
            val observations = ArrayList<ObservationEntity>(aps.size)

            for (ap in aps) {
                val existing = networkDao.byBssid(ap.bssid)
                val firstSeen = existing?.firstSeen ?: now
                val (bestLat, bestLon, bestSignal) = pickBest(existing, ap, pLat, pLon)

                networks.add(
                    NetworkEntity(
                        bssid = ap.bssid,
                        ssid = ap.ssid.takeIf { it.isNotBlank() && it != "<hidden>" } ?: existing?.ssid,
                        manuf = ap.manuf.ifBlank { null } ?: existing?.manuf,
                        crypt = ap.crypt.ifBlank { null } ?: existing?.crypt,
                        channel = ap.channel.ifBlank { null } ?: existing?.channel,
                        frequencyKhz = if (ap.frequencyKhz > 0) ap.frequencyKhz else (existing?.frequencyKhz ?: 0L),
                        firstSeen = firstSeen,
                        lastSeen = ap.lastTime.takeIf { it > 0 } ?: now,
                        lastLat = pLat ?: existing?.lastLat,
                        lastLon = pLon ?: existing?.lastLon,
                        bestLat = bestLat,
                        bestLon = bestLon,
                        bestSignalDbm = bestSignal,
                        sourceLast = source,
                        type = type,
                    )
                )

                observations.add(
                    ObservationEntity(
                        sessionId = sessionId,
                        bssid = ap.bssid,
                        ts = ap.lastTime.takeIf { it > 0 } ?: now,
                        signalDbm = ap.signalDbm,
                        lat = pLat,
                        lon = pLon,
                        altitude = pAlt,
                        accuracy = pAcc,
                        source = source,
                        sourceServer = sourceServer,
                    )
                )
            }

            networkDao.upsertAll(networks)
            obsDao.insertAll(observations)
        }
    }

    private fun pickBest(
        existing: NetworkEntity?,
        ap: KismetAp,
        phoneLat: Double?,
        phoneLon: Double?,
    ): Triple<Double?, Double?, Int?> {
        val phoneHasGps = phoneLat != null && phoneLon != null
        val incomingSignal = ap.signalDbm
        val existingBestSignal = existing?.bestSignalDbm

        return when {
            // Phone has GPS now AND this signal beats anything we've recorded
            phoneHasGps && incomingSignal != null &&
                (existingBestSignal == null || incomingSignal > existingBestSignal) ->
                    Triple(phoneLat, phoneLon, incomingSignal)
            // Otherwise keep whatever we already had
            existing?.bestLat != null && existing.bestLon != null ->
                Triple(existing.bestLat, existing.bestLon, existingBestSignal)
            // First-time sighting with phone GPS but no prior best — use it
            phoneHasGps ->
                Triple(phoneLat, phoneLon, incomingSignal)
            else ->
                Triple(null, null, null)
        }
    }
}
