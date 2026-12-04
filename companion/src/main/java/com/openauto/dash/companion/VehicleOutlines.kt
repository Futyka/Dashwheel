package com.openauto.dash.companion

import android.content.Context
import com.openauto.dash.roadwatch.Detection
import com.openauto.dash.roadwatch.DrawnRoad
import com.openauto.dash.roadwatch.Luma
import com.openauto.dash.roadwatch.Outline
import com.openauto.dash.roadwatch.RoadBand
import com.openauto.dash.roadwatch.Upright
import com.openauto.dash.roadwatch.VehicleTracker
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * The outline model on the phone (experimental, for the HUD view): which pixels of each vehicle the detector boxed are
 * the vehicle ([Outline]). Our own small network, `vehicle_outline.tflite` in the app's assets, taught by Segment
 * Anything on recorded drives (tools/roadwatch-replay/outlines_model.py, whose way of cutting a vehicle's picture this
 * follows). Only shown: nothing is measured or warned of by it.
 */
class VehicleOutlines(context: Context) {
    private val interpreter = Interpreter(
        context.assets.open(MODEL).use { it.readBytes() }.let { bytes -> ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() } },
        Interpreter.Options().setNumThreads(1)
    )
    private val input = ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(OUT * OUT * 4).order(ByteOrder.nativeOrder())

    /** The outlines of the sure vehicles of [found] in the RGBA frame [rgba] (see [Upright.index]), the biggest [MOST] of them. */
    fun read(rgba: ByteBuffer, width: Int, height: Int, rowStride: Int, rotation: Int, found: List<Detection>, band: RoadBand): List<Outline> {
        val uw = Upright.width(width, height, rotation)
        val uh = Upright.height(width, height, rotation)
        return found
            .filter { it.score >= VehicleTracker.HIGH && !DrawnRoad.own(it, band) && it.box.width * uw >= SMALL_PX }
            .sortedByDescending { it.box.width * it.box.height }.take(MOST)
            .map { d ->
                val outline = Outline(d.box, Luma(OUT, OUT))
                val g = outline.cut
                input.rewind()
                for (y in 0 until SIZE) {
                    // Past the frame's edge, the edge's pixels again.
                    val v = ((g.top + (y + 0.5f) / SIZE * g.height) * uh).toInt().coerceIn(0, uh - 1)
                    for (x in 0 until SIZE) {
                        val i = Upright.index(((g.left + (x + 0.5f) / SIZE * g.width) * uw).toInt().coerceIn(0, uw - 1), v, width, height, rowStride, rotation)
                        input.putFloat((rgba.get(i).toInt() and 255) / 255f)
                        input.putFloat((rgba.get(i + 1).toInt() and 255) / 255f)
                        input.putFloat((rgba.get(i + 2).toInt() and 255) / 255f)
                    }
                }
                input.rewind()
                output.rewind()
                interpreter.run(input, output)
                output.rewind()
                val chances = output.asFloatBuffer()
                for (i in outline.mask.px.indices) outline.mask.px[i] = (chances.get(i) * 255).roundToInt()
                outline
            }
    }

    fun close() = interpreter.close()

    private companion object {
        const val MODEL = "vehicle_outline.tflite"
        /** The model's picture of a vehicle, and its mask of it. */
        const val SIZE = 64
        const val OUT = 32
        /** At most this many vehicles a frame; and one narrower than this in the frame, pixels, keeps its box: too small to outline. */
        const val MOST = 6
        const val SMALL_PX = 24
    }
}
