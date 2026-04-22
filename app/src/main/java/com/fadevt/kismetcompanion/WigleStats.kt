package com.fadevt.kismetcompanion

/**
 * Subset of WiGLE's `/api/v2/stats/user` response that we care about.
 * Field names match the JSON; nothing else.
 */
data class WigleStats(
    val user: String,
    val rank: Long,
    val prevRank: Long,
    val monthRank: Long,
    val prevMonthRank: Long,
    val discoveredWiFi: Long,
    val discoveredWiFiGPS: Long,
    val totalWiFiLocations: Long,
    val eventMonthCount: Long,
    val eventPrevMonthCount: Long,
    val firstTransactionId: String?,
    val lastTransactionId: String?,
)
