package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.tan

class RoadPictureTest {
    private val band = RoadBand(horizonY = 0.5f, bonnetY = 0.92f)
    private val focal = 1f / (2 * tan(Math.toRadians(33.0)).toFloat())
    private val aspect = 0.75f

    /** A [kind] as the camera (66° across, 1.3 m up) boxes it [d] metres ahead and [dx] metres aside, its foot on the road. */
    private fun boxOf(kind: ThingKind, d: Float, dx: Float = 0f): Box {
        val w = kind.widthM * focal / d
        val hgt = kind.heightM * focal / d / aspect
        val cx = 0.5f + dx * focal / d
        val foot = 0.5f + GroundPlace.CAMERA_HEIGHT_M * focal / d / aspect
        return Box(cx - w / 2, foot - hgt, cx + w / 2, foot)
    }

    private fun place(box: Box, kind: ThingKind) = GroundPlace.of(box, kind, band, LaneState(), 0.5f, 66f, aspect)

    @Test
    fun aCarIsPlacedWhereItStands() {
        val p = place(boxOf(ThingKind.CAR, 30f, 3.5f), ThingKind.CAR)
        assertEquals(30f, p.z, 0.5f)
        assertEquals(3.5f, p.x, 0.2f)
        assertTrue(p.sure)
    }

    @Test
    fun aPersonIsMeasuredByTheirHeight() {
        val p = place(boxOf(ThingKind.PERSON, 15f, -4f), ThingKind.PERSON)
        assertEquals(15f, p.z, 0.3f)
        assertEquals(-4f, p.x, 0.2f)
    }

    @Test
    fun aBoxWhoseFootAndSizeDisagreeIsUnsure() {
        // A car on a rise: as wide as one 30 m ahead, its foot where one 10 m ahead would stand.
        val far = boxOf(ThingKind.CAR, 30f)
        val near = boxOf(ThingKind.CAR, 10f)
        val p = place(Box(far.left, near.bottom - far.height, far.right, near.bottom), ThingKind.CAR)
        assertFalse(p.sure)
        assertEquals(30f, p.z, 0.5f)
    }

    @Test
    fun aTrafficLightAboveTheHorizonIsMeasuredByItsSize() {
        val h = ThingKind.TRAFFIC_LIGHT.heightM * focal / 40f / aspect
        val p = place(Box(0.6f, 0.3f, 0.61f, 0.3f + h), ThingKind.TRAFFIC_LIGHT)
        assertEquals(40f, p.z, 0.5f)
        assertTrue(p.x > 0f)
    }

    @Test
    fun theLitLampIsRead() {
        // A dark housing with one lamp lit in its top, middle or bottom third.
        fun lamp(third: Int, colour: Int): (Float, Float) -> Int = { _, y -> if ((y * 3).toInt() == third) colour else 0x202020 }
        assertEquals(LightColour.RED, LightColour.of(lamp(0, 0xFF3C32)))
        assertEquals(LightColour.AMBER, LightColour.of(lamp(1, 0xFFB428)))
        assertEquals(LightColour.GREEN, LightColour.of(lamp(2, 0x3CFFC8)))
        assertNull(LightColour.of { _, _ -> 0x202020 })
        // Washed out to white: no telling.
        assertNull(LightColour.of { _, _ -> 0xFFFFFF })
    }

    @Test
    fun aThingMissedForAFrameStaysAndThenGoes() {
        val tracker = ThingTracker()
        val seen = Seen(boxOf(ThingKind.CAR, 20f), ThingKind.CAR)
        // Not drawn on one sighting or two: the detector invents things for a frame.
        assertEquals(0, tracker.update(listOf(seen to Placed(0f, 20f)), null, 0).size)
        assertEquals(0, tracker.update(listOf(seen to Placed(0f, 20f)), null, 100).size)
        assertEquals(1, tracker.update(listOf(seen to Placed(0f, 20f)), null, 200).size)
        assertEquals(1, tracker.update(emptyList(), null, 500).size)
        assertEquals(0, tracker.update(emptyList(), null, 800).size)
    }

    @Test
    fun theLeadIsDrawnAtTheWarningsDistance() {
        val box = boxOf(ThingKind.CAR, 20f)
        val tracker = ThingTracker()
        val one = listOf(Seen(box, ThingKind.CAR) to Placed(0f, 23f, sure = false))
        repeat(2) { tracker.update(one, Lead(box, VehicleKind.CAR, 20f), it * 100L) }
        val things = tracker.update(one, Lead(box, VehicleKind.CAR, 20f), 200)
        assertTrue(things.single().lead)
        assertEquals(20f, things.single().z, 0.01f)
    }

    @Test
    fun aPostTakenForATrafficLightIsNotDrawn() {
        val tracker = ThingTracker()
        val post = Seen(Box(0.7f, 0.2f, 0.72f, 0.4f), ThingKind.TRAFFIC_LIGHT)
        // Seen again and again with no lamp lit: a post, a sign's back.
        repeat(5) { assertEquals(0, tracker.update(listOf(post to Placed(6f, 40f)), null, it * 100L).size) }
        // A lamp read once: a light, and it stays one when glare hides the lamp.
        assertEquals(LightColour.RED, tracker.update(listOf(post.copy(light = LightColour.RED) to Placed(6f, 40f)), null, 500).single().light)
        assertEquals(LightColour.RED, tracker.update(listOf(post to Placed(6f, 40f)), null, 600).single().light)
    }

    @Test
    fun aBoxOfTheWrongShapeIsNotWhatItIsCalled() {
        // A hand across the picture called a person; a wide sign called a traffic light.
        assertFalse(Seen(Box(0.2f, 0.6f, 0.6f, 0.9f), ThingKind.PERSON).plausible(aspect))
        assertFalse(Seen(Box(0.6f, 0.3f, 0.7f, 0.4f), ThingKind.TRAFFIC_LIGHT).plausible(aspect))
        assertTrue(Seen(boxOf(ThingKind.PERSON, 15f), ThingKind.PERSON).plausible(aspect))
        assertTrue(Seen(Box(0.6f, 0.3f, 0.62f, 0.38f), ThingKind.TRAFFIC_LIGHT).plausible(aspect))
    }

    @Test
    fun aCarIsPutAsideByTheLanesLinesWhicheverWayTheCameraPoints() {
        // The camera turned left: the lane's lines meet at 0.35 of the width, not the middle, and are 0.2 to 0.8 at the bonnet.
        val lane = LaneState(LaneLine(bottomX = 0.2f, topX = 0.33f), LaneLine(bottomX = 0.8f, topX = 0.37f))
        fun car(cx: Float, bottom: Float) = Box(cx - 0.03f, bottom - 0.05f, cx + 0.03f, bottom)
        // Far up the road, between the lines where they are: in the lane, though well left of the picture's middle.
        assertEquals(0f, GroundPlace.aside(car(0.35f, band.topY), band, lane)!!, 0.1f)
        // Halfway down, on the left line: half a lane left; a lane's width further left: the next lane.
        val s = 0.5f
        val y = band.topY + s * (band.bonnetY - band.topY)
        val l = lane.left!!.xAt(s)
        val r = lane.right!!.xAt(s)
        assertEquals(-1.75f, GroundPlace.aside(car(l, y), band, lane)!!, 0.05f)
        assertEquals(-3.5f, GroundPlace.aside(car((l + r) / 2 - (r - l), y), band, lane)!!, 0.05f)
        assertNull(GroundPlace.aside(car(0.5f, y), band, LaneState(left = lane.left)))
    }

