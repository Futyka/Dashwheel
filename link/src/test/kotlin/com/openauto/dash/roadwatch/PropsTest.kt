package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PropsTest {
    private val half = Math.tan(Math.toRadians(30.0)).toFloat()

    @Test
    fun aPropSeenOffTheMiddleStandsOnThePavementAtTheDistanceItsAngleSays() {
        // A quarter of the photo right of its middle: 5.5 m to the right, so ahead by 5.5 / (0.25 * 2 * half).
        val (x, z) = Props.onKerb(0.75f, 0.5f, half)!!
        assertEquals(Props.KERB_M, x, 1e-4f)
        assertEquals(Props.KERB_M / (0.5f * half), z, 1e-3f)
        assertTrue(Props.onKerb(0.2f, 0.5f, half)!!.first < 0f)
        // Almost on the middle line: too far to tell.
        assertNull(Props.onKerb(0.51f, 0.5f, half))
    }

    @Test
    fun treesSpreadOverAWoodStayPutAndInsideIt() {
        val square = listOf(1000.0, 2000.0, 1100.0, 2000.0, 1100.0, 2100.0, 1000.0, 2100.0)
        val trees = Props.scatter(square, 10.0, 1000) { _, _ -> true }
        assertTrue(trees.size in 90..110)
        assertTrue(trees.all { (e, n) -> e in 1000.0..1100.0 && n in 2000.0..2100.0 })
        assertEquals(trees, Props.scatter(square, 10.0, 1000) { _, _ -> true })
        assertEquals(5, Props.scatter(square, 10.0, 5) { _, _ -> true }.size)
    }

    @Test
    fun noTreeStandsOnABuilding() {
        val house = Props.Footprints(listOf(listOf(10.0, 10.0, 20.0, 10.0, 20.0, 20.0, 10.0, 20.0)))
        assertTrue(house.covers(15.0, 15.0))
        assertTrue(house.covers(21.0, 15.0))
        assertTrue(!house.covers(25.0, 15.0))
    }

    @Test
    fun aWallSeenAlongThePavementRunsInStretchesFacingTheRoad() {
        // From a third right of the middle to the photo's right edge: on the right, from far to near.
        val line = Props.kerbLine(0.65f, 1f, 0.5f, half)!!
        assertEquals(Props.KERB_M, line[0], 1e-4f)
        assertEquals(Props.KERB_M, line[2], 1e-4f)
        assertTrue(line[1] > line[3])
        assertNull(Props.kerbLine(0.3f, 0.7f, 0.5f, half))
        // 20 m north: three stretches, their length across the way they face (east or west).
        val parts = Props.segments(listOf(0.0, 0.0, 0.0, 20.0))
        assertEquals(3, parts.size)
        assertEquals(20.0, parts.sumOf { it.lenM }, 1e-6)
        assertEquals(-90.0, parts[0].turnDeg, 1e-6)
        val wall = Props.parts(Props.WALL, -90.0, 1, false, 6f, 0xAA5533)
        assertEquals(0xAA5533, wall[0].colour)
        // Six metres long north to south.
        val ns = wall[0].ring.filterIndexed { i, _ -> i % 2 == 1 }
        assertEquals(6f, ns.max() - ns.min(), 0.01f)
    }

    @Test
    fun aRowOfTreesIsEvenlySpaced() {
        val row = Props.along(listOf(0.0, 0.0, 30.0, 0.0, 30.0, 30.0), 10.0)
        assertEquals(listOf(5.0 to 0.0, 15.0 to 0.0, 25.0 to 0.0, 30.0 to 5.0, 30.0 to 15.0, 30.0 to 25.0), row)
    }

    @Test
    fun overpassPointsAndOutlinesAreRead() {
        val text = """{"elements":[
            {"type":"node","id":1,"lat":49.5,"lon":2.0,"tags":{"natural":"tree"}},
            {"type":"node","id":2,"lat":49.6,"lon":2.1,"tags":{"amenity":"bench","direction":"90"}},
            {"type":"node","id":3,"lat":49.6,"lon":2.1,"tags":{"amenity":"cafe"}},
            {"type":"way","id":5,"tags":{"barrier":"wall"},"geometry":[{"lat":49.5,"lon":2.0},{"lat":49.5,"lon":2.001}]},
            {"type":"way","id":4,"tags":{"barrier":"hedge"},"geometry":[{"lat":49.5,"lon":2.0},{"lat":49.51,"lon":2.01}]}
        ]}"""
        val (points, outlines) = Props.parseOverpass(text)
        assertEquals(listOf(Props.Point(Props.TREE, 49.5, 2.0), Props.Point(Props.BENCH, 49.6, 2.1, 90.0)), points)
        assertEquals(listOf(Props.Outline(Props.WALL, listOf(49.5, 2.0, 49.5, 2.001)), Props.Outline(Props.HEDGE, listOf(49.5, 2.0, 49.51, 2.01))), outlines)
        assertEquals(emptyList<Props.Point>(), Props.parseOverpass("not json").first)
    }

    @Test
    fun aLampIsLitOnlyAtNight() {
        assertTrue(Props.parts(Props.LAMP, 0.0, 1, night = true).any { it.glow })
        assertTrue(Props.parts(Props.LAMP, 0.0, 1, night = false).none { it.glow })
        assertTrue(Props.KINDS.all { Props.parts(it, 45.0, 3, false).isNotEmpty() })
    }
}
