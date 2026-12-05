package com.openauto.dash.roadwatch

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import kotlin.math.sin

/** How much a vehicle's picture has grown, read off the frame. */
class GrowthTest {
    /** A patterned thing about (640, 360), [scale] times its size, moved [dx] pixels right. */
    private fun frame(scale: Float, dx: Float): (Int, Int) -> Int = { x, y ->
        val u = (x - 640f - dx) / scale
        val v = (y - 360f) / scale
        (128 + 60 * sin(u * 0.45f) * sin(v * 0.6f) + 40 * sin(u * 0.17f + v * 0.23f)).toInt()
    }

    private fun box(scale: Float, dx: Float) = Box((640 + dx - 20 * scale) / 1280, (360 - 15 * scale) / 720, (640 + dx + 20 * scale) / 1280, (360 + 15 * scale) / 720)

    @Test
    fun aPictureGrownIsReadToAFractionOfAPixel() {
        val g = Growth()
        assertNull(g.update(1, box(1f, 0f), 0L, 200L, 1280, 720, frame(1f, 0f)))
        // 7 % bigger a fifth of a second on, and 3 pixels aside; its box off by a pixel or two, as the detector's are.
        val off = box(1.07f, 3f).let { Box(it.left + 0.0015f, it.top - 0.002f, it.right + 0.002f, it.bottom + 0.001f) }
        val grown = g.update(1, off, 200L, 200L, 1280, 720, frame(1.07f, 3f))!!
        assertEquals(1.07f, grown.scale, 0.005f)
        assertEquals(0.2f, grown.dtS, 0.001f)
    }

    @Test
    fun aFlatPatchSaysNothing() {
        val g = Growth()
        g.update(1, box(1f, 0f), 0L, 200L, 1280, 720) { _, _ -> 90 }
        assertNull(g.update(1, box(1.07f, 0f), 200L, 200L, 1280, 720) { _, _ -> 90 })
    }
}
