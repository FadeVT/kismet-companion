package com.fadevt.kismetcompanion

import com.fadevt.kismetcompanion.db.RoutePointEntity
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object GeoDistance {

    private const val EARTH_RADIUS_M = 6_371_000.0
    private const val METERS_PER_MILE = 1609.344

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).let { it * it } +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2).let { it * it }
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return EARTH_RADIUS_M * c
    }

    /** Total track length in meters, summing haversine across consecutive route points. */
    fun trackLengthMeters(points: List<RoutePointEntity>): Double {
        if (points.size < 2) return 0.0
        var total = 0.0
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            total += haversineMeters(a.lat, a.lon, b.lat, b.lon)
        }
        return total
    }

    fun metersToMiles(meters: Double) = meters / METERS_PER_MILE

    /** Compact "4.2 mi" / "842 ft" formatting. */
    fun formatDistanceImperial(meters: Double): String {
        val miles = metersToMiles(meters)
        return if (miles >= 0.1) "%.2f mi".format(miles)
        else "%d ft".format((meters * 3.28084).toInt())
    }
}
