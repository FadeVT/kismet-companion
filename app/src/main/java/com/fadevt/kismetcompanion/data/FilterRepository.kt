package com.fadevt.kismetcompanion.data

import com.fadevt.kismetcompanion.db.AppDatabase
import com.fadevt.kismetcompanion.db.FilterEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

object FilterKinds {
    const val HIDE = "hide"
    const val BLOCK = "block"
    const val ALERT = "alert"
}

object FilterPatternTypes {
    const val SSID = "ssid"
    const val BSSID = "bssid"
    const val OUI = "oui"
}

/**
 * Immutable snapshot of the current filter set, pre-indexed for O(1) matching.
 * Cheap to rebuild (filter table expected to be small, dozens max).
 */
data class FilterIndex(
    private val ssid: Map<String, Set<String>>,
    private val bssid: Map<String, Set<String>>,
    private val oui: Map<String, Set<String>>,
) {
    fun isBlocked(bssidStr: String, ssidStr: String?) = matches(FilterKinds.BLOCK, bssidStr, ssidStr)
    fun isHidden(bssidStr: String, ssidStr: String?) = matches(FilterKinds.HIDE, bssidStr, ssidStr)
    fun isAlerted(bssidStr: String, ssidStr: String?) = matches(FilterKinds.ALERT, bssidStr, ssidStr)

    private fun matches(kind: String, bssidStr: String, ssidStr: String?): Boolean {
        val bss = bssidStr.lowercase()
        if (bssid[kind]?.contains(bss) == true) return true
        val prefix = bss.take(8) // "aa:bb:cc" style OUI
        if (oui[kind]?.contains(prefix) == true) return true
        if (ssidStr != null && ssid[kind]?.contains(ssidStr.lowercase()) == true) return true
        return false
    }

    companion object {
        val EMPTY = FilterIndex(emptyMap(), emptyMap(), emptyMap())

        fun from(filters: List<FilterEntity>): FilterIndex {
            val s = HashMap<String, MutableSet<String>>()
            val b = HashMap<String, MutableSet<String>>()
            val o = HashMap<String, MutableSet<String>>()
            for (f in filters) {
                val bucket = when (f.patternType) {
                    FilterPatternTypes.SSID -> s
                    FilterPatternTypes.BSSID -> b
                    FilterPatternTypes.OUI -> o
                    else -> continue
                }
                bucket.getOrPut(f.kind) { HashSet() }.add(f.pattern.lowercase())
            }
            return FilterIndex(s, b, o)
        }
    }
}

class FilterRepository(private val db: AppDatabase) {

    fun observeAll(): Flow<List<FilterEntity>> = db.filterDao().observeAll()

    fun observeIndex(): Flow<FilterIndex> = observeAll().map { FilterIndex.from(it) }

    suspend fun snapshot(): FilterIndex = FilterIndex.from(db.filterDao().all())

    suspend fun add(kind: String, patternType: String, pattern: String): Long {
        val normalized = when (patternType) {
            FilterPatternTypes.BSSID -> pattern.lowercase().trim()
            FilterPatternTypes.OUI -> normalizeOui(pattern)
            else -> pattern.trim()
        }
        return db.filterDao().insert(
            FilterEntity(
                kind = kind,
                patternType = patternType,
                pattern = normalized,
                createdAt = System.currentTimeMillis() / 1000,
            )
        )
    }

    suspend fun delete(id: Long) = db.filterDao().delete(id)

    /**
     * Normalize OUI to canonical "aa:bb:cc" form. Accepts variants like
     * "AABBCC", "aa-bb-cc", "aa:bb:cc:dd:ee:ff" (takes first three octets).
     */
    private fun normalizeOui(raw: String): String {
        val hex = raw.lowercase().replace(Regex("[^0-9a-f]"), "")
        val first6 = hex.take(6)
        if (first6.length < 6) return raw.lowercase().trim()
        return "${first6.substring(0, 2)}:${first6.substring(2, 4)}:${first6.substring(4, 6)}"
    }
}
