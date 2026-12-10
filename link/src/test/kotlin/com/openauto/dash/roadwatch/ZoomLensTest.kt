package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZoomLensTest {
    @Test
    fun aBoxComesBackWhereTheMainPictureHasIt() {
        // The zoom lens's whole picture is the main one's middle third or so.
        val all = ZoomLens.toMain(Box(0f, 0f, 1f, 1f), 0.345f)
        assertEquals(0.3275f, all.left, 1e-4f)
        assertEquals(0.6725f, all.bottom, 1e-4f)
        // The horizon, taken there and back.
        val y = ZoomLens.horizon(0.45f, 0.345f)!!
        assertEquals(0.45f, ZoomLens.toMain(Box(0.4f, y, 0.6f, y), 0.345f).top, 1e-4f)
    }

    @Test
    fun noLookWhenTheHorizonIsOutOfTheZoomLens() {
        assertNull(ZoomLens.horizon(0.3f, 0.345f))
        assertNull(ZoomLens.horizon(0.5f, 0f))
    }
}
