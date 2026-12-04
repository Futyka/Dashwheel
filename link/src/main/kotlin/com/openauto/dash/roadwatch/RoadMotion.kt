package com.openauto.dash.roadwatch

import kotlin.math.abs

/**
 * The phone's drawing moved on between two of them, on the car. Each comes a frame's reading old, and drawn as it came
 * the road moved in steps, a vehicle a metre at a time at a town's speed. Here each vehicle (by its [Thing.id]) goes on
 * nearing or drawing away at the pace it did between the last drawings, and the lane's dashes at the car's own, for no
 * longer than [AHEAD_MS]: then it holds where it was last drawn until the next comes. Not aside: a vehicle there is in a
 * lane, and goes to the next one in a step (RoadComposer).
 */
class RoadMotion {
    private var last: RoadPicture? = null
    private var lastAt = 0L
    /** Each vehicle's pace, metres a millisecond, nearing negative. */
    private var pace = HashMap<Int, Float>()
    private var travel = 0f

    /** A drawing from the phone, come at [now] (ms). */
    fun feed(picture: RoadPicture, now: Long) {
        val was = last
        val dt = (now - lastAt).toFloat()
        val next = HashMap<Int, Float>()
        if (was != null && dt >= 1f && dt <= GAP_MS) {
            val before = was.things.filter { it.id != 0 }.associateBy { it.id }
            for (t in picture.things) {
                val b = before[t.id] ?: continue
                if (t.id == 0) continue
                val seen = ((t.z - b.z) / dt).coerceIn(-MAX_PACE, MAX_PACE)
                next[t.id] = pace[t.id]?.let { it + (seen - it) * EASE } ?: seen
            }
            travel = ((picture.travelledM - was.travelledM) / dt).coerceIn(0f, MAX_PACE)
        } else {
            travel = 0f
        }
        pace = next
        last = picture
        lastAt = now
    }

    /** The drawing as it would be at [now] (ms); null before the first. */
    fun at(now: Long): RoadPicture? {
        val p = last ?: return null
        val dt = (now - lastAt).coerceIn(0L, AHEAD_MS).toFloat()
        if (dt == 0f) return p
        return p.copy(
            things = p.things.map { t -> pace[t.id]?.takeIf { abs(it) > 0f }?.let { t.copy(z = (t.z + it * dt).coerceAtLeast(MIN_Z_M)) } ?: t },
            travelledM = p.travelledM + travel * dt
        )
    }

    fun clear() {
        last = null
        pace.clear()
        travel = 0f
    }

    companion object {
        /** Moved on for no longer than this past the last drawing: about the time between two. */
        const val AHEAD_MS = 120L
        /** Two drawings further apart than this say nothing of a pace. */
        const val GAP_MS = 500f
        /** How fast a pace follows what the last two drawings show. */
        const val EASE = 0.5f
        /** 250 km/h, metres a millisecond. */
        const val MAX_PACE = 0.07f
        const val MIN_Z_M = 1f
    }
}
