package com.openauto.dash

import com.openauto.dash.unit.AinaviBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AinaviBusTest {
    @Test fun speedDigestRequiresThreeBytes() {
        assertEquals(80f, AinaviBus.speedOf(byteArrayOf(80, 0, 0)))
        assertEquals(200f, AinaviBus.speedOf(byteArrayOf(200.toByte(), 0, 0)))
        assertNull(AinaviBus.speedOf(byteArrayOf(80)))
        assertNull(AinaviBus.speedOf(byteArrayOf(255.toByte(), 0, 0)))
    }
}