    @Test
    fun aVehicleComingTowardsTheCarIsToldFromOneAhead() {
        val own = 19f
        val coming = Oncoming()
        val parked = Oncoming()
        val ahead = Oncoming()
        var isComing = false
        var isParked = false
        var isAhead = false
        for (k in 0..10) {
            val t = k * 100L
            // 40 m/s nearer: it drives at the car. 19 m/s nearer, the car's own speed: it stands. No nearer: it drives ahead.
            isComing = coming.update(1, 60f - 4f * k, 0f, own, t)
            isParked = parked.update(1, 60f - 1.9f * k, -3.5f, own, t)
            isAhead = ahead.update(1, 30f + (if (k % 2 == 0) 0.5f else -0.5f), 0f, own, t)
        }
        assertTrue(isComing)
        assertFalse(isParked)
        assertFalse(isAhead)
    }

    @Test
    fun aLaneIsDrawnOnlyWhereAVehicleWasSeen() {
        val p = RoadPicture(listOf(Thing(ThingKind.CAR, 3.4f, 20f), Thing(ThingKind.PERSON, -6f, 10f)))
        assertEquals(1, p.lanesBeside(1))
        assertEquals(0, p.lanesBeside(-1))
    }

    @Test
    fun thePictureCrossesTheLinkWhole() {
        val picture = RoadPicture(
            listOf(Thing(ThingKind.TRAFFIC_LIGHT, 5f, 40f, light = LightColour.RED), Thing(ThingKind.CAR, 0f, 20f, sure = false, lead = true)),
            offset = -0.1f, leftSeen = true, warning = RoadWarning.TOO_CLOSE, travelledM = 12.5f,
            around = Surroundings(listOf(0f, 0f, 2f, 50f), listOf(SideRoad(listOf(0f, 30f, 40f, 30f), 3f)), listOf(Block(listOf(8f, 10f, 18f, 10f, 18f, 20f), 9f)))
        )
        val sent = com.openauto.dash.link.LinkCodec.encode(com.openauto.dash.link.RoadSketch(picture))
        assertEquals(com.openauto.dash.link.RoadSketch(picture), com.openauto.dash.link.LinkCodec.decode(sent))
    }

    @Test
    fun aBendCarriesWhatStandsOnTheRoadWithIt() {
        // The road bends 10 m to the right by 50 m ahead: a car there is drawn that much further right, whole.
        val car = Thing(ThingKind.CAR, 0f, 50f)
        fun shadow(p: RoadPicture) = RoadPainter.paint(p, 1000f, 500f, RoadLook.DAY).filterIsInstance<RoadShape.Poly>()
            .first { it.argb ushr 24 in 1..90 && it.argb and 0xFFFFFF == 0x5A6373 }.points
        val straight = shadow(RoadPicture(listOf(car)))
        val bent = shadow(RoadPicture(listOf(car), around = Surroundings(listOf(0f, 0f, 10f, 50f, 20f, 100f))))
        assertTrue(bent[0] > straight[0] + 20f)
        // Not sheared: as wide at its far end as on the straight road.
        assertEquals(straight[4] - straight[6], bent[4] - bent[6], 0.01f)
        assertEquals(straight[2] - straight[0], bent[2] - bent[0], 0.01f)
    }

    @Test
    fun farThingsArePaintedFirstAndSmaller() {
        val picture = RoadPicture(listOf(Thing(ThingKind.CAR, 0f, 10f, lead = true), Thing(ThingKind.CAR, 0f, 60f)), leadLabel = "10 m")
        val shapes = RoadPainter.paint(picture, 1000f, 500f, RoadLook.DAY)
        // Each vehicle starts with its shadow, the only see-through four-cornered shapes after the road's.
        val shadows = shapes.filterIsInstance<RoadShape.Poly>().filter { it.argb ushr 24 in 1..90 && it.argb and 0xFFFFFF == 0x5A6373 }
        assertEquals(3, shadows.size)
        fun width(s: RoadShape.Poly) = s.points[2] - s.points[0]
        // The far car, the near car, then the driver's own: each lower on the screen and wider than the last.
        assertTrue(width(shadows[0]) < width(shadows[1]) && width(shadows[1]) < width(shadows[2]))
        assertTrue(shadows[0].points[1] < shadows[1].points[1] && shadows[1].points[1] < shadows[2].points[1])
        val label = shapes.last() as RoadShape.Label
        assertEquals("10 m", label.text)
        assertEquals(500f, label.x, 0.5f)
    }

    @Test
    fun inTheOtherLaneAVehicleIsSeenToComeSooner() {
        val left = Oncoming()
        val mine = Oncoming()
        var l = false
        var m = false
        // 30 m/s nearer at 19 m/s: after two steps told in the other lane, not yet in the car's own.
        for (k in 0..2) {
            l = left.update(1, 44f - 6f * k, -3.5f, 19f, k * 200L)
            m = mine.update(1, 44f - 6f * k, 0f, 19f, k * 200L)
        }
        assertTrue(l)
        assertFalse(m)
    }

    @Test
    fun aTallCarIsAVanOnceItsOutlineHasSaidSo() {
        val shapes = Oncoming()
        assertFalse(shapes.tall(1, 1.1f))
        shapes.update(1, 30f, 0f, 19f, 0L)
        assertTrue(shapes.tall(1, 1.05f))
        shapes.update(2, 30f, 0f, 19f, 0L)
        assertFalse(shapes.tall(2, 0.8f))
        // One tall box among a saloon's does not turn it into a van.
        assertFalse(shapes.tall(2, 1.1f))
        assertTrue(ThingKind.VAN.vehicle)
        assertFalse(ThingKind.PERSON.vehicle)
    }

    @Test
    fun aLaneSeenAMomentAgoIsKept() {
        val now = RoadPicture(listOf(Thing(ThingKind.CAR, -3.5f, 30f)))
        assertEquals(1, now.lanesBeside(-1))
        assertEquals(0, now.lanesBeside(1))
        assertEquals(1, RoadPicture(lanesLeft = 1).lanesBeside(-1))
        assertEquals(0, RoadPicture(lanesLeft = 1).lanesNow(-1))
    }

