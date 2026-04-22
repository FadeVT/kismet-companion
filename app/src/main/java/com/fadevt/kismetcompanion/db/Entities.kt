package com.fadevt.kismetcompanion.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long?,
    val label: String?,
    val kismetHost: String?,
)

@Entity(
    tableName = "networks",
    indices = [Index("type")]
)
data class NetworkEntity(
    @PrimaryKey val bssid: String,
    val ssid: String?,
    val manuf: String?,
    val crypt: String?,
    val channel: String?,
    val frequencyKhz: Long,
    val firstSeen: Long,
    val lastSeen: Long,
    val lastLat: Double?,
    val lastLon: Double?,
    val bestLat: Double?,
    val bestLon: Double?,
    val bestSignalDbm: Int?,
    val sourceLast: String,
    val type: String = "ap", // "ap" | "client"
)

@Entity(
    tableName = "observations",
    indices = [
        Index("bssid"),
        Index("ts"),
        Index("session_id"),
        Index(value = ["bssid", "ts"]),
    ]
)
data class ObservationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @androidx.room.ColumnInfo(name = "session_id") val sessionId: Long?,
    val bssid: String,
    val ts: Long,
    val signalDbm: Int?,
    val lat: Double?,
    val lon: Double?,
    val altitude: Double?,
    val accuracy: Float?,
    val source: String,
    val sourceServer: String?,
)

@Entity(
    tableName = "route_points",
    indices = [Index("session_id"), Index("ts")]
)
data class RoutePointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @androidx.room.ColumnInfo(name = "session_id") val sessionId: Long,
    val ts: Long,
    val lat: Double,
    val lon: Double,
    val altitude: Double?,
    val accuracy: Float?,
)

@Entity(tableName = "kismet_servers")
data class KismetServerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val host: String,
    val port: Int,
    val useTls: Boolean,
    val apiKey: String,
    val createdAt: Long,
)

@Entity(
    tableName = "filters",
    indices = [Index(value = ["kind", "patternType"])]
)
data class FilterEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,        // "hide" | "block" | "alert"
    val patternType: String, // "ssid" | "bssid" | "oui"
    val pattern: String,     // already lowercased at insert time
    val createdAt: Long,
)

/**
 * Set of BSSIDs the user has ever uploaded to WiGLE from any device.
 * Populated by the /api/v2/network/mine sync. Lets us compute "new to WiGLE
 * globally for this user" rather than just "new to this device's local DB."
 */
@Entity(tableName = "wigle_discovered")
data class WigleDiscoveredEntity(
    @PrimaryKey val bssid: String,
    val syncedAt: Long,
)

@Entity(tableName = "wigle_uploads")
data class WigleUploadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val attemptedAt: Long,
    val succeededAt: Long?,
    val obsIdStart: Long,
    val obsIdEnd: Long,
    val obsCount: Int,
    val bytes: Long,
    val serverResponse: String?,
    val error: String?,
)
