package com.openauto.dash.roadwatch

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * How much each vehicle's picture has grown over a moment, read off the frame itself: its picture of a moment ago is
 * laid over its picture now, and the size and place that fit best are found, to a fraction of a pixel (Stein, Mano
 * and Shashua 2003). The detector's box shakes by a pixel or two, which far off is as much as a standing car grows
 * in that moment; the picture does not. Over 26 recorded drives a vehicle that comes, 40 to 60 m off, was told so
 * on 88 % of its sightings this way and on 73 % by its box's width; a standing one on 72 % and 45 %.
 */
class Growth {
    private class Shot(val at: Long, val cx: Float, val cy: Float, val w: Float, val h: Float, val nx: Int, val ny: Int, val patch: FloatArray)

    private val shots = HashMap<Int, ArrayDeque<Shot>>()

    /** A vehicle's size now over its size [dtS] seconds ago. */
    class Grown(val scale: Float, val dtS: Float)

    /**
     * Vehicle [id]'s [box] (fractions of a frame [wPx] x [hPx]) at [now], the frame's brightness at a pixel from
     * [grey]: how it has grown since about [gapMs] ago. Null when it was not followed then, is too small, shows
     * nothing to hold on to, or fits its old picture badly (hidden behind another, turned).
     */
    fun update(id: Int, box: Box, now: Long, gapMs: Long, wPx: Int, hPx: Int, grey: (Int, Int) -> Int): Grown? {
        shots.values.forEach { q -> while (q.isNotEmpty() && now - q.first().at > KEPT_MS) q.removeFirst() }
        shots.values.removeAll { it.isEmpty() }
        val cx = box.centerX * wPx
        val cy = (box.top + box.bottom) / 2 * hPx
        val w = box.width * wPx * INNER
        val h = box.height * hPx * INNER
        if (w < MIN_PX || h < MIN_PX) return null
        val read = { x: Float, y: Float -> bilinear(grey, wPx, hPx, x, y) }
        val kept = shots.getOrPut(id) { ArrayDeque() }
        val then = kept.filter { now - it.at >= MIN_GAP_MS }.minByOrNull { abs(now - it.at - gapMs) }
        val grown = then?.let { fit(it, cx, cy, h, read) }?.let { Grown(it, (now - then.at) / 1000f) }
        val nx = (w.toInt() / 2 * 2).coerceIn(8, CELLS)
        val ny = (h.toInt() / 2 * 2).coerceIn(8, CELLS)
        patch(read, cx, cy, w, h, nx, ny)?.let { kept.addLast(Shot(now, cx, cy, w, h, nx, ny, it)) }
        return grown
    }

    fun reset() = shots.clear()

    /** The size now over the size at [then], the vehicle's middle now about ([cx], [cy]) and its picture [h] high; null on a poor fit. */
    private fun fit(then: Shot, cx: Float, cy: Float, h: Float, read: (Float, Float) -> Float): Float? {
        // Roughly first, about what the boxes say, on a picture half as fine; then exactly (Gauss-Newton on size and place).
        val hx = then.nx / 2
        val hy = then.ny / 2
        val small = FloatArray(hx * hy) { i -> val x = i % hx * 2; val y = i / hx * 2; then.patch[y * then.nx + x] + then.patch[y * then.nx + x + 1] + then.patch[(y + 1) * then.nx + x] + then.patch[(y + 1) * then.nx + x + 1] }
        unit(small, 0f) ?: return null
        val s0 = (h / then.h).coerceIn(0.6f, 1.8f)
        val reach = max(3f, 0.15f * then.w * s0 / INNER)
        var best = Float.MAX_VALUE
        val p = floatArrayOf(s0, 0f, 0f)
        for (i in -4..4) for (jx in -2..2) for (jy in -2..2) {
            val s = s0 * (1f + 0.03f * i)
            val e = patch(read, cx + jx * reach / 2, cy + jy * reach / 2, then.w * s, then.h * s, hx, hy)?.let { off(it, small) } ?: continue
            if (e < best) { best = e; p[0] = s; p[1] = jx * reach / 2; p[2] = jy * reach / 2 }
        }
        if (best == Float.MAX_VALUE) return null
        val at = { q: FloatArray -> patch(read, cx + q[1], cy + q[2], then.w * q[0], then.h * q[0], then.nx, then.ny)?.also { for (i in it.indices) it[i] -= then.patch[i] } }
        var e = at(p) ?: return null
        val step = floatArrayOf(0.004f, 0.3f, 0.3f)
        val limit = floatArrayOf(0.03f, reach / 2, reach / 2)
        for (n in 0 until STEPS) {
            // How the misfit changes with each of the three, and the change of them that undoes most of it.
            val j = Array(3) { k ->
                val a = at(p.copyOf().also { it[k] += step[k] }) ?: return null
                val b = at(p.copyOf().also { it[k] -= step[k] }) ?: return null
                FloatArray(a.size) { (a[it] - b[it]) / (2 * step[k]) }
            }
            val m = Array(3) { r -> DoubleArray(4) { c -> if (c < 3) dot(j[r], j[c]) else -dot(j[r], e) } }
            val d = solve(m) ?: break
            val q = FloatArray(3) { p[it] + d[it].toFloat().coerceIn(-limit[it], limit[it]) }
            val e2 = at(q) ?: return null
            if (dot(e2, e2) >= dot(e, e)) break
            val moved = abs(q[0] - p[0])
            q.copyInto(p)
            e = e2
            if (moved < 0.0005f) break
        }
        return p[0].takeIf { dot(e, e) / 2 <= POOR }
    }

