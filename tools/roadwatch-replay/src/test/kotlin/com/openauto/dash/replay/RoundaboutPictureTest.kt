package com.openauto.dash.replay

import com.openauto.dash.roadwatch.MapRoad
import com.openauto.dash.roadwatch.RoadLook
import com.openauto.dash.roadwatch.RoadMap
import com.openauto.dash.roadwatch.RoadPainter
import com.openauto.dash.roadwatch.RoadPicture
import com.openauto.dash.roadwatch.RoadRaster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.sin

/** A roundabout as the map's tiles have it, driven into and round: found, and drawn (build/roundabout.png to look at). */
class RoundaboutPictureTest {
    private val lat0 = 49.43
    private val lon0 = 2.116

    /** A road through local points (metres east, north of lat0, lon0). */
    private fun road(half: Float, vararg en: Pair<Double, Double>): MapRoad = MapRoad(
        en.map { RoadMap.worldX(lon0 + it.first / (111_320.0 * cos(Math.toRadians(lat0)))) }.toDoubleArray(),
        en.map { RoadMap.worldY(lat0 + it.second / 111_320.0) }.toDoubleArray(), half
    )

    /** The ring (25 m round, driven anticlockwise) between [a0] and [a1] degrees from east. */
    private fun ring(a0: Int, a1: Int): MapRoad = road(3f, *(a0..a1 step 15).map { val a = Math.toRadians(it.toDouble()); 25 * cos(a) to 25 * sin(a) }.toTypedArray())

    private val map: RoadMap = RoadMap(
        listOf(ring(270, 360), ring(0, 90), ring(90, 180), ring(180, 270),
            road(4.5f, 0.0 to -300.0, 0.0 to -25.0), road(4.5f, 25.0 to 0.0, 300.0 to 0.0), road(4.5f, 0.0 to 25.0, 0.0 to 300.0), road(4.5f, -25.0 to 0.0, -300.0 to 0.0)),
        emptyList()
    )

    private fun at(e: Double, n: Double, bearing: Float): com.openauto.dash.roadwatch.Surroundings = map.around(lat0 + n / 111_320.0, lon0 + e / (111_320.0 * cos(Math.toRadians(lat0))), bearing)!!

    @Test
    fun theRoundaboutIsFoundAndDrawn() {
        val views = listOf(at(0.0, -70.0, 0f), at(0.0, -32.0, 0f), at(25 * cos(Math.toRadians(300.0)), 25 * sin(Math.toRadians(300.0)), 30f), at(25.0, 0.0, 0f))
        // Ahead of the car coming in: 70 m on, less the ring's radius, its middle straight on.
        assertEquals(1, views[0].rings.size)
        assertEquals(70f, views[0].rings[0].z, 2f)
        assertEquals(0f, views[0].rings[0].x, 2f)
        assertEquals(25f, views[0].rings[0].radius, 1f)
        // On the ring: its middle on the car's left, a radius off.
        val on = views[3].rings.single()
        assertTrue(on.x < -20f)
        // Pictures to look at.
        val w = 800; val h = 500
        val sheet = BufferedImage(w * 2, h * 2, BufferedImage.TYPE_INT_ARGB)
        views.forEachIndexed { i, s ->
            val px = RoadRaster(w, h).render(RoadPainter.paint(RoadPicture(around = s), w.toFloat(), h.toFloat(), RoadLook.DAY, solid = true))
            sheet.setRGB(i % 2 * w, i / 2 * h, w, h, px, 0, w)
        }
        File("build").mkdirs()
        ImageIO.write(sheet, "png", File("build/roundabout.png"))
    }
}
