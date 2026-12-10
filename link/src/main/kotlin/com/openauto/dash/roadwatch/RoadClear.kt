package com.openauto.dash.roadwatch

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Keeps what stands off the car's road as drawn. The map's buildings are where the map has them, but the road is drawn
 * where the car drives it: its lanes are wider than a town street's, its corners are rounded, the GPS is some metres
 * out. A row of houses then stood on the tarmac. One that reaches onto the road moves aside until it is clear of it;
 * one that lies right across it is left out.
 */
object RoadClear {
    /** Reaching further onto the road than this, it lies across it rather than beside it. */
    const val MAX_PUSH_M = 9f
    private const val STEP_M = 4f

    /**
     * How far [ring] (x, z pairs in the car's frame) moves aside (x) to clear the road from [xl] to [xr] of its middle,
     * the middle being [middle] aside at a distance ahead; only what of it lies [from] to [to] ahead counts.
     * 0: clear as it stands. Null: across the road.
     */
    fun push(ring: List<Float>, xl: Float, xr: Float, from: Float, to: Float, middle: (Float) -> Float): Float? {
        val n = ring.size / 2
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        var sum = 0f
        var count = 0
        for (i in 0 until n) {
            val j = (i + 1) % n
            val ax = ring[i * 2]; val az = ring[i * 2 + 1]
            val bx = ring[j * 2]; val bz = ring[j * 2 + 1]
            // Along each wall too: a long one's corners may be clear of a road its middle stands on.
            val steps = maxOf(1, (hypot(bx - ax, bz - az) / STEP_M).toInt())
            for (s in 0 until steps) {
                val z = az + (bz - az) * s / steps
                if (z < from || z > to) continue
                val d = ax + (bx - ax) * s / steps - middle(z)
                if (d < lo) lo = d
                if (d > hi) hi = d
                sum += d
                count++
            }
        }
        if (count == 0 || hi <= xl || lo >= xr) return 0f
        // To the side most of it is on.
        val push = if (sum / count < (xl + xr) / 2) xl - hi else xr - lo
        return push.takeIf { abs(it) <= MAX_PUSH_M }
    }
}
