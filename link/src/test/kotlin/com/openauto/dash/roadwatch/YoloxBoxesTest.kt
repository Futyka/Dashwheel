package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Test

class YoloxBoxesTest {
    private val scale = 4f
    private val zero = 50

    private fun q(px: Float) = (px / scale + zero).toInt().toByte()

    /** Cells as (x0, y0, x1, y1 in pixels, score, class of COCO's 80). */
    private fun decode(vararg cells: List<Float>) = YoloxBoxes.decode(
        cells.flatMap { c -> c.take(4).map(::q) }.toByteArray(), scale, zero,
        cells.map { (it[4] / 0.004f).toInt().toByte() }.toByteArray(), 0.004f,
        cells.map { it[5].toInt().toByte() }.toByteArray(), size = 640, minScore = 0.2f
    )

    @Test
    fun theSurestOfOverlappingBoxesIsKeptAndTheWeakDropped() {
        val found = decode(
            listOf(100f, 200f, 300f, 400f, 0.6f, 2f),
            listOf(104f, 204f, 300f, 404f, 0.8f, 2f), // the same car, surer
            listOf(500f, 200f, 560f, 260f, 0.5f, 2f), // another car
            listOf(0f, 0f, 40f, 40f, 0.1f, 2f), // too doubtful
        )
        assertEquals(2, found.size)
        assertEquals(0.8f, found[0].score, 0.01f)
        assertEquals(104f / 640, found[0].x0, 0.01f)
        assertEquals(404f / 640, found[0].y1, 0.01f)
    }

    @Test
    fun overlappingBoxesOfTwoClassesStayAndClassesReadAsEfficientDets() {
        val found = decode(
            listOf(100f, 200f, 300f, 400f, 0.7f, 2f),
            listOf(100f, 200f, 300f, 400f, 0.5f, 7f),
            listOf(500f, 100f, 520f, 140f, 0.9f, 11f), // stop sign: 12 in EfficientDet's numbers
            listOf(500f, 300f, 600f, 400f, 0.9f, 40f), // a bottle: not read
        )
        assertEquals(listOf(12, 2, 7), found.map { it.coco })
    }

    @Test
    fun unroundedAnswersReadTheSame() {
        val found = YoloxBoxes.decode(
            floatArrayOf(100f, 200f, 300f, 400f, 104f, 204f, 300f, 404f, 0f, 0f, 40f, 40f),
            floatArrayOf(0.6f, 0.8f, 0.1f), intArrayOf(7, 7, 2), size = 640, minScore = 0.2f
        )
        assertEquals(1, found.size)
        assertEquals(7, found[0].coco)
        assertEquals(104f / 640, found[0].x0, 1e-4f)
    }
}
