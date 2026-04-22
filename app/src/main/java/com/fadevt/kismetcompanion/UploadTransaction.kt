package com.fadevt.kismetcompanion

/**
 * One row from WiGLE's `/api/v2/file/transactions` response. Field names are
 * our internal names; JSON keys are mapped in [com.fadevt.kismetcompanion.export.WigleUploadsFetcher].
 *
 * WiGLE quirks worth remembering:
 *  - `wait` is only meaningful when [status] is [Status.QUEUED]; it's the
 *    1-based position in the processing queue.
 *  - `discoveredWiFi` (their JSON: `total`) is confusingly named "total seen,"
 *    not "discovered." `newWifi` (`discovered`) is the actual new-to-WiGLE count.
 */
data class UploadTransaction(
    val transid: String,
    val fileName: String,
    val fileSize: Long,
    val status: Status,
    val humanReadableStatus: String,
    val percentDone: Int,
    val wait: Long,

    val totalWifi: Long,
    val totalWifiGps: Long,
    val newWifi: Long,
    val newWifiGps: Long,

    val totalBt: Long,
    val totalBtGps: Long,
    val newBt: Long,
    val newBtGps: Long,

    val totalCell: Long,
    val totalCellGps: Long,
    val newCell: Long,
    val newCellGps: Long,
) {
    enum class Status(val code: String) {
        QUEUED("W"),
        PARSING("I"),
        TRILATERATING("T"),
        STATS("S"),
        SUCCESS("D"),
        FAILED("E"),
        ARCHIVE("A"),
        CATALOG("C"),
        GEOINDEX("G"),
        UNKNOWN("?");

        companion object {
            val IN_PROGRESS: Set<Status> =
                setOf(QUEUED, PARSING, TRILATERATING, STATS, GEOINDEX, ARCHIVE, CATALOG)

            fun fromCode(code: String?): Status =
                entries.firstOrNull { it.code == code } ?: UNKNOWN
        }
    }
}

/**
 * Server queue depths from the same response envelope.
 * WiGLE shows these as a three-number header at the top of their Uploads page.
 */
data class UploadsQueueDepths(
    val processing: Long,
    val trilateration: Long,
    val geo: Long,
)

data class UploadsPage(
    val items: List<UploadTransaction>,
    val queue: UploadsQueueDepths,
)
