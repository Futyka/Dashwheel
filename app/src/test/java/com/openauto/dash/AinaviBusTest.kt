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

    @Test fun capturedChoicewayFrames() {
        // Actual A5 2E frames from the Ainavi H6 broadcast capture.
        val fields = AinaviBus.rawFields(byteArrayOf(
            0xa5.toByte(), 0x2e, 0x26, 0x02, 0xfc.toByte(), 0xff.toByte(), 0xdc.toByte(),
            0xa5.toByte(), 0x2e, 0x7d, 0x02, 0x01, 0xc0.toByte(), 0xbf.toByte()
        ))
        assertEquals("FC FF", fields["ainavi:frame:26:02:FC"])
        assertEquals("01 C0", fields["ainavi:frame:7D:02:01"])
    }

    @Test fun repeatedFramesKeepCorrectByteAndBitIndexes() {
        // Choiceway headlight-candidate frame observed with distinct bit states.
        val fields = AinaviBus.rawFields(byteArrayOf(
            0xa5.toByte(), 0x2e, 0x7d, 0x02, 0x01, 0x80.toByte(), 0xff.toByte(),
            0xa5.toByte(), 0x2e, 0x7d, 0x02, 0x01, 0xc0.toByte(), 0xbf.toByte()
        ))
        val key = "ainavi:frame:7D:02:01"
        assertEquals("01 80", fields["ainavi:frame_index:0:$key"])
        assertEquals("01 C0", fields["ainavi:frame_index:1:$key"])
        assertEquals("128", fields["ainavi:frame_index:0:$key:b1"])
        assertEquals("192", fields["ainavi:frame_index:1:$key:b1"])
        assertEquals("0", fields["ainavi:frame_index:0:$key:b1:bit6"])
        assertEquals("1", fields["ainavi:frame_index:1:$key:b1:bit6"])
        assertEquals("1", fields["ainavi:frame_index:0:$key:b1:bit7"])
    }

    @Test fun smart451CoolantTestFrame() {
        // 75°C => D0=115 (0x73), 0x60 marker, valid checksum 0xF7.
        val fields = AinaviBus.rawFields(byteArrayOf(
            0xa5.toByte(), 0x2e, 0x41, 0x03, 0xf1.toByte(), 0x73, 0x60, 0xf7
        ))
        assertEquals(75.0, AinaviBus.coolantCandidate(fields))
        assertNull(AinaviBus.coolantCandidate(mapOf(
            "ainavi:frame:41:03:F1:b1" to "115",
            "ainavi:frame:41:03:F1:b2" to "0"
        )))
    }

    @Test fun truncatedFrame() {
        assertEquals(emptyMap<String, String>(), AinaviBus.rawFields(byteArrayOf(0x2e, 0x10, 2, 1, 2)))
    }
}
