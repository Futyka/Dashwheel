package com.openauto.dash.companion

import android.content.Context
import com.openauto.dash.roadwatch.Detection
import com.openauto.dash.roadwatch.Upright
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

/**
 * The facing network on the phone: which end of itself each vehicle shows, its front, its tail or its side, from the
 * picture of its box. Our own small network, `vehicle_facing.tflite` in the app's assets, taught on the Vehicle
 * Orientation Dataset and on recorded drives (tools/roadwatch-replay/facing_model.py). The 3D road draws a vehicle
 * the way round it says, and takes one that shows its front on the other way's side to come
 * ([com.openauto.dash.roadwatch.RoadComposer.compose]'s faces).
 */
class VehicleFacing(context: Context) {
    private val interpreter = Interpreter(
        context.assets.open(MODEL).use { it.readBytes() }.let { bytes -> ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() } },
        Interpreter.Options().setNumThreads(1)
    )
    private val input = ByteBuffer.allocateDirect(SIDE * SIDE * 3 * 4).order(ByteOrder.nativeOrder())
    private val output = Array(1) { FloatArray(3) }
    private val sums = IntArray(SIDE * SIDE * 3)

    /**
     * By vehicle id, how likely its front, its tail and its side, for the vehicles of [found] the detector saw on this
     * RGBA frame [rgba] (see [Upright.index]) and wide enough to tell, the biggest [MOST] of them.
     */
    fun read(rgba: ByteBuffer, width: Int, height: Int, rowStride: Int, rotation: Int, found: List<Detection>): Map<Int, FloatArray> {
        val uw = Upright.width(width, height, rotation)
        val uh = Upright.height(width, height, rotation)
        return found.filter { it.fresh && it.box.width * uw >= SMALL_PX }.sortedByDescending { it.box.width }.take(MOST).associate { d ->
            // Its box and a little about it, each cell of the picture the mean of up to 3 x 3 of the frame's pixels spread
            // over it (facing_look.py cuts it the same way); past the frame's edge, the edge's pixels again.
            val left = (d.box.left - MARGIN * d.box.width) * uw
            val top = (d.box.top - MARGIN * d.box.height) * uh
            val wide = d.box.width * (1 + 2 * MARGIN) * uw
            val high = d.box.height * (1 + 2 * MARGIN) * uh
            val k = ceil(wide / SIDE).toInt().coerceIn(1, 3)
            sums.fill(0)
            for (y in 0 until SIDE * k) {
                val v = (top + (y + 0.5f) / (SIDE * k) * high).toInt().coerceIn(0, uh - 1)
                for (x in 0 until SIDE * k) {
                    val i = Upright.index((left + (x + 0.5f) / (SIDE * k) * wide).toInt().coerceIn(0, uw - 1), v, width, height, rowStride, rotation)
                    val o = (y / k * SIDE + x / k) * 3
                    sums[o] += rgba.get(i).toInt() and 255
                    sums[o + 1] += rgba.get(i + 1).toInt() and 255
                    sums[o + 2] += rgba.get(i + 2).toInt() and 255
                }
            }
            input.rewind()
            for (s in sums) input.putFloat((s / (k * k)) / 255f)
            input.rewind()
            interpreter.run(input, output)
            d.id to output[0].copyOf()
        }
    }

    fun close() = interpreter.close()

    private companion object {
        const val MODEL = "vehicle_facing.tflite"
        const val SIDE = 40
        /** The share of its box added on each side (facing_model.py MARGIN). */
        const val MARGIN = 0.08f
        /** At most this many vehicles a frame; and one narrower than this in the frame, pixels, is too small to tell. */
        const val MOST = 10
        const val SMALL_PX = 12
    }
}
