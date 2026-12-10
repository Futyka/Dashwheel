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

    @Test fun rpmCandidate() {
        assertEquals(800, AinaviBus.rpmOf(byteArrayOf(0, 3, 32)))
        assertEquals(10000, AinaviBus.rpmOf(byteArrayOf(0, 39, 16)))
        assertNull(AinaviBus.rpmOf(byteArrayOf(0, 39, 17)))
        assertNull(AinaviBus.rpmOf(byteArrayOf(0, 3)))
    }

    @Test fun validFrame() {
        val fields = AinaviBus.rawFields(byteArrayOf(0x2e, 0x10, 2, 1, 2, 0xea.toByte()))
        assertEquals("01 02", fields["ainavi:frame:10:02:01"])
        assertEquals("258", fields["ainavi:frame:10:02:01:w0"])
    }

    @Test fun badChecksum() {
        assertEquals(emptyMap<String, String>(), AinaviBus.rawFields(byteArrayOf(0x2e, 0x10, 2, 1, 2, 0)))
    }

    @Test fun twoFrames() {
        val fields = AinaviBus.rawFields(byteArrayOf(0xa5.toByte(), 0x2e, 0x10, 2, 1, 2, 0xea.toByte(), 0x2e, 0x11, 1, 3, 0xea.toByte()))
        assertEquals("01 02", fields["ainavi:frame:10:02:01"])
        assertEquals("03", fields["ainavi:frame:11:01:03"])
    }

    @Test fun truncatedFrame() {
        assertEquals(emptyMap<String, String>(), AinaviBus.rawFields(byteArrayOf(0x2e, 0x10, 2, 1, 2)))
    }
}