    @Test
    fun aBuildingIsDressedAsTheCameraSawIt() {
        // Brick is brick, white is white, whatever the exposure did to them a little.
        assertEquals(4, Facades.nearest(0xA05840))
        assertEquals(3, Facades.nearest(0xF5F5F5))
        // Chosen on the mean of several looks, not on the first.
        val chooser = Facades.Chooser()
        var look: Int? = null
        for (k in 0 until 6) {
            assertNull(look)
            look = chooser.saw(7L, if (k == 2) 0x8A5A50 else 0xA05840)
        }
        assertEquals(4, look)
        // Dressed, it has windows: more to paint than the plain block.
        fun shapes(look: Int) = RoadPainter.paint(RoadPicture(around = Surroundings(buildings = listOf(Block(listOf(8f, 20f, 18f, 20f, 18f, 30f, 8f, 30f), 9f, look)))), 1600f, 800f, RoadLook.DAY).size
        assertTrue(shapes(4) > shapes(0) + 6)
    }

    @Test
    fun aWallsPhotoIsCutFromWhereTheCameraSeesIt() {
        // A house right of the road, 20 to 32 m ahead; the camera 80 degrees wide, its picture 16:9.
        val house = Block(listOf(8f, 20f, 18f, 20f, 18f, 32f, 8f, 32f), 7f)
        val view = WallPhoto.View(0.5f, 0.45f, 0.84f, 0.5625f)
        val pick = WallPhoto.best(house, view)!!
        // The wall along the road (from the last corner back to the first) is the one seen widest.
        assertEquals(3, pick.wall)
        assertTrue(pick.left > 0.5f && pick.right < 1f && pick.top < 0.45f && pick.bottom > 0.45f)
        // Laid flat: the picture's left of the wall is the photo's far end, its top the photo's first rows.
        val photo = WallPhoto.sample(house, pick.wall, view) { u, v -> ((u * 255).toInt() shl 16) or (v * 255).toInt() }
        val n = WallPhoto.SIZE
        fun red(i: Int) = photo[i] shr 16 and 255
        fun blue(i: Int) = photo[i] and 255
        assertTrue(red(0) < red(n - 1))
        assertTrue(blue(0) < blue(n * (n - 1)))
        // Too near, part of it is out of the picture: no photo.
        assertNull(WallPhoto.best(Block(listOf(3f, 2f, 13f, 2f, 13f, 9f, 3f, 9f), 7f), view))
        // Painted by day where the phone holds it, not by night.
        fun photos(look: RoadLook) = RoadPainter.paint(RoadPicture(around = Surroundings(buildings = listOf(house.copy(id = 5L, photo = 3)))), 1600f, 800f, look).count { it is RoadShape.Photo }
        assertEquals(1, photos(RoadLook.DAY))
        assertEquals(0, photos(RoadLook.NIGHT))
    }

    @Test
    fun theDriversOwnCarIsDrawnLeftOutOrAPicture() {
        val road = RoadPicture(listOf(Thing(ThingKind.CAR, 0f, 20f, lead = true)), leadLabel = "20 m")
        fun shapes(own: OwnCar) = RoadPainter.paint(road, 1600f, 800f, RoadLook.DAY, own = own)
        assertTrue(shapes(OwnCar.HIDDEN).size < shapes(OwnCar.DRAWN).size)
        assertEquals(0, shapes(OwnCar.DRAWN).count { it is RoadShape.Car })
        val car = shapes(OwnCar.PICTURE).filterIsInstance<RoadShape.Car>().single()
        // In the middle, low on the screen, about a lane's fifth... a car's width wide.
        assertEquals(800f, car.x, 1f)
        assertTrue(car.y > 600f && car.w in 120f..220f)
        // The car's picture goes to the phone as any message does.
        val sent = com.openauto.dash.link.LinkCodec.encode(com.openauto.dash.link.OwnCarBack("aGk="))
        assertEquals(com.openauto.dash.link.OwnCarBack("aGk="), com.openauto.dash.link.LinkCodec.decode(sent))
    }

    @Test
    fun theRoadHasNoMoreLanesThanItHasRoomFor() {
        // Astride the line, or far off where its place aside is a guess: no lane for it.
        assertEquals(0, RoadPicture(listOf(Thing(ThingKind.CAR, 2.2f, 20f))).lanesBeside(1))
        assertEquals(0, RoadPicture(listOf(Thing(ThingKind.CAR, 3.5f, 80f))).lanesBeside(1))
        // A street of the map has two lanes: the one that comes, and no third for the cars parked on the right.
        val street = RoadPicture(listOf(Thing(ThingKind.CAR, -3.5f, 30f), Thing(ThingKind.CAR, 4f, 20f), Thing(ThingKind.CAR, -7f, 25f)), around = Surroundings(halfWidth = 3f))
        assertEquals(1, street.lanesBeside(-1))
        assertEquals(0, street.lanesBeside(1))
        // A main road has room for one more.
        assertEquals(1, street.copy(things = listOf(Thing(ThingKind.CAR, 3.5f, 20f)), around = Surroundings(halfWidth = 4.5f)).lanesBeside(1))
    }

    @Test
    fun fromTheSeatTheRoadIsDrawnWithoutTheCar() {
        val house = Block(listOf(6f, -10f, 14f, -10f, 14f, 30f, 6f, 30f), 9f)
        val road = RoadPicture(listOf(Thing(ThingKind.CAR, 0f, 25f, lead = true)), leftSeen = true, rightSeen = true, around = Surroundings(buildings = listOf(house)))
        val behind = RoadPainter.paint(road, 1600f, 800f, RoadLook.DAY)
        val seat = RoadPainter.paint(road, 1600f, 800f, RoadLook.DAY, seat = true)
        // The driver's own car is not in it, whatever the screen asks for.
        assertEquals(RoadPainter.paint(road, 1600f, 800f, RoadLook.DAY, own = OwnCar.HIDDEN, seat = true).size, seat.size)
        assertTrue(behind.size > RoadPainter.paint(road, 1600f, 800f, RoadLook.DAY, own = OwnCar.HIDDEN).size)
        // The house passes beside the seat: cut there, not drawn inside out across the screen.
        for (s in seat.filterIsInstance<RoadShape.Poly>()) for (v in s.points) assertTrue(v.isFinite() && kotlin.math.abs(v) < 60_000f)
    }

    @Test
    fun theRoadKeepsItsBendWhenTheMapDropsOut() {
        // A road straight for 40 m, then off to the right; a house 50 m ahead.
        val map = Surroundings(listOf(0f, 0f, 0f, 40f, 30f, 80f), buildings = listOf(Block(listOf(8f, 50f, 18f, 50f, 18f, 60f, 8f, 60f), 9f)), halfWidth = 3f)
        val later = map.movedOn(20f)
        assertEquals(listOf(0f, 0f, 0f, 20f, 30f, 60f), later.path)
        assertEquals(30f, later.buildings[0].ring[1], 0.01f)
        assertEquals(3f, later.halfWidth, 0f)
        // Into the bend: the road ahead still sets off from the car.
        val inBend = map.movedOn(60f)
        assertEquals(listOf(0f, 0f, 15f, 20f), inBend.path)
        // With no map, the lane's lines say which way the road goes: meeting right of the car's line, it bends right.
        val right = Surroundings.meet(LaneLine(0.2f, 0.5f), LaneLine(0.9f, 0.62f))!!
        assertTrue(right > 0.5f)
        val bent = Surroundings.bending((right - 0.5f) * 2 * 0.6f).path
        assertEquals(0f, bent[0], 0f)
        assertTrue(bent[bent.size - 2] > 5f)
        assertEquals(null, Surroundings.meet(LaneLine(0.2f, 0.3f), LaneLine(0.8f, 0.9f)))
    }

