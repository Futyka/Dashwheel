package com.openauto.dash

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The lights-left-on warning (#178): lights on, a front door open, engine not running. */
class LightsLeftOnTest {
    private val driver = McuReader.DoorState(frontLeft = true)

    @Test fun warnsWhenGettingOutWithTheLightsOn() {
        assertTrue(CarCare.lightsLeftOn(true, driver, false))
        assertTrue(CarCare.lightsLeftOn(true, McuReader.DoorState(frontRight = true), null))
    }

    @Test fun quietOtherwise() {
        assertFalse(CarCare.lightsLeftOn(true, driver, true))
        assertFalse(CarCare.lightsLeftOn(false, driver, false))
        assertFalse(CarCare.lightsLeftOn(null, driver, false))
        assertFalse(CarCare.lightsLeftOn(true, McuReader.DoorState(rearLeft = true, tailgate = true), false))
        assertFalse(CarCare.lightsLeftOn(true, null, false))
    }

    @Test fun chargingBatteryMeansTheEngineRunsWhenTheUnitHasNoEngineState() {
        assertFalse(CarCare.lightsLeftOn(true, driver, null, 14.0))
        assertTrue(CarCare.lightsLeftOn(true, driver, null, 12.4))
    }

    @Test fun ignitionOnMeansTheEngineMayRunWhenTheUnitSaysNothingElse() {
        assertFalse(CarCare.lightsLeftOn(true, McuReader.DoorState(frontRight = true), null, null, ignition = true))
        assertTrue(CarCare.lightsLeftOn(true, driver, null, null, ignition = false))
        // An engine reported stopped, or a battery not charging, outweighs the ignition.
        assertTrue(CarCare.lightsLeftOn(true, driver, false, null, ignition = true))
        assertTrue(CarCare.lightsLeftOn(true, driver, null, 12.4, ignition = true))
    }
}
