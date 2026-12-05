package com.openauto.dash.roadwatch

/**
 * Which of the map's buildings Gemini described, one by one, in a photo of the street ahead: each described building
 * says where its front is across the photo, and each map building falls somewhere across it too, by the camera that
 * took it. A map building takes the description whose span holds the middle of what shows of it.
 */
object FacadeMatch {
    /** Map building [id] as the photo shows it: across from [u0] to [u1] (0 the photo's left edge, 1 its right), its nearest corner [z] m ahead. */
    data class InView(val id: Long, val u0: Float, val u1: Float, val z: Float)

    /**
     * Where the buildings of [around] (the car's frame) fall across a photo whose middle line looks along the road at
     * [carX] across, [half] the tangent of half its angle across: the part of each that nearer ones leave in sight.
     */
    fun inView(around: List<Block>, carX: Float, half: Float): List<InView> {
        val spans = around.mapNotNull { b ->
            if (b.id == 0L || b.ring.size < 6) return@mapNotNull null
            var u0 = Float.MAX_VALUE
            var u1 = -Float.MAX_VALUE
            var near = Float.MAX_VALUE
            for (i in 0 until b.ring.size / 2) {
                val x = b.ring[i * 2]
                val z = b.ring[i * 2 + 1]
                // A building reaching beside or behind the camera has no span on the photo to tell it by.
                if (z < MIN_Z_M) return@mapNotNull null
                val u = carX + x / (z * 2 * half)
                u0 = minOf(u0, u); u1 = maxOf(u1, u); near = minOf(near, z)
            }
            if (near > MAX_Z_M || u1 <= 0f || u0 >= 1f) null else InView(b.id, u0.coerceIn(0f, 1f), u1.coerceIn(0f, 1f), near)
        }.sortedBy { it.z }
        // Nearer first: what each leaves in sight of those behind it.
        val covered = ArrayList<Pair<Float, Float>>()
        val out = ArrayList<InView>()
        for (s in spans) {
            var pieces = listOf(s.u0 to s.u1)
            for ((c0, c1) in covered) pieces = pieces.flatMap { (a, b) ->
                if (c1 <= a || c0 >= b) listOf(a to b) else listOfNotNull((a to c0).takeIf { c0 > a }, (c1 to b).takeIf { c1 < b })
            }
            val widest = pieces.maxByOrNull { it.second - it.first } ?: continue
            if (widest.second - widest.first >= MIN_SHOWN) out += s.copy(u0 = widest.first, u1 = widest.second)
            covered += s.u0 to s.u1
        }
        return out
    }

    /** For each building [seen], the index of the description among [described] spans (x0 to x1) that holds its middle. */
    fun match(seen: List<InView>, described: List<Pair<Float, Float>>): Map<Long, Int> {
        val out = HashMap<Long, Int>()
        for (s in seen) {
            val mid = (s.u0 + s.u1) / 2
            described.indices.filter { described[it].first <= mid && mid <= described[it].second && described[it].second > described[it].first }
                .minByOrNull { kotlin.math.abs((described[it].first + described[it].second) / 2 - mid) }
                ?.let { out[s.id] = it }
        }
        return out
    }

    private const val MIN_Z_M = 2f
    /** Farther, a building is a few pixels of the photo: Gemini's spans are not that fine. */
    private const val MAX_Z_M = 80f
    private const val MIN_SHOWN = 0.02f
}
