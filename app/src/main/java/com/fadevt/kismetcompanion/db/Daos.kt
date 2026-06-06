package com.fadevt.kismetcompanion.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Insert
    suspend fun insert(session: SessionEntity): Long

    @Query("UPDATE sessions SET endedAt = :endedAt WHERE id = :id")
    suspend fun end(id: Long, endedAt: Long)

    @Query("SELECT * FROM sessions ORDER BY startedAt DESC")
    fun observeAll(): Flow<List<SessionEntity>>

    @Query("SELECT COUNT(*) FROM sessions")
    suspend fun count(): Int

    @Query("SELECT * FROM sessions WHERE id = :id")
    suspend fun byId(id: Long): SessionEntity?

    @Query("DELETE FROM sessions")
    suspend fun deleteAll()

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface NetworkDao {
    @Upsert
    suspend fun upsert(network: NetworkEntity)

    @Upsert
    suspend fun upsertAll(networks: List<NetworkEntity>)

    @Query("SELECT * FROM networks WHERE bssid = :bssid")
    suspend fun byBssid(bssid: String): NetworkEntity?

    @Query("SELECT COUNT(*) FROM networks")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM networks WHERE type = :type")
    fun observeCountByType(type: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM networks WHERE firstSeen >= :since AND type = :type")
    fun observeCountSinceByType(since: Long, type: String): Flow<Int>

    /**
     * Networks first-seen since [since] of [type] that are NOT in the user's
     * WiGLE-discovered set — i.e. "new to WiGLE globally for this user,"
     * not just "new to this device's local DB." Empty `wigle_discovered`
     * table degenerates cleanly to the same answer as `observeCountSinceByType`.
     */
    @Query(
        """
        SELECT COUNT(*) FROM networks
        WHERE firstSeen >= :since
          AND type = :type
          AND bssid NOT IN (SELECT bssid FROM wigle_discovered)
        """
    )
    fun observeNewToWigleCountSinceByType(since: Long, type: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM networks WHERE firstSeen >= :since")
    fun observeCountSince(since: Long): Flow<Int>

    @Query("SELECT * FROM networks ORDER BY bssid ASC LIMIT :limit OFFSET :offset")
    suspend fun page(offset: Int, limit: Int): List<NetworkEntity>

    @Query("SELECT * FROM networks WHERE bestLat IS NOT NULL AND bestLon IS NOT NULL")
    fun observeLocated(): Flow<List<NetworkEntity>>

    @Query(
        """
        SELECT n.* FROM networks n
        WHERE n.bestLat IS NOT NULL AND n.bestLon IS NOT NULL
          AND EXISTS (
            SELECT 1 FROM observations o
            WHERE o.bssid = n.bssid AND o.session_id = :sessionId
          )
        """
    )
    fun observeLocatedInSession(sessionId: Long): Flow<List<NetworkEntity>>

    @Query("DELETE FROM networks")
    suspend fun deleteAll()
}

/**
 * Flat projection for wiglecsv export — one observation joined to its network.
 * Flat rather than @Embedded because `observations` and `networks` both have a
 * `bssid` column, which would collide under an embedded mapping.
 */
data class WiglecsvRow(
    val obsId: Long,
    val bssid: String,
    val ssid: String?,
    val crypt: String?,
    val channel: String?,
    val frequencyKhz: Long,
    val firstSeen: Long,
    val signalDbm: Int?,
    val lat: Double,
    val lon: Double,
    val altitude: Double?,
    val accuracy: Float?,
)

@Dao
interface ObservationDao {
    @Insert
    suspend fun insert(obs: ObservationEntity): Long

    @Insert
    suspend fun insertAll(obs: List<ObservationEntity>): List<Long>

    @Query("SELECT COALESCE(MAX(id), 0) FROM observations")
    suspend fun maxId(): Long

    @Query("SELECT COUNT(*) FROM observations")
    suspend fun count(): Int

    @Query("SELECT MAX(ts) FROM observations")
    suspend fun mostRecentTs(): Long?

    @Query("SELECT * FROM observations WHERE id > :sinceId ORDER BY id ASC LIMIT :limit")
    suspend fun batchAfter(sinceId: Long, limit: Int): List<ObservationEntity>

    /**
     * Keyset-paginated wiglecsv projection: AP observations with GPS, joined to
     * their network row, in the id range (sinceId, ceiling]. Filtering happens
     * in SQL so clients and GPS-less rows never leave SQLite.
     */
    @Query(
        """
        SELECT o.id AS obsId, n.bssid AS bssid, n.ssid AS ssid, n.crypt AS crypt,
               n.channel AS channel, n.frequencyKhz AS frequencyKhz, n.firstSeen AS firstSeen,
               o.signalDbm AS signalDbm, o.lat AS lat, o.lon AS lon,
               o.altitude AS altitude, o.accuracy AS accuracy
        FROM observations o
        JOIN networks n ON n.bssid = o.bssid
        WHERE o.id > :sinceId AND o.id <= :ceiling
          AND n.type = 'ap' AND o.lat IS NOT NULL AND o.lon IS NOT NULL
        ORDER BY o.id ASC LIMIT :limit
        """
    )
    suspend fun wiglecsvBatch(sinceId: Long, ceiling: Long, limit: Int): List<WiglecsvRow>

    @Query("SELECT COUNT(DISTINCT bssid) FROM observations WHERE session_id = :sessionId")
    fun observeDistinctBssidInSession(sessionId: Long): Flow<Int>

    @Query("SELECT COUNT(DISTINCT bssid) FROM observations WHERE id > :sinceId")
    fun observeDistinctBssidSinceId(sinceId: Long): Flow<Int>

    @Query("DELETE FROM observations")
    suspend fun deleteAll()

    @Query("DELETE FROM observations WHERE session_id = :sessionId")
    suspend fun deleteForSession(sessionId: Long)
}

@Dao
interface RoutePointDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(point: RoutePointEntity): Long

    @Query("SELECT * FROM route_points WHERE session_id = :sessionId ORDER BY ts ASC")
    suspend fun forSession(sessionId: Long): List<RoutePointEntity>

    @Query("SELECT COUNT(*) FROM route_points WHERE session_id = :sessionId")
    suspend fun countForSession(sessionId: Long): Int

    @Query("SELECT COUNT(*) FROM route_points WHERE session_id = :sessionId")
    fun observeCountForSession(sessionId: Long): Flow<Int>

    @Query("SELECT * FROM route_points WHERE session_id = :sessionId ORDER BY ts ASC")
    fun observeForSession(sessionId: Long): Flow<List<RoutePointEntity>>

    @Query("DELETE FROM route_points WHERE session_id = :sessionId")
    suspend fun deleteForSession(sessionId: Long)

    @Query("DELETE FROM route_points")
    suspend fun deleteAll()
}

@Dao
interface KismetServerDao {
    @Insert
    suspend fun insert(server: KismetServerEntity): Long

    @Update
    suspend fun update(server: KismetServerEntity)

    @Query("DELETE FROM kismet_servers WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM kismet_servers")
    suspend fun deleteAll()

    @Query("SELECT * FROM kismet_servers ORDER BY label COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<KismetServerEntity>>

    @Query("SELECT * FROM kismet_servers ORDER BY label COLLATE NOCASE ASC")
    suspend fun all(): List<KismetServerEntity>
}

@Dao
interface FilterDao {
    @Insert
    suspend fun insert(filter: FilterEntity): Long

    @Query("DELETE FROM filters WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM filters")
    suspend fun deleteAll()

    @Query("SELECT * FROM filters ORDER BY kind ASC, patternType ASC, pattern ASC")
    fun observeAll(): Flow<List<FilterEntity>>

    @Query("SELECT * FROM filters")
    suspend fun all(): List<FilterEntity>
}

@Dao
interface WigleDiscoveredDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<WigleDiscoveredEntity>)

    @Query("SELECT COUNT(*) FROM wigle_discovered")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM wigle_discovered")
    fun observeCount(): Flow<Int>

    @Query("SELECT EXISTS(SELECT 1 FROM wigle_discovered WHERE bssid = :bssid)")
    suspend fun contains(bssid: String): Boolean

    @Query("SELECT MAX(syncedAt) FROM wigle_discovered")
    suspend fun lastSyncedAt(): Long?

    @Query("DELETE FROM wigle_discovered")
    suspend fun deleteAll()
}

@Dao
interface WigleUploadDao {
    @Insert
    suspend fun insert(upload: WigleUploadEntity): Long

    @Update
    suspend fun update(upload: WigleUploadEntity)

    @Query("SELECT COALESCE(MAX(obsIdEnd), 0) FROM wigle_uploads WHERE succeededAt IS NOT NULL")
    suspend fun maxUploadedObservationId(): Long

    @Query("SELECT * FROM wigle_uploads ORDER BY attemptedAt DESC")
    fun observeAll(): Flow<List<WigleUploadEntity>>
}
