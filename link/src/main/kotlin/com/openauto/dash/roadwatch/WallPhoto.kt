package com.openauto.dash.roadwatch

import kotlin.math.hypot

/**
 * A building's wall as the camera saw it (issue 179): where the map's wall
 * falls in the camera's picture, and that piece of the picture laid flat as a
 * small square photo for the 3D road to paint on the wall. Rough by nature:
 * the GPS is metres off, so the piece may be part the neighbour's; it is taken
 * only when the wall is whole in the picture and wide enough to be worth it.
 */
object WallPhoto {
    /** The photo is this many pixels square. */
    const val SIZE = 64
    /** The photo covers a wall up to this height: higher, a near building leaves the picture. */
    const val TOP_M = 9f
    /** A wall narrower than this share of the picture's width is too few pixels to stretch over a wall. */
    private const val MIN_WIDTH = 0.06f
    private const val NEAR_M = 8f
    private const val EDGE = 0.02f

    /** The camera: the car's column in its picture, the horizon's row, the tangent of half its angle, its height over its width. */
    class View(val carX: Float, val horizonY: Float, val half: Float, val aspect: Float) {
        fun u(x: Float, z: Float): Float = carX + x / (z * 2 * half)
        fun v(y: Float, z: Float): Float = horizonY - (y - GroundPlace.CAMERA_HEIGHT_M) / (z * 2 * half) / aspect
    }

    /** Wall [wall] of a building (from its ring's corner of that number to the next) and the part of the picture it takes. */
    class Pick(val wall: Int, val left: Float, val right: Float, val top: Float, val bottom: Float) {
        val width: Float get() = right - left
    }

    /** The wall of [b] the camera sees widest, whole in its picture, or null. */
    fun best(b: Block, view: View): Pick? {
        val r = b.ring
        val n = r.size / 2
        if (n < 3) return null
        var area = 0f
        for (i in 0 until n) {
            val j = (i + 1) % n
            area += r[i * 2] * r[j * 2 + 1] - r[j * 2] * r[i * 2 + 1]
        }
        val turn = if (area > 0) 1f else -1f
        val top = minOf(b.height, TOP_M)
        var best: Pick? = null
        for (i in 0 until n) {
            val j = (i + 1) % n
            val ax = r[i * 2]; val az = r[i * 2 + 1]
            val bx = r[j * 2]; val bz = r[j * 2 + 1]
            if (az < NEAR_M || bz < NEAR_M) continue
            val len = hypot(bx - ax, bz - az)
            if (len < 2f) continue
            // Its outward side towards the camera, as the painter tells the walls it draws.
            if ((bz - az) / len * turn * -(ax + bx) / 2 + -(bx - ax) / len * turn * -(az + bz) / 2 <= 0f) continue
            val left = minOf(view.u(ax, az), view.u(bx, bz))
            val right = maxOf(view.u(ax, az), view.u(bx, bz))
            val up = minOf(view.v(top, az), view.v(top, bz))
            val down = maxOf(view.v(0f, az), view.v(0f, bz))
            if (left < EDGE || right > 1 - EDGE || up < EDGE || down > 1f || right - left < MIN_WIDTH) continue
            if (best == null || right - left > best.width) best = Pick(i, left, right, up, down)
        }
        return best
    }

    /**
     * Wall [wall] of [b] as [SIZE] x [SIZE] colours, row by row from its top:
     * across, from the wall's first corner to its second; [pixel] reads the
     * camera's picture at a place in it (0..1 across and down).
     */
    fun sample(b: Block, wall: Int, view: View, pixel: (Float, Float) -> Int): IntArray {
        val r = b.ring
        val j = (wall + 1) % (r.size / 2)
        val top = minOf(b.height, TOP_M)
        val out = IntArray(SIZE * SIZE)
        for (row in 0 until SIZE) {
            val y = top * (1 - (row + 0.5f) / SIZE)
            for (col in 0 until SIZE) {
                val t = (col + 0.5f) / SIZE
                val x = r[wall * 2] + (r[j * 2] - r[wall * 2]) * t
                val z = r[wall * 2 + 1] + (r[j * 2 + 1] - r[wall * 2 + 1]) * t
                out[row * SIZE + col] = pixel(view.u(x, z), view.v(y, z)) or (0xFF shl 24)
            }
        }
        return out
    }
}
