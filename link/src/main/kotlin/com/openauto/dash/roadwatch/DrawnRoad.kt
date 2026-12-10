package com.openauto.dash.roadwatch

import kotlin.math.max
import kotlin.math.tan

/** A vehicle put on the drawn road: metres ahead of the car and to its right (negative: its left). */
data class PlacedVehicle(val id: Int, val kind: VehicleKind, val aheadM: Float, val sideM: Float, val lead: Boolean)

/**
 * Road watch drawn instead of filmed (experimental): where each vehicle the
 * camera found stands on the road, from its box alone. As far as its kind's
 * usual width makes it look, as LeadTracker reckons it, and as far to the
 * side as its middle is off the car's own in the picture.
 */
object DrawnRoad {
    /** Nearer or further than this, a vehicle is left out: a box that wide or that small is no vehicle to draw. */
    const val NEAR_M = 2f
    const val FAR_M = 200f

    /** A vehicle's wheels this far above the horizon are still on the road: it climbs ahead, or the horizon is a little off. */
    const val HORIZON_SLACK = 0.03f

    /**
     * The car's own bonnet or dashboard, taken for a vehicle: low in the picture, or as wide as the detector's whole look
     * and at its foot. Not drawn, or the 3D road shows a second car on the driver's own.
     */
    fun own(d: Detection, band: RoadBand): Boolean =
        (d.box.top + d.box.bottom) / 2 > band.bonnetY || (d.box.width > 0.6f && d.box.bottom > 0.9f)

    /**
     * Whether [box] is cut by the side of what the detector looks at: the middle [across] of the frame's width (a square
     * out of a wide picture, so three quarters of it). A vehicle passing out of it shows less than its width.
     */
    fun cut(box: Box, across: Float): Boolean = box.left < (1 - across) / 2 + 0.01f || box.right > (1 + across) / 2 - 0.01f

    /**
     * The sure vehicles of [seen] below the horizon, the furthest first, as they are drawn. [aspect]: the frame's height
     * over its width, and [across] as in [cut]: one cut by the detector's side is no further than its wheels say (0: not
     * looked at), or a vehicle passing out of the picture drove off into the distance as its box narrowed.
     */
    fun place(seen: List<Detection>, lead: Lead?, band: RoadBand, carX: Float, hfovDeg: Float, aspect: Float = 0f, across: Float = 1f): List<PlacedVehicle> {
        val half = tan(Math.toRadians(hfovDeg / 2.0)).toFloat()
        return seen
            // A doubtful box too where the tracker follows a vehicle (id): far off, the detector doubts most of its sightings.
            .filter { (it.score >= VehicleTracker.HIGH || it.id != 0) && it.box.bottom > band.horizonY - HORIZON_SLACK && !own(it, band) }
            .map { d ->
                val isLead = lead != null && d.box == lead.box
                val byWidth = d.kind.widthM / (2 * half * max(d.box.width, 0.005f))
                val drop = (d.box.bottom - band.horizonY) * aspect
                val ahead = if (isLead) lead!!.distanceM
                else if (drop > 0.01f && cut(d.box, across)) minOf(byWidth, GroundPlace.CAMERA_HEIGHT_M / (2 * half * drop))
                else byWidth
                PlacedVehicle(d.id, d.kind, ahead, ahead * 2 * half * (d.box.centerX - carX), isLead)
            }
            // The vehicle ahead is drawn however near: queued close behind it, the car drew none ahead.
            .map { if (it.lead) it.copy(aheadM = it.aheadM.coerceAtLeast(NEAR_M)) else it }
            .filter { it.aheadM in NEAR_M..FAR_M }
            .sortedByDescending { it.aheadM }
    }
}
