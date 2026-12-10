package com.openauto.dash.companion

import android.Manifest
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import java.nio.ByteBuffer
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.util.Log
import android.util.Size
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import androidx.camera.core.CameraSelector
import androidx.camera.core.ConcurrentCamera.SingleCameraConfig
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.openauto.dash.roadwatch.Upright
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.BrightnessLow
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size as GeoSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.openauto.dash.roadwatch.RoadWarning
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.filled.Straighten
import com.openauto.dash.roadwatch.Mount
import kotlin.math.tan
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.TextButton

/**
 * Road watch's screen: the phone in its holder behind the windscreen,
 * sideways or upright, the camera's picture full screen with what it reads drawn over it (the lane,
 * the vehicle ahead and how far it is), a line to drag onto the horizon, and
 * a warning across the screen when no car is linked to give it. The screen
 * stays on; it can be dimmed.
 */
class RoadWatchActivity : ComponentActivity() {
    private lateinit var watch: RoadWatch
    private lateinit var frames: ExecutorService
    /** The zoom lens's frames, where the phone has one: copied there, read on [frames] with the main one's. */
    private lateinit var zoomFrames: Handler
    private var analysis: ImageAnalysis? = null
    /** The road recorder, once the camera is bound with it (the driver turned recording on). */
    private val recorder = MutableStateFlow<RoadRecorder?>(null)
    /** Gravity in the phone's axes (pointing up), for placing the phone and noticing it moved. */
    private val up = MutableStateFlow<FloatArray?>(null)
    private val gravity = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            up.value = e.values.copyOf()
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        // Turned in its holder (sideways, upright, either way up): no restart, so the frames are told.
        override fun onDisplayChanged(displayId: Int) {
            val rotation = ContextCompat.getDisplayOrDefault(this@RoadWatchActivity).rotation
            analysis?.targetRotation = rotation
            // The video too, or the clips recorded after the turn come out on their side.
            recorder.value?.let { it.videoCapture.targetRotation = rotation }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        watch = RoadWatch(this)
        frames = Executors.newSingleThreadExecutor()
        zoomFrames = Handler(HandlerThread("zoom lens").apply { start() }.looper)
        val video = intent.data
        val test = video != null || intent.getBooleanExtra(EXTRA_TEST, false)
        if (test) {
            watch.test = true
            // No car to say its Experimental features are on: a test is where the drawn views are wanted.
            RoadTelemetry.experimental.value = true
        }
        if (video != null) playVideo(video)
        getSystemService(DisplayManager::class.java)?.registerDisplayListener(displays, null)
        setContent {
            CompanionTheme {
                RoadWatchScreen(
                    watch,
                    recorder,
                    up,
                    videoFrame.takeIf { video != null },
                    picture,
                    test,
                    onCamera = { view -> bind(view) },
                    onDim = { dim -> dim(dim) },
                    onModel = { onFrames { watch.modelArrived() } },
                    onClose = { finish() }
                )
            }
        }
    }

    /** The zoom lens runs beside the main one: no preview of the camera's own then, and [picture] in its place. */
    @Volatile private var zoomed = false
    /** The share of the main lens's frames the zoom lens's show ([com.openauto.dash.roadwatch.ZoomLens]); 0 until known. */
    @Volatile private var zoomShare = 0f
    private val picture = MutableStateFlow<Bitmap?>(null)
    private val pictures = arrayOfNulls<Bitmap>(2)
    private var pixels = IntArray(0)

    /** The frame [image] upright at half its size into [picture], two bitmaps in turn so the one on screen is never written. */
    private fun show(image: ImageProxy) {
        val plane = image.planes[0]
        val rotation = image.imageInfo.rotationDegrees
        val w = Upright.width(image.width, image.height, rotation) / 2
        val h = Upright.height(image.width, image.height, rotation) / 2
        if (pixels.size != w * h) pixels = IntArray(w * h)
        val little = plane.buffer.order() == java.nio.ByteOrder.LITTLE_ENDIAN
        for (y in 0 until h) {
            val base = Upright.index(0, y * 2, image.width, image.height, plane.rowStride, rotation)
            val step = (Upright.index(1, y * 2, image.width, image.height, plane.rowStride, rotation) - base) * 2
            for (x in 0 until w) {
                val p = plane.buffer.getInt(base + x * step)
                // The frame's bytes are R, G, B, A; a bitmap's numbers A, R, G, B.
                pixels[y * w + x] = if (little) (p and 0xff00ff00.toInt()) or ((p and 0xff) shl 16) or ((p shr 16) and 0xff) else (p ushr 8) or (p shl 24)
            }
        }
        val next = if (picture.value === pictures[0]) 1 else 0
        val bitmap = pictures[next]?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { pictures[next] = it }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        picture.value = bitmap
    }

    /** The frame of the video under test now on the screen. */
    private val videoFrame = MutableStateFlow<Bitmap?>(null)
    @Volatile private var videoOver = false

