package com.openauto.dash

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Consumption widget's litres and the kilometres they are set against. */
class FuelUsedRulesTest {

    @Test
    fun litresAndKilometresAreCountedTogether() {
        // An hour at 6 L/h and 100 km/h, a second at a time: 6 L over 100 km.
        var s = FuelUsedState()
        repeat(3_600) { s = FuelUsedRules.tick(s, 6.0, 100.0, 1_000L) }
        assertEquals(6.0, s.totalL, 1e-6)
        assertEquals(100.0, s.totalKm, 1e-6)
        assertEquals(6.0, FuelUsedRules.per100(s.sinceFillL, s.sinceFillKm)!!, 1e-6)
        assertEquals(6.0, FuelUsedRules.per100(s.totalL, s.totalKm)!!, 1e-6)
    }

    @Test
    fun idlingAddsLitresButNoDistance() {
        val s = FuelUsedRules.tick(FuelUsedState(), 0.8, 0.0, 60_000L)
        assertEquals(0.8 / 60, s.totalL, 1e-9)
        assertEquals(0.0, s.totalKm, 0.0)
        // A misread below zero counts for nothing rather than taking fuel or road back.
        assertEquals(s, FuelUsedRules.tick(s, -1.0, -5.0, 1_000L))
    }

    @Test
    fun noFigureUntilAKilometreIsCounted() {
        assertNull(FuelUsedRules.per100(0.0, 0.0))
        assertNull(FuelUsedRules.per100(0.2, 0.5))
        assertNull(FuelUsedRules.per100(0.0, 50.0))
        assertEquals(5.0, FuelUsedRules.per100(0.5, 10.0)!!, 1e-9)
    }

    @Test
    fun aRefuelRestartsTheCountSinceTheFillOnly() {
        val s = FuelUsedState(fillAt = 1L, sinceFillL = 20.0, totalL = 50.0, sinceFillKm = 300.0, totalKm = 800.0)
        assertEquals(FuelUsedState(fillAt = 2L, totalL = 50.0, totalKm = 800.0), FuelUsedRules.refuel(s, 2L))
        // The same refuel seen again, or none: nothing moves.
        assertEquals(s, FuelUsedRules.refuel(s, 1L))
        assertEquals(s, FuelUsedRules.refuel(s, null))
    }

    @Test
    fun theSavedStateComesBack() {
        val s = FuelUsedState(fillAt = 7L, sinceFillL = 3.5, totalL = 40.25, sinceFillKm = 61.0, totalKm = 702.5)
        assertEquals(s, FuelUsedRules.fromJson(JSONObject(FuelUsedRules.toJson(s).toString())))
        val none = FuelUsedState()
        assertEquals(none, FuelUsedRules.fromJson(JSONObject(FuelUsedRules.toJson(none).toString())))
    }

    @Test
    fun aStateSavedBeforeTheKilometresKeepsItsRefuelAndStartsAgain() {
        // As written before: litres with the GPS trip's metres, which did not cover the same road.
        val old = JSONObject("""{"fill":7,"since_l":1.0,"total_l":12.0,"m":4000000.0,"trip":5,"trip_m":1200.0}""")
        val s = FuelUsedRules.fromJson(old)
        assertEquals(FuelUsedState(fillAt = 7L), s)
        assertNull(FuelUsedRules.per100(s.totalL, s.totalKm))
    }
}