    @Test
    fun aPhotographedBuildingGetsNoInventedWindows() {
        val house = Block(listOf(8f, 20f, 18f, 20f, 18f, 40f, 8f, 40f), 9f, look = 4, id = 7L)
        fun shapes(b: Block, look: RoadLook = RoadLook.DAY) = RoadPainter.paint(RoadPicture(around = Surroundings(buildings = listOf(b))), 1600f, 800f, look).size
        // With a photo of one wall: that photo, its haze, and no window on any wall.
        assertTrue(shapes(house.copy(photo = 3)) < shapes(house) - 4)
        // By night no photo is shown, and the lit windows are what tell the building.
        assertEquals(shapes(house, RoadLook.NIGHT), shapes(house.copy(photo = 3), RoadLook.NIGHT))
    }

    @Test
    fun aBuildingTakesTheColourTheMapGivesIt() {
        assertEquals(0xFFE0A0, MapTile.colour("#ffe0a0"))
        assertEquals(0xFFEEDD, MapTile.colour("#FED"))
        assertEquals(0xF5F5DC, MapTile.colour("Beige"))
        assertEquals(0xD3D3D3, MapTile.colour("light_grey"))
        assertEquals(0, MapTile.colour("stripes"))
        assertEquals(0, MapTile.colour(null))
        // On the road, it is the sample wall nearest that colour, before the camera has seen it; without one, plain.
        val u = 1 / RoadMap.EARTH_M
        fun xs(vararg east: Double) = DoubleArray(east.size) { 0.5 + east[it] * u }
        fun ys(vararg north: Double) = DoubleArray(north.size) { 0.5 - north[it] * u }
        val map = RoadMap(
            listOf(MapRoad(xs(0.0, 0.0), ys(-50.0, 100.0), 3f)),
            listOf(MapBuilding(xs(10.0, 20.0, 20.0, 10.0), ys(30.0, 30.0, 40.0, 40.0), 9f, 0xA05840), MapBuilding(xs(-10.0, -20.0, -20.0, -10.0), ys(30.0, 30.0, 40.0, 40.0), 9f))
        )
        val looks = map.around(0.0, 0.0, null)!!.buildings.map { it.look }.sorted()
        assertEquals(listOf(0, 4), looks)
    }

    @Test
    fun aGreenLightIsWaitedOnOnlyWhenTheWayIsClear() {
        val light = Thing(ThingKind.TRAFFIC_LIGHT, 4f, 25f, light = LightColour.GREEN)
        assertTrue(RoadPicture(listOf(light)).greenAhead)
        // One car before the driver's: it may be the one asleep.
        assertTrue(RoadPicture(listOf(light, Thing(ThingKind.CAR, 0f, 6f, lead = true))).greenAhead)
        // Two: a queue that has yet to move. Cars in the other lanes and those that come don't count.
        assertFalse(RoadPicture(listOf(light, Thing(ThingKind.CAR, 0f, 6f, lead = true), Thing(ThingKind.CAR, 0.3f, 13f))).greenAhead)
        assertTrue(RoadPicture(listOf(light, Thing(ThingKind.CAR, 0f, 6f, lead = true), Thing(ThingKind.CAR, 3.5f, 8f), Thing(ThingKind.CAR, -3.5f, 20f, oncoming = true))).greenAhead)
        assertFalse(RoadPicture(listOf(light.copy(light = LightColour.RED))).greenAhead)
        assertFalse(RoadPicture(listOf(light.copy(z = 120f))).greenAhead)
    }

    @Test
    fun theRoadsLanesAreLearnedFromWhereTrafficDrives() {
        val learner = LaneLearner()
        val beside = listOf(Thing(ThingKind.CAR, 3.5f, 20f))
        // A glimpse of a car to the right is not a lane; a second and a half of it is.
        for (t in 0L..1_000L step 100) learner.update(beside, t)
        assertEquals(0, learner.lanes(1))
        for (t in 1_100L..2_000L step 100) learner.update(beside, t)
        assertEquals(1, learner.lanes(1))
        assertEquals(0, learner.lanes(-1))
        // It is still there a minute after the car has gone, and the drawing takes it over what stands there now.
        for (t in 2_100L..62_000L step 100) learner.update(emptyList(), t)
        assertEquals(1, learner.lanes(1))
        assertEquals(1, RoadPicture(lanesRight = learner.lanes(1), lanesLearned = true, around = Surroundings(halfWidth = 2f)).lanesBeside(1))
        assertEquals(0, RoadPicture(listOf(Thing(ThingKind.CAR, -3.5f, 20f)), lanesLearned = true).lanesBeside(-1))
        // A stretch driven before starts with its lanes; another road with none.
        learner.reset()
        assertEquals(0, learner.lanes(1))
        learner.known(1, 0)
        assertEquals(1, learner.lanes(-1))
    }

    @Test
    fun aParkedCarIsToldFromOneThatDrives() {
        val o = Oncoming()
        // At 10 m/s: one nears as fast as the car drives (it stands), one keeps its distance (it drives), one comes.
        for (k in 0..8) {
            val t = k * 100L
            o.update(1, 40f - k, 3.5f, 10f, t)
            o.update(2, 30f - 0.1f * k, 3.5f, 10f, t)
            o.update(3, 44f - 2.5f * k, -3.5f, 10f, t)
        }
        assertFalse(o.drives(1, 10f))
        assertTrue(o.drives(2, 10f))
        assertTrue(o.drives(3, 10f))
        // Standing oneself, a queue and a row of parked cars look alike: nothing is told.
        assertFalse(o.drives(2, 0f))
    }

    @Test
    fun aVehicleIsTurnedByHowWideItsOutlineIs() {
        // A car's tail, 1.8 m wide: straight. As wide as it is long: side-on. Between: part turned.
        assertEquals(0f, Turned.of(ThingKind.CAR, 1.9f, 0f, 20f), 0f)
        assertEquals(Turned.QUARTER, Turned.of(ThingKind.CAR, 4.4f, 0f, 20f), 0.01f)
        assertEquals(Math.toRadians(20.0).toFloat(), Turned.of(ThingKind.CAR, 3.2f, 0f, 20f), 0.03f)
        // In the next lane and near, one that drives straight shows its flank: no turn in that.
        assertEquals(0f, Turned.of(ThingKind.CAR, 2.7f, 3.5f, 8f), 0f)
        // A pickup the detector calls a lorry is low for one: not turned for that.
        assertEquals(0f, Turned.of(ThingKind.TRUCK, 3.7f, 0f, 20f), 0f)
        // Its nose is the way it moves across the road; and it is further off than its width as a tail's said.
        val o = Oncoming()
        var turn = 0f
        for (k in 0..20) turn = o.turn(1, ThingKind.CAR, 4.4f, 4f - 0.4f * k, 12f, k * 100L)
        assertEquals(-Turned.QUARTER, turn, 0.1f)
        assertEquals(4.4f / 1.8f, Turned.wider(ThingKind.CAR, turn), 0.1f)
        // Standing aslant right of the road: nose away from it.
        assertTrue(Oncoming().turn(2, ThingKind.CAR, 3.2f, 1f, 20f, 0L) > 0f)
        // The facing network's word beats the outline's width: a narrow outline it calls a side is drawn side-on, a wide one it calls an end straight.
        var told = 0f
        val sideOn = Oncoming()
        for (k in 0..20) told = sideOn.turn(3, ThingKind.CAR, 1.8f, 3f, 12f, k * 100L, side = true)
        assertEquals(Turned.QUARTER, kotlin.math.abs(told), 0.1f)
        val end = Oncoming()
        for (k in 0..20) told = end.turn(4, ThingKind.CAR, 4.4f, 3f, 12f, k * 100L, side = false)
        assertEquals(0f, told, 0.05f)
    }