    /**
     * Road watch on a video file in place of the camera: its frames, taken at the pace of the clock (so speeds read
     * true, at as many frames a second as the phone decodes), handed to [watch] on the frames' thread and shown where
     * the camera's picture would be. Round again at the end.
     */
    private fun playVideo(uri: Uri) {
        Thread({
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(this, uri)
                val length = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 } ?: return@Thread
                val start = SystemClock.elapsedRealtime()
                // One buffer for the whole test: the frame is read to the end before the next is copied in.
                var rgba: ByteBuffer? = null
                while (!videoOver) {
                    val at = (SystemClock.elapsedRealtime() - start) % length
                    val frame = reader.getScaledFrameAtTime(at * 1000, MediaMetadataRetriever.OPTION_CLOSEST, VIDEO_WIDTH, VIDEO_WIDTH)
                        ?.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }
                    if (frame == null) { Thread.sleep(50); continue }
                    val rgba = rgba?.takeIf { it.capacity() == frame.byteCount }?.also { it.clear() }
                        ?: ByteBuffer.allocateDirect(frame.byteCount).also { rgba = it }
                    frame.copyPixelsToBuffer(rgba)
                    rgba.rewind()
                    if (frames.isShutdown) break
                    runCatching { frames.submit { watch.videoFrame(rgba, frame.width, frame.height, frame.rowBytes) }.get() }
                    videoFrame.value = frame
                }
            } catch (e: Exception) {
                Log.w("RoadWatch", "could not play the video", e)
            } finally {
                runCatching { reader.release() }
            }
        }, "road-video").start()
    }

    override fun onStart() {
        super.onStart()
        getSystemService(SensorManager::class.java)?.let { s ->
            s.getDefaultSensor(Sensor.TYPE_GRAVITY)?.let { s.registerListener(gravity, it, SensorManager.SENSOR_DELAY_UI) }
        }
        // On the frames' thread like stop, so a quick stop and start keep their order.
        onFrames { watch.start() }
        // Stopped with the screen (a call over it, the power button): the camera comes
        // back by itself, the recorder did not, and no clip was kept for the rest of the drive.
        recorder.value?.start()
    }

    override fun onStop() {
        getSystemService(SensorManager::class.java)?.unregisterListener(gravity)
        recorder.value?.stop()
        // On the frames' own thread, after the frame being read.
        onFrames { watch.stop() }
        super.onStop()
    }

    override fun onDestroy() {
        getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(displays)
        videoOver = true
        // The test said so itself; the car says it again, truly, with its next word.
        if (watch.test) RoadTelemetry.experimental.value = false
        analysis?.clearAnalyzer()
        recorder.value?.close()
        frames.execute { watch.close() }
        frames.shutdown()
        zoomFrames.looper.quitSafely()
        super.onDestroy()
    }

    /** [work] on the frames' thread, unless the screen is already gone. */
    private fun onFrames(work: () -> Unit) {
        if (!frames.isShutdown) frames.execute(work)
    }

    private fun dim(on: Boolean) {
        window.attributes = window.attributes.apply {
            screenBrightness = if (on) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bind(view: PreviewView) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            val fourByThree = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                // 1920 across. The detector needs a vehicle some 30 pixels wide in its own picture: over 26 recorded drives it
                // found 5 % of the vehicles 45 to 60 m off at half the detail. At 1280 its horizon look had every pixel
                // there was; here its far look ([RoadDetector.detect]) has half as many again, and each vehicle's own
                // picture, for the way it faces and how it grows, is that much finer.
                .setResolutionStrategy(ResolutionStrategy(Size(1920, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build()
            fun preview() = Preview.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
                )
                .build()
                .also { it.setSurfaceProvider(view.surfaceProvider) }
            fun reader() = ImageAnalysis.Builder()
                .setResolutionSelector(fourByThree)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
                .also {
                    it.setAnalyzer(frames) { image ->
                        // Beside the zoom lens the screen's picture is made of the frames, while it is looked at.
                        if (zoomed && picture.subscriptionCount.value > 0) show(image)
                        watch.analyze(image)
                    }
                    it.targetRotation = ContextCompat.getDisplayOrDefault(this@RoadWatchActivity).rotation
                    analysis = it
                }
            provider.unbindAll()
            val back = CameraSelector.DEFAULT_BACK_CAMERA
            // The zoom lens's frames beside the main one's, for the far look, where the phone has one and gives both at once.
            val zoomLens = zoomLens(provider)
            val far = zoomLens?.let {
                // As a preview, and the only one: CameraX names a lens for a preview's stream alone, not for a frame reader's
                // (1.4 to 1.6), and allows no third stream of any use beside the two (so the screen's picture is made of the frames: [show]).
                Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()).build().also {
                    it.setSurfaceProvider { request ->
                        val images = ImageReader.newInstance(request.resolution.width, request.resolution.height, ImageFormat.YUV_420_888, 2)
                        images.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.let { image -> watch.zoomFrame(image, zoomShare) } }, zoomFrames)
                        request.provideSurface(images.surface, ContextCompat.getMainExecutor(this@RoadWatchActivity)) { images.close() }
                    }
                }
            }
            zoomShare = 0f
            zoomed = false
            picture.value = null
            RoadStats.zoomLooks = 0
            // The recorder's video beside the frames, when the driver turned recording on; some phones can't
            // run the three together, and then the road is watched without being recorded.
            val rec = if (RoadClips.enabled.value) RoadRecorder(this).also { recorder.value = it; watch.recorder = it } else null
            var camera: Camera? = rec?.let { r ->
                // shortcut: no zoom lens while recording (a fourth stream, and the video's lens to name too); try them together once the three are proven.
                runCatching {
                    val group = UseCaseGroup.Builder().addUseCase(preview()).addUseCase(reader()).addUseCase(r.videoCapture).addEffect(r.overlay).build()
                    provider.bindToLifecycle(this@RoadWatchActivity, back, group)
                }.onFailure {
                    Log.w("RoadWatch", "no recording beside Road watch on this phone", it)
                    provider.unbindAll()
                    r.unsupported()
                }.getOrNull()
            }
            if (camera != null) {
                rec?.start()
            } else {
                camera = far?.takeIf { rec == null }?.let { f ->
                    runCatching {
                        // One camera, each lens named for its own streams (CameraX's binding for two lenses of a camera).
                        fun lens(id: String) = CameraSelector.Builder().requireLensFacing(CameraSelector.LENS_FACING_BACK).setPhysicalCameraId(id).build()
                        val main = UseCaseGroup.Builder().addUseCase(reader()).build()
                        provider.bindToLifecycle(listOf(
                            SingleCameraConfig(lens(zoomLens.first), main, this@RoadWatchActivity),
                            SingleCameraConfig(lens(zoomLens.second), UseCaseGroup.Builder().addUseCase(f).build(), this@RoadWatchActivity)
                        )).cameras.first().also { zoomed = true }
                    }
                        .onFailure { Log.w("RoadWatch", "no zoom lens beside the camera's frames", it); provider.unbindAll() }.getOrNull()
                } ?: runCatching { provider.bindToLifecycle(this@RoadWatchActivity, back, preview(), reader()) }.getOrNull() ?: return@addListener
            }
            val bound = camera ?: return@addListener
            val zoom = zoom(bound)
            // The camera's zoom narrows the main lens's frames alone: the zoom lens's stay whole (their pictures matched, S25, 2026-12-10).
            if (zoomed) zoomShare = zoomLens!!.third * zoom
            RoadStats.zoomLens = zoomShare
            fieldOfView(bound, zoom)?.let { (wide, tall) -> watch.fieldOfView(wide, tall) }
            lifecycleScope.launch { watch.view.map { it.dark }.distinctUntilChanged().collect { dark -> exposure(bound, dark) } }
        }, ContextCompat.getMainExecutor(this))
    }

    /**
     * The back camera's zoom lens, where it is one of several behind it: the main lens's id, its own, and the share of the main lens's
     * picture it shows ([com.openauto.dash.roadwatch.ZoomLens]); null without one that shows under two thirds of it.
     * (The S25's camera puts both lenses on one centre: its own report, 2026-12-10.)
     */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun zoomLens(provider: ProcessCameraProvider): Triple<String, String, Float>? = runCatching {
        val info = CameraSelector.DEFAULT_BACK_CAMERA.filter(provider.availableCameraInfos).firstOrNull() ?: return null
        val manager = getSystemService(android.hardware.camera2.CameraManager::class.java)
        fun tan(c: CameraCharacteristics): Float? {
            val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
            return (c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null).width / focal
        }
        val whole = manager.getCameraCharacteristics(Camera2CameraInfo.from(info).cameraId)
        val main = tan(whole) ?: return null
        val lenses = whole.physicalCameraIds.mapNotNull { id -> tan(manager.getCameraCharacteristics(id))?.let { id to it / main } }
        val own = lenses.minByOrNull { kotlin.math.abs(it.second - 1f) }?.takeIf { kotlin.math.abs(it.second - 1f) < 0.05f } ?: return null
        lenses.minByOrNull { it.second }?.takeIf { it.second < 0.67f }?.let { Triple(own.first, it.first, it.second) }
    }.getOrNull()

    /**
     * At night the camera exposes [NIGHT_EV] less than it would: the auto
     * exposure opens up for the dark road and oncoming headlights then wash
     * out the car ahead's tail lights and the lane's lines. By day, as it is.
     */
    private fun exposure(camera: Camera, dark: Boolean) {
        val state = camera.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val step = state.exposureCompensationStep.toFloat()
        if (step <= 0f) return
        val index = if (dark) (NIGHT_EV / step).roundToInt().coerceIn(state.exposureCompensationRange.lower, state.exposureCompensationRange.upper) else 0
        runCatching { camera.cameraControl.setExposureCompensationIndex(index) }
    }

    /**
     * The camera zoomed in a little ([ROAD_ZOOM]): less dashboard and sky, and
     * the road ahead in more of the sensor's detail. The ratio it ends at.
     */
    private fun zoom(camera: Camera): Float {
        val state = camera.cameraInfo.zoomState.value ?: return 1f
        val ratio = ROAD_ZOOM.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        camera.cameraControl.setZoomRatio(ratio)
        RoadStats.zoom = ratio
        return ratio
    }

    /**
     * The camera's view across its long side and across its short one, at
     * [zoom]: the upright frame's width with the phone sideways, then with it upright.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun fieldOfView(camera: Camera, zoom: Float): Pair<Float, Float>? = runCatching {
        val info = Camera2CameraInfo.from(camera.cameraInfo)
        val focal = (info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null) * zoom
        val sensor = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val wide = viewDegrees(max(sensor.width, sensor.height), focal) ?: return null
        val tall = viewDegrees(min(sensor.width, sensor.height), focal) ?: return null
        wide to tall
    }.getOrNull()

    private fun viewDegrees(sensorMm: Float, focalMm: Float): Float? =
        Math.toDegrees(2 * atan(sensorMm / (2.0 * focalMm))).toFloat().takeIf { it in 25f..120f }

    companion object {
        /** [video]: a video file to watch in place of the camera, to try Road watch at a desk. */
        fun open(context: Context, video: Uri? = null, test: Boolean = false) {
            context.startActivity(
                Intent(context, RoadWatchActivity::class.java).apply {
                    if (video != null) { data = video; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    putExtra(EXTRA_TEST, test)
                }
            )
        }

        /** Road watch tried at a desk, the camera on a road video: see [RoadWatch.test]. */
        private const val EXTRA_TEST = "test"

        /** The video under test is read at most this wide and tall: about what the camera's frames are. */
        private const val VIDEO_WIDTH = 640
    }
}