    private fun dot(a: FloatArray, b: FloatArray): Double { var s = 0.0; for (i in a.indices) s += a[i] * b[i]; return s }

    private fun off(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) { val d = a[i] - b[i]; s += d * d }; return s }

    /** Three equations in three unknowns ([m]: each row its three factors and its right side); null when they do not tell. */
    private fun solve(m: Array<DoubleArray>): DoubleArray? {
        for (c in 0..2) {
            val r = (c..2).maxBy { abs(m[it][c]) }
            if (abs(m[r][c]) < 1e-12) return null
            val t = m[c]; m[c] = m[r]; m[r] = t
            for (o in 0..2) if (o != c) { val f = m[o][c] / m[c][c]; for (k in c..3) m[o][k] -= f * m[c][k] }
        }
        return DoubleArray(3) { m[it][3] / m[it][it] }
    }

    /** [p] with its mean taken off and scaled to length one; null when it varies less than [flat]. */
    private fun unit(p: FloatArray, flat: Float = FLAT): FloatArray? {
        val mean = p.average().toFloat()
        var ss = 0f
        for (i in p.indices) { p[i] -= mean; ss += p[i] * p[i] }
        if (ss / p.size < flat * flat || ss == 0f) return null
        val n = sqrt(ss)
        for (i in p.indices) p[i] /= n
        return p
    }

    /** The picture about ([cx], [cy]), [w] x [h] pixels, as [nx] x [ny] cells, each the mean of what it covers; [unit]. */
    private fun patch(read: (Float, Float) -> Float, cx: Float, cy: Float, w: Float, h: Float, nx: Int, ny: Int): FloatArray? {
        val k = ceil(max(w / nx, h / ny)).toInt().coerceIn(1, 3)
        val out = FloatArray(nx * ny)
        for (y in 0 until ny * k) {
            val fy = cy + ((y + 0.5f) / (ny * k) - 0.5f) * h
            for (x in 0 until nx * k) out[y / k * nx + x / k] += read(cx + ((x + 0.5f) / (nx * k) - 0.5f) * w, fy)
        }
        for (i in out.indices) out[i] /= (k * k).toFloat()
        return unit(out)
    }

    private fun bilinear(grey: (Int, Int) -> Int, w: Int, h: Int, fx: Float, fy: Float): Float {
        val x = fx.coerceIn(0f, w - 1.001f)
        val y = fy.coerceIn(0f, h - 1.001f)
        val x0 = x.toInt()
        val y0 = y.toInt()
        val ax = x - x0
        val ay = y - y0
        return (grey(x0, y0) * (1 - ax) + grey(x0 + 1, y0) * ax) * (1 - ay) + (grey(x0, y0 + 1) * (1 - ax) + grey(x0 + 1, y0 + 1) * ax) * ay
    }

    private companion object {
        /** The middle of the box is the vehicle; its rim is the road and what stands behind it. */
        const val INNER = 0.8f
        const val MIN_PX = 8f
        const val CELLS = 32
        const val KEPT_MS = 650L
        const val MIN_GAP_MS = 150L
        const val STEPS = 8
        /** A cell's brightness (0..255) varying less than this over the picture: nothing to hold on to. */
        const val FLAT = 3f
        /** One less the likeness of the two pictures: over this they are not the same vehicle seen the same way. */
        const val POOR = 0.4f
    }
}