    @Test
    fun aTurnedVehicleIsDrawnTurned() {
        fun shapes(turn: Float, x: Float = 0f) = RoadPainter.paint(RoadPicture(listOf(Thing(ThingKind.CAR, x, 20f, turn = turn))), 800f, 480f, RoadLook.DAY, own = OwnCar.HIDDEN)
        val road = RoadPainter.paint(RoadPicture(), 800f, 480f, RoadLook.DAY, own = OwnCar.HIDDEN).filterIsInstance<RoadShape.Poly>().map { it.points.toList() }.toSet()
        val straight = shapes(0f)
        val side = shapes(Turned.QUARTER)
        // Side-on it shows its two wheels, and is the wider on the screen for it.
        // (Its faces are counted no longer: those turned away from the eye are not painted.)
        fun wheels(all: List<RoadShape>) = all.count { it is RoadShape.Disc }
        assertEquals(wheels(straight) + 2, wheels(side))
        fun car(all: List<RoadShape>) = all.filterIsInstance<RoadShape.Poly>().filter { it.points.toList() !in road }.flatMap { p -> p.points.filterIndexed { i, _ -> i % 2 == 0 } }.let { it.max() - it.min() }
        assertTrue(car(side) > car(straight) * 1.8f)
        // Left of the eye with its nose to the right, it is its nose end the eye sees: drawn all the same.
        assertEquals(wheels(side), wheels(shapes(Turned.QUARTER, -2f)))
    }

    @Test
    fun aParkedCarFirstSeenFarOffIsNotTakenToCome() {
        // A car parked on the left kerb, as a drive at 41 km/h recorded it (ms, metres): its first far steps raced.
        val seen = listOf(
            55378 to 82.4f, 55618 to 76.8f, 56118 to 70.7f, 56374 to 65.9f, 56613 to 60.5f, 56852 to 57.7f, 57095 to 57.4f,
            57335 to 55.4f, 57573 to 52.7f, 58073 to 51.7f, 58551 to 46.2f, 58799 to 44.7f, 59034 to 43.1f, 59265 to 41.1f,
            59500 to 39.0f, 59738 to 36.1f, 59977 to 33.5f, 60209 to 31.4f, 60445 to 28.4f, 60682 to 25.4f, 60927 to 23.0f,
            61167 to 20.9f, 61393 to 18.7f, 61622 to 16.2f, 61867 to 14.2f, 62108 to 11.8f, 62346 to 10.1f, 62591 to 8.9f
        )
        val o = Oncoming()
        for ((t, z) in seen) assertFalse("at $t", o.update(1, z, -3.5f, 11.4f, t.toLong()))
        // Standing in a car park, the shake of a parked car's box from frame to frame is no speed.
        val p = Oncoming()
        for (k in 0..100) assertFalse(p.update(1, 21f + if (k % 2 == 0) 0.5f else -0.5f, -3.5f, 0f, k * 50L))
        // One taken to come that then nears like a standing thing is taken back.
        val b = Oncoming()
        for (k in 0..5) b.update(1, 50f - 5f * k, -3.5f, 10f, k * 200L)
        assertTrue(b.update(1, 20f, -3.5f, 10f, 1_200L))
        var towards = true
        for (k in 1..10) towards = b.update(1, 20f - 2f * k, -3.5f, 10f, 1_200L + k * 200L)
        assertFalse(towards)
    }

    @Test
    fun offTheRoadNoRoadIsDrawnUnderTheCar() {
        fun polys(around: Surroundings) = RoadPainter.paint(RoadPicture(around = around), 800f, 480f, RoadLook.DAY).count { it is RoadShape.Poly }
        val side = listOf(SideRoad(listOf(-25f, -10f, -25f, 100f), 3f))
        // The road, its two edges and its lit way are gone; the map's road beside the car park is still there.
        assertTrue(polys(Surroundings(roads = side, offRoad = true)) < polys(Surroundings(path = listOf(0f, 0f, 0f, 100f), roads = side)) - 3)
        assertTrue(polys(Surroundings(roads = side, offRoad = true)) > polys(Surroundings(offRoad = true)))
    }

    @Test
    fun fromTheDrivesOf20261201ParkedCarsStandAndATruckComes() {
        fun share(own: Float, seen: List<Pair<Int, Float>>): Float {
            val o = Oncoming()
            return seen.count { (t, z) -> o.update(1, z, -3.5f, own, t.toLong()) } / seen.size.toFloat()
        }
        // Waiting at a red light, a car parked across the junction, 45 m off: its distance jumps by 8 m in a step.
        assertEquals(0f, share(0f, listOf(
            56638 to 46.8f, 56871 to 44.7f, 57091 to 45.3f, 57319 to 44.9f, 57553 to 45.1f, 57782 to 45.0f, 58004 to 44.3f, 58233 to 42.3f,
            58923 to 34.8f, 59154 to 41.9f, 59388 to 45.0f, 59620 to 45.5f, 59857 to 45.1f, 60072 to 44.7f, 60299 to 44.8f, 60539 to 45.9f,
            60772 to 49.6f, 60996 to 46.8f, 61206 to 45.9f, 61418 to 45.5f, 61642 to 44.9f, 61877 to 45.2f, 62100 to 45.8f, 62341 to 46.8f,
            62573 to 46.7f, 63048 to 38.5f, 63262 to 44.0f, 63497 to 46.1f, 63727 to 47.4f, 63958 to 46.4f, 64190 to 46.4f, 64423 to 45.6f
        )), 0f)
        // A car parked on the left kerb, passed at 36 km/h: from 70 m to 44 m its distance fell at three times that.
        assertTrue(share(10f, listOf(
            22357 to 83.9f, 22561 to 82.0f, 23147 to 70.5f, 23446 to 68.4f, 23649 to 66.6f, 23854 to 68.5f, 24146 to 58.7f, 24351 to 50.2f,
            24654 to 43.9f, 24945 to 49.3f, 25151 to 50.7f, 25749 to 40.7f, 26043 to 32.7f, 26256 to 34.1f, 26457 to 37.2f, 26665 to 36.8f,
            26869 to 36.9f, 27169 to 34.6f, 27384 to 33.7f, 27588 to 31.8f, 27795 to 29.9f, 28096 to 28.8f, 28310 to 27.7f, 28517 to 25.2f,
            28723 to 23.3f, 28930 to 21.8f, 29131 to 20.4f, 29339 to 18.5f, 29556 to 16.6f, 29770 to 14.5f, 29974 to 12.4f, 30181 to 10.7f
        )) < 0.1f)
        // A truck that came, in sight for under two seconds: told for most of them.
        assertTrue(share(8.8f, listOf(
            16086 to 45.0f, 16312 to 39.3f, 16528 to 34.5f, 16749 to 30.1f, 16959 to 24.8f, 17179 to 19.4f, 17387 to 14.9f, 17608 to 11.2f, 17826 to 7.8f
        )) > 0.6f)
    }

