package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadClearTest {
    private fun box(x0: Float, x1: Float, z0: Float = 20f, z1: Float = 30f) = listOf(x0, z0, x1, z0, x1, z1, x0, z1)
    private fun push(ring: List<Float>, middle: (Float) -> Float = { 0f }) = RoadClear.push(ring, -3f, 3f, -15f, 200f, middle)

    @Test
    fun aBuildingBesideTheRoadStays() = assertEquals(0f, push(box(-20f, -3f))!!, 0f)

    @Test
    fun oneReachingOntoTheRoadMovesToItsOwnSide() {
        assertEquals(-2f, push(box(-20f, -1f))!!, 1e-4f)
        assertEquals(2.5f, push(box(0.5f, 20f))!!, 1e-4f)
    }

    @Test
    fun oneAcrossTheRoadIsLeftOut() = assertNull(push(box(-20f, 20f)))

    @Test
    fun theRoadIsWhereItBends() {
        // The road 10 m to the right there: what stood beside the straight road stands on the bent one.
        assertEquals(-5f, push(box(-10f, 12f)) { 10f }!!, 1e-4f)
    }

    @Test
    fun aLongWallWhoseCornersAreClearIsFoundOnTheRoad() {
        // The road swings left only by the wall's middle.
        val moved = push(box(-30f, -4f, 0f, 80f)) { z -> if (z in 30f..50f) -6f else 0f }!!
        assertEquals(-5f, moved, 1e-4f)
    }

    @Test
    fun whatIsBehindOrBeyondDoesNotCount() = assertEquals(0f, push(box(-1f, 1f, 300f, 320f))!!, 0f)

    @Test
    fun aLaneGoneForAMomentStaysDrawn() {
        val c = LaneCounts()
        assertEquals(1, c.held(-1, 1, 0L))
        assertEquals(1, c.held(-1, 0, 100L))
        assertEquals(1, c.held(-1, 0, 4_000L))
        assertEquals(1, c.held(-1, 1, 4_100L))
        // Fewer again: the wait starts over.
        assertEquals(1, c.held(-1, 0, 8_000L))
        assertEquals(1, c.held(-1, 0, 12_900L))
        assertEquals(0, c.held(-1, 0, 13_000L))
        // One more is drawn at once, and each side is its own.
        assertEquals(2, c.held(-1, 2, 13_100L))
        assertEquals(0, c.held(1, 0, 13_100L))
    }

    @Test
    fun oneComingDownTheNextLaneOnTheLeft() {
        val comer = Thing(ThingKind.CAR, -RoadPicture.LANE_M, 30f, id = 7)
        assertTrue(RoadComposer.comesBeside(listOf(comer), setOf(7)))
        // Not one that does not come, nor one two lanes off (another carriageway), nor one far off.
        assertFalse(RoadComposer.comesBeside(listOf(comer), emptySet()))
        assertFalse(RoadComposer.comesBeside(listOf(comer.copy(x = -2 * RoadPicture.LANE_M)), setOf(7)))
        assertFalse(RoadComposer.comesBeside(listOf(comer.copy(z = 90f)), setOf(7)))
    }
}
