package com.openauto.dash.roadwatch

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * A building rebuilt from what Gemini said of its street (Road watch's photos): its walls' and roof's colours (RGB),
 * its floors, its roof's shape ([FLAT], [GABLED], [HIPPED], [MANSARD]), what its walls are of ([RENDER], [BRICK],
 * [STONE], [CONCRETE], [GLASS]), how far apart its windows are, a shop on its ground floor, balconies above.
 */
@Serializable
data class BuildingStyle(
    val wall: Int,
    val roof: Int,
    val floors: Int,
    val roofShape: String = FLAT,
    val material: String = RENDER,
    val bayM: Float = 3f,
    val shop: Boolean = false,
    val balconies: Boolean = false
) {
    /** A storey's height: taller in stone and glass, the old town's and the offices'. */
    val floorM: Float get() = if (material == STONE || material == GLASS) 3.4f else 3f
    val heightM: Float get() = floors * floorM + if (shop) 0.8f else 0f

    companion object {
        const val FLAT = "flat"
        const val GABLED = "gabled"
        const val HIPPED = "hipped"
        const val MANSARD = "mansard"
        val ROOFS = listOf(FLAT, GABLED, HIPPED, MANSARD)

        const val RENDER = "render"
        const val BRICK = "brick"
        const val STONE = "stone"
        const val CONCRETE = "concrete"
        const val GLASS = "glass"
        val MATERIALS = listOf(RENDER, BRICK, STONE, CONCRETE, GLASS)
    }
}

/**
 * A roof's faces over a building's outline, in the painter's space: each face its corners as x, y, z triples (y up).
 * A pitched roof's ridge runs along the outline's longest wall, through its middle: a gable ends it at the outline's
 * ends (its end faces stand upright, over the end walls), a hip short of them. Right for the oblong outlines most
 * buildings have; a courtyard block gets a roof over its outline's span, rough but whole.
 */
object Roofs {
    /** Pitch of a pitched roof, and the most it rises: a wide building's roof does not tower over the street. */
    private val PITCH = tan(Math.toRadians(35.0)).toFloat()
    private const val MAX_RISE_M = 4.5f
    /** A mansard's steep lower part: its rise, and how far in its top stands from the walls. */
    private const val MANSARD_RISE_M = 2.6f
    private const val MANSARD_IN_M = 1.2f

    /** The faces of a [shape] roof on the outline [xs], [zs] (corners in order) whose walls stop at [top]. */
    fun faces(xs: FloatArray, zs: FloatArray, top: Float, shape: String): List<FloatArray> {
        val n = xs.size
        if (n < 3) return emptyList()
        fun flat(y: Float, ax: FloatArray, az: FloatArray) = listOf(FloatArray(ax.size * 3).also { f ->
            for (i in ax.indices) { f[i * 3] = ax[i]; f[i * 3 + 1] = y; f[i * 3 + 2] = az[i] }
        })
        // The longest wall's way, and across it.
        var best = -1f
        var ux = 1f; var uz = 0f
        for (i in 0 until n) {
            val j = (i + 1) % n
            val len = hypot(xs[j] - xs[i], zs[j] - zs[i])
            if (len > best) { best = len; ux = (xs[j] - xs[i]) / len; uz = (zs[j] - zs[i]) / len }
        }
        val vx = -uz; val vz = ux
        var u0 = Float.MAX_VALUE; var u1 = -Float.MAX_VALUE; var v0 = Float.MAX_VALUE; var v1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            val u = xs[i] * ux + zs[i] * uz
            val v = xs[i] * vx + zs[i] * vz
            u0 = min(u0, u); u1 = max(u1, u); v0 = min(v0, v); v1 = max(v1, v)
        }
        val half = (v1 - v0) / 2
        val vc = (v0 + v1) / 2
        return when (shape) {
            BuildingStyle.GABLED, BuildingStyle.HIPPED -> {
                val rise = min(half * PITCH, MAX_RISE_M)
                val inset = if (shape == BuildingStyle.HIPPED) min(half, (u1 - u0) / 2) else 0f
                val r0 = u0 + inset
                val r1 = u1 - inset
                (0 until n).map { i ->
                    val j = (i + 1) % n
                    // Each wall's top, up to the stretch of ridge over it.
                    fun ridge(k: Int): Pair<Float, Float> {
                        val u = (xs[k] * ux + zs[k] * uz).coerceIn(r0, r1)
                        return (u * ux + vc * vx) to (u * uz + vc * vz)
                    }
                    val (ax, az) = ridge(i)
                    val (bx, bz) = ridge(j)
                    if (abs(ax - bx) < 0.01f && abs(az - bz) < 0.01f) floatArrayOf(xs[i], top, zs[i], xs[j], top, zs[j], ax, top + rise, az)
                    else floatArrayOf(xs[i], top, zs[i], xs[j], top, zs[j], bx, top + rise, bz, ax, top + rise, az)
                }
            }
            BuildingStyle.MANSARD -> {
                // The top: the outline drawn in towards its middle.
                val cx = xs.average().toFloat()
                val cz = zs.average().toFloat()
                val k = (1f - MANSARD_IN_M / max(half, MANSARD_IN_M * 2)).coerceIn(0.3f, 1f)
                val ix = FloatArray(n) { cx + (xs[it] - cx) * k }
                val iz = FloatArray(n) { cz + (zs[it] - cz) * k }
                val y = top + MANSARD_RISE_M
                (0 until n).map { i ->
                    val j = (i + 1) % n
                    floatArrayOf(xs[i], top, zs[i], xs[j], top, zs[j], ix[j], y, iz[j], ix[i], y, iz[i])
                } + flat(y, ix, iz)
            }
            else -> flat(top, xs, zs)
        }
    }
}
