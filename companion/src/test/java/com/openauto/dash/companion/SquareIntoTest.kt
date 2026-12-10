package com.openauto.dash.companion

import com.openauto.dash.roadwatch.Upright
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SquareIntoTest {
    /** Every turn of the frame, both byte orders, rows wider than their pixels: the same as pixel by pixel, as bytes and as floats. */
    @Test
    fun sameAsByteByByte() {
        val w = 40
        val h = 30
        val stride = w * 4 + 8
        val size = 16
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) for (rotation in listOf(0, 90, 180, 270)) {
            val rgba = ByteBuffer.allocateDirect((h - 1) * stride + w * 4).order(order)
            for (i in 0 until rgba.capacity()) rgba.put(i, (i * 31 + 7).toByte())
            val uw = Upright.width(w, h, rotation)
            val uh = Upright.height(w, h, rotation)
            val side = minOf(uw, uh) - 3
            val left = uw - side
            val top = uh - side
            val want = ByteArray(size * size * 3)
            var o = 0
            for (y in 0 until size) for (x in 0 until size) {
                val i = Upright.index(left + x * side / size, top + y * side / size, w, h, stride, rotation)
                for (k in 0..2) want[o++] = rgba.get(i + k)
            }
            val out = ByteBuffer.allocate(size * size * 3)
            squareInto(rgba, w, h, stride, rotation, left, top, side, size, ByteArray(size * 3), out)
            assertArrayEquals("$order $rotation", want, out.array())

            val asFloats = ByteBuffer.allocateDirect(size * size * 3 * 4).order(ByteOrder.nativeOrder())
            squareInto(rgba, w, h, stride, rotation, left, top, side, size, ByteArray(size * 3), asFloats, FloatArray(size * 3))
            val got = FloatArray(size * size * 3).also { asFloats.asFloatBuffer().get(it) }
            assertArrayEquals("$order $rotation floats", FloatArray(want.size) { (want[it].toInt() and 0xff).toFloat() }, got, 0f)
        }
    }
}
