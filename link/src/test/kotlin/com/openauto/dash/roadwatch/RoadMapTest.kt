package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

class RoadMapTest {
    private val lat = 48.0
    private val lon = 2.0
    private val unit = 1 / (RoadMap.EARTH_M * cos(Math.toRadians(lat)))

    /** World units of a place [east] and [north] metres from the test's origin. */
    private fun xs(vararg east: Double) = DoubleArray(east.size) { RoadMap.worldX(lon) + east[it] * unit }
    private fun ys(vararg north: Double) = DoubleArray(north.size) { RoadMap.worldY(lat) - north[it] * unit }

    // A road north, going on into a bend to the right; a side road east at 60 m; a house on the right at 30..40 m.
    private val map = RoadMap(
        listOf(
            MapRoad(xs(0.0, 0.0), ys(-50.0, 100.0), 3f),
            MapRoad(xs(0.0, 15.0, 40.0), ys(100.0, 150.0, 200.0), 3f),
            MapRoad(xs(0.0, 80.0), ys(60.0, 60.0), 2f)
        ),
        listOf(MapBuilding(xs(10.0, 20.0, 20.0, 10.0), ys(30.0, 30.0, 40.0, 40.0), 12f))
    )

    /** The car [east] metres off the road's middle, at the origin. */
    private fun around(bearing: Float?, east: Double = 1.0) = map.around(lat, lon + east * unit * 360, bearing)

    @Test
    fun theRoadAheadFollowsTheBendOntoTheNextRoad() {
        val s = assertNotNullAnd(around(0f))
        // From the car, on the road's middle whatever the GPS says across it.
        assertEquals(listOf(0f, 0f), s.path.take(2))
        // Its origin on the road's middle (the GPS a metre east of it), heading north.
        assertEquals(lon, s.originLon, 1e-7)
        assertEquals(0.0, s.frameDeg, 0.01)
        // Round the corner where the next road starts (0, 100), straight before it.
        val points = s.path.chunked(2)
        assertTrue(points.any { (x, z) -> hypot(x, z - 100f) < 2.5f })
        assertTrue(points.filter { it[1] < 80f }.all { abs(it[0]) < 0.05f })
        assertTrue(points.size > 10)
        assertEquals(40f, s.path[s.path.size - 2], 0.2f)
        assertEquals(200f, s.path.last(), 0.2f)
    }

    @Test
    fun nearTheCarTheRoadFollowsTheCurveTheCarDrives() {
        // The map straight on; the car turning right on a 50 m radius.
        val s = Surroundings(path = listOf(0f, 0f, 0f, 100f), halfWidth = 3f).turning(1f / 50f + 0.002f)
        // Near: on the car's own arc.
        assertEquals(50f - Math.sqrt(2500.0 - 25.0).toFloat(), s.bendAt(5f), 0.1f)
        // Further on, the map's line again.
        assertEquals(0f, s.bendAt(40f), 0.05f)
        assertEquals(100f, s.path.last(), 0f)
        // Going straight: the map as it is.
        val straight = Surroundings(path = listOf(0f, 0f, 0f, 100f))
        assertEquals(straight, straight.turning(0.003f))
    }

    @Test
    fun onABendTheRoadCurvesAndTheCarHeadsAlongIt() {
        // The map's points 50 m apart round a bend to the right, as on a country lane: its middle through them, smooth.
        val lane = RoadMap(listOf(MapRoad(xs(0.0, 0.0, 15.0, 50.0), ys(-50.0, 0.0, 45.0, 75.0), 2f)), emptyList())
        val s = assertNotNullAnd(lane.around(lat, lon, 0f))
        // Heading along the curve at the car, between the stretch behind and the one ahead: the road ahead already bends right.
        assertTrue(s.path.chunked(2).first { it[1] > 15f }[0] > 0.5f)
        // No corner: each step turns a little.
        val dirs = s.path.chunked(2).zipWithNext().map { (a, b) -> Math.atan2((b[0] - a[0]).toDouble(), (b[1] - a[1]).toDouble()) }
        assertTrue(dirs.zipWithNext().all { (a, b) -> abs(b - a) < 0.35 })
        // And still to the map's last point (turned with the car, the same distance off).
        assertEquals(hypot(50f, 75f), hypot(s.path[s.path.size - 2], s.path.last()), 0.3f)
    }

