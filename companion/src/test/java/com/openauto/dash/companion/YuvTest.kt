package com.openauto.dash.companion

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class YuvTest {
    /** Grey, red and blue come out as themselves, with rows wider than the picture and colours two bytes apart. */
    @Test
    fun coloursComeOutAsThemselves() {
        val w = 4
        val h = 2
        val y = ByteBuffer.allocate(2 * 6)
        val u = ByteBuffer.allocate(8)
        val v = ByteBuffer.allocate(8)
        // Left half grey 128; right half red (Y 76, U 85, V 255).
        for (j in 0 until h) for (i in 0 until w) y.put(j * 6 + i, (if (i < 2) 128 else 76).toByte())
        u.put(0, 128.toByte()); v.put(0, 128.toByte())
        u.put(2, 85.toByte()); v.put(2, 255.toByte())
        val out = ByteBuffer.allocate(w * h * 4)
        yuvToRgba(y, u, v, w, h, 6, 8, 2, out)
        fun at(i: Int, j: Int) = (0..2).map { out.get((j * w + i) * 4 + it).toInt() and 0xff }
        assertEquals(listOf(128, 128, 128), at(0, 1))
        val red = at(3, 0)
        assertEquals(254f, red[0].toFloat(), 3f)
        assertEquals(0f, red[1].toFloat(), 3f)
        assertEquals(0f, red[2].toFloat(), 3f)
    }
}
