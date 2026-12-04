package com.openauto.dash

import com.openauto.dash.unit.TopwayRadio
import com.openauto.unitproto.topway.TopwayProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A Topway tuner's messages, built up into the station the tile shows. */
class TopwayRadioTest {
    private val none = TopwayRadio.Station(0, 0, null, null, -1)

    @Test
    fun aBandSaidBeforeTheFirstFrequencyIsKept() {
        val band = TopwayRadio.tuned(none, TopwayProtocol.TUNER_BAND, TopwayProtocol.TUNER_AM, null)!!
        val station = TopwayRadio.tuned(band, TopwayProtocol.TUNER_FREQ, 999, null)!!
        assertEquals(TopwayProtocol.TUNER_AM, station.band)
        assertEquals(999, station.freq)
        // The first band heard is no change of band: presets heard before it stay.
        assertFalse(TopwayRadio.bandChanged(none, band))
    }

    @Test
    fun aNewFrequencyForgetsTheLastStationsRds() {
        val was = TopwayRadio.Station(9800, 0, "Old", "its text", 2)
        val now = TopwayRadio.tuned(was, TopwayProtocol.TUNER_FREQ, 10110, null)!!
        assertNull(now.name)
        assertNull(now.text)
        assertEquals("Old", TopwayRadio.tuned(was, TopwayProtocol.TUNER_FREQ, 9800, null)!!.name)
    }

    @Test
    fun anotherBandUnderAStationChangesThePresets() {
        val was = TopwayRadio.Station(9800, 0, null, null, -1)
        assertTrue(TopwayRadio.bandChanged(was, TopwayRadio.tuned(was, TopwayProtocol.TUNER_BAND, 1, null)!!))
        assertNull(TopwayRadio.tuned(was, 99, 1, null))
    }
}

/** A command kept for a command service that had not answered yet. */
class TopwayMediaTest {
    @Test
    fun aCommandTheServiceAnswersLateIsDropped() {
        assertTrue(com.openauto.dash.unit.TopwayMedia.pendingStillWanted(400))
        assertFalse(com.openauto.dash.unit.TopwayMedia.pendingStillWanted(60_000))
    }
}
