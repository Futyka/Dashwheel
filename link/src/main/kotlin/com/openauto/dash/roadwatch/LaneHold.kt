package com.openauto.dash.roadwatch

import kotlin.math.abs

/**
 * The last word on where a drawn vehicle stands aside, the same for every screen. [RoadComposer] puts each vehicle in
 * a lane's middle or at the kerb, frame by frame, and that word shakes far off: over 8 clips (2026-12-09, YOLOX-M)
 * one in 260 drawn vehicle-frames went a lane over and back within 1.5 s, the car ahead most of all, and parked cars
 * stepped a lane's width as the road's lane count was learned. Here a vehicle keeps its place until the new one has
 * held a while (longer for one that stands), and one the tracker lost and found again under a new number keeps it too.
 */
class LaneHold {
    private class Held(var x: Float, var z: Float, var wanted: Float, var since: Long, var seen: Long) {
        val born = seen
    }

    private val held = HashMap<Int, Held>()

    /** [things] as composed at [now] (ms); [stands]: whether a vehicle stands still on the road (parked, queued). */
    fun update(things: List<Thing>, now: Long, stands: (Int) -> Boolean): List<Thing> {
        val ids = things.mapTo(HashSet()) { it.id }
        val out = things.map { t ->
            if (!t.kind.vehicle || t.id == 0) return@map t
            val h = held[t.id] ?: held.entries.firstOrNull { (id, o) ->
                // Lost and found again: where a vehicle was a moment ago and is no more.
                id !in ids && now - o.seen < RELINK_MS && abs(o.x - t.x) < RoadPicture.LANE_M * 0.6f && abs(o.z - t.z) < 0.2f * t.z + 2f
            }?.let { held.remove(it.key) } ?: Held(t.x, t.z, t.x, now, now)
            held[t.id] = h
            h.z = t.z
            h.seen = now
            // New, its place is still being worked out (whether it stands, which side): followed.
            if (abs(t.x - h.x) < MOVED_M || now - h.born < SETTLE_MS) { h.x = t.x; h.wanted = t.x; h.since = now }
            else {
                if (abs(t.x - h.wanted) >= MOVED_M) { h.wanted = t.x; h.since = now }
                if (now - h.since >= if (stands(t.id)) STANDING_MS else MOVING_MS) h.x = t.x
            }
            t.copy(x = h.x)
        }
        held.entries.removeAll { now - it.value.seen > RELINK_MS }
        return out
    }

    fun reset() = held.clear()

    companion object {
        /** Less than this aside is the same place (lanes are 3.5 m apart): followed at once. */
        const val MOVED_M = 1f
        /** A new place is drawn once held this long, ms: a lane change shows a second late, a hop not at all. */
        const val MOVING_MS = 1_000L
        const val STANDING_MS = 2_500L
        /** A vehicle unseen this long is forgotten; one found near where it was within it is the same. */
        const val RELINK_MS = 1_000L
        /** For this long after it is first drawn, a vehicle's place is followed at once. */
        const val SETTLE_MS = 1_500L
    }
}
