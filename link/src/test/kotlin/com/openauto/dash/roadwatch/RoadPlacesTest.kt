package com.openauto.dash.roadwatch

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

/** Where the drawn road puts its vehicles: in the map's lanes or at the kerb, never between (clip 20261204-133829). */
class RoadPlacesTest {
    private val band = RoadBand(horizonY = 0.45f, bonnetY = 0.99f)
    private val street = Surroundings(path = listOf(0f, 0f, 0f, 200f), halfWidth = 4.5f)

    /** A car [sideM] aside, standing ([paceMps] 0) or driving towards the car, drawn over 2 s of the car driving at 10 m/s. */
    private fun drawn(sideM: Float, paceMps: Float = 0f, map: Surroundings? = street, ownMps: Float = 10f, startM: Float = 40f, lead: (Int) -> Boolean = { false }): Thing? {
        val c = RoadComposer()
        var last: RoadPicture? = null
        for (f in 0..20) {
            val z = startM - (ownMps + paceMps) * f / 10f
            // A box as high as a car's tail is (not turned), growing as it nears.
            val s = 0.6f / z
            val car = Detection(Box(0.3f, 0.5f, 0.3f + s, 0.5f + s), VehicleKind.CAR, 0.8f, id = 5)
            last = c.compose(listOf(car), listOf(PlacedVehicle(5, VehicleKind.CAR, z, sideM, lead(f))), emptyList(), band, LaneState(), 0.5f, 60f, 0.5625f, 0.75f, ownMps, ownMps, map, map, false, null, 0f, f * 100L)
        }
        return last!!.things.singleOrNull()
    }

    @Test
    fun aParkedCarIsDrawnAtTheKerbNotInALane() {
        // Parked on a two-way street's left, read 4.8 m aside: at the kerb beyond the other way's lane, facing the car.
        val left = drawn(-4.8f)!!
        assertEquals(-(RoadPicture.LANE_M * 1.5f + RoadComposer.KERB_M), left.x, 0.01f)
        assertTrue(left.oncoming)
        // On the right, where the road has no lane: at the kerb beside the car's own lane, not in a lane of its own.
        assertEquals(RoadPicture.LANE_M * 0.5f + RoadComposer.KERB_M, drawn(3.9f)!!.x, 0.01f)
    }

    @Test
    fun oneStandingRightOfTheLanesMiddleIsParkedUnlessItIsTheVehicleAhead() {
        val kerb = RoadPicture.LANE_M * 0.5f + RoadComposer.KERB_M
        // Standing a metre right of the lane's middle, never the vehicle ahead: parked, not stopped in the car's lane.
        assertEquals(kerb, drawn(1f)!!.x, 0.01f)
        // The same one the warnings hold all along is stopped in the lane.
        assertEquals(0f, drawn(1f, lead = { true })!!.x, 0.01f)
        // Parked at the kerb, then taken up by the warnings on a bend: at the kerb still.
        assertEquals(kerb, drawn(2f, lead = { it > 10 })!!.x, 0.01f)
    }

    @Test
    fun aCarThatComesIsDrawnInTheOtherWaysLane() {
        // Coming at 12 m/s, read anywhere from the line to the kerb: in the middle of the other way's lane.
        for (side in listOf(-2.6f, -3.5f, -4.6f)) assertEquals(-RoadPicture.LANE_M, drawn(side, paceMps = 12f)!!.x, 0.01f)
    }

    @Test
    fun nothingComesOnTheRightOfTheCarsLane() {
        // A box nearing as fast as one that comes, 3.9 m on the right (it slid along a row of parked cars): at the kerb
        // still, tail on, not coming down the car's own lane.
        val right = drawn(3.9f, paceMps = 12f)!!
        assertEquals(RoadPicture.LANE_M * 0.5f + RoadComposer.KERB_M, right.x, 0.01f)
        assertFalse(right.oncoming)
    }

