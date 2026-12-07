package com.openauto.dash.replay

import com.openauto.dash.roadwatch.PropSpot
import com.openauto.dash.roadwatch.Surroundings
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * `--props <file>`: the street's lamps, benches and plants as points (kind, lat, lon, turn: PropsGeoJson's .points.csv),
 * laid in each frame's recorded map about the car, as the phone's RoadMap.around lays StreetProps': placed by the clip's
 * GPS and heading ([StreetLooksFile.place]).
 */
internal class StreetPropsFile(propsFile: File, private val track: StreetLooksFile) {
    private class Point(val kind: String, val lat: Double, val lon: Double, val turn: Double, val len: Float, val colour: Int)

    private val points = propsFile.readLines().mapNotNull { line ->
        val p = line.split(',')
        if (p.size < 4) null else Point(p[0], p[1].toDouble(), p[2].toDouble(), p[3].toDouble(), p.getOrNull(4)?.toFloat() ?: 0f, p.getOrNull(5)?.toInt() ?: 0)
    }

    fun with(around: Surroundings?, ms: Long): Surroundings? {
        if (around == null) return null
        val (lat, lon, heading) = track.place(ms) ?: return around
        val rad = Math.toRadians(heading)
        val spots = points.mapNotNull { p ->
            val north = (p.lat - lat) * M_PER_DEG
            val east = (p.lon - lon) * M_PER_DEG * cos(Math.toRadians(lat))
            val z = (north * cos(rad) + east * sin(rad)).toFloat()
            val x = (east * cos(rad) - north * sin(rad)).toFloat()
            if (z !in -10f..140f || abs(x) > 60f) null
            else hypot(x, z) to PropSpot(p.kind, x, z, (p.turn - heading).toFloat(), ((p.lat * 1e6).toLong() xor (p.lon * 1e6).toLong() * 31).toInt() and 0x7FFF_FFFF, p.len, p.colour)
        }.sortedBy { it.first }.take(160).map { it.second }
        return around.copy(props = spots)
    }

    private companion object {
        const val M_PER_DEG = 111_320.0
    }
}