@Composable
private fun RoadWatchScreen(
    watch: RoadWatch,
    recorder: StateFlow<RoadRecorder?>,
    up: StateFlow<FloatArray?>,
    /** The frames of a video under test, shown in place of the camera's picture; null with the camera. */
    video: StateFlow<Bitmap?>?,
    /** The camera's picture made of its frames, where the camera gives no preview of its own (beside a zoom lens); null otherwise. */
    picture: StateFlow<Bitmap?>,
    /** A test at a desk: no placing the phone, which is in a hand. */
    test: Boolean,
    onCamera: (PreviewView) -> Unit,
    onDim: (Boolean) -> Unit,
    onModel: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(video != null || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    // The car shows the warnings: once linked, the phone's screen dims by itself, and a tap brings it back;
    // not while Road watch is experimental, when the driver wants to see what it sees.
    var dimmed by remember { mutableStateOf(false) }
    val link by LinkServer.state.collectAsState()
    val linked = link is LinkState.Connected
    // Experimental, and only once the car says its Experimental features are on: the road drawn instead of filmed.
    val experimental by RoadTelemetry.experimental.collectAsState()
    val choice by RoadViewChoice.kind.collectAsState()
    // The live style: the 3D road from what the camera sees alone.
    val roadStyle by RoadViewChoice.style.collectAsState()
    LaunchedEffect(roadStyle) { watch.live = roadStyle == RoadStyle.LIVE }
    LaunchedEffect(choice, experimental) { watch.hud = experimental && choice == RoadViewKind.HUD }
    // A test at a desk opens on the 3D road, which is what is being tried; the driver's own choice stays as it was kept.
    LaunchedEffect(Unit) { RoadViewChoice.load(context); if (test) RoadViewChoice.show(RoadViewKind.SCENE) }
    val setDimmed: (Boolean) -> Unit = { on -> dimmed = on; onDim(on) }
    LaunchedEffect(linked, dimmed) {
        if (linked && !dimmed && !ROAD_WATCH_EXPERIMENTAL) {
            delay(AUTO_DIM_MS)
            setDimmed(true)
        }
    }
    // The battery, every half minute: a word when it goes down with no charger, and the recorder paused before the phone dies.
    var battery by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            val b = batteryNow(context)
            battery = b
            recorder.value?.lowPower(b != null && !b.second && b.first < RECORDER_MIN_PERCENT)
            delay(30_000L)
        }
    }

    // Placing the phone: the first time, when asked, and when it has turned in its holder (once the car stands).
    var placing by remember { mutableStateOf(!test && watch.placedUp() == null) }
    var moved by remember { mutableStateOf(false) }
    var putOff by remember { mutableStateOf(false) }
    LaunchedEffect(placing) { watch.placing = placing }
    LaunchedEffect(Unit) {
        var turnedFor = 0
        while (true) {
            delay(1_000L)
            val saved = watch.placedUp()
            val now = up.value
            val turned = saved != null && now != null && Mount.turnedDeg(saved, now) > Mount.MOVED_DEG
            turnedFor = if (turned) turnedFor + 1 else 0
            val still = (watch.view.value.speedKmh ?: 0f) < STILL_KMH
            if (!test && turnedFor >= MOVED_SECONDS && still && !placing && !putOff) {
                moved = true
                placing = true
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            if (video == null) {
                CameraBinder(onCamera)
                // Only while the camera's picture is looked at: the drawn views cover it.
                if (!experimental || placing || choice == RoadViewKind.CAMERA) {
                    val frame by picture.collectAsState()
                    frame?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
            } else {
                val frame by video.collectAsState()
                frame?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
            // Placing the phone needs the camera's picture.
            RoadDrawing(watch, shown = if (experimental && !placing) choice else RoadViewKind.CAMERA, onTap = { if (dimmed) setDimmed(false) })
            if (placing) {
                PlacementGuide(
                    watch, up, moved,
                    onDone = { placing = false; moved = false },
                    onLater = { placing = false; putOff = true }
                )
            }
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.road_camera_needed), color = Color.White)
                Spacer(Modifier.padding(6.dp))
                Button(onClick = { ask.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.road_allow_camera)) }
            }
        }
        RoadControls(
            watch, recorder, dimmed, setDimmed, battery, onModel, onClose, onPlace = { moved = false; placing = true },
            shown = choice.takeIf { experimental }, onShown = { if (test) RoadViewChoice.show(it) else RoadViewChoice.set(context, it) }
        )
    }
}

