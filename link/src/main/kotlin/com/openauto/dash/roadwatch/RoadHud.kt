package com.openauto.dash.roadwatch

import kotlin.math.abs

/**
 * Road watch's HUD view (experimental): the camera's own picture, dimmed, with what Road watch reads in it lit up on
 * it, after a schematic driving display a tester pointed to (labellerr.com, "Building a real-time schematic ADAS",
 * 2026-12-02): the lane's lines in green, each vehicle filled red (a lorry or a bus blue), a pale zone on the road
 * ahead of the car that turns amber as the car drifts over a line and red on a collision warning, and in a corner a
 * small black panel with the same seen from above. That display fills each vehicle's outline, from a model far too
 * heavy for a phone; here it is the detector's box, its corners cut.
 */
object RoadHud {
    /** What the status line says: the screen has the words. */
    enum class Status { CLEAR, STEER_LEFT, STEER_RIGHT, TOO_CLOSE, COLLISION }

    fun status(warning: RoadWarning?): Status = when (warning) {
        RoadWarning.COLLISION -> Status.COLLISION
        RoadWarning.TOO_CLOSE -> Status.TOO_CLOSE
        // Over the left line: back to the right.
        RoadWarning.LANE_LEFT -> Status.STEER_RIGHT
        RoadWarning.LANE_RIGHT -> Status.STEER_LEFT
        else -> Status.CLEAR
    }

