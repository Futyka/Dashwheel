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
    fun onABendAPropStandsOnThePavementTheRoadTurnsAwayFrom() {
        // A road 6 m wide bending left: from 20 m on it runs off to the left, a metre aside for two ahead.
        val road = Surroundings(path = listOf(0f, 0f, 0f, 20f, -20f, 60f, -40f, 100f), halfWidth = 3f)
        // Seen straight ahead: a straight road would never reach the pavement; this one leaves it on the right.
        val (x, z) = Props.onKerb(0.5f, 0.5f, half, road)!!
        assertTrue(z in 20f..40f)
        assertEquals(road.bendAt(z) - 1.5f + 3f + Props.VERGE_M, x, 0.01f)
        // Slightly left of the middle: still on the right-hand pavement, further on.
        val (x2, z2) = Props.onKerb(0.47f, 0.5f, half, road)!!
        assertTrue(x2 > road.bendAt(z2) - 1.5f && z2 > z)
        // A rock face Gemini says is on the right, inside a bend to the right sharper than its line of sight: still on the
        // right, where that line comes nearest it; not across the road.
        val right = Surroundings(path = listOf(0f, 0f, 0f, 5f, 10f, 25f, 30f, 35f), halfWidth = 3f)
        val (rx, rz) = Props.onKerb(0.9f, 0.5f, half, right, side = 1)!!
        assertEquals(right.bendAt(rz) - 1.5f + 3f + Props.VERGE_M, rx, 0.01f)
        assertTrue(rz < 15f)
        assertNull(Props.onKerb(0.2f, 0.5f, half, null, side = 1))
        // A narrow lane's pavement is nearer than a town street's.
        val lane = Surroundings(path = listOf(0f, 0f, 0f, 100f), halfWidth = 2f)
        assertEquals(-1f + 2f + Props.VERGE_M, Props.onKerb(0.8f, 0.5f, half, lane)!!.first, 0.01f)
        // With houses beside it, a town street: a pavement before the walls.
        val street = lane.copy(buildings = listOf(Block(listOf(6f, 20f, 15f, 20f, 15f, 30f, 6f, 30f), 9f)))
        assertEquals(-1f + 2f + Props.PAVEMENT_M, Props.onKerb(0.8f, 0.5f, half, street)!!.first, 0.01f)
        // A wall along the bend follows it.
        val wall = Props.kerbLine(0.45f, 0.55f, 0.5f, half, road)!!
        val xs = wall.filterIndexed { i, _ -> i % 2 == 0 }
        assertTrue(xs.max() - xs.min() > 2f)
        wall.chunked(2).forEach { (wx, wz) -> assertEquals(road.bendAt(wz) - 1.5f + 3f + Props.VERGE_M, wx, 0.01f) }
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
    fun aWoodIsOneForestAndACopseItsTrees() {
        val square = listOf(1000.0, 2000.0, 1100.0, 2000.0, 1100.0, 2100.0, 1000.0, 2100.0)
        assertNull(Props.treesOrForest(square, 10.0, 1000) { _, _ -> true })
        // Only a corner of it near the car: a few trees.
        assertTrue(Props.treesOrForest(square, 10.0, 1000) { e, n -> e < 1020 && n < 2020 }!!.size in 1 until Props.FOREST_TREES)
        assertEquals(7f, Props.area(Props.FOREST, 3)!!.first)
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