/** Turned this long, the phone has moved in its holder, not shaken over a bump. */
private const val MOVED_SECONDS = 3
/** Slower than this the car stands: the guide may come up. */
private const val STILL_KMH = 5f

/**
 * The guide to placing the phone: level, aimed with the horizon a little
 * above the middle, little dashboard and no windscreen pillar in the
 * picture, each with what to do. The horizon gravity says, over the band it
 * belongs in. All good for a few seconds, it keeps itself: the horizon to
 * start from, where the dashboard starts, and how the phone sits, to notice
 * it moved.
 */
@Composable
private fun PlacementGuide(watch: RoadWatch, up: StateFlow<FloatArray?>, moved: Boolean, onDone: () -> Unit, onLater: () -> Unit) {
    val context = LocalContext.current
    val view by watch.view.collectAsState()
    val gravity by up.collectAsState()
    val displayDeg = ContextCompat.getDisplayOrDefault(context).rotation * 90
    val reading = gravity?.let { Mount.read(it, displayDeg, view.vfovDeg) }
    val dashboardOk = view.dashboardTop?.let { 1f - it <= Mount.MAX_DASHBOARD }
    val pillarOk = view.pillar?.let { it <= Mount.MAX_PILLAR }
    val allOk = reading != null && reading.level && reading.aimed && dashboardOk != false && pillarOk != false
    val keep = {
        reading?.let { watch.setHorizon(it.horizonY) }
        view.dashboardTop?.let { if (it < 0.98f) watch.setBonnet(it - 0.01f) }
        gravity?.let { watch.placed(it.copyOf()) }
        onDone()
    }
    LaunchedEffect(allOk) {
        if (allOk) {
            delay(KEEP_AFTER_MS)
            keep()
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val frame = frameRect(w, h, view.frameW, view.frameH)
        Canvas(Modifier.fillMaxSize()) {
            // Where the horizon belongs, and where gravity says it is, leaning as the phone leans.
            drawRect(
                Color(0xFF2E7D32).copy(alpha = 0.18f),
                topLeft = Offset(frame.left, frame.top + Mount.HORIZON_TOP * frame.height),
                size = GeoSize(frame.width, (Mount.HORIZON_BOTTOM - Mount.HORIZON_TOP) * frame.height)
            )
            reading?.let { r ->
                val cy = frame.top + r.horizonY * frame.height
                val dy = tan(Math.toRadians(r.rollDeg.toDouble())).toFloat() * frame.width / 2
                drawLine(
                    if (r.level && r.aimed) CompanionColors.Teal else CompanionColors.Amber,
                    Offset(frame.left, cy - dy), Offset(frame.right, cy + dy), strokeWidth = 8f
                )
            }
        }
        Surface(
            color = Color.Black.copy(alpha = 0.7f), shape = RoundedCornerShape(14.dp),
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp).widthIn(max = 420.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    stringResource(if (moved) R.string.road_place_moved else R.string.road_place_title),
                    color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold
                )
                PlaceRow(reading?.level, when {
                    reading == null || reading.level -> R.string.road_place_level_ok
                    reading.rollDeg > 0f -> R.string.road_place_level_right
                    else -> R.string.road_place_level_left
                })
                PlaceRow(reading?.aimed, when {
                    reading == null || reading.aimed -> R.string.road_place_aim_ok
                    reading.horizonY > Mount.HORIZON_BOTTOM -> R.string.road_place_aim_down
                    else -> R.string.road_place_aim_up
                })
                PlaceRow(dashboardOk, when (dashboardOk) {
                    null -> R.string.road_place_dark
                    true -> R.string.road_place_dash_ok
                    false -> R.string.road_place_dash
                })
                PlaceRow(pillarOk, when (pillarOk) {
                    null -> R.string.road_place_dark
                    true -> R.string.road_place_pillar_ok
                    false -> R.string.road_place_pillar
                })
                Text(stringResource(R.string.road_place_keeps), color = CompanionColors.Muted, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onLater) { Text(stringResource(R.string.road_place_later)) }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = keep) { Text(stringResource(R.string.road_place_done)) }
                }
            }
        }
    }
}

