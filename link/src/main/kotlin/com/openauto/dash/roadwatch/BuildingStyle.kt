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
 * [b] rebuilt as its street was described ([style]); itself when too small or too narrow to be one of the street's
 * buildings (a shed, a garage, a kiosk): those keep the map's look. Given a street's floors and a mansard, a 3 m wide
 * outbuilding seen end-on stood as a thin tower over the road.
 */
fun rebuilt(b: Block, style: BuildingStyle): Block {
    val n = b.ring.size / 2
    if (n < 3) return b
    val xs = FloatArray(n) { b.ring[it * 2] }
    val zs = FloatArray(n) { b.ring[it * 2 + 1] }
    var area = 0f
    for (i in 0 until n) {
        val j = (i + 1) % n
        area += xs[i] * zs[j] - xs[j] * zs[i]
    }
    if (abs(area) / 2 < MIN_AREA_M2 || Roofs.width(xs, zs) < MIN_WIDTH_M) return b
    return b.copy(height = style.heightM, look = 0, photo = -1, style = style)
}

private const val MIN_AREA_M2 = 40f
private const val MIN_WIDTH_M = 5f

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

    /** How wide the outline [xs], [zs] is across its longest wall. */
    fun width(xs: FloatArray, zs: FloatArray): Float {
        val (u, v) = axes(xs, zs)
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (i in xs.indices) { val d = xs[i] * v.first + zs[i] * v.second; lo = min(lo, d); hi = max(hi, d) }
        return if (u.first.isNaN()) 0f else hi - lo
    }

    /** The way of the outline's longest wall, and across it. */
    private fun axes(xs: FloatArray, zs: FloatArray): Pair<Pair<Float, Float>, Pair<Float, Float>> {
        val n = xs.size
        var best = -1f
        var ux = 1f; var uz = 0f
        for (i in 0 until n) {
            val j = (i + 1) % n
            val len = hypot(xs[j] - xs[i], zs[j] - zs[i])
            if (len > best) { best = len; ux = (xs[j] - xs[i]) / len; uz = (zs[j] - zs[i]) / len }
        }
        return (ux to uz) to (-uz to ux)
    }

    /** One step of a roof built of flat slabs (a map that draws only upright walls): its outline, x and z pairs, from and to how far above the walls' top. */
    class Slice(val ring: FloatArray, val from: Float, val to: Float)

    /**
     * A [shape] roof on the outline [xs], [zs] as [steps] slabs, each narrower than the one under it, as [faces] would
     * cut it: a pitched roof over the outline's span along its longest wall, a mansard's steep part drawn in towards its
     * middle and its flat top. None for a flat roof.
     */
    fun slices(xs: FloatArray, zs: FloatArray, shape: String, steps: Int = 4): List<Slice> {
        val n = xs.size
        if (n < 3) return emptyList()
        val (u, v) = axes(xs, zs)
        val (ux, uz) = u
        val (vx, vz) = v
        var u0 = Float.MAX_VALUE; var u1 = -Float.MAX_VALUE; var v0 = Float.MAX_VALUE; var v1 = -Float.MAX_VALUE
        for (i in 0 until n) {
            val a = xs[i] * ux + zs[i] * uz
            val b = xs[i] * vx + zs[i] * vz
            u0 = min(u0, a); u1 = max(u1, a); v0 = min(v0, b); v1 = max(v1, b)
        }
        val half = (v1 - v0) / 2
        val vc = (v0 + v1) / 2
        return when (shape) {
            BuildingStyle.GABLED, BuildingStyle.HIPPED -> {
                val rise = min(half * PITCH, MAX_RISE_M)
                val inset = if (shape == BuildingStyle.HIPPED) min(half, (u1 - u0) / 2) else 0f
                (0 until steps).map { k ->
                    val f = k.toFloat() / steps
                    val ua = u0 + inset * f; val ub = u1 - inset * f
                    val va = vc - half * (1 - f); val vb = vc + half * (1 - f)
                    val ring = FloatArray(8)
                    listOf(ua to va, ub to va, ub to vb, ua to vb).forEachIndexed { i, (a, b) ->
                        ring[i * 2] = a * ux + b * vx; ring[i * 2 + 1] = a * uz + b * vz
                    }
                    Slice(ring, rise * k / steps, rise * (k + 1) / steps)
                }
            }
            BuildingStyle.MANSARD -> {
                val cx = xs.average().toFloat()
                val cz = zs.average().toFloat()
                val inner = (1f - MANSARD_IN_M / max(half, MANSARD_IN_M * 2)).coerceIn(0.3f, 1f)
                (0 until steps).map { k ->
                    val scale = 1f - (1f - inner) * (k + 1f) / steps
                    val ring = FloatArray(n * 2) { i -> if (i % 2 == 0) cx + (xs[i / 2] - cx) * scale else cz + (zs[i / 2] - cz) * scale }
                    Slice(ring, MANSARD_RISE_M * k / steps, MANSARD_RISE_M * (k + 1) / steps)
                }
            }
            else -> emptyList()
        }
    }

    /** The faces of a [shape] roof on the outline [xs], [zs] (corners in order) whose walls stop at [top]. */
    fun faces(xs: FloatArray, zs: FloatArray, top: Float, shape: String): List<FloatArray> {
        val n = xs.size
        if (n < 3) return emptyList()
        fun flat(y: Float, ax: FloatArray, az: FloatArray) = listOf(FloatArray(ax.size * 3).also { f ->
            for (i in ax.indices) { f[i * 3] = ax[i]; f[i * 3 + 1] = y; f[i * 3 + 2] = az[i] }
        })
        // The longest wall's way, and across it.
        val (u, v) = axes(xs, zs)
        val (ux, uz) = u
        val (vx, vz) = v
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
                val r1 = max(r0, u1 - inset) // a square hip's ridge is a point: rounding may put r1 a hair before r0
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
