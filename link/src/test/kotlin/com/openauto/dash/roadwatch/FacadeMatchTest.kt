package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gemini's buildings, one by one, laid on the map's (FacadeMatch). */
class FacadeMatchTest {
    // A photo 60° across: half its angle's tangent.
    private val half = Math.tan(Math.toRadians(30.0)).toFloat()
    private fun box(id: Long, x0: Float, x1: Float, z0: Float, z1: Float) = Block(listOf(x0, z0, x1, z0, x1, z1, x0, z1), 8f, id = id)

    @Test
    fun eachBuildingTakesTheDescriptionWhereItShows() {
        // Two houses on the right, one behind the other along the street, and one on the left.
        val near = box(1, 6f, 14f, 15f, 25f)
        val far = box(2, 6f, 14f, 27f, 37f)
        val left = box(3, -14f, -6f, 15f, 25f)
        val seen = FacadeMatch.inView(listOf(near, far, left), 0.5f, half)
        assertEquals(setOf(1L, 2L, 3L), seen.map { it.id }.toSet())
        // On the photo the far house shows between the road and the near one.
        val n = seen.first { it.id == 1L }
        val f = seen.first { it.id == 2L }
        assertTrue(f.u1 <= n.u0 + 1e-4f)
        // Gemini: the left house, then the far right one, then the near right one.
        val got = FacadeMatch.match(seen, listOf(0f to 0.3f, (f.u0 + 0.01f) to (f.u1 - 0.01f).coerceAtLeast(f.u0 + 0.02f), n.u0 to 1f))
        assertEquals(mapOf(3L to 0, 2L to 1, 1L to 2), got)
    }

    @Test
    fun aBuildingHiddenByANearerOneIsNotMatched() {
        // Straight behind the near one, as wide on the photo: none of it shows.
        val near = box(1, 3f, 40f, 15f, 18f)
        val hidden = box(2, 10f, 20f, 40f, 45f)
        assertEquals(listOf(1L), FacadeMatch.inView(listOf(near, hidden), 0.5f, half).map { it.id })
    }
}