/** One check of the guide: green when good, amber with what to do, grey when it can't be told. */
@Composable
private fun PlaceRow(ok: Boolean?, text: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val color = when (ok) {
            true -> CompanionColors.Teal
            false -> CompanionColors.Amber
            null -> CompanionColors.Muted
        }
        Box(Modifier.size(12.dp).background(color, CircleShape))
        Spacer(Modifier.width(10.dp))
        Text(stringResource(text), color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
}

/** All good this long, the guide keeps the placing by itself. */
private const val KEEP_AFTER_MS = 3_000L

/** Linked to a car, the screen dims after this long. */
private const val AUTO_DIM_MS = 30_000L
/** Under this, with no charger, the recorder stops so Road watch itself lasts longer. */
private const val RECORDER_MIN_PERCENT = 10
/** Under this, with no charger, the screen says to plug the phone in. */
private const val PLUG_IN_PERCENT = 20

/** The battery as a share and whether it charges, or null when Android doesn't say. */
private fun batteryNow(context: Context): Pair<Int, Boolean>? {
    val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
    val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return null
    val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL ||
        i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    return level * 100 / scale to charging
}

/** The recorder's light, top right: recording, keeping a clip, or why not. */
@Composable
private fun RecorderBadge(recorder: RoadRecorder, modifier: Modifier) {
    val state by recorder.state.collectAsState()
    val keeping by recorder.keeping.collectAsState()
    val (text, tint) = when {
        state == RoadRecorder.State.OFF -> return
        keeping > 0 -> stringResource(R.string.rec_state_keeping) to CompanionColors.Amber
        state == RoadRecorder.State.RECORDING -> stringResource(R.string.rec_state_recording) to CompanionColors.Red
        state == RoadRecorder.State.PAUSED_HOT -> stringResource(R.string.rec_state_hot) to CompanionColors.Amber
        state == RoadRecorder.State.PAUSED_FULL -> stringResource(R.string.rec_state_full) to CompanionColors.Amber
        state == RoadRecorder.State.PAUSED_LOW -> stringResource(R.string.rec_state_low) to CompanionColors.Amber
        else -> stringResource(R.string.rec_state_unsupported) to CompanionColors.Muted
    }
    Surface(color = Color.Black.copy(alpha = 0.55f), shape = RoundedCornerShape(12.dp), modifier = modifier) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(tint, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(text, color = Color.White, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The camera's picture, bound once its view exists; the camera then follows the screen's life. */
@Composable
private fun CameraBinder(onCamera: (PreviewView) -> Unit) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx -> PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }.also(onCamera) }
    )
}