    /**
     * The shapes to paint over the camera's picture, [w] x [h] pixels: [found], the frame's vehicles; [lead], the one
     * ahead; [picture], the 3D road's, for the panel's view from above. [carX]: where the car's middle is in the frame.
     * [seen]: the lane model's masks of the frame, when it ran: the road it found is tinted and every marking it found is
     * lit, in place of the lane's two straight lines.
     */
    fun paint(band: RoadBand, lane: LaneState, found: List<Detection>, lead: Lead?, warning: RoadWarning?, picture: RoadPicture, carX: Float, w: Float, h: Float, seen: SeenRoad? = null): List<RoadShape> {
        val out = ArrayList<RoadShape>()
        fun quad(argb: Int, vararg p: Float) { out += RoadShape.Poly(FloatArray(p.size) { if (it % 2 == 0) p[it] * w else p[it] * h }, argb) }
        val state = status(warning)
        val alarm = when (state) { Status.COLLISION, Status.TOO_CLOSE -> RED; Status.STEER_LEFT, Status.STEER_RIGHT -> AMBER; Status.CLEAR -> 0 }
        // The world dimmed, so what is read in it stands out.
        quad(DIM, 0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        // The model's masks, row by row: each stretch of road a faint band, each stretch of marking a bright one.
        fun runs(mask: Luma, over: Int, argb: Int) {
            for (y in 0 until mask.h) {
                var x = 0
                while (x < mask.w) {
                    if (mask.px[y * mask.w + x] < over) { x++; continue }
                    val from = x
                    while (x < mask.w && mask.px[y * mask.w + x] >= over) x++
                    quad(argb, from.toFloat() / mask.w, y.toFloat() / mask.h, x.toFloat() / mask.w, y.toFloat() / mask.h, x.toFloat() / mask.w, (y + 1f) / mask.h, from.toFloat() / mask.w, (y + 1f) / mask.h)
                }
            }
        }
        seen?.let { runs(it.road, MASK_OVER, alpha(ROAD, 0.16f)) }

        // The zone ahead of the car: its lane between the lines, or as wide as a lane where they are not seen, from the
        // bonnet up to the vehicle ahead or some way up the road.
        val top = (lead?.box?.bottom ?: (band.topY + (band.bonnetY - band.topY) * ZONE_TOP)).coerceIn(band.topY, band.bonnetY - 0.02f)
        fun sides(y: Float): Pair<Float, Float> {
            val s = band.s(y)
            val l = lane.left
            val r = lane.right
            val half = CORRIDOR * band.depth(y)
            val a = l?.xAt(s) ?: (r?.xAt(s)?.minus(2 * half)) ?: (carX - half)
            val b = r?.xAt(s) ?: (l?.xAt(s)?.plus(2 * half)) ?: (carX + half)
            val inset = (b - a) * ZONE_INSET
            return a + inset to b - inset
        }
        val (tl, tr) = sides(top)
        val (bl, br) = sides(band.bonnetY)
        quad(alpha(if (alarm != 0) alarm else WHITE, 0.42f), tl, top, tr, top, br, band.bonnetY, bl, band.bonnetY)

        // The lane's lines, thicker towards the car; the one the car drifts over in the warning's colour.
        fun line(l: LaneLine, argb: Int) {
            quad(argb, l.topX - LINE_TOP, band.topY, l.topX + LINE_TOP, band.topY, l.bottomX + LINE_FOOT, band.bonnetY, l.bottomX - LINE_FOOT, band.bonnetY)
        }
        if (seen != null) runs(seen.lane, MASK_OVER, if (alarm == AMBER) AMBER else GREEN) else {
            lane.left?.let { line(it, if (warning == RoadWarning.LANE_LEFT) AMBER else GREEN) }
            lane.right?.let { line(it, if (warning == RoadWarning.LANE_RIGHT) AMBER else GREEN) }
        }

        // Each sure vehicle filled, its corners cut as its outline's are; the one a warning is about stronger.
        for (d in found) {
            if (d.score < VehicleTracker.HIGH || DrawnRoad.own(d, band)) continue
            val b = d.box
            // (A sliver far taller than wide is what is left of one passing out of the picture, carried on by the tracker.)
            if (b.width * w < b.height * h * SLIVER) continue
            val cx = b.width * 0.18f
            val cy = b.height * 0.22f
            val about = lead != null && d.box == lead.box && (state == Status.COLLISION || state == Status.TOO_CLOSE)
            val col = if (d.kind == VehicleKind.TRUCK || d.kind == VehicleKind.BUS) BLUE else RED
            quad(alpha(col, if (about) 0.85f else 0.6f), b.left + cx, b.top, b.right - cx, b.top, b.right, b.top + cy, b.right, b.bottom - cy * 0.5f, b.right - cx * 0.5f, b.bottom, b.left + cx * 0.5f, b.bottom, b.left, b.bottom - cy * 0.5f, b.left, b.top + cy)
        }

        // The panel: the same from above, white on black, the car a blue arrowhead at its foot.
        val pw = if (w > h) 0.17f else 0.3f
        val ph = pw * w / h * 1.35f
        val x0 = 0.015f
        val y0 = 0.02f * w / h
        quad(alpha(WHITE, 0.9f), x0 - 0.002f, y0 - 0.002f * w / h, x0 + pw + 0.002f, y0 - 0.002f * w / h, x0 + pw + 0.002f, y0 + ph + 0.002f * w / h, x0 - 0.002f, y0 + ph + 0.002f * w / h)
        quad(BLACK, x0, y0, x0 + pw, y0, x0 + pw, y0 + ph, x0, y0 + ph)
        // Metres to the panel: [PANEL_AHEAD_M] up it, [PANEL_ASIDE_M] to each side.
        val foot = y0 + ph * 0.88f
        fun px(x: Float) = x0 + pw * (0.5f + (x / PANEL_ASIDE_M).coerceIn(-1f, 1f) * 0.5f)
        fun py(z: Float) = foot - (z / PANEL_AHEAD_M).coerceIn(0f, 1f) * (foot - y0 - ph * 0.04f)
        fun bar(argb: Int, xa: Float, xb: Float, za: Float, zb: Float) = quad(argb, px(xa), py(zb), px(xb), py(zb), px(xb), py(za), px(xa), py(za))
        val lane2 = RoadPicture.LANE_M / 2
        val reach = lead?.distanceM?.coerceAtMost(PANEL_AHEAD_M) ?: ZONE_M
        bar(if (alarm != 0) alarm else WHITE, -lane2 * 0.8f, lane2 * 0.8f, 1.5f, reach - 0.5f)
        for (i in -picture.lanesLeft..picture.lanesRight + 1) {
            val x = (i - 0.5f) * RoadPicture.LANE_M
            val solid = i == -picture.lanesLeft || i == picture.lanesRight + 1
            var z = 0f
            while (z < PANEL_AHEAD_M) {
                bar(alpha(WHITE, 0.85f), x - 0.12f, x + 0.12f, z, minOf(z + if (solid) PANEL_AHEAD_M else 3f, PANEL_AHEAD_M))
                z += if (solid) PANEL_AHEAD_M else 9f
            }
        }
        for (t in picture.things) {
            if (!t.kind.vehicle || t.z > PANEL_AHEAD_M || abs(t.x) > PANEL_ASIDE_M) continue
            val long = if (t.kind == ThingKind.TRUCK || t.kind == ThingKind.BUS) 9f else 4.4f
            bar(if (t.lead && alarm == RED) RED else WHITE, t.x - 0.9f, t.x + 0.9f, t.z, t.z + long)
        }
        quad(EGO, px(0f), foot + ph * 0.02f, px(0f) + pw * 0.05f, foot + ph * 0.09f, px(0f) - pw * 0.05f, foot + ph * 0.09f)
        return out
    }

    private fun alpha(argb: Int, a: Float): Int = (argb and 0xFFFFFF) or ((a * 255).toInt() shl 24)

    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val BLACK = 0xFF000000.toInt()
    private const val DIM = 0x47000000
    private const val GREEN = 0xFF2BE04A.toInt()
    private const val RED = 0xFFFF3B30.toInt()
    private const val BLUE = 0xFF2F6BFF.toInt()
    private const val AMBER = 0xFFFF9F0A.toInt()
    private const val EGO = 0xFF2F8BFF.toInt()
    private const val ROAD = 0xFF7FD4FF.toInt()
    /** A pixel of the lane model's masks this likely (of 255) is road, or marking. */
    private const val MASK_OVER = 128
    /** Half a lane at the bonnet's row where no line is seen, a share of the frame's width; and how far in from its lines the zone keeps. */
    private const val CORRIDOR = 0.3f
    private const val ZONE_INSET = 0.18f
    private const val SLIVER = 0.45f
    /** With no vehicle ahead the zone reaches this far up the road's band (0 its top), and this far on the panel, metres. */
    private const val ZONE_TOP = 0.3f
    private const val ZONE_M = 22f
    /** Half a line's width at the top of the band and at the bonnet, shares of the frame's width. */
    private const val LINE_TOP = 0.0025f
    private const val LINE_FOOT = 0.011f
    private const val PANEL_AHEAD_M = 70f
    private const val PANEL_ASIDE_M = 9f
}
