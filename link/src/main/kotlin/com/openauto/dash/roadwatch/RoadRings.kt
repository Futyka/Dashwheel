package com.openauto.dash.roadwatch

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The roundabouts in the map's roads. The map's tiles don't say which roads are one: a ring is told by its shape, the
 * roads (often several, one between each pair of exits) that lie on one small circle and between them go most of the
 * way round it. Drawn as a road bending, a roundabout read as a plain bend (clip 20261202-115444).
 */
object RoadRings {
    /** [roads]: each road's line (x, z pairs, metres) and its half width. */
    fun find(roads: List<Pair<FloatArray, Float>>): List<RoadRing> {
        // Each road that bends round a circle of a roundabout's size, with that circle.
        val arcs = roads.mapNotNull { (l, half) -> arcOf(l)?.let { Triple(it, l, half) } }
        val rings = ArrayList<RoadRing>()
        val taken = BooleanArray(arcs.size)
        for (i in arcs.indices) {
            if (taken[i]) continue
            val (c, _, _) = arcs[i]
            val group = arcs.indices.filter { j -> !taken[j] && arcs[j].first.let { o -> hypot(o[0] - c[0], o[1] - c[1]) < SAME_CENTRE * c[2] && abs(o[2] - c[2]) < SAME_CENTRE * c[2] } }
            // Round all of the group's points, the centre and radius again; then how much of the way round they go.
            val pts = group.flatMap { j -> dense(arcs[j].second).asList() }.toFloatArray()
            val fit = circle(pts) ?: continue
            if (fit[2] !in MIN_R..MAX_R) continue
            val bins = BooleanArray(BINS)
            for (k in pts.indices step 2) {
                if (abs(hypot(pts[k] - fit[0], pts[k + 1] - fit[1]) - fit[2]) > OFF_CIRCLE * fit[2]) continue
                val a = atan2(pts[k + 1] - fit[1], pts[k] - fit[0])
                bins[(((a + PI) / (2 * PI)) * BINS).toInt().coerceIn(0, BINS - 1)] = true
            }
            if (bins.count { it } < ROUND_BINS) continue
            group.forEach { taken[it] = true }
            rings += RoadRing(fit[0], fit[1], fit[2], group.map { arcs[it].third }.maxOrNull() ?: 3f)
        }
        return rings
    }

    /** The circle a road's line bends round, [x, z, r], when it is a roundabout's size, the line on it and turning a good part of it. */
    private fun arcOf(line: FloatArray): FloatArray? {
        if (line.size < 6) return null
        val pts = dense(line)
        val c = circle(pts) ?: return null
        if (c[2] !in MIN_R..MAX_R) return null
        for (k in pts.indices step 2) if (abs(hypot(pts[k] - c[0], pts[k + 1] - c[1]) - c[2]) > OFF_CIRCLE * c[2]) return null
        var turn = 0.0
        for (k in 1 until line.size / 2 - 1) {
            val a1 = atan2((line[k * 2] - line[k * 2 - 2]).toDouble(), (line[k * 2 + 1] - line[k * 2 - 1]).toDouble())
            val a2 = atan2((line[k * 2 + 2] - line[k * 2]).toDouble(), (line[k * 2 + 3] - line[k * 2 + 1]).toDouble())
            var d = a2 - a1
            while (d > PI) d -= 2 * PI
            while (d < -PI) d += 2 * PI
            turn += d
        }
        return if (abs(turn) >= MIN_TURN) c else null
    }

    /** The line's points, with more along its long stretches (every [STEP_M]), so no stretch counts for less. */
    private fun dense(line: FloatArray): FloatArray {
        val out = ArrayList<Float>()
        for (i in 0 until line.size / 2 - 1) {
            val ax = line[i * 2]; val az = line[i * 2 + 1]; val bx = line[i * 2 + 2]; val bz = line[i * 2 + 3]
            val n = (hypot(bx - ax, bz - az) / STEP_M).toInt().coerceAtLeast(1)
            for (k in 0 until n) { out += ax + (bx - ax) * k / n; out += az + (bz - az) * k / n }
        }
        out += line[line.size - 2]; out += line[line.size - 1]
        return out.toFloatArray()
    }

    /** The circle nearest the points (x, z pairs) by least squares, [x, z, r]; null for points on a line. */
    private fun circle(p: FloatArray): FloatArray? {
        val n = p.size / 2
        if (n < 3) return null
        var mx = 0.0; var mz = 0.0
        for (i in 0 until n) { mx += p[i * 2]; mz += p[i * 2 + 1] }
        mx /= n; mz /= n
        var suu = 0.0; var svv = 0.0; var suv = 0.0; var suuu = 0.0; var svvv = 0.0; var suvv = 0.0; var svuu = 0.0
        for (i in 0 until n) {
            val u = p[i * 2] - mx; val v = p[i * 2 + 1] - mz
            suu += u * u; svv += v * v; suv += u * v; suuu += u * u * u; svvv += v * v * v; suvv += u * v * v; svuu += v * u * u
        }
        val det = suu * svv - suv * suv
        if (abs(det) < 1e-6) return null
        val b1 = (suuu + suvv) / 2; val b2 = (svvv + svuu) / 2
        val uc = (b1 * svv - b2 * suv) / det
        val vc = (b2 * suu - b1 * suv) / det
        val r = sqrt(uc * uc + vc * vc + (suu + svv) / n)
        return floatArrayOf((uc + mx).toFloat(), (vc + mz).toFloat(), r.toFloat())
    }

    /** A roundabout's ring is this big round, metres (its middle line): from a mini one in town to a large one at a motorway's end. */
    const val MIN_R = 6f
    const val MAX_R = 70f
    /** A point this far off the circle, as a share of its radius, is not on it. */
    private const val OFF_CIRCLE = 0.15f
    /** Roads round centres this close (as a share of the radius) are one ring's. */
    private const val SAME_CENTRE = 0.3f
    /** A road turns at least this much (radians) to be part of a ring, and a ring's roads go round this many of [BINS]. */
    private const val MIN_TURN = 0.8
    private const val BINS = 36
    private const val ROUND_BINS = 26
    private const val STEP_M = 3f
}
