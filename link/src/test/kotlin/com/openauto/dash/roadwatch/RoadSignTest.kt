package com.openauto.dash.roadwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoadSignTest {
    @Test
    fun theEndOfOvertakingEndsBothBansAndNothingElse() {
        val held = setOf(RoadSign.NO_OVERTAKING, RoadSign.NO_OVERTAKING_TRUCKS, RoadSign.NO_TRUCKS)
        assertEquals(setOf(RoadSign.NO_TRUCKS), RoadSign.after(held, RoadSign.END_NO_OVERTAKING))
        assertEquals(setOf(RoadSign.NO_ENTRY), RoadSign.after(emptySet(), RoadSign.NO_ENTRY))
    }

    @Test
    fun labelsTheCarDoesNotKnowAreSkipped() {
        assertEquals(RoadSign.NO_ENTRY, RoadSign.of("no_entry"))
        assertNull(RoadSign.of("90"))
        assertNull(RoadSign.of("end"))
        assertNull(RoadSign.of(null))
    }

    @Test
    fun aSignIsBelievedOnceReadTwiceLikeALimit() {
        val c = SignConfirm()
        assertNull(c.read(RoadSign.NO_OVERTAKING, 0))
        assertNull(c.read(30, 200))
        assertEquals(RoadSign.NO_OVERTAKING, c.read(RoadSign.NO_OVERTAKING, 400))
    }
}