    @Test
    fun propsAndTreesOverAParkStandWhereTheyAreButNotOnTheHouse() {
        // A lamp 5 m right of the road 20 m on, a bench behind the car: out; a park over the house, right of the road.
        val lamp = Props.Point(Props.LAMP, lat + 20.0 / 111_320, lon + 5.0 * unit * 360, turnDeg = 270.0)
        val bench = Props.Point(Props.BENCH, lat - 40.0 / 111_320, lon)
        val park = MapGreen(xs(5.0, 40.0, 40.0, 5.0), ys(25.0, 25.0, 60.0, 60.0), wood = false)
        val withPark = RoadMap(map.roads, map.buildings, listOf(park))
        val s = assertNotNullAnd(withPark.around(lat, lon + unit * 360, 0f, props = listOf(lamp, bench)))
        val l = s.props.single { it.kind == Props.LAMP }
        assertEquals(5f, l.x, 0.3f)
        assertEquals(20f, l.z, 0.3f)
        // Facing the road: west, a quarter turn left of the road's north.
        assertEquals(270f, l.turn, 0.5f)
        assertTrue(s.props.none { it.kind == Props.BENCH })
        val trees = s.props.filter { it.kind == Props.TREE }
        assertTrue(trees.size in 2..12)
        // None on the side road crossing the park's far end at 60 m, nor within 2 m of its edge.
        assertTrue(trees.none { it.z > 56f })
        assertTrue(trees.all { it.x in 4f..41f && it.z in 24f..61f })
        // None on the house (10..20 right, 30..40 on), nor within 2 m of it.
        assertTrue(trees.none { it.x in 8f..22f && it.z in 28f..42f })
        // The same trees frame after frame.
        assertEquals(trees, withPark.around(lat, lon + unit * 360, 0f)!!.props)
    }

    @Test
    fun theSideRoadAndTheHouseAreWhereTheyStand() {
        val s = assertNotNullAnd(around(0f))
        val side = s.roads.single()
        assertEquals(listOf(0f, 60f, 80f, 60f), side.line)
        val house = s.buildings.single()
        assertEquals(12f, house.height, 0f)
        assertEquals(listOf(10f, 30f, 20f, 30f, 20f, 40f, 10f, 40f), house.ring)
    }

    @Test
    fun headingTheOtherWayTheMapTurnsRound() {
        val s = assertNotNullAnd(around(180f))
        // Fifty metres of road left that way, and the house now behind: not drawn.
        assertEquals(50f, s.path.last(), 0.2f)
        assertTrue(s.buildings.isEmpty())
        // The side road's start is behind the car, on its left now.
        assertTrue(s.roads.isEmpty() || s.roads.all { r -> r.line.filterIndexed { i, _ -> i % 2 == 1 }.all { it >= -15f } })
    }

    @Test
    fun acrossTheRoadIsNotTheCarsRoad() {
        // Heading east at the origin: the road north is not the car's, and the side road is 60 m away.
        assertNull(around(90f))
    }

    @Test
    fun farFromAnyRoadThereIsNoMap() {
        assertNull(around(0f, east = 500.0))
        assertNotNull(around(null))
    }

    private fun assertNotNullAnd(s: Surroundings?): Surroundings {
        assertNotNull(s)
        return s!!
    }

    @Test
    fun offTheRoadNoRoadIsTheCarsOwn() {
        // 25 m east of the road, in a car park: the map still takes the road for the car's, and says how far off it is.
        val on = assertNotNullAnd(around(0f, east = 25.0))
        assertEquals(25f, on.away, 0.5f)
        assertEquals(0f, assertNotNullAnd(around(0f, east = 0.0)).away, 0.5f)
        // Told it is off the road: no path, and that road where it runs, 25 m to the car's left.
        val off = assertNotNullAnd(map.around(lat, lon + 25.0 * unit * 360, 0f, off = true))
        assertTrue(off.offRoad)
        assertTrue(off.path.isEmpty())
        assertTrue(off.roads.any { r -> r.line.filterIndexed { k, _ -> k % 2 == 0 }.all { kotlin.math.abs(it + 25f) < 0.5f } })
        // Further than any road is taken for the car's, there is still the map around it.
        assertNull(around(0f, east = -60.0))
        assertTrue(assertNotNullAnd(map.around(lat, lon - 60.0 * unit * 360, 0f, off = true)).offRoad)
    }

    @Test
    fun theRoadsBendIsReadOffItsPath() {
        // Straight for 20 m, then 10 m to the left over the next 20.
        val s = Surroundings(path = listOf(0f, 0f, 0f, 20f, -10f, 40f))
        assertEquals(0f, s.bendAt(10f), 0f)
        assertEquals(-5f, s.bendAt(30f), 0.01f)
        assertEquals(0f, Surroundings().bendAt(30f), 0f)
    }
}
