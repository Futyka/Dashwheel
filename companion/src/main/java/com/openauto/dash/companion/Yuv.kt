package com.openauto.dash.companion

import java.nio.ByteBuffer

/**
 * A camera's YUV picture ([w] x [h]; its three planes with their rows' and pixels' steps) as RGBA into [out], rows of
 * [w] * 4 bytes: what Road watch's finder reads. For the zoom lens's frames, which CameraX hands over unconverted.
 */
internal fun yuvToRgba(
    y: ByteBuffer, u: ByteBuffer, v: ByteBuffer, w: Int, h: Int, yRow: Int, uvRow: Int, uvPixel: Int, out: ByteBuffer
) {
    // A row at a time through arrays: read a byte at a time from the camera's buffers, a frame took 280 ms.
    val line = ByteArray(w * 4)
    val ys = ByteArray(w)
    val us = ByteArray((w - 1) / 2 * uvPixel + 1)
    val vs = ByteArray(us.size)
    val yIn = y.duplicate()
    val uIn = u.duplicate()
    val vIn = v.duplicate()
    out.clear()
    for (j in 0 until h) {
        yIn.position(j * yRow); yIn.get(ys)
        if (j % 2 == 0) {
            uIn.position(j / 2 * uvRow); uIn.get(us)
            vIn.position(j / 2 * uvRow); vIn.get(vs)
        }
        var o = 0
        for (i in 0 until w) {
            val c = (i / 2) * uvPixel
            val l = ys[i].toInt() and 0xff
            val cb = (us[c].toInt() and 0xff) - 128
            val cr = (vs[c].toInt() and 0xff) - 128
            // BT.601, full range, in 1/1024ths.
            val r = l + (1436 * cr shr 10)
            val g = l - ((352 * cb + 731 * cr) shr 10)
            val b = l + (1815 * cb shr 10)
            line[o] = (if (r < 0) 0 else if (r > 255) 255 else r).toByte()
            line[o + 1] = (if (g < 0) 0 else if (g > 255) 255 else g).toByte()
            line[o + 2] = (if (b < 0) 0 else if (b > 255) 255 else b).toByte()
            line[o + 3] = -1
            o += 4
        }
        out.put(line)
    }
    out.rewind()
}
