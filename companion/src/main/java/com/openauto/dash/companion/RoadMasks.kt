package com.openauto.dash.companion

import android.content.Context
import com.openauto.dash.roadwatch.RoadBand
import com.openauto.dash.roadwatch.SeenRoad
import com.openauto.dash.roadwatch.Upright
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * The lane model on the phone (experimental, for the HUD view): where the lane lines and the drivable road are in the
 * frame, pixel by pixel ([SeenRoad]). TwinLiteNet (MIT), `road_lanes.tflite` in the app's assets, the one the replay
 * runs on a PC (tools/roadwatch-replay/lanes.py, whose way of feeding it this follows; docs/road-watch.md, "The lane
 * model"). Only shown: the car's lane and the warnings are still the brightness finder's.
 */
class RoadMasks(context: Context) {
    private val interpreter = Interpreter(
        context.assets.open(MODEL).use { it.readBytes() }.let { bytes -> ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() } },
        Interpreter.Options().setNumThreads(2)
    )
    private val input = ByteBuffer.allocateDirect(W * H * 3 * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(2 * W * H * 4).order(ByteOrder.nativeOrder())

    /** The masks of the RGBA frame [rgba] (see [Upright.index]), laid over the whole upright frame at a small size. */
    fun read(rgba: ByteBuffer, width: Int, height: Int, rowStride: Int, rotation: Int, band: RoadBand): SeenRoad {
        val uw = Upright.width(width, height, rotation)
        val uh = Upright.height(width, height, rotation)
        // A 16:9 band as wide as the frame, set on the road.
        val bandH = minOf(uh, uw * H / W)
        val top = (((band.horizonY + band.bonnetY) / 2 * uh).roundToInt() - bandH / 2).coerceIn(0, uh - bandH)
        input.rewind()
        for (y in 0 until H) {
            val v = top + y * bandH / H
            for (x in 0 until W) {
                val i = Upright.index(x * uw / W, v, width, height, rowStride, rotation)
                input.putFloat((rgba.get(i).toInt() and 255) / 255f)
                input.putFloat((rgba.get(i + 1).toInt() and 255) / 255f)
                input.putFloat((rgba.get(i + 2).toInt() and 255) / 255f)
            }
        }
        input.rewind()
        output.rewind()
        interpreter.run(input, output)
        output.rewind()
        return SeenRoad.fromModel(output.asFloatBuffer(), W, H, top.toFloat() / uh, bandH.toFloat() / uh, OUT_W, OUT_W * uh / uw)
    }

    fun close() = interpreter.close()

    private companion object {
        const val MODEL = "road_lanes.tflite"
        /** The model's picture, and how wide the masks handed on are. */
        const val W = 320
        const val H = 176
        const val OUT_W = 160
    }
}
