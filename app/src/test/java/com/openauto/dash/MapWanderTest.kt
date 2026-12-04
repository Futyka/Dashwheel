package com.openauto.dash

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapWanderTest {
    @Test
    fun aParkedCarsFixInsideItsOwnAccuracyIsWander() {
        // The K706's fixes say 10 m: 6 m off the last one shown is no move.
        assertTrue(isWander(still = true, movedM = 6f, accuracyM = 10f))
        assertFalse(isWander(still = true, movedM = 12f, accuracyM = 10f))
        // A fix that claims to be exact still wanders a few metres.
        assertTrue(isWander(still = true, movedM = 2f, accuracyM = 0f))
    }

    @Test
    fun aMovingCarsFixIsNeverWander() {
        assertFalse(isWander(still = false, movedM = 0.5f, accuracyM = 10f))
    }
}