    @Test
    fun linesACarsWidthApartAreNoLane() {
        // 16:9, the horizon at 0.45, the bonnet at 0.99: a frame's width at the bonnet's row is 4.3 m of road.
        val band = RoadBand(horizonY = 0.45f, bonnetY = 0.99f)
        val lane = LaneState(LaneLine(0.1f, 0.45f), LaneLine(0.9f, 0.55f), offset = 0.1f)
        assertEquals(3.4f, GroundPlace.laneWidthM(band, lane, 0.5625f)!!, 0.1f)
        assertEquals(2, GroundPlace.trusted(band, lane, 0.5625f).lines)
        // A wet gleam and a kerb, 1.8 m apart: not the lane's lines, and nothing is placed by them.
        val gleam = LaneState(LaneLine(0.47f, 0.49f), LaneLine(0.89f, 0.55f), offset = -0.4f)
        assertEquals(0, GroundPlace.trusted(band, gleam, 0.5625f).lines)
        // One line alone is left as it is.
        assertEquals(1, GroundPlace.trusted(band, LaneState(left = LaneLine(0.1f, 0.45f)), 0.5625f).lines)
    }

    @Test
    fun theCarIsNotDrawnJumpingOffItsRoad() {
        val band = RoadBand(horizonY = 0.45f, bonnetY = 0.99f)
        fun lane(offset: Float) = LaneState(LaneLine(0.1f, 0.45f), LaneLine(0.9f, 0.55f), offset = offset)
        fun drive(speedMps: Float = 10f, offsets: (Int) -> Float): List<Float?> {
            val c = RoadComposer()
            return (0 until 60).map { f ->
                c.compose(emptyList(), emptyList(), emptyList(), band, lane(offsets(f)), 0.5f, 60f, 0.5625f, 0.75f, speedMps, speedMps, null, null, false, null, 0f, f * 100L).offset
            }
        }
        // Held still for a moment, the car's place in its lane is drawn; no further aside than a wheel over the line.
        assertEquals(0.1f, drive { 0.1f }.last()!!, 0.001f)
        assertEquals(RoadComposer.OFFSET_MAX, drive { 0.48f }.last()!!, 0.001f)
        // Thrown from side to side (lines found on a road that has none), or standing: in the middle.
        assertTrue(drive { if (it % 7 < 3) -0.4f else 0.3f }.all { it == null })
        assertTrue(drive(speedMps = 0f) { 0.1f }.all { it == null })
    }

    @Test
    fun aTwoWayRoadWithNoLinesIsDrawnAsWideAsTheMapHasIt() {
        fun leftmost(around: Surroundings) = RoadPainter.paint(RoadPicture(around = around, lanesLearned = true), 800f, 480f, RoadLook.DAY)
            .filterIsInstance<RoadShape.Poly>().filter { p -> p.points.filterIndexed { i, _ -> i % 2 == 1 }.all { it > 300f } }.minOf { p -> p.points.filterIndexed { i, _ -> i % 2 == 0 }.min() }
        val path = listOf(0f, 0f, 0f, 200f)
        // A street 6 m across: tarmac to the car's left too. A track as wide as a lane, or a motorway's carriageway: the car's lane alone.
        assertTrue(leftmost(Surroundings(path = path, halfWidth = 3f)) < leftmost(Surroundings(path = path, halfWidth = 1.75f)) - 50f)
        assertEquals(leftmost(Surroundings(path = path, halfWidth = 1.75f)), leftmost(Surroundings(path = path, halfWidth = 5.5f)), 1f)
    }

    @Test
    fun aRedLampGlaringOrangeIsStillRed() {
        val orange = 0xFFB050
        val dark = 0x202020
        // Lit at the top of the housing: the red lamp, whatever the camera makes of its colour. At its middle: the amber one.
        assertEquals(LightColour.RED, LightColour.of { _, y -> if (y < 0.3f) orange else dark })
        assertEquals(LightColour.AMBER, LightColour.of { _, y -> if (y in 0.36f..0.64f) orange else dark })
        // A speed limit's ring is no stop sign; a sign red all over is.
        assertFalse(StopSign.red { x, y -> if (kotlin.math.hypot(x - 0.5f, y - 0.5f) > 0.4f) 0xC02020 else 0xF0F0F0 })
        assertTrue(StopSign.red { x, _ -> if (x in 0.4f..0.6f) 0xF0F0F0 else 0xC02020 })
    }

    @Test
    fun aVehicleIsDrawnInTheColourTheCameraSawIt() {
        val band = RoadBand(horizonY = 0.45f, bonnetY = 0.99f)
        val car = Detection(Box(0.45f, 0.5f, 0.55f, 0.6f), VehicleKind.CAR, 0.8f, id = 7)
        val placed = DrawnRoad.place(listOf(car), null, band, 0.5f, 60f)
        // (Drawn from its second sighting.)
        fun picture(rgb: ((Float, Float) -> Int)?) = RoadComposer().let { c -> listOf(0L, 300L).map { c.compose(listOf(car), placed, emptyList(), band, LaneState(), 0.5f, 60f, 0.5625f, 0.75f, 10f, 10f, null, null, false, null, 0f, it, rgb = rgb) }.last() }
        // A red car, its lamps brighter and its plate white: red. With no frame to read: the drawing's own.
        val red = picture { x, y -> if (y > 0.58f) 0xF0F0F0 else if (x < 0.47f) 0xFF5040 else 0xB02020 }.things.single().colour
        assertEquals(0xB02020, red)
        assertEquals(0, picture(null).things.single().colour)
        // Painted so: redder than the drawing's grey.
        fun reds(colour: Int) = RoadPainter.paint(RoadPicture(listOf(Thing(ThingKind.CAR, 0f, 15f, colour = colour))), 800f, 480f, RoadLook.DAY, own = OwnCar.HIDDEN)
            .filterIsInstance<RoadShape.Poly>().count { (it.argb shr 16 and 255) > (it.argb and 255) + 60 }
        assertTrue(reds(red) > reds(0) + 10)
    }

