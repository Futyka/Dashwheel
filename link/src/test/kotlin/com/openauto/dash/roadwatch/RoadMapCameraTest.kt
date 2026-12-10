package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The road painted over a map: by the map's camera, and nothing of its own ground. */
class RoadMapCameraTest {

    private fun own(map: MapCamera, picture: RoadPicture = RoadPicture()) =
        RoadPainter.paint(picture, 1000f, 600f, RoadLook.NIGHT, own = OwnCar.PICTURE, map = map).filterIsInstance<RoadShape.Car>().single()

    @Test
    fun fromLowBehindTheCarItSitsLowAndSeemsNear() {
        // Tilted 75°, 4.5 m up: the car's foot low on the screen, and drawn wider than from the 60° camera's 10 m.
        val low = own(MapCamera(75f, 17.4f, 3.3f, 0.70f))
        val high = own(MapCamera(distM = 20f, aheadM = 2f, centreY = 0.88f))
        assertTrue("${low.y}", low.y in 0.72f * 600f..0.95f * 600f)
        assertTrue("${low.w} ${high.w}", low.w > high.w)
    }

    @Test
    fun whatTheMapLooksAtIsTheScreensMiddle() {
        // Looking at the car's tail (the phone is 2.6 m ahead of it): the car stands in the middle of the screen.
        val car = own(MapCamera(aheadM = -2.6f))
        assertEquals(500f, car.x, 0.01f)
        assertEquals(300f, car.y, 0.01f)
    }

    @Test
    fun theCarIsLowWhenTheMapLooksAhead() {
        val car = own(MapCamera(aheadM = 20f))
        assertEquals(500f, car.x, 0.01f)
        assertTrue(car.y > 300f && car.y < 600f)
        // Nearer, bigger: as far away as the map's camera, it is the 1.9 m it is drawn over at MapLibre's focal length.
        assertTrue(car.w > 1.9f * 1.5f * 600f / 70f)
    }

    @Test
    fun noSkyNoGroundUnderAMap() {
        val shapes = RoadPainter.paint(RoadPicture(), 1000f, 600f, RoadLook.DAY, map = MapCamera())
        val full = shapes.filterIsInstance<RoadShape.Poly>().filter { p ->
            val xs = p.points.filterIndexed { i, _ -> i % 2 == 0 }
            val ys = p.points.filterIndexed { i, _ -> i % 2 == 1 }
            xs.min() <= 0f && xs.max() >= 1000f && ys.min() <= 0f
        }
        assertTrue(full.isEmpty())
    }

    @Test
    fun theStreetsPropsAreDrawnOnTheRoadButLeftToAMap() {
        val props = Surroundings(props = listOf(PropSpot(Props.TREE, 8f, 30f), PropSpot(Props.LAMP, -6f, 20f, 90f)))
        fun count(around: Surroundings?, map: MapCamera?) =
            RoadPainter.paint(RoadPicture(around = around), 1000f, 600f, RoadLook.DAY, map = map).filterIsInstance<RoadShape.Poly>().size
        assertTrue(count(props, null) > count(Surroundings(), null) + 10)
        assertEquals(count(Surroundings(), MapCamera()), count(props, MapCamera()))
    }

    @Test
    fun aLowerCentreMovesTheMapsDrawingDown() {
        val car = RoadPicture(around = Surroundings())
        fun lowest(c: MapCamera) = RoadPainter.paint(car, 1000f, 600f, RoadLook.DAY, map = c).filterIsInstance<RoadShape.Poly>()
            .maxOf { p -> p.points.filterIndexed { i, _ -> i % 2 == 1 }.max() }
        assertTrue(lowest(MapCamera(distM = 20f, aheadM = 2f, centreY = 0.88f)) > lowest(MapCamera(distM = 20f, aheadM = 2f)) + 100f)
    }

    @Test
    fun underAMapOnlyRebuiltBuildingsAreDrawn() {
        // Two 10 x 20 m buildings 30 m ahead, either side of the road: one rebuilt, red brick under a gabled green roof.
        val left = listOf(-18f, 30f, -8f, 30f, -8f, 50f, -18f, 50f)
        val right = listOf(8f, 30f, 18f, 30f, 18f, 50f, 8f, 50f)
        val style = BuildingStyle(0x8A3B2E, 0x2E7D32, 4, BuildingStyle.GABLED, BuildingStyle.BRICK)
        fun shapes(vararg blocks: Block) = RoadPainter.paint(
            RoadPicture(around = Surroundings(buildings = blocks.toList())), 1000f, 600f, RoadLook.DAY, map = MapCamera()
        ).filterIsInstance<RoadShape.Poly>()
        val none = shapes().size
        assertEquals(none, shapes(Block(right, 9f)).size)
        val rebuilt = shapes(Block(left, style.heightM, style = style), Block(right, 9f))
        assertTrue(rebuilt.size > none + 10)
        // Its roof shows, in a shade of its green.
        fun green(p: RoadShape.Poly) = (p.argb shr 8 and 255) > (p.argb shr 16 and 255) + 40
        assertTrue(rebuilt.count(::green) > shapes().count(::green))
    }
}
