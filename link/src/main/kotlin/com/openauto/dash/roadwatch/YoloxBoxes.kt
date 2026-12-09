package com.openauto.dash.roadwatch

/**
 * What YOLOX (Qualcomm's 8-bit build, for a Snapdragon's NPU) found in its square: it gives a box, a score and a
 * class for each of its 8400 cells, the same object often in several; the surest of each overlapping lot is kept.
 */
object YoloxBoxes {
    /** A box in the square's fractions (x0, y0, x1, y1), with its class as EfficientDet numbers it ([VehicleKind.ofCoco]). */
    class Found(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val coco: Int, val score: Float)

    /**
     * [boxes]: 4 bytes a cell, x0 y0 x1 y1 in the square's pixels ([size]) as `(q - boxZero) * boxScale`;
     * [scores]: a byte a cell, `q * scoreScale`; [classes]: a byte a cell, COCO's 80.
     */
    fun decode(
        boxes: ByteArray, boxScale: Float, boxZero: Int, scores: ByteArray, scoreScale: Float, classes: ByteArray,
        size: Int, minScore: Float
    ): List<Found> = decode(
        FloatArray(boxes.size) { ((boxes[it].toInt() and 0xff) - boxZero) * boxScale },
        FloatArray(scores.size) { (scores[it].toInt() and 0xff) * scoreScale },
        IntArray(classes.size) { classes[it].toInt() and 0xff }, size, minScore
    )

    /** The same from a model that gives its answers unrounded (YOLOX-M): [boxes] in pixels, [scores] 0..1, [classes] COCO's 80. */
    fun decode(boxes: FloatArray, scores: FloatArray, classes: IntArray, size: Int, minScore: Float): List<Found> {
        val sure = ArrayList<Found>()
        for (i in scores.indices) {
            val score = scores[i]
            if (score < minScore) continue
            val coco = coco(classes[i])
            if (coco < 0) continue
            sure += Found(boxes[i * 4] / size, boxes[i * 4 + 1] / size, boxes[i * 4 + 2] / size, boxes[i * 4 + 3] / size, coco, score)
        }
        sure.sortByDescending { it.score }
        val kept = ArrayList<Found>()
        for (f in sure) if (kept.none { it.coco == f.coco && overlap(it, f) > SAME }) kept += f
        return kept
    }

    /** COCO's 80 to EfficientDet's numbers, up to the stop sign (all Road watch reads); -1 past it. */
    private fun coco(c: Int): Int = if (c <= 10) c else if (c == 11) 12 else -1

    private fun overlap(a: Found, b: Found): Float {
        val w = minOf(a.x1, b.x1) - maxOf(a.x0, b.x0)
        val h = minOf(a.y1, b.y1) - maxOf(a.y0, b.y0)
        if (w <= 0f || h <= 0f) return 0f
        val both = w * h
        return both / ((a.x1 - a.x0) * (a.y1 - a.y0) + (b.x1 - b.x0) * (b.y1 - b.y0) - both)
    }

    /** Boxes of one class overlapping more than this are one object (as YOLOX's own tools). */
    private const val SAME = 0.45f
}
