package com.openauto.dash

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** gs_usb as a candleLight CANable speaks it. */
class GsUsbTest {
    private fun ints(vararg v: Int): ByteArray {
        val b = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { b.putInt(it) }
        return b.array()
    }

    // candleLight on an STM32F0/F072: 48 MHz, bxCAN's limits, listen-only among its features.
    private val f0 = GsUsb.limits(ints(0x1 or 0x2 or 0x10, 48_000_000, 1, 16, 1, 8, 4, 1, 1024, 1))!!

    private fun packet(echo: Int, canId: Int, vararg data: Int): ByteArray {
        val b = ByteBuffer.allocate(GsUsb.FRAME_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(echo).putInt(canId).put(data.size.toByte()).put(0).put(0).put(0)
        data.forEach { b.put(it.toByte()) }
        return b.array()
    }

    @Test
    fun readsItsLimits() {
        assertTrue(f0.listenOnly)
        assertEquals(48_000_000, f0.clock)
        assertNull(GsUsb.limits(ByteArray(12)))
    }

    @Test
    fun timesEveryCarBitRateNearCiAsSamplePoint() {
        for (bps in Slcan.CAR_BITRATES) {
            val t = GsUsb.timing(f0, bps)!!
            val quanta = 1 + t.prop + t.phase1 + t.phase2
            assertEquals("bit rate $bps", f0.clock.toLong(), t.brp.toLong() * quanta * bps)
            assertEquals("sample point at $bps", 875, (quanta - t.phase2) * 1000 / quanta)
            assertTrue(t.prop + t.phase1 in 1..16 && t.phase2 in 1..8 && t.sjw in 1..4)
        }
        // 500k on 48 MHz: 6 × 16 quanta, sampled at 14.
        assertEquals(GsUsb.Timing(6, 7, 2, 2, 6), GsUsb.timing(f0, 500_000))
    }

    @Test
    fun noTimingWhereNoPrescalerDividesTheClock() {
        assertNull(GsUsb.timing(f0.copy(clock = 7_000_001), 500_000))
    }

    @Test
    fun sendsLittleEndian() {
        assertArrayEquals(byteArrayOf(1, 0, 0, 0, 1, 0, 0, 0), GsUsb.modeBytes(GsUsb.MODE_START, GsUsb.FLAG_LISTEN_ONLY))
        assertArrayEquals(byteArrayOf(0xef.toByte(), 0xbe.toByte(), 0, 0), GsUsb.hostFormatBytes())
    }

    @Test
    fun readsFramesHeard() {
        assertEquals(CanFrame(0x123, false, listOf(0xDE, 0xAD)), GsUsb.frame(packet(-1, 0x123, 0xDE, 0xAD)))
        assertEquals(CanFrame(0x18DAF110, true, listOf(1)), GsUsb.frame(packet(-1, 0x80000000.toInt() or 0x18DAF110, 1)))
        // With a time stamp after it, and in a buffer longer than the packet.
        assertEquals(CanFrame(0x7E8, false, emptyList()), GsUsb.frame(packet(-1, 0x7E8) + ByteArray(40), 24))
    }

    @Test
    fun skipsWhatIsNotAFrameHeard() {
        assertNull(GsUsb.frame(packet(3, 0x123, 1)))                    // an echo of a frame sent
        assertNull(GsUsb.frame(packet(-1, 0x40000000 or 0x123)))        // a remote request
        assertNull(GsUsb.frame(packet(-1, 0x20000000 or 0x004, 0, 0)))  // an error frame
        assertNull(GsUsb.frame(packet(-1, 0x123, 1), 12))               // cut short
    }
}
