package com.openauto.dash.replay

import com.openauto.dash.roadwatch.BuildingStyle
import com.openauto.dash.roadwatch.Surroundings
import com.openauto.dash.roadwatch.rebuilt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * `--looks <file>`: the streets' descriptions as the phone keeps them (StreetLooks' street_looks.txt: lat, lon, side,
 * walls, roof, floors, roof shape, material, window spacing, shops, balconies), laid on the recorded map's buildings as
 * the phone does: each takes the nearest within [NEAR_M]. A clip's buildings are placed by the GPS of its notes, the way
 * the car goes between two fixes, since the ids of older recordings do not say where a building stands.
 */
internal class StreetLooksFile(looksFile: File?, clipFile: File) {
    private class Spot(val lat: Double, val lon: Double, val style: BuildingStyle)
    private class Fix(val ms: Long, val lat: Double, val lon: Double)

    private val spots = looksFile?.readLines().orEmpty().mapNotNull { line ->
        val p = line.split(',')
        if (p.size != 11) return@mapNotNull null
        Spot(
            p[0].toDouble(), p[1].toDouble(),
            BuildingStyle(p[3].removePrefix("#").toInt(16), p[4].removePrefix("#").toInt(16), p[5].toInt(), p[6], p[7], p[8].toFloat(), p[9] == "1", p[10] == "1")
        )
    }

    private val track = Json.parseToJsonElement(clipFile.readText()).jsonObject["samples"]?.jsonArray?.mapNotNull { s ->
        val o = s.jsonObject
        Fix(o["offsetMs"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null, o["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null, o["lng"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null)
    }.orEmpty().sortedBy { it.ms }

    /** Where the car was at [ms] and which way it went (degrees clockwise from north), from the fixes about then. */
    fun place(ms: Long): Triple<Double, Double, Double>? {
        if (track.size < 2) return null
        val i = track.indexOfLast { it.ms <= ms }.coerceIn(0, track.size - 2)
        val a = track[i]
        val b = track[i + 1]
        val t = ((ms - a.ms).toDouble() / (b.ms - a.ms).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        // The heading over the fixes about then that are some metres apart: standing still, the GPS wanders.
        var from = i
        var to = i + 1
        while (metres(track[from], track[to]) < 4.0 && (from > 0 || to < track.size - 1)) { if (from > 0) from--; if (to < track.size - 1) to++ }
        val north = (track[to].lat - track[from].lat) * M_PER_DEG
        val east = (track[to].lon - track[from].lon) * M_PER_DEG * cos(Math.toRadians(a.lat))
        return Triple(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t, Math.toDegrees(atan2(east, north)))
    }

    /** [around] with its buildings rebuilt as their streets were described. */
    fun styled(around: Surroundings?, ms: Long): Surroundings? {
        if (around == null || spots.isEmpty()) return around
        val (lat, lon, heading) = place(ms) ?: return around
        val rad = Math.toRadians(heading)
        return around.copy(buildings = around.buildings.map { b ->
            val x = b.ring.filterIndexed { i, _ -> i % 2 == 0 }.average()
            val z = b.ring.filterIndexed { i, _ -> i % 2 == 1 }.average()
            val north = z * cos(rad) - x * sin(rad)
            val east = z * sin(rad) + x * cos(rad)
            val bl = lat + north / M_PER_DEG
            val bo = lon + east / (M_PER_DEG * cos(Math.toRadians(lat)))
            val near = spots.map { it to hypot((it.lat - bl) * M_PER_DEG, (it.lon - bo) * M_PER_DEG * cos(Math.toRadians(bl))) }
                .filter { it.second < NEAR_M }.minByOrNull { it.second }?.first
            if (near == null) b else rebuilt(b, near.style)
        })
    }

    private fun metres(a: Fix, b: Fix) = hypot((b.lat - a.lat) * M_PER_DEG, (b.lon - a.lon) * M_PER_DEG * cos(Math.toRadians(a.lat)))

    private companion object {
        const val M_PER_DEG = 111_320.0
        const val NEAR_M = 45.0
    }
}
