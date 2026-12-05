package com.openauto.dash.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 3D map's zoom puts MapLibre's camera as far from the road as the painter's. */
class RoadMapZoomTest {

    @Test
    fun theCameraStandsTheRoadPaintersDistanceAway() {
        val zoom = zoomFor(70f, 48.85, 800f)
        // Back: at that zoom a dp is this many metres, and the camera 1.5 heights of them away.
        val metresPerDp = 40_075_016.686 * Math.cos(Math.toRadians(48.85)) / (512 * Math.pow(2.0, zoom))
        assertEquals(70.0, 1.5 * 800 * metresPerDp, 1e-6)
        // Close over the street, inside MapLibre's zooms.
        assertTrue(zoom in 18.0..21.0)
    }
}
