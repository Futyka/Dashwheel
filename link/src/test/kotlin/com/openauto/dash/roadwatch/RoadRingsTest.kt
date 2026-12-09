package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class RoadRingsTest {
    /** An arc round (cx, cz) of radius [r] from angle [a0] to [a1] (degrees), a point every [step] degrees. */
    private fun arc(cx: Float, cz: Float, r: Float, a0: Int, a1: Int, step: Int = 20): FloatArray =
        (a0..a1 step step).flatMap { val a = Math.toRadians(it.toDouble()); listOf(cx + r * cos(a).toFloat(), cz + r * sin(a).toFloat()) }.toFloatArray()

    @Test
    fun aRingInFourPiecesIsOneRoundabout() {
        // Mapped between its exits, as the tiles have it; and a straight road leading in.
        val roads = listOf(0 to 80, 90 to 170, 180 to 260, 270 to 350).map { (a, b) -> arc(5f, 60f, 22f, a, b) to 3f } +
            (floatArrayOf(0f, 0f, 0f, 38f) to 4.5f)
        val rings = RoadRings.find(roads)
        assertEquals(1, rings.size)
        assertEquals(5f, rings[0].x, 0.5f)
        assertEquals(60f, rings[0].z, 0.5f)
        assertEquals(22f, rings[0].radius, 0.5f)
    }

    @Test
    fun aBendIsNoRoundabout() {
        // A quarter of a circle (a bend, a slip road) and a long sweeping curve.
        assertTrue(RoadRings.find(listOf(arc(0f, 50f, 30f, 180, 270, 10) to 3f, arc(0f, 0f, 300f, 0, 60, 5) to 3f)).isEmpty())
    }
}
