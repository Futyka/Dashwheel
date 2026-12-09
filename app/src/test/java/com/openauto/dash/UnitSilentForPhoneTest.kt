package com.openauto.dash

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnitSilentForPhoneTest {
    @Test fun `phone music reaching the unit with no source is silent`() {
        assertTrue(unitSilentForPhone(true, "1", "nothing"))
        assertTrue(unitSilentForPhone(true, "1", null))
    }
    @Test fun `Bluetooth music or the radio already has the sound`() {
        assertFalse(unitSilentForPhone(true, "1", "com.qf.bluetooth"))
        assertFalse(unitSilentForPhone(true, "1", "com.android.fmradio.ext"))
    }
    @Test fun `a paused phone or one not heard by the unit is left alone`() {
        assertFalse(unitSilentForPhone(false, "1", "nothing"))
        assertFalse(unitSilentForPhone(true, "2", "nothing"))
        assertFalse(unitSilentForPhone(true, null, "nothing"))
    }
}

class PhoneMusicStartsTest {
    @Test fun `music started on the phone is a start`() {
        assertTrue(phoneMusicStarts(wasPlaying = false, pausedForMs = null, playing = true))
        assertTrue(phoneMusicStarts(wasPlaying = false, pausedForMs = 60_000, playing = true))
    }
    @Test fun `a new track or cover while playing is not`() {
        assertFalse(phoneMusicStarts(wasPlaying = true, pausedForMs = null, playing = true))
    }
    @Test fun `a resume after an alert's short pause is not`() {
        assertFalse(phoneMusicStarts(wasPlaying = false, pausedForMs = 1_500, playing = true))
    }
    @Test fun `a pause is not`() {
        assertFalse(phoneMusicStarts(wasPlaying = true, pausedForMs = null, playing = false))
    }
}