    @Test
    fun aCarDrivingTheCarsWayOnATwoWayRoadIsInTheCarsLane() {
        // The car ahead round a bend, keeping its distance, its bearing 4 m right of the road as mapped: in the car's
        // lane, not at the kerb nor in a lane of its own on the right. Well left, it overtakes in the other way's lane.
        // (The helper's box is a little wide for a tail: read a half further off and aside than given.)
        assertEquals(0f, drawn(2.7f, paceMps = -10f, startM = 25f)!!.x, 0.01f)
        assertEquals(0f, drawn(-1.3f, paceMps = -10f, startM = 25f)!!.x, 0.01f)
        val overtaking = drawn(-3.6f, paceMps = -10f, startM = 25f)!!
        assertEquals(-RoadPicture.LANE_M, overtaking.x, 0.01f)
        assertFalse(overtaking.oncoming)
    }

    @Test
    fun aStreetSplitRoundAnIslandIsTwoWay() {
        val path = listOf(0f, 0f, 0f, 200f)
        fun beside(x: Float) = SideRoad(listOf(x, -10f, x, 80f), 4.5f)
        // The other way's half 4 m on the left: one street. 9 m off: a dual carriageway. A trunk road's: a dual carriageway.
        assertTrue(Surroundings(path, listOf(beside(-4f)), halfWidth = 4.5f, oneWay = true).splitLeft())
        assertFalse(Surroundings(path, listOf(beside(-9f)), halfWidth = 4.5f, oneWay = true).splitLeft())
        assertFalse(Surroundings(path, listOf(beside(-4f)), halfWidth = 5f, oneWay = true).splitLeft())
        // A road beside on the right, or one that crosses: no.
        assertFalse(Surroundings(path, listOf(beside(4f)), halfWidth = 4.5f, oneWay = true).splitLeft())
        assertFalse(Surroundings(path, listOf(SideRoad(listOf(-30f, 20f, 30f, 20f), 4.5f)), halfWidth = 4.5f, oneWay = true).splitLeft())
        // So a car parked on the left of such a street is at its kerb, not in a second lane of the car's way.
        val split = Surroundings(path, listOf(beside(-4f)), halfWidth = 4.5f, oneWay = true)
        assertEquals(-(RoadPicture.LANE_M * 1.5f + RoadComposer.KERB_M), drawn(-4.8f, map = split)!!.x, 0.01f)
    }

    @Test
    fun aVehicleLeavingThePictureIsGoneAtOnce() {
        val s = SteadyVehicles()
        fun car(x: Float, z: Float) = Thing(ThingKind.CAR, x, z, id = 4)
        for (f in 0..10) s.update(listOf(car(3.5f, 20f - f)), f * 100L)
        // Passed on the right 10 m on: gone with the frame it was lost in, not drawn beside the car for a second.
        assertTrue(s.update(emptyList(), 1_100L).isEmpty())
        // Lost far ahead in the lane, it is kept a moment (the detector doubts every few frames).
        val t = SteadyVehicles()
        for (f in 0..10) t.update(listOf(car(0f, 40f)), f * 100L)
        assertEquals(1, t.update(emptyList(), 1_100L).size)
        // Gone out by the picture's side: at once.
        assertTrue(t.update(emptyList(), 1_200L, left = setOf(4)).isEmpty())
    }

    @Test
    fun theCarAheadIsDrawnHoweverNear() {
        val box = Box(0.3f, 0.3f, 0.7f, 0.95f)
        val car = Detection(box, VehicleKind.CAR, 0.9f, id = 2)
        val placed = DrawnRoad.place(listOf(car), Lead(box, VehicleKind.CAR, 1.2f), band, 0.5f, 60f)
        assertEquals(DrawnRoad.NEAR_M, placed.single().aheadM, 0.001f)
    }

    @Test
    fun theCarsDrawingMovesOnBetweenThePhones() {
        val m = RoadMotion()
        assertNull(m.at(0L))
        m.feed(RoadPicture(listOf(Thing(ThingKind.CAR, 0f, 30f, id = 1)), travelledM = 100f), 0L)
        m.feed(RoadPicture(listOf(Thing(ThingKind.CAR, 0f, 29f, id = 1)), travelledM = 101f), 100L)
        // Nearing at 10 m/s, the car's own 10 m/s on its dashes: 50 ms on, half a metre each.
        val half = m.at(150L)!!
        assertEquals(28.5f, half.things.single().z, 0.05f)
        assertEquals(101.5f, half.travelledM, 0.05f)
        // No further than about a drawing's time past the last.
        assertEquals(m.at(100L + RoadMotion.AHEAD_MS)!!.things.single().z, m.at(5_000L)!!.things.single().z, 0.001f)
    }
}
