package com.openauto.dash.roadwatch

import org.junit.Test
import org.junit.Assert.assertEquals

class LaneHoldTest {
    /** Seen at [x] since 0, until [LaneHold.SETTLE_MS]: past the time a new one's place is followed at once. */
    private fun LaneHold.settled(x: Float, stands: Boolean) { for (t in 0..LaneHold.SETTLE_MS step 100) update(listOf(car(1, x)), t, { stands }) }

    private fun car(id: Int, x: Float, z: Float = 30f) = Thing(ThingKind.CAR, x, z, id = id)

    @Test
    fun aHopIsNotDrawnALaneChangeIsLate() {
        val hold = LaneHold()
        val o = LaneHold.SETTLE_MS
        hold.settled(0f, false)
        // A frame a lane over, then back: never drawn there.
        assertEquals(0f, hold.update(listOf(car(1, 3.5f)), o + 100, { false })[0].x, 0f)
        assertEquals(0f, hold.update(listOf(car(1, 0f)), o + 200, { false })[0].x, 0f)
        // Over there for good: drawn there once it held a second.
        assertEquals(0f, hold.update(listOf(car(1, 3.5f)), o + 300, { false })[0].x, 0f)
        assertEquals(0f, hold.update(listOf(car(1, 3.5f)), o + 1_200, { false })[0].x, 0f)
        assertEquals(3.5f, hold.update(listOf(car(1, 3.5f)), o + 1_300, { false })[0].x, 0f)
    }

    @Test
    fun aParkedCarWaitsLongerAndARenumberedOneKeepsItsPlace() {
        val hold = LaneHold()
        val o = LaneHold.SETTLE_MS
        hold.settled(4.7f, true)
        assertEquals(4.7f, hold.update(listOf(car(1, 8.2f)), o + 100, { true })[0].x, 0f)
        assertEquals(4.7f, hold.update(listOf(car(1, 8.2f)), o + 1_500, { true })[0].x, 0f)
        assertEquals(8.2f, hold.update(listOf(car(1, 8.2f)), o + 2_600, { true })[0].x, 0f)
        // Lost, found again as 2 a lane over: keeps its place.
        hold.update(listOf(car(3, 0f, 50f)), o + 2_700, { false })
        assertEquals(8.2f, hold.update(listOf(car(2, 6.5f)), o + 2_800, { true })[0].x, 0f)
    }
}