/** Where the upright frame is drawn on a [w] x [h] screen, fitted in the middle as the preview is. */
private fun frameRect(w: Float, h: Float, frameW: Int, frameH: Int): Rect {
    val scale = minOf(w / frameW, h / frameH)
    val fw = frameW * scale
    val fh = frameH * scale
    return Rect(Offset((w - fw) / 2, (h - fh) / 2), GeoSize(fw, fh))
}

@Composable
private fun RoadDrawing(watch: RoadWatch, shown: RoadViewKind, onTap: () -> Unit) {
    val hud = shown == RoadViewKind.HUD
    val drawn = shown != RoadViewKind.CAMERA && !hud
    val view by watch.view.collectAsState()
    // The learned horizon, or where the driver is dragging it.
    var dragged by remember { mutableStateOf<Float?>(null) }
    val horizon = dragged ?: view.band.horizonY
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val frame = frameRect(w, h, view.frameW, view.frameH)
        fun at(x: Float, y: Float) = Offset(frame.left + x * frame.width, frame.top + y * frame.height)
        val warn = view.warning
        val standing = watch.test || (view.speedKmh ?: 0f) < STILL_KMH
        if (shown == RoadViewKind.SCENE || shown == RoadViewKind.SEAT || shown == RoadViewKind.MAP)
            DrawnScene(view, Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onTap() } }, seat = shown == RoadViewKind.SEAT, map = shown == RoadViewKind.MAP)
        else if (drawn) RoadDrawn(view, Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onTap() } })
        else Canvas(
            Modifier.fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { onTap() } }
                .pointerInput(frame, standing) {
                    // Only while the car stands (or in a test): a stray touch on the move shifted every distance.
                    if (!standing) return@pointerInput
                    detectVerticalDragGestures(
                        onDragStart = { dragged = watch.band.horizonY },
                        onDragEnd = { dragged?.let(watch::setHorizon); dragged = null },
                        onDragCancel = { dragged = null }
                    ) { _, dy ->
                        dragged = ((dragged ?: watch.band.horizonY) + dy / frame.height).coerceIn(0.25f, 0.7f)
                    }
                }
        ) {
            if (hud) {
                // The HUD view: what is read in the picture lit up on it ([RoadHud]), placed over the frame.
                val path = androidx.compose.ui.graphics.Path()
                for (s in com.openauto.dash.roadwatch.RoadHud.paint(view.band, view.lane, view.found, view.lead, warn, view.picture, view.carX, frame.width, frame.height, view.seen, view.outlines)) {
                    if (s !is com.openauto.dash.roadwatch.RoadShape.Poly) continue
                    val p = s.points
                    path.rewind()
                    path.moveTo(frame.left + p[0], frame.top + p[1])
                    for (i in 2 until p.size step 2) path.lineTo(frame.left + p[i], frame.top + p[i + 1])
                    path.close()
                    drawPath(path, Color(s.argb))
                }
                return@Canvas
            }
            // The horizon, to drag where the road meets the sky.
            val hy = frame.top + horizon * frame.height
            drawLine(
                Color.White.copy(alpha = 0.7f), Offset(frame.left, hy), Offset(frame.right, hy), strokeWidth = 3f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f))
            )
            val band = view.band
            val laneColor = when (warn) {
                RoadWarning.LANE_LEFT, RoadWarning.LANE_RIGHT -> CompanionColors.Amber
                else -> CompanionColors.Teal
            }
            listOfNotNull(view.lane.left, view.lane.right).forEach { line ->
                drawLine(laneColor, at(line.topX, band.topY), at(line.bottomX, band.bonnetY), strokeWidth = 10f)
            }
            view.lead?.let { lead ->
                val b = lead.box
                val color = if (warn == RoadWarning.COLLISION || warn == RoadWarning.TOO_CLOSE) CompanionColors.Red else Color.White
                drawRect(
                    color, topLeft = at(b.left, b.top),
                    size = GeoSize(b.width * frame.width, b.height * frame.height), style = Stroke(width = 6f)
                )
            }
            if (warn == RoadWarning.COLLISION) drawRect(CompanionColors.Red.copy(alpha = 0.28f), frame.topLeft, frame.size)
        }
        if (!drawn) view.lead?.let { lead ->
            val p = at(lead.box.left, lead.box.bottom)
            Surface(
                color = Color.Black.copy(alpha = 0.6f), shape = RoundedCornerShape(8.dp),
                modifier = Modifier.padding(
                    start = with(density) { p.x.coerceAtLeast(0f).toDp() },
                    top = with(density) { (p.y + 6f).coerceAtMost(h - 120f).toDp() }
                )
            ) {
                Text(
                    stringResource(R.string.road_lead_m, lead.distanceM.roundToInt()), color = Color.White,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
        // Over the camera's picture a warning takes the middle of the screen; over a drawn view, which shows it on the road
        // itself, it stands at the top, small, and leaves the car in sight.
        val tall = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
        // The HUD view says how things stand all along, in a line at the top: the way clear, or what to do.
        if (hud) {
            val status = com.openauto.dash.roadwatch.RoadHud.status(warn)
            Surface(color = Color.Black.copy(alpha = 0.65f), shape = RoundedCornerShape(8.dp), modifier = Modifier.align(Alignment.TopCenter).padding(top = if (tall) 170.dp else 14.dp)) {
                Text(
                    stringResource(
                        when (status) {
                            com.openauto.dash.roadwatch.RoadHud.Status.CLEAR -> R.string.road_hud_clear
                            com.openauto.dash.roadwatch.RoadHud.Status.STEER_LEFT -> R.string.road_hud_left
                            com.openauto.dash.roadwatch.RoadHud.Status.STEER_RIGHT -> R.string.road_hud_right
                            com.openauto.dash.roadwatch.RoadHud.Status.TOO_CLOSE -> R.string.road_warn_close
                            com.openauto.dash.roadwatch.RoadHud.Status.COLLISION -> R.string.road_warn_collision
                        }
                    ),
                    color = when (status) {
                        com.openauto.dash.roadwatch.RoadHud.Status.CLEAR -> Color.White
                        com.openauto.dash.roadwatch.RoadHud.Status.COLLISION -> CompanionColors.Red
                        else -> CompanionColors.Amber
                    },
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
        } else warn?.let {
            if (drawn) RoadWarningBanner(it, Modifier.align(Alignment.TopCenter).padding(top = if (tall) 170.dp else 14.dp), small = true)
            else RoadWarningBanner(it, Modifier.align(Alignment.Center))
        }
        val limit = view.signKmh
        when {
            // Under the recorder's badge, not on it.
            limit != null -> SignBadge(limit, Modifier.align(Alignment.TopEnd).padding(top = 68.dp, end = 16.dp))
            view.signEnd -> EndBadge(Modifier.align(Alignment.TopEnd).padding(top = 68.dp, end = 16.dp))
        }
    }
}

/** The sign that ended the limit, drawn as the sign: a bar across an empty face. */
@Composable
private fun EndBadge(modifier: Modifier) {
    Canvas(modifier.size(64.dp).background(Color.White, CircleShape).border(3.dp, Color.Black, CircleShape)) {
        val inset = size.minDimension * 0.18f
        drawLine(Color.Black, Offset(inset, size.height - inset), Offset(size.width - inset, inset), strokeWidth = size.minDimension * 0.11f)
    }
}

/** The speed limit last read off a sign, drawn as the sign. */
@Composable
private fun SignBadge(kmh: Int, modifier: Modifier) {
    Box(
        modifier.size(64.dp).background(Color.White, CircleShape).border(7.dp, Color(0xFFD32F2F), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(kmh.toString(), color = Color.Black, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun RoadWarningBanner(warning: RoadWarning, modifier: Modifier, small: Boolean = false) {
    val text = stringResource(
        when (warning) {
            RoadWarning.COLLISION -> R.string.road_warn_collision
            RoadWarning.LANE_LEFT, RoadWarning.LANE_RIGHT -> R.string.road_warn_lane
            RoadWarning.TOO_CLOSE -> R.string.road_warn_close
            RoadWarning.MOVED_OFF -> R.string.road_warn_moved_off
            RoadWarning.GREEN_LIGHT -> R.string.road_warn_green
        }
    )
    val tint = if (warning == RoadWarning.COLLISION) CompanionColors.Red else CompanionColors.Amber
    Surface(color = tint, shape = RoundedCornerShape(18.dp), modifier = modifier) {
        Text(
            text, color = CompanionColors.Background, style = if (small) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold, modifier = if (small) Modifier.padding(horizontal = 20.dp, vertical = 8.dp) else Modifier.padding(horizontal = 28.dp, vertical = 14.dp)
        )
    }
}

// Kotlin's OptIn by name: this file's OptIn import is androidx's, for the Camera2 interop.
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoadControls(
    watch: RoadWatch,
    recorder: StateFlow<RoadRecorder?>,
    dimmed: Boolean,
    setDimmed: (Boolean) -> Unit,
    battery: Pair<Int, Boolean>?,
    onModel: () -> Unit,
    onClose: () -> Unit,
    onPlace: () -> Unit,
    /** The view shown; null while the drawn views aren't offered. */
    shown: RoadViewKind?,
    onShown: (RoadViewKind) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Of the per-frame view only the three things shown here, so the controls don't recompose with every frame.
    fun shown(v: RoadView) = Triple(v.lane.lines > 0, v.speedKmh?.roundToInt(), v.horizonSet)
    val (laneSeen, speedKmh, horizonSet) = remember(watch) { watch.view.map(::shown).distinctUntilChanged() }.collectAsState(shown(watch.view.value)).value
    val rec by recorder.collectAsState()
    val link by LinkServer.state.collectAsState()
    val model by RoadModel.state.collectAsState()
    LaunchedEffect(Unit) { RoadModel.check(context) }
    val tall = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    Box(Modifier.fillMaxSize().padding(16.dp)) {
        // What it reads, top left: the car it warns, the lane, the vehicle finder.
        Column(Modifier.align(Alignment.TopStart), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(color = Color.Black.copy(alpha = 0.55f), shape = RoundedCornerShape(12.dp)) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                val l = link
                Text(
                    if (l is LinkState.Connected) stringResource(R.string.road_linked, l.unitName) else stringResource(R.string.road_not_linked),
                    color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold
                )
                Text(
                    if (laneSeen) stringResource(R.string.road_lane_seen) else stringResource(R.string.road_lane_looking),
                    color = CompanionColors.Muted, style = MaterialTheme.typography.bodySmall
                )
                speedKmh?.let {
                    Text(stringResource(R.string.road_speed, it), color = CompanionColors.Muted, style = MaterialTheme.typography.bodySmall)
                }
                if (!horizonSet) Text(stringResource(R.string.road_horizon_hint), color = CompanionColors.Muted, style = MaterialTheme.typography.bodySmall)
                battery?.let { (percent, charging) ->
                    if (!charging && percent < PLUG_IN_PERCENT) {
                        Text(stringResource(R.string.road_plug_in, percent), color = CompanionColors.Amber, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        if (shown != null && tall) { ViewPicker(shown, onShown); if (shown == RoadViewKind.SCENE || shown == RoadViewKind.SEAT) StylePicker() }
        // In a test: the angle of the video's camera, to set until a car's distance reads right.
        if (watch.test) {
            var angle by remember { mutableStateOf(watch.testHfov) }
            Surface(color = Color.Black.copy(alpha = 0.55f), shape = RoundedCornerShape(12.dp)) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).width(220.dp)) {
                    Text(stringResource(R.string.road_test_angle, angle.roundToInt()), color = Color.White, style = MaterialTheme.typography.bodySmall)
                    Slider(value = angle, onValueChange = { angle = it; watch.testHfov = it }, valueRange = 50f..150f)
                }
            }
        }
        }
        rec?.let { RecorderBadge(it, Modifier.align(Alignment.TopEnd)) }
        // The foot of the screen is where a drawn view has the car: the views' picker keeps to its left corner and the
        // buttons, small and round, to its right one. Upright, where the foot is narrow, the picker goes under the status.
        if (shown != null && !tall) Column(Modifier.align(Alignment.BottomStart), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (shown == RoadViewKind.SCENE || shown == RoadViewKind.SEAT) StylePicker()
            ViewPicker(shown, onShown)
        }
        Row(Modifier.align(Alignment.BottomEnd), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val r = rec
            val recState = r?.state?.collectAsState()?.value
            when (val m = model) {
                ModelDownload.State.Ready -> Unit
                is ModelDownload.State.Getting -> Text(
                    stringResource(R.string.road_model_getting, (m.done * 100).roundToInt()), color = Color.White,
                    style = MaterialTheme.typography.bodySmall
                )
                else -> FilledTonalButton(onClick = { scope.launch { if (RoadModel.get(context)) onModel() } }) {
                    Icon(Icons.Filled.DirectionsCar, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (m == ModelDownload.State.Failed) R.string.road_model_retry else R.string.road_model_get))
                }
            }
            if (r != null && recState == RoadRecorder.State.RECORDING) {
                FilledTonalIconButton(onClick = { r.keep("button") }) { Icon(Icons.Filled.Videocam, contentDescription = stringResource(R.string.rec_keep)) }
            }
            // On the 3D road: the driver's own car, shown or left out.
            if (shown == RoadViewKind.SCENE || shown == RoadViewKind.MAP) {
                val car by RoadViewChoice.car.collectAsState()
                FilledTonalIconButton(onClick = { RoadViewChoice.setCar(context, !car) }) {
                    Icon(Icons.Filled.DirectionsCar, contentDescription = stringResource(R.string.road_own_car), modifier = Modifier.alpha(if (car) 1f else 0.35f))
                }
            }
            FilledTonalIconButton(onClick = onPlace) { Icon(Icons.Filled.Straighten, contentDescription = stringResource(R.string.road_place_button)) }
            FilledTonalIconButton(onClick = { setDimmed(!dimmed) }) {
                Icon(if (dimmed) Icons.Filled.BrightnessHigh else Icons.Filled.BrightnessLow, contentDescription = stringResource(if (dimmed) R.string.road_bright else R.string.road_dim))
            }
            FilledIconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.road_stop)) }
        }
    }
}

/** How the 3D road is made and painted ([RoadStyle]), to try one against another. */
@Composable
private fun StylePicker(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val style by RoadViewChoice.style.collectAsState()
    Surface(color = Color.Black.copy(alpha = 0.55f), shape = RoundedCornerShape(24.dp), modifier = modifier) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            RoadStyle.entries.forEach { s ->
                val label = stringResource(
                    when (s) {
                        RoadStyle.FLAT -> R.string.road_style_flat
                        RoadStyle.SOLID -> R.string.road_style_solid
                        RoadStyle.LIVE -> R.string.road_style_live
                    }
                )
                if (s == style) FilledTonalButton(onClick = {}) { Text(label) }
                else TextButton(onClick = { RoadViewChoice.setStyle(context, s) }) { Text(label, color = Color.White) }
            }
        }
    }
}

/** The views side by side, the one shown filled in; slid sideways where the screen is too narrow for them all. */
@Composable
private fun ViewPicker(shown: RoadViewKind, onShown: (RoadViewKind) -> Unit, modifier: Modifier = Modifier) {
    Surface(color = Color.Black.copy(alpha = 0.55f), shape = RoundedCornerShape(24.dp), modifier = modifier) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            RoadViewKind.entries.forEach { kind ->
                val label = stringResource(
                    when (kind) {
                        RoadViewKind.CAMERA -> R.string.road_view_camera
                        RoadViewKind.HUD -> R.string.road_view_hud
                        RoadViewKind.DRAWN -> R.string.road_view_drawn
                        RoadViewKind.SCENE -> R.string.road_view_scene
                        RoadViewKind.SEAT -> R.string.road_view_seat
                        RoadViewKind.MAP -> R.string.road_view_map
                    }
                )
                if (kind == shown) FilledTonalButton(onClick = {}) { Text(label) }
                else TextButton(onClick = { onShown(kind) }) { Text(label, color = Color.White) }
            }
        }
    }
}

/**
 * Road watch's zoom on the main camera. On the user's recorded drives (2026-10-26) a 1.3 zoom found the
 * car ahead at 50 to 80 m 80 % of the time against 60 %, invented half as many boxes and gave 13 false
 * collision warnings against 15, signs as readable; the lane lines came out better on some drives,
 * worse on others.
 */
private const val ROAD_ZOOM = 1.3f
/** How much less the camera exposes at night, in EV (stops). */
private const val NIGHT_EV = -0.5f
