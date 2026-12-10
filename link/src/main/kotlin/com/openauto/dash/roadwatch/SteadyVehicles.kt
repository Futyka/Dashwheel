package com.openauto.dash.roadwatch

import kotlin.math.abs
import kotlin.math.exp

/**
 * The drawn vehicles held steady from frame to frame. Each frame places every vehicle afresh from its box, and a box
 * shakes: over 22 clips (2026-12-02) a drawn vehicle stepped a quarter of a metre sideways a frame, jumped over a
 * metre 45 times in 1000 frames, and went missing for a frame or more ten times in its life (a doubtful box is not
 * drawn, and the detector doubts every few frames). Here each is followed by its id: its distance with its own pace
 * (so one that comes is not left behind), its place aside eased, and it is kept on its way for a moment while the
 * detector does not see it. One the tracker lost and found again under another id goes on as the same.
 */
class SteadyVehicles {
    private class Track(var thing: Thing, var x: Float, var z: Float, var at: Long) {
        var pace = 0f
        var seenAt = at
        val since = at
        var hits = 1
    }

    private val tracks = HashMap<Int, Track>()

    /**
     * [seen]: the frame's vehicles as placed, at [now] (ms). Those to draw, the furthest first. [left]: those that went
     * out of the picture by its side: gone at once, not carried on (a car passed was drawn beside the car a second on).
     */
    fun update(seen: List<Thing>, now: Long, left: Set<Int> = emptySet()): List<Thing> {
        val ids = seen.mapTo(HashSet()) { it.id }
        for (t in seen) {
            var k = tracks[t.id]
            if (k == null) {
                // Lost and found again: where one of its kind was last seen, unseen in this frame.
                val was = tracks.entries.firstOrNull { (id, o) ->
                    id !in ids && o.thing.kind.vehicle == t.kind.vehicle && abs(o.z - t.z) < SAME_Z * t.z + 2f && abs(o.x - t.x) < SAME_X_M
                }
                k = was?.let { tracks.remove(it.key); it.value } ?: Track(t, t.x, t.z, now).also { it.hits = 0 }
                tracks[t.id] = k
            }
            val dt = (now - k.at) / 1000f
            if (dt > 0f) {
                // Its distance: carried on at its pace, then drawn to where it is seen, no single box believed by much.
                val ahead = (k.z + k.pace * dt).coerceAtLeast(1f)
                val a = 1f - exp(-dt / Z_EASE_S)
                val off = (t.z - ahead).coerceIn(-MAX_STEP * ahead, MAX_STEP * ahead)
                k.z = ahead + a * off
                k.pace += a * a / (2f - a) * off / dt
                k.x += (t.x - k.x) * (1f - exp(-dt / X_EASE_S))
            }
            k.thing = t
            k.at = now
            k.seenAt = now
            k.hits++
        }
        // Unseen: on its way for a moment (a gap in the detector's sight), no faster than a vehicle goes, then gone.
        val gone = ArrayList<Int>()
        for ((id, k) in tracks) {
            if (id in ids) continue
            val dt = (now - k.at) / 1000f
            k.z += k.pace.coerceIn(-MAX_PACE_MPS, MAX_PACE_MPS) * dt
            k.at = now
            // One near and beside the car's lane that the camera lost is being passed: it is out of the picture, not hidden.
            val passed = k.z < PASSED_WITHIN_M && abs(k.x) > RoadPicture.LANE_M * 0.6f
            if (id in left || passed || now - k.seenAt > (if (k.hits >= STEADY_HITS) STEADY_HOLD_MS else HOLD_MS) || k.z < DrawnRoad.NEAR_M || k.z > DrawnRoad.FAR_M) gone += id
        }
        gone.forEach(tracks::remove)
        // Not on its first sighting alone: what the detector invents for a frame or two is not drawn.
        return tracks.entries.filter { (_, k) -> k.hits >= CONFIRM_HITS && now - k.since >= CONFIRM_MS }
            // One carried on unseen is a guess: drawn fainter ([Thing.sure]), as every doubt is, rather than gone and back.
            .map { (id, k) -> k.thing.copy(x = k.x, z = k.z, id = id, sure = k.thing.sure && id in ids) }
            .sortedByDescending { it.z }
    }

    fun reset() = tracks.clear()

    companion object {
        /** How fast a distance and a place aside follow what is seen, seconds. */
        const val Z_EASE_S = 0.3f
        const val X_EASE_S = 0.45f
        /** No frame moves a vehicle's distance by more than this share of it. */
        const val MAX_STEP = 0.25f
        const val MAX_PACE_MPS = 70f
        /** Kept this long unseen, and drawn once seen this often over this long. */
        const val HOLD_MS = 700L
        /**
         * One seen this often is a vehicle, not a box the detector invented: kept this long unseen, so it does not blink
         * out while the detector doubts it (far off, behind another). Going out of the picture, passed or out of range
         * still lets it go at once.
         */
        const val STEADY_HITS = 8
        const val STEADY_HOLD_MS = 4_000L
        const val CONFIRM_HITS = 2
        const val CONFIRM_MS = 100L
        /** Lost this near and beside the car's lane, a vehicle has been passed. */
        const val PASSED_WITHIN_M = 12f
        /** One found within this of where another was lost is the same vehicle. */
        const val SAME_Z = 0.2f
        const val SAME_X_M = 1.5f
    }
}
