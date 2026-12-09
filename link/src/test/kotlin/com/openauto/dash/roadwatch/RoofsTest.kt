package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Roofs rebuilt over an outline (BuildingStyle.kt): a 20 x 8 m oblong, walls 9 m tall. */
class RoofsTest {
    @Test
    fun aGableAsSlabsNarrowsUpToItsRidgeAndAFlatRoofHasNone() {
        val xs = floatArrayOf(0f, 20f, 20f, 0f)
        val zs = floatArrayOf(0f, 0f, 10f, 10f)
        val slabs = Roofs.slices(xs, zs, BuildingStyle.GABLED)
        assertEquals(4, slabs.size)
        fun across(s: Roofs.Slice) = s.ring.filterIndexed { i, _ -> i % 2 == 1 }.let { it.max() - it.min() }
        fun along(s: Roofs.Slice) = s.ring.filterIndexed { i, _ -> i % 2 == 0 }.let { it.max() - it.min() }
        assertEquals(10f, across(slabs[0]), 1e-3f)
        assertTrue(slabs.zipWithNext().all { (a, b) -> across(b) < across(a) && b.from == a.to && along(b) == 20f })
        assertTrue(slabs.last().to in 3f..4.5f)
        assertTrue(Roofs.slices(xs, zs, BuildingStyle.HIPPED).last().let { along(it) < 20f })
        assertTrue(Roofs.slices(xs, zs, BuildingStyle.FLAT).isEmpty())
    }

    private val xs = floatArrayOf(0f, 20f, 20f, 0f)
    private val zs = floatArrayOf(10f, 10f, 18f, 18f)

    @Test
    fun aGableStandsUprightOverTheEndWalls() {
        val faces = Roofs.faces(xs, zs, 9f, BuildingStyle.GABLED)
        assertEquals(4, faces.size)
        // The long walls slope up to a ridge along the middle, 4 m wide at 35°: 2.8 m up.
        val long = faces[0]
        assertEquals(4 * 3, long.size)
        assertEquals(9f + 4f * 0.7002f, long[7], 0.01f)
        assertEquals(14f, long[8], 0.01f)
        // The end at x = 20: a triangle whose peak is straight over the end wall.
        val end = faces[1]
        assertEquals(3 * 3, end.size)
        assertEquals(20f, end[6], 0.01f)
        assertEquals(14f, end[8], 0.01f)
    }

    @Test
    fun aHipSlopesBackAtTheEnds() {
        val end = Roofs.faces(xs, zs, 9f, BuildingStyle.HIPPED)[1]
        assertEquals(3 * 3, end.size)
        // The ridge stops half the building's width short of the end wall.
        assertEquals(16f, end[6], 0.01f)
    }

    @Test
    fun aSquareHipComesToAPointWithoutCrashing() {
        // Square, the ridge shrinks to nothing: rounding once put its end before its start (a crash in 1.0.1066).
        for (deg in 0 until 360 step 7) for (side in listOf(7.3f, 9.9f, 12.03f, 17.1f)) {
            val a = Math.toRadians(deg.toDouble())
            val c = kotlin.math.cos(a).toFloat() * side; val s = kotlin.math.sin(a).toFloat() * side
            val x = floatArrayOf(3.1f, 3.1f + c, 3.1f + c - s, 3.1f - s)
            val z = floatArrayOf(41.7f, 41.7f + s, 41.7f + s + c, 41.7f + c)
            assertEquals(4, Roofs.faces(x, z, 9f, BuildingStyle.HIPPED).size)
        }
    }

    @Test
    fun aMansardIsSteepSidesAndAFlatTop() {
        val faces = Roofs.faces(xs, zs, 9f, BuildingStyle.MANSARD)
        assertEquals(5, faces.size)
        val top = faces.last()
        assertTrue((0 until 4).all { kotlin.math.abs(top[it * 3 + 1] - 11.6f) < 0.001f })
        assertTrue(top[0] > 0f && top[2] > 10f)
    }

    @Test
    fun aFlatRoofIsTheOutlineAtTheTop() {
        val faces = Roofs.faces(xs, zs, 9f, BuildingStyle.FLAT)
        assertEquals(1, faces.size)
        assertEquals(9f, faces[0][1], 0f)
    }
}

/** A building known by its id is found again on the map (RoadMap.buildingAt). */
class BuildingAtTest {
    @Test
    fun theIdGivesBackWhereTheBuildingStands() {
        val id = RoadMap.buildingId(RoadMap.worldX(2.3522), RoadMap.worldY(48.8566))
        val (lat, lon) = RoadMap.buildingAt(id)
        assertEquals(48.8566, lat, 1e-5)
        assertEquals(2.3522, lon, 1e-5)
    }

    @Test
    fun theMapsCornerReadByMapLibreGivesTheSameId() {
        // A tile corner: whole steps across the world, as a building's outline starts.
        val id = RoadMap.buildingId(34_000_123 / RoadMap.ID_UNITS, 23_000_456 / RoadMap.ID_UNITS)
        val (lat, lon) = RoadMap.buildingAt(id)
        assertEquals(id, RoadMap.buildingIdAt(lat + 1e-9, lon - 1e-9))
    }
}

/** What a street's description rebuilds, and what it leaves as the map has it (rebuilt). */
class RebuiltTest {
    private val style = BuildingStyle(0x8A3B2E, 0x4A4E55, 3, BuildingStyle.MANSARD, BuildingStyle.BRICK)

    @Test
    fun aHouseIsRebuiltAShedIsNot() {
        val house = Block(listOf(0f, 10f, 12f, 10f, 12f, 19f, 0f, 19f), 6f)
        assertEquals(style, rebuilt(house, style).style)
        assertEquals(style.heightM, rebuilt(house, style).height, 0f)
        val shed = Block(listOf(0f, 10f, 4f, 10f, 4f, 14f, 0f, 14f), 3f)
        assertEquals(shed, rebuilt(shed, style))
        // Long but narrow: an outbuilding along a yard, not a tower.
        val narrow = Block(listOf(0f, 10f, 3f, 10f, 3f, 30f, 0f, 30f), 4f)
        assertEquals(narrow, rebuilt(narrow, style))
    }
}
