package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The road painted over a map: by the map's camera, and nothing of its own ground. */
class RoadMapCameraTest {

    private fun own(map: MapCamera, picture: RoadPicture = RoadPicture()) =
        RoadPainter.paint(picture, 1000f, 600f, RoadLook.NIGHT, own = OwnCar.PICTURE, map = map).filterIsInstance<RoadShape.Car>().single()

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
}
