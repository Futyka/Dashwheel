package com.openauto.dash.companion

import android.content.Context
import android.util.Log
import com.openauto.dash.roadwatch.Box
import com.openauto.dash.roadwatch.Detection
import com.openauto.dash.roadwatch.Seen
import com.openauto.dash.roadwatch.ThingKind
import com.openauto.dash.roadwatch.Upright
import com.openauto.dash.roadwatch.VehicleKind
import com.openauto.dash.roadwatch.VehicleTracker
import com.openauto.dash.roadwatch.YoloxBoxes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import android.os.SystemClock
import com.qualcomm.qti.QnnDelegate
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.gpu.GpuDelegateFactory
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The vehicle finder Road watch uses: EfficientDet-Lite2, a detector
 * trained on everyday photos (Apache 2.0, from TensorFlow's model garden),
 * fetched once on the driver's say-so rather than shipped in every phone's
 * app. Checked against its known fingerprint before it is used. It replaced
 * Lite0: on recorded drives it found the car ahead at 50 to 80 m 60 % of
 * the time against 21 % (with the horizon look, [RoadDetector.detect]).
 */
object RoadModel : ModelDownload(
    "https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/object_detection/android/lite-model_efficientdet_lite2_detection_metadata_1.tflite",
    "6fd32c84ab1eb0f7e7f3a7a20a20d7df1530daa8378728f7c79571096286bd52", 7_557_887L, "road_vehicles.tflite"
)

/**
 * YOLOX-M for the NPU (tools/roadwatch-replay/yolox_m.md), 101 MB: finds a third more vehicles than YOLOX-S
 * ([RoadDetector.YOLOX], in the app), the far and half-hidden ones. Fetched only when the driver asks, from the app's own
 * GitHub release (Apache 2.0, its licence beside it there).
 */
object YoloxMModel : ModelDownload("$MODELS/road_yolox_m.tflite", "56aa542dc2db8aa384c753f0f0724ffecd4b1d99eb0d96ab18b60bea331e097a", 101_430_524L, "road_yolox_m.tflite")

private const val MODELS = "https://github.com/deviloufr-ai/Dashwheel/releases/download/road-models-1"

/** A model fetched once on the driver's say-so, from [url], checked against its fingerprint [sha256] before it is used. */
open class ModelDownload(private val url: String, private val sha256: String, val bytes: Long, private val name: String) {
    /** Names this model's compiled copy on the graphics chip or the NPU: a new model gets a new one. */
    val token: String get() = sha256.take(16)

    sealed interface State {
        data object Missing : State
        /** [done]: 0..1. */
        data class Getting(val done: Float) : State
        data object Ready : State
        data object Failed : State
    }

    private val _state = MutableStateFlow<State>(State.Missing)
    val state: StateFlow<State> = _state

    fun file(context: Context): File = File(context.noBackupFilesDir, name)

    /** Whether the model is on the phone; [state] follows. */
    fun check(context: Context): Boolean {
        val ok = file(context).length() == bytes
        if (_state.value !is State.Getting) _state.value = if (ok) State.Ready else State.Missing
        return ok
    }

    /** A phone that fetched the earlier finder gets this one by itself: the driver already said yes to it. */
    suspend fun upgrade(context: Context) {
        val f = file(context)
        if (f.exists() && f.length() != bytes) get(context)
    }

    /** Fetches the model, unless it is here or on its way. True once it is on the phone, checked. */
    suspend fun get(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (check(context)) return@withContext true
        if (_state.value is State.Getting) return@withContext false
        _state.value = State.Getting(0f)
        val target = file(context)
        val part = File(target.path + ".part")
        val ok = try {
            download(part)
            part.renameTo(target)
        } catch (e: IOException) {
            Log.w("RoadModel", "could not get $name", e)
            false
        } finally {
            part.delete()
        }
        _state.value = if (ok) State.Ready else State.Failed
        ok
    }

    /** The driver no longer wants it on the phone. */
    fun delete(context: Context) {
        if (_state.value is State.Getting) return
        file(context).delete()
        check(context)
    }

    private fun download(to: File) {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
            val digest = MessageDigest.getInstance("SHA-256")
            var read = 0L
            connection.inputStream.use { input ->
                to.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        read += n
                        if (read > bytes) throw IOException("bigger than the model")
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                        _state.value = State.Getting(read.toFloat() / bytes)
                    }
                }
            }
            val sum = digest.digest().joinToString("") { "%02x".format(it) }
            if (sum != sha256) throw IOException("not the model: $sum")
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * The square of the upright frame from ([left], [top]), [side] pixels a side, into [out] as [size] x [size] RGB: a byte
 * each, or with [floats] ([size] * 3 of them) a float each, 0..255. [row]: [size] * 3 bytes to work in. A pixel's four
 * bytes in one read, a row's place in the frame found once, and a row written at a time: byte by byte this was the
 * costly part of a frame, as it was for [com.openauto.dash.roadwatch.Luma] (and the NPU's model takes 3 ms).
 */
internal fun squareInto(
    rgba: ByteBuffer, width: Int, height: Int, rowStride: Int, rotation: Int,
    left: Int, top: Int, side: Int, size: Int, row: ByteArray, out: ByteBuffer, floats: FloatArray? = null
) {
    val cols = IntArray(size) { left + it * side / size }
    val bigEndian = rgba.order() == ByteOrder.BIG_ENDIAN
    val floatsOut = if (floats != null) out.asFloatBuffer() else null
    for (y in 0 until size) {
        val v = top + y * side / size
        // Along a row of the upright frame the pixels lie a fixed step apart, whichever way the frame is turned.
        val base = Upright.index(0, v, width, height, rowStride, rotation)
        val step = Upright.index(1, v, width, height, rowStride, rotation) - base
        var o = 0
        for (x in 0 until size) {
            val p = rgba.getInt(base + cols[x] * step)
            if (bigEndian) {
                row[o] = (p ushr 24).toByte(); row[o + 1] = (p ushr 16).toByte(); row[o + 2] = (p ushr 8).toByte()
            } else {
                row[o] = p.toByte(); row[o + 1] = (p ushr 8).toByte(); row[o + 2] = (p ushr 16).toByte()
            }
            o += 3
        }
        if (floats != null && floatsOut != null) {
            for (k in 0 until size * 3) floats[k] = (row[k].toInt() and 0xff).toFloat()
            floatsOut.put(floats, 0, size * 3)
        } else out.put(row, 0, size * 3)
    }
}

/**
 * The vehicles in a camera frame, from [RoadModel]. The detector looks at a
 * square of the upright frame, as wide as its shorter side and set on the
 * road ahead (or the middle of it around the horizon, at twice the
 * detail), so a wide or a tall frame isn't squashed; the boxes come back
 * in the whole upright frame's fractions. Not thread-safe: one frame at a time.
 */
class RoadDetector private constructor(private val interpreter: Interpreter, private val gpu: GpuDelegate?, private val npu: QnnDelegate? = null) {
    /** The model runs on the phone's graphics chip, not its processor. */
    val onGpu: Boolean get() = gpu != null
    /** The model runs on a Snapdragon's NPU (Qualcomm's AI Engine): YOLOX ([YOLOX], [YoloxMModel]) rather than EfficientDet. */
    val onNpu: Boolean get() = npu != null

    /** How long the model took on the last frames, ms (a running average). */
    @Volatile var runMs = 0f
        private set
    /** The model's square, pixels: 448 for EfficientDet-Lite2, 640 for YOLOX. */
    private val size = interpreter.getInputTensor(0).shape()[1]
    /** The model takes its pixels unrounded, 0..255: YOLOX-M ([YoloxMModel]); the others a byte each. */
    val big: Boolean = interpreter.getInputTensor(0).dataType() == DataType.FLOAT32
    /**
     * YOLOX's outputs (boxes, scores, classes for each of its cells), told by shape (the converted YOLOX-M names
     * them PartitionedCall:n): boxes [1, n, 4], the class a whole number; null for EfficientDet's four.
     */
    private val yolox = if (interpreter.outputTensorCount != 3) null else (0 until 3).associateBy {
        val t = interpreter.getOutputTensor(it)
        if (t.shape().size == 3) "boxes" else if (t.dataType() == DataType.INT32 || (t.dataType() == DataType.UINT8 && t.quantizationParams().scale == 0f)) "class_idx" else "scores"
    }
    private val yoloxOut = yolox?.let { o -> o.mapValues { ByteBuffer.allocateDirect(interpreter.getOutputTensor(it.value).numBytes()).order(ByteOrder.nativeOrder()) } }
    private val input = ByteBuffer.allocateDirect(interpreter.getInputTensor(0).numBytes()).order(ByteOrder.nativeOrder())
    private val row = ByteArray(size * 3)
    private val floats = if (big) FloatArray(size * 3) else null
    private var runs = 0
    private val boxes = Array(1) { Array(MAX) { FloatArray(4) } }
    private val classes = Array(1) { FloatArray(MAX) }
    private val scores = Array(1) { FloatArray(MAX) }
    private val count = FloatArray(1)

    /**
     * The vehicles in the RGBA frame [rgba] (see [Upright.index] for the
     * other arguments). [centreY]: where the road ahead is, a fraction of the
     * upright frame's height, for a tall frame to be looked at there rather
     * than in its middle. [roadside], when given, takes what the frame holds
     * beside the vehicles (people, traffic lights, stop signs), for the 3D
     * road; the warnings don't use them.
     * [far]: with [horizonY], the far look rather than the horizon look.
     */
    fun detect(
        rgba: ByteBuffer, width: Int, height: Int, rowStride: Int, rotation: Int, centreY: Float = 0.5f, horizonY: Float? = null,
        roadside: MutableList<Seen>? = null, far: Boolean = false
    ): List<Detection> {
        val uw = Upright.width(width, height, rotation)
        val uh = Upright.height(width, height, rotation)
        // With [horizonY], the middle of the square around the horizon at twice the detail: far vehicles. And [far],
        // where the frame has the pixels for it ([hasFar]): less of it still, each of the model's pixels one of the frame's.
        val side = if (horizonY == null) min(uw, uh) else if (far && hasFar(uw, uh)) FAR_SIDE else min(uw, uh) / 2
        val left = (uw - side) / 2
        val top = (if (horizonY == null) (centreY * uh).roundToInt() - side / 2 else (horizonY * uh - side / 3f).roundToInt()).coerceIn(0, uh - side)
        input.rewind()
        squareInto(rgba, width, height, rowStride, rotation, left, top, side, size, row, input, floats)
        input.rewind()
        val started = SystemClock.elapsedRealtimeNanos()
        val seen = if (yolox != null && yoloxOut != null) {
            yoloxOut.values.forEach { it.rewind() }
            interpreter.runForMultipleInputsOutputs(arrayOf<Any>(input), yolox.entries.associate { it.value to yoloxOut.getValue(it.key) })
            fun bytes(name: String) = yoloxOut.getValue(name).let { b -> ByteArray(b.capacity()).also { b.rewind(); b.get(it) } }
            fun floats(name: String) = yoloxOut.getValue(name).let { b -> b.rewind(); FloatArray(b.capacity() / 4).also { b.asFloatBuffer().get(it) } }
            if (big) {
                val c = yoloxOut.getValue("class_idx").let { b -> b.rewind(); IntArray(b.capacity() / 4).also { b.asIntBuffer().get(it) } }
                YoloxBoxes.decode(floats("boxes"), floats("scores"), c, size, MIN_SCORE)
            } else {
                val bq = interpreter.getOutputTensor(yolox.getValue("boxes")).quantizationParams()
                val sq = interpreter.getOutputTensor(yolox.getValue("scores")).quantizationParams()
                YoloxBoxes.decode(bytes("boxes"), bq.scale, bq.zeroPoint, bytes("scores"), sq.scale, bytes("class_idx"), size, MIN_SCORE)
            }.map { floatArrayOf(it.y0, it.x0, it.y1, it.x1, it.coco.toFloat(), it.score) }
        } else {
            interpreter.runForMultipleInputsOutputs(arrayOf<Any>(input), mapOf<Int, Any>(0 to boxes, 1 to classes, 2 to scores, 3 to count))
            (0 until min(MAX, count[0].toInt())).map { k -> boxes[0][k] + floatArrayOf(classes[0][k], scores[0][k]) }
        }
        val took = (SystemClock.elapsedRealtimeNanos() - started) / 1e6f
        // The first runs are the slowest: left out, or they weigh on the trial between the NPU, the chip and the processor.
        if (++runs > WARM_UP) runMs = if (runMs == 0f) took else runMs * 0.9f + took * 0.1f
        val found = ArrayList<Detection>()
        for (s in seen) {
            val score = s[5]
            if (score < MIN_SCORE) continue
            val id = s[4].toInt()
            val kind = VehicleKind.ofCoco(id)
            // What stands beside the road is drawn only when the detector is surer of it than of a vehicle: it invents these more.
            val beside = if (kind != null || roadside == null || score < ROADSIDE_SCORE) null else ThingKind.roadsideOfCoco(id)
            if (kind == null && beside == null) continue
            val (ymin, xmin, ymax, xmax) = s
            // Cut off by the horizon look's edges: a near vehicle, whose width would read wrong; the square has it whole.
            if (horizonY != null && (xmin < EDGE || ymin < EDGE || xmax > 1 - EDGE || ymax > 1 - EDGE)) continue
            val box = Box(
                (left + xmin * side) / uw, (top + ymin * side) / uh,
                (left + xmax * side) / uw, (top + ymax * side) / uh
            )
            if (kind != null) found += Detection(box, kind, score) else if (beside != null) roadside?.add(Seen(box, beside))
        }
        return found
    }

    fun close() {
        interpreter.close()
        gpu?.close()
        npu?.close()
    }

    companion object {
        /**
         * YOLOX-S as Qualcomm builds it for a Snapdragon's NPU (8-bit, 640 px; Apache 2.0, in the app's assets): the
         * whole of it runs there, 2.6 ms a frame on an S25 against 30 on its graphics chip for EfficientDet, and on
         * recorded drives it found a fifth more vehicles, twice the far ones. EfficientDet's 8-bit build won't run there.
         */
        const val YOLOX = "road_yolox.tflite"

        /** The far look's square, the frame's pixels: EfficientDet's own size; YOLOX sees it a little bigger still. */
        private const val FAR_SIDE = 448

        /**
         * Whether an upright frame [uw] x [uh] is fine enough for a far look: the horizon look shrinks it by a good
         * third or more, so a look at the frame's own pixels shows the furthest vehicles that much bigger.
         */
        fun hasFar(uw: Int, uh: Int): Boolean = min(uw, uh) / 2 >= FAR_SIDE * 1.4f

        private const val EDGE = 0.01f
        private const val MAX = 25
        private const val WARM_UP = 3
        /** Down to the doubtful boxes: [VehicleTracker] keeps those only where a vehicle already is (0.4 started a vehicle outright before). */
        private const val ROADSIDE_SCORE = 0.5f
        private const val MIN_SCORE = VehicleTracker.LOW

        /**
         * The detector, or null without the model (or if this phone can't run it): on a Snapdragon's NPU where
         * [onNpu] asks for it and the phone has one; else on the graphics chip where it can run there and [onGpu]
         * asks for it; on four processor threads otherwise. Which is faster depends on the phone and how hot it is:
         * Road watch times them ([RoadWatch]).
         */
        fun open(context: Context, onGpu: Boolean = true, onNpu: Boolean = false, big: Boolean = true): RoadDetector? {
            if (!RoadModel.check(context)) return null
            // On the NPU, with what the driver fetched of them: YOLOX-M where [big] asks for it and it runs; else YOLOX-S.
            if (onNpu) (if (big) openNpu(context, true) else null)?.let { return it }
            if (onNpu) openNpu(context, false)?.let { return it }
            val gpu = if (!onGpu) null else runCatching {
                val phone = CompatibilityList()
                // The default is tuned for one quick answer; this model runs for the whole drive.
                if (phone.isDelegateSupportedOnThisDevice) {
                    GpuDelegate(
                        phone.bestOptionsForThisDevice.setInferencePreference(GpuDelegateFactory.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED)
                            // Half precision: plenty for boxes, and half the chip's work and heat.
                            .setPrecisionLossAllowed(true)
                            // The chip's compiled model kept between starts: a switch to the chip stalled the picture 2.6 s (S25).
                            .setSerializationParams(context.codeCacheDir.absolutePath, "road_vehicles_" + RoadModel.token)
                    )
                } else null
            }.getOrNull()
            if (gpu != null) {
                runCatching { RoadDetector(Interpreter(RoadModel.file(context), Interpreter.Options().addDelegate(gpu)), gpu) }
                    .onFailure { Log.w("RoadDetector", "the graphics chip can't run the model", it); gpu.close() }
                    .getOrNull()?.let { return it }
            }
            return runCatching {
                RoadDetector(Interpreter(RoadModel.file(context), Interpreter.Options().setNumThreads(4)), null)
            }.onFailure { Log.w("RoadDetector", "could not open the model", it) }.getOrNull()
        }

        /** On Qualcomm's NPU (HTP), its compiled model kept between starts; null on any other phone or if it won't run. */
        private fun openNpu(context: Context, big: Boolean): RoadDetector? = runCatching {
            if (big && !YoloxMModel.check(context)) {
                npuWhy = "YOLOX-M not fetched"
                return null
            }
            // Where the DSP looks for its half of the NPU's code: the app's own, then where the S25 keeps the system's.
            // Read once, on the first load: set before it.
            android.system.Os.setenv("ADSP_LIBRARY_PATH", (listOf(context.applicationInfo.nativeLibraryDir) + DSP_DIRS).joinToString(";"), true)
            // (Not a Snapdragon, or no NPU for an 8-bit model: the libraries load all the same and say no.)
            if (!QnnDelegate.checkCapability(QnnDelegate.Capability.HTP_RUNTIME_QUANTIZED)) {
                npuWhy = "no NPU for an 8-bit model"
                return null
            }
            val options = QnnDelegate.Options().apply {
                setBackendType(QnnDelegate.Options.BackendType.HTP_BACKEND)
                setSkelLibraryDir(context.applicationInfo.nativeLibraryDir)
                setHtpPerformanceMode(QnnDelegate.Options.HtpPerformanceMode.HTP_PERFORMANCE_SUSTAINED_HIGH_PERFORMANCE)
                // YOLOX-M's 32-bit numbers at half precision: as quick as its 8-bit build would be, without its invented boxes.
                if (big) setHtpPrecision(QnnDelegate.Options.HtpPrecision.HTP_PRECISION_FP16)
                setCacheDir(context.codeCacheDir.absolutePath)
                setModelToken(if (big) "road_" + YoloxMModel.token else "road_yolox_qaihm_0_68")
                // Its warnings in the log: read back below when it fails.
                setLogLevel(QnnDelegate.Options.LogLevel.LOG_LEVEL_WARN)
            }
            val npu = QnnDelegate(options)
            // YOLOX-M (100 MB) mapped from its file; YOLOX-S read from the app.
            val model: ByteBuffer = if (big) java.io.RandomAccessFile(YoloxMModel.file(context), "r").use { it.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, it.length()) }
            else context.assets.open(YOLOX).use { it.readBytes() }.let { ByteBuffer.allocateDirect(it.size).order(ByteOrder.nativeOrder()).apply { put(it); rewind() } }
            runCatching { RoadDetector(Interpreter(model, Interpreter.Options().addDelegate(npu)), null, npu) }
                .onFailure { npu.close() }.getOrThrow()
                .also { npuWhy = null }
        }.onFailure { Log.w("RoadDetector", "the NPU can't run the model", it); npuWhy = it.toString().take(400) + npuLog() }.getOrNull()

        /** The NPU's own lines (Qualcomm's library, the DSP's link) from this app's log, the last few: the reason it gives no exception for. */
        private fun npuLog(): String = runCatching {
            val p = ProcessBuilder("logcat", "-d", "-t", "400", "--pid", android.os.Process.myPid().toString()).redirectErrorStream(true).start()
            val lines = p.inputStream.bufferedReader().readLines().filter { NPU_LOG.containsMatchIn(it) }
            p.destroy()
            if (lines.isEmpty()) "" else "\n" + lines.takeLast(25).joinToString("\n") { it.take(240) }
        }.getOrDefault("")

        private val NPU_LOG = Regex("qnn|htp|rpc|dsp|skel", RegexOption.IGNORE_CASE)

        /** Why the NPU was not used, for the stats page; null when it was, or not tried. */
        @Volatile var npuWhy: String? = null
            private set

        private val DSP_DIRS = listOf("/vendor/lib64/rfs/dsp/snap", "/vendor/dsp/cdsp", "/vendor/lib/rfs/dsp/snap", "/vendor/dsp", "/system/lib/rfsa/adsp", "/system/vendor/lib/rfsa/adsp", "/dsp")
    }
}
