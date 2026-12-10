package com.openauto.dash

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

/** The part of the photo that fills the screen (Wallpaper.kt): cropped, never stretched. */
class WallpaperTest {

    @Test fun tallPhotoOnWideScreenLosesTopAndBottom() =
        assertEquals(IntOffset(0, 1125) to IntSize(3000, 1250), coverCrop(3000, 3500, 1920f, 800f))

    @Test fun widePhotoOnSquareScreenLosesTheSides() =
        assertEquals(IntOffset(500, 0) to IntSize(1000, 1000), coverCrop(2000, 1000, 600f, 600f))

    @Test fun sameShapeKeepsAll() =
        assertEquals(IntOffset(0, 0) to IntSize(1920, 1080), coverCrop(1920, 1080, 1280f, 720f))

    @Test fun portraitPhotoKeepsEnoughToFillTheWidth() =
        assertEquals(0.64f, fitScale(3000, 4000, 1920, 1080), 0.001f)

    @Test fun landscapePhotoKeepsEnoughToFillTheHeight() =
        assertEquals(0.48f, fitScale(4000, 3000, 1920, 1080), 0.001f)

    @Test fun smallPhotoIsNeverBlownUp() =
        assertEquals(1f, fitScale(800, 600, 1920, 1080), 0f)

    @Test fun noBoxYetKeepsAll() =
        assertEquals(IntOffset(0, 0) to IntSize(800, 600), coverCrop(800, 600, 0f, 0f))
}