    @Test
    fun aDashedLineOnTheLeftIsAnotherLaneThere() {
        val band = RoadBand(horizonY = 0.45f, bonnetY = 0.99f)
        val lane = LaneState(LaneLine(0.1f, 0.45f), LaneLine(0.9f, 0.55f), offset = 0f)
        fun lanes(left: Float, right: Float, map: Surroundings? = null): Pair<Int, Int> {
            val c = RoadComposer()
            return (0 until 80).map { f ->
                c.compose(emptyList(), emptyList(), emptyList(), band, lane, 0.5f, 60f, 0.5625f, 0.75f, 25f, 25f, map, map, false, null, 0f, f * 100L, left, right)
            }.last().let { it.lanesLeft to it.lanesRight }
        }
        // The right lane of a dual carriageway: dashes on the left, the edge's solid line on the right.
        assertEquals(1 to 0, lanes(0.2f, 0.42f))
        // Both dashed (a French road's edge is), both solid, or the dashes on the right: nothing is known of the left.
        assertEquals(0 to 0, lanes(0.2f, 0.22f))
        assertEquals(0 to 0, lanes(0.42f, 0.42f))
        assertEquals(0 to 0, lanes(0.42f, 0.2f))
        // On a road the map has as driven one way, dashes on the right are a lane there: the car is in the left lane.
        assertEquals(0 to 1, lanes(0.42f, 0.2f, Surroundings(oneWay = true)))
    }

    @Test
    fun aNearVehicleAheadWellAsideIsDrawnWhereItStands() {
        val band = RoadBand(horizonY = 0.45f, bonnetY = 0.99f)
        fun x(box: Box, z: Float): Float {
            val car = Detection(box, VehicleKind.CAR, 0.8f, id = 3)
            val placed = DrawnRoad.place(listOf(car), Lead(box, VehicleKind.CAR, z), band, 0.5f, 60f)
            val c = RoadComposer()
            return listOf(0L, 300L).map { c.compose(listOf(car), placed, emptyList(), band, LaneState(), 0.5f, 60f, 0.5625f, 0.75f, 10f, 10f, null, null, false, null, 0f, it) }.last().things.single().x
        }
        // Parked at the kerb, 5 m on and nearly out of the picture: beside the car's path. Far ahead, a little off the
        // picture's middle: in the lane, as before.
        assertTrue(x(Box(0.64f, 0.5f, 0.88f, 0.87f), 5.5f) > 1.2f)
        assertEquals(0f, x(Box(0.5f, 0.5f, 0.54f, 0.55f), 40f), 0.001f)
    }

    @Test
    fun aDrawnVehicleIsHeldSteady() {
        val s = SteadyVehicles()
        fun car(x: Float, z: Float, id: Int = 4) = Thing(ThingKind.CAR, x, z, id = id)
        // Not drawn on one sighting; then where it is, its shaking place aside eased out.
        assertTrue(s.update(listOf(car(0f, 30f)), 0L).isEmpty())
        var last = emptyList<Thing>()
        for (f in 1..30) last = s.update(listOf(car(if (f % 2 == 0) 0.6f else -0.6f, 30f)), f * 100L)
        assertEquals(0f, last.single().x, 0.2f)
        assertEquals(30f, last.single().z, 0.5f)
        // Unseen for a few frames it stays; found again under another id it is the same one, not two.
        assertEquals(1, s.update(emptyList(), 3_300L).size)
        assertEquals(listOf(9), s.update(listOf(car(0.2f, 30f, id = 9)), 3_400L).map { it.id })
        // Seen often, it is held while unseen for seconds; unseen for longer, it is gone.
        assertEquals(1, s.update(emptyList(), 6_400L).size)
        assertTrue(s.update(emptyList(), 7_500L).isEmpty())
        // Seen only twice, it is let go soon: what the detector invents does not linger.
        val u = SteadyVehicles()
        u.update(listOf(car(0f, 30f)), 0L); u.update(listOf(car(0f, 30f)), 100L)
        assertTrue(u.update(emptyList(), 900L).isEmpty())
        // One that comes at 30 m/s is not left behind.
        val t = SteadyVehicles()
        for (f in 0..20) last = t.update(listOf(car(-3.5f, 90f - 3f * f)), f * 100L)
        assertEquals(30f, last.single().z, 2f)
    }

    @Test
    fun aVehicleShowingWhiteLampsIsDrawnFacingTheCar() {
        val band = RoadBand(horizonY = 0.45f, bonnetY = 0.99f)
        val car = Detection(Box(0.3f, 0.47f, 0.34f, 0.5f), VehicleKind.CAR, 0.8f, id = 7)
        val placed = DrawnRoad.place(listOf(car), null, band, 0.5f, 60f)
        fun last(rgb: (Float, Float) -> Int) = RoadComposer().let { c ->
            (0..5).map { c.compose(listOf(car), placed, emptyList(), band, LaneState(), 0.5f, 60f, 0.5625f, 0.75f, 20f, 20f, null, null, false, null, 0f, it * 100L, rgb = rgb) }.last().things.single()
        }
        // By dusk, standing still in the picture: two white lamps on a dark car are its front, two red ones its tail.
        val lampAt = { x: Float, y: Float -> y in 0.482f..0.49f && (x < 0.31f || x > 0.33f) }
        assertTrue(last { x, y -> if (lampAt(x, y)) 0xFFFFF0 else 0x202830 }.oncoming)
        assertFalse(last { x, y -> if (lampAt(x, y)) 0xF02010 else 0x202830 }.oncoming)
        // A white car by day has no lamps brighter than itself: not told.
        assertFalse(last { _, _ -> 0xE8E8E8 }.oncoming)
    }

    @Test
    fun onATwoWayRoadTheLeftLanesVehiclesFaceTheCar() {
        val band = RoadBand(horizonY = 0.45f, bonnetY = 0.99f)
        val left = Detection(Box(0.36f, 0.47f, 0.4f, 0.5f), VehicleKind.CAR, 0.8f, id = 7)
        val ahead = Detection(Box(0.48f, 0.47f, 0.52f, 0.5f), VehicleKind.CAR, 0.8f, id = 8)
        fun last(map: Surroundings?) = RoadComposer().let { c ->
            val placed = DrawnRoad.place(listOf(left, ahead), null, band, 0.5f, 60f)
            (0..5).map { c.compose(listOf(left, ahead), placed, emptyList(), band, LaneState(), 0.5f, 60f, 0.5625f, 0.75f, 20f, 20f, map, map, false, null, 0f, it * 100L) }.last().things.associate { it.id to it.oncoming }
        }
        // From the first, with no telling yet how fast it nears. The one ahead does not.
        assertEquals(mapOf(7 to true, 8 to false), last(Surroundings(halfWidth = 3.5f)))
        // Not on one carriageway of two, nor where the map says nothing.
        assertEquals(mapOf(7 to false, 8 to false), last(Surroundings(halfWidth = 5f, oneWay = true)))
        assertEquals(mapOf(7 to false, 8 to false), last(null))
        // And two-way roads are a lane each way, whatever shaking vehicles seemed to drive further out.
        val c = RoadComposer()
        val far = Thing(ThingKind.CAR, -8f, 12f, oncoming = true, id = 3)
        repeat(40) { c.laneLearner.update(listOf(far), it * 100L) }
        assertEquals(2, c.laneLearner.lanes(-1))
        assertEquals(1, c.compose(emptyList(), emptyList(), emptyList(), band, LaneState(), 0.5f, 60f, 0.5625f, 0.75f, 20f, 20f, Surroundings(halfWidth = 3.5f), Surroundings(halfWidth = 3.5f), false, null, 0f, 4_000L).lanesLeft)
    }

