package com.openauto.dash.companion

import org.junit.Assert.assertEquals
import org.junit.Test

/** Where the street's two sides are, ahead of the car (StreetLooks). */
class StreetGeoTest {

    @Test
    fun theRightSideIsToTheRightOfTheWayTheCarHeads() {
        // Heading east: ahead is east, the right side is south.
        val (lat, lon) = StreetGeo.offset(48.0, 2.0, 90.0, 25.0, 12.0)
        assertEquals(-12.0, (lat - 48.0) * 111_320.0, 0.01)
        assertEquals(25.0, StreetGeo.metres(48.0, 2.0, 48.0, lon), 0.01)
        // And as far from the car as Pythagoras says.
        assertEquals(Math.hypot(25.0, 12.0), StreetGeo.metres(48.0, 2.0, lat, lon), 0.05)
    }

    @Test
    fun headingNorthTheLeftSideIsWest() {
        val (lat, lon) = StreetGeo.offset(48.0, 2.0, 0.0, 0.0, -10.0)
        assertEquals(48.0, lat, 1e-9)
        assertEquals(true, lon < 2.0)
    }
}