    @Test
    fun paintedInDepthTheNearerSurfaceShowsWhicheverIsPaintedFirst() {
        fun square(argb: Int, far: Float, normals: FloatArray? = null) = RoadShape.Poly(floatArrayOf(2f, 2f, 18f, 2f, 18f, 18f, 2f, 18f), argb, argb, FloatArray(4) { far }, normals)
        val red = 0xFFC00000.toInt()
        val blue = 0xFF0000C0.toInt()
        val r = RoadRaster(20, 20)
        assertEquals(red, r.render(listOf(square(red, 10f), square(blue, 30f)))[10 * 20 + 10])
        assertEquals(red, r.render(listOf(square(blue, 30f), square(red, 10f)))[10 * 20 + 10])
        // A see-through one tints what is behind it, and leaves it the nearest thing there.
        val tinted = r.render(listOf(square(blue, 30f), square(0x80C00000.toInt(), 10f), square(0xFF00C000.toInt(), 20f)))[10 * 20 + 10]
        assertEquals(0xFF00C000.toInt(), tinted)
        // A rounded body is lit by the way it faces: towards the light brighter than away from it.
        fun facing(y: Float) = FloatArray(12) { if (it % 3 == 1) y else if (it % 3 == 2) -0.2f else 0f }
        val up = r.render(listOf(square(0xFF808080.toInt(), 10f, facing(1f))))[10 * 20 + 10] and 255
        val down = r.render(listOf(square(0xFF808080.toInt(), 10f, facing(-1f))))[10 * 20 + 10] and 255
        assertTrue(up > down + 40)
        // And the painter gives every shape its depth, and a car's skin its facing, when asked to.
        val shapes = RoadPainter.paint(RoadPicture(listOf(Thing(ThingKind.CAR, 0f, 15f))), 800f, 480f, RoadLook.DAY, solid = true).filterIsInstance<RoadShape.Poly>()
        assertTrue(shapes.any { it.normals != null })
        assertTrue(RoadPainter.paint(RoadPicture(listOf(Thing(ThingKind.CAR, 0f, 15f))), 800f, 480f, RoadLook.DAY).filterIsInstance<RoadShape.Poly>().none { it.depth != null || it.normals != null })
    }

    @Test
    fun theHudLightsUpWhatIsReadInThePicture() {
        val band = RoadBand(horizonY = 0.45f, bonnetY = 0.95f)
        val lane = LaneState(LaneLine(0.2f, 0.45f), LaneLine(0.8f, 0.55f), offset = 0f)
        val car = Detection(Box(0.45f, 0.5f, 0.55f, 0.6f), VehicleKind.CAR, 0.8f, id = 1)
        val doubtful = Detection(Box(0.1f, 0.5f, 0.2f, 0.6f), VehicleKind.CAR, 0.25f, id = 2)
        fun shapes(warning: RoadWarning?) = RoadHud.paint(band, lane, listOf(car, doubtful), null, warning, RoadPicture(listOf(Thing(ThingKind.CAR, 0f, 20f, id = 1))), 0.5f, 1000f, 600f).filterIsInstance<RoadShape.Poly>()
        fun count(list: List<RoadShape.Poly>, rgb: Int) = list.count { it.argb and 0xFFFFFF == rgb }
        // Two green lines, one red vehicle (the doubtful box is none), and nothing amber while the way is clear.
        assertEquals(2, count(shapes(null), 0x2BE04A))
        assertEquals(1, count(shapes(null), 0xFF3B30))
        assertEquals(0, count(shapes(null), 0xFF9F0A))
        // Drifting over the left line: that line and the zone ahead (on the picture and on the panel) turn amber, and the word is to steer right.
        assertEquals(1, count(shapes(RoadWarning.LANE_LEFT), 0x2BE04A))
        assertEquals(3, count(shapes(RoadWarning.LANE_LEFT), 0xFF9F0A))
        assertEquals(RoadHud.Status.STEER_RIGHT, RoadHud.status(RoadWarning.LANE_LEFT))
        assertEquals(RoadHud.Status.CLEAR, RoadHud.status(null))
        // All of it within the picture.
        assertTrue(shapes(null).all { p -> p.points.indices.all { p.points[it] in -1f..(if (it % 2 == 0) 1001f else 601f) } })
    }

    @Test
    fun aVehicleIsFilledAsItsOutlineWhereTheModelGaveOne() {
        val band = RoadBand(horizonY = 0.45f, bonnetY = 0.95f)
        val car = Detection(Box(0.4f, 0.5f, 0.6f, 0.7f), VehicleKind.CAR, 0.8f, id = 1)
        // A round blob in the middle of the mask, fading over two pixels at its rim.
        val mask = Luma(32, 32, IntArray(32 * 32) { i -> (255 * (11.5f - kotlin.math.hypot(i % 32 - 15.5f, i / 32 - 15.5f))).toInt().coerceIn(0, 255) })
        val outline = Outline(car.box, mask)
        val shape = outline.shape()!!
        // Down one side and up the other: every row a point each side, the right of the left, all within the model's picture.
        assertEquals(0, shape.size % 4)
        val n = shape.size / 4
        assertTrue(n in 20..24)
        for (k in 0 until n) {
            assertEquals(shape[2 * k + 1], shape[shape.size - 1 - 2 * k], 1e-6f)
            assertTrue(shape[2 * k] < shape[shape.size - 2 - 2 * k])
        }
        assertTrue(shape.indices.all { shape[it] in (if (it % 2 == 0) outline.cut.left..outline.cut.right else outline.cut.top..outline.cut.bottom) })
        // As wide at its middle as the blob: 22 of the mask's 32 pixels, of the grown box's width.
        assertEquals(22f / 32 * outline.cut.width, shape[shape.size - 2 - 2 * (n / 2)] - shape[2 * (n / 2)], 0.01f)
        // The HUD fills that shape for the vehicle, not its box; a vehicle elsewhere keeps its box; no vehicle found, no shape.
        fun red(of: Detection) = RoadHud.paint(band, LaneState(null, null, offset = 0f), listOf(of), null, null, RoadPicture(emptyList()), 0.5f, 1000f, 600f, outlines = listOf(outline))
            .filterIsInstance<RoadShape.Poly>().single { it.argb and 0xFFFFFF == 0xFF3B30 }
        assertEquals(shape.size, red(car).points.size)
        assertEquals(16, red(car.copy(box = Box(0.1f, 0.5f, 0.2f, 0.6f))).points.size)
        assertEquals(null, Outline(car.box, Luma(32, 32)).shape())
    }
}
