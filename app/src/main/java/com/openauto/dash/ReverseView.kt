package com.openauto.dash

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import android.view.Gravity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openauto.dash.vehicle.K
import com.openauto.dash.vehicle.Vehicle
import com.openauto.dash.vehicle.reversingFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/*
 * Dashwheel's reverse view, over the ROM's reversing camera (com.qf.backcar,
 * which keeps showing the picture): guide lines coloured by distance, lines
 * that bend with the steering wheel, the parking radar and the driver's car
 * from above. Drawn through the accessibility service, the only window above
 * the camera ([AlertWindow]); up while reverse is engaged, gone with it.
 *
 * The steering angle comes from the car app's own broadcast for its guide
 * lines ([K.STEERING_ANGLE]), which it only sends while those lines are on;
 * with them off, from the line picture the car app saves at every step of the
 * wheel. Hidden from here, it's also read, finer, from the car app's log of
 * the CAN box's frames (root, see [StockLines]).
 */

internal enum class ReverseLayout(val titleRes: Int) {
    BOTH(R.string.reverse_layout_both),
    CAMERA(R.string.reverse_layout_camera),
    RADAR(R.string.reverse_layout_radar)
}

/**
 * How the radar looks in the reverse view: on the ground the camera filmed,
 * on plain dark, or as the parking radar alert draws it ([RadarFromAbove]).
 */
internal enum class ReverseRadarLook(val titleRes: Int, val hintRes: Int) {
    GROUND(R.string.reverse_radar_ground, R.string.reverse_radar_ground_hint),
    PLAIN(R.string.reverse_radar_plain, R.string.reverse_radar_plain_hint),
    ALERT(R.string.reverse_radar_alert, R.string.reverse_radar_alert_hint)
}

/** Where the radar sits over the camera picture (#125): a strip along the bottom, or a box on the right. */
internal enum class RadarSpot(val titleRes: Int) {
    BOTTOM(R.string.reverse_radar_spot_bottom),
    RIGHT(R.string.reverse_radar_spot_right),
    BOTTOM_RIGHT(R.string.reverse_radar_spot_bottom_right)
}

/**
 * Where the guide lines sit on the camera picture, set on the reverse screen
 * itself: [shift] moves them sideways (a share of the screen width), [bumper]
 * and [far] are the heights of the 0 m and 3 m lines, [width] the car's width
 * at the bumper; [mirror] bends the steering lines the other way, [steer]
 * bends them more or less than the car says (a box that counts the wheel in
 * other units), and [flipPicture] turns Dashwheel's own picture left to
 * right on top of what the car app does ([ReverseCamera.flips]).
 */
internal data class ReverseCalibration(
    val shift: Float = 0f,
    val bumper: Float = 0.94f,
    val far: Float = 0.50f,
    val width: Float = 0.60f,
    val mirror: Boolean = false,
    /** The wide-angle lens's bend: negative pulls the picture's edges in, as a fish-eye shows them. */
    val lens: Float = 0f,
    val steer: Float = 1f,
    val flipPicture: Boolean = false
)

/** The car's shape for the lines, in metres: the user's C4 Picasso until the car profile carries it. */
internal object CarShape {
    const val WIDTH = 1.83f
    const val LENGTH = 4.59f
    const val WHEELBASE = 2.73f
    const val REAR_OVERHANG = 0.95f
    /** Steering wheel degrees per road wheel degree: 545° at full lock, about 33° at the wheels. */
    const val STEERING_RATIO = 16.5f
}

internal object ReverseView {
    private const val TAG = "ReverseView"
    private const val PREFS = "reverse_view"
    private const val PREVIEW_MS = 20_000L
    /** The C4 Picasso's tailgate, measured from its hinge to its edge: about 95 cm behind the bumper when open. */
    const val DEFAULT_TAILGATE_M = 0.95f
    /** Saved for a second screen that keeps its page in reverse (nothing saved: the default, on). */
    private const val SECOND_SCREEN_OFF = "OFF"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false
    private var window: AlertWindow? = null
    private var previewJob: Job? = null

    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _layout = MutableStateFlow(ReverseLayout.BOTH)
    val layout: StateFlow<ReverseLayout> = _layout.asStateFlow()

    private val _calibration = MutableStateFlow(ReverseCalibration())
    val calibration: StateFlow<ReverseCalibration> = _calibration.asStateFlow()

    private val _ownCamera = MutableStateFlow(false)
    /** Experimental: Dashwheel shows the camera's picture itself ([ReverseCamera]). */
    val ownCamera: StateFlow<Boolean> = _ownCamera.asStateFlow()

    private val _voiceQuiet = MutableStateFlow(true)
    /**
     * The car's voice holds what it has to say while reversing, so the parking
     * sensors are heard, and says it after ([AlertVoice], [CarVoice.hold]); off,
     * it keeps talking. On by default, and set here, with the reverse view's
     * settings, whether or not the view itself is on.
     */
    val voiceQuiet: StateFlow<Boolean> = _voiceQuiet.asStateFlow()

    private val _hideStock = MutableStateFlow(false)
    /** The car app's own lines are off: the angle is read from its log. */
    val hideStock: StateFlow<Boolean> = _hideStock.asStateFlow()

    private val _secondScreen = MutableStateFlow<ReverseLayout?>(ReverseLayout.BOTH)
    /**
     * What the second screen shows while reversing, in place of its page; null: its page stays.
     * Camera and radar until the driver says otherwise: the second screen turns to it by itself.
     */
    val secondScreen: StateFlow<ReverseLayout?> = _secondScreen.asStateFlow()

    /** For a report: a reverse with no picture of Dashwheel's is this view off, or its own camera off, as often as a fault. */
    fun describe(): String =
        "${if (_on.value) "on" else "off"}, layout ${_layout.value}, own camera ${_ownCamera.value}, " +
            "car app's lines hidden ${_hideStock.value}, second screen ${_secondScreen.value ?: "its page"}, shown now ${_covering.value}"

    private val _radarLook = MutableStateFlow(ReverseRadarLook.GROUND)
    val radarLook: StateFlow<ReverseRadarLook> = _radarLook.asStateFlow()

    private val _radarOverPicture = MutableStateFlow(false)
    /** The "Camera" layout with the radar see-through over the picture, while a sensor sees something (#125). */
    val radarOverPicture: StateFlow<Boolean> = _radarOverPicture.asStateFlow()

    private val _radarSpot = MutableStateFlow(RadarSpot.BOTTOM)
    val radarSpot: StateFlow<RadarSpot> = _radarSpot.asStateFlow()

    private val _tailgate = MutableStateFlow(DEFAULT_TAILGATE_M)
    /** Room the tailgate needs behind the bumper to open, in metres; 0 hides its line. */
    val tailgate: StateFlow<Float> = _tailgate.asStateFlow()

    /** The lines are being lined up on the reverse screen. */
    val adjusting = MutableStateFlow(false)

    private val previewSteering = MutableStateFlow<Float?>(null)
    private val previewRadar = MutableStateFlow<Radar?>(null)
    private val _preview = MutableStateFlow(false)
    /** Tried from the settings: made-up steering and sensors, no camera. */
    val preview: StateFlow<Boolean> = _preview.asStateFlow()

    /** The reverse view is wanted on screen now. */
    val wanted: StateFlow<Boolean> =
        combine(_on, reversingFlow(), _preview) { on, reversing, preview -> preview || on && reversing }
            .stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * What the second screen shows now ([ReverseSecondScreen]): in reverse gear,
     * whether or not the head unit shows Dashwheel's reverse view. A screen
     * that draws its own pages (the Pi's map) is streamed the head unit's
     * picture for it while it lasts ([SecondScreenRules.output]). Its camera
     * picture is the head unit's ([ReverseCamera.mirror]): without it, the radar.
     */
    val secondScreenShown: StateFlow<ReverseLayout?> =
        combine(reversingFlow(), _preview, _secondScreen, SecondScreenStore.config) { reversing, preview, shown, config ->
            // Whether the screen streams or draws its own cluster: in reverse it streams this ([SecondScreenRules.output]).
            shown?.takeIf { (reversing || preview) && config.mode != SecondScreenMode.OFF }
        }.stateIn(scope, SharingStarted.Eagerly, null)

    private val _covering = MutableStateFlow(false)
    /** The reverse view is up: the radar alert stays away ([RadarOverlay]). */
    val covering: StateFlow<Boolean> = _covering.asStateFlow()

    /** Steering wheel degrees, right positive, scaled and mirrored if asked. */
    val steering: StateFlow<Float?> =
        combine(Vehicle.bus.value(K.STEERING_ANGLE).map { it?.toFloat() }, previewSteering, _preview, _calibration) { real, fake, preview, cal ->
            (if (preview) fake else real?.times(cal.steer))?.let { if (cal.mirror) -it else it }
        }.stateIn(scope, SharingStarted.Eagerly, null)

    val radar: StateFlow<Radar?> =
        combine(Vehicle.bus.value(K.RADAR), previewRadar, _preview) { real, fake, preview -> if (preview) fake else real }
            .stateIn(scope, SharingStarted.Eagerly, null)

    fun start(context: Context) {
        CarPaintStore.load(context)
        if (started) return
        started = true
        val app = AppLanguage.wrap(context.applicationContext)
        load(app)
        ParkingMotion.start()
        ReverseCamera.watch(app)
        scope.launch {
            wanted.collect { want ->
                if (want) {
                    val w = window ?: AlertWindow(app, "reverse", Gravity.TOP or Gravity.START, aboveCamera = { true }).also { window = it }
                    _covering.value = w.canShow() && w.show(AlertStyle.FULL) { ReverseScreen() }
                } else {
                    adjusting.value = false
                    ReverseCamera.reverseEnded()
                    window?.hide()
                    _covering.value = false
                }
            }
        }
        // The camera's picture copied for the second screen only while it shows it.
        scope.launch {
            secondScreenShown.collect { ReverseCamera.setMirror(it == ReverseLayout.CAMERA || it == ReverseLayout.BOTH) }
        }
        // The car app's log is only read while it's needed: reversing with its lines hidden.
        scope.launch {
            combine(reversingFlow(), _hideStock, _on) { r, hide, on -> r && hide && on }.collect { read ->
                if (read) StockLines.readAngles(app) else StockLines.stopReading()
            }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(context: Context) {
        val p = prefs(context)
        _on.value = p.getBoolean("on", false)
        _layout.value = runCatching { ReverseLayout.valueOf(p.getString("layout", null) ?: "") }.getOrDefault(ReverseLayout.BOTH)
        _hideStock.value = p.getBoolean("hide_stock", false)
        _voiceQuiet.value = p.getBoolean("voice_quiet", true)
        // The own picture takes the camera from the car app as root: never in the Play edition.
        _ownCamera.value = Edition.full && p.getBoolean("own_camera", false)
        _tailgate.value = p.getFloat("tailgate", DEFAULT_TAILGATE_M)
        _radarLook.value = ReverseRadarLook.entries.firstOrNull { it.name == p.getString("radar_look", null) } ?: ReverseRadarLook.GROUND
        _radarOverPicture.value = p.getBoolean("radar_over_picture", false)
        _radarSpot.value = RadarSpot.entries.firstOrNull { it.name == p.getString("radar_spot", null) } ?: RadarSpot.BOTTOM
        _secondScreen.value = when (val saved = p.getString("second_screen", null)) {
            null -> ReverseLayout.BOTH
            SECOND_SCREEN_OFF -> null
            else -> ReverseLayout.entries.firstOrNull { it.name == saved } ?: ReverseLayout.BOTH
        }
        val d = ReverseCalibration()
        _calibration.value = ReverseCalibration(
            shift = p.getFloat("shift", d.shift),
            bumper = p.getFloat("bumper", d.bumper),
            far = p.getFloat("far", d.far),
            width = p.getFloat("width", d.width),
            lens = p.getFloat("lens", d.lens),
            mirror = p.getBoolean("mirror", d.mirror),
            steer = p.getFloat("steer", d.steer),
            flipPicture = p.getBoolean("flip_picture", d.flipPicture)
        )
    }

    fun setOn(context: Context, on: Boolean) {
        _on.value = on
        prefs(context).edit().putBoolean("on", on).apply()
        // The radar arrives with the car app's sharing, which this switch may be the first to need.
        if (on) CarBox.register(context)
    }

    fun setTailgate(context: Context, metres: Float) {
        _tailgate.value = metres
        prefs(context).edit().putFloat("tailgate", metres).apply()
    }

    fun setVoiceQuiet(context: Context, quiet: Boolean) {
        _voiceQuiet.value = quiet
        prefs(context).edit().putBoolean("voice_quiet", quiet).apply()
    }

    /**
     * Back to the car as it was before Dashwheel: its own camera picture, its
     * own lines, and no reverse view over them. False when the car app's lines
     * stayed hidden (no root to bring them back); the rest is done either way.
     */
    suspend fun backToCar(context: Context): Boolean {
        setOwnCamera(context, false)
        val lines = !_hideStock.value || setHideStock(context, false)
        setOn(context, false)
        return lines
    }

    fun setOwnCamera(context: Context, own: Boolean) {
        if (Edition.play) return
        _ownCamera.value = own
        prefs(context).edit().putBoolean("own_camera", own).apply()
    }

    fun setSecondScreen(context: Context, shown: ReverseLayout?) {
        _secondScreen.value = shown
        prefs(context).edit().putString("second_screen", shown?.name ?: SECOND_SCREEN_OFF).apply()
    }

    fun setRadarSpot(context: Context, spot: RadarSpot) {
        _radarSpot.value = spot
        prefs(context).edit().putString("radar_spot", spot.name).apply()
    }

    fun setRadarOverPicture(context: Context, over: Boolean) {
        _radarOverPicture.value = over
        prefs(context).edit().putBoolean("radar_over_picture", over).apply()
    }

    fun setRadarLook(context: Context, look: ReverseRadarLook) {
        _radarLook.value = look
        prefs(context).edit().putString("radar_look", look.name).apply()
    }

    fun setLayout(context: Context, layout: ReverseLayout) {
        _layout.value = layout
        prefs(context).edit().putString("layout", layout.name).apply()
    }

    fun setCalibration(context: Context, c: ReverseCalibration) {
        val fixed = c.copy(
            shift = c.shift.coerceIn(-0.3f, 0.3f),
            bumper = c.bumper.coerceIn(0.5f, 1.1f),
            far = c.far.coerceIn(0.1f, c.bumper.coerceIn(0.5f, 1.1f) - 0.05f),
            width = c.width.coerceIn(0.2f, 1.2f),
            lens = c.lens.coerceIn(-0.6f, 0.3f),
            steer = c.steer.coerceIn(MIN_STEER, MAX_STEER)
        )
        _calibration.value = fixed
        prefs(context).edit()
            .putFloat("shift", fixed.shift).putFloat("bumper", fixed.bumper).putFloat("far", fixed.far)
            .putFloat("width", fixed.width).putBoolean("mirror", fixed.mirror).putFloat("lens", fixed.lens)
            .putFloat("steer", fixed.steer).putBoolean("flip_picture", fixed.flipPicture)
            .apply()
    }

    /** Hides or brings back the car app's lines; false when it couldn't (no root). */
    suspend fun setHideStock(context: Context, hide: Boolean): Boolean {
        val ok = StockLines.set(context, hide)
        if (ok) {
            _hideStock.value = hide
            prefs(context).edit().putBoolean("hide_stock", hide).apply()
        }
        return ok
    }

    /** Twenty seconds of a made-up parking manoeuvre, without the camera. */
    fun tryIt() {
        previewJob?.cancel()
        _preview.value = true
        ParkingMotion.previewBegin()
        previewJob = scope.launch {
            // The monotonic clock: GPS sets the wall clock mid-preview.
            val t0 = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                val t = (android.os.SystemClock.elapsedRealtime() - t0).toFloat()
                if (t > PREVIEW_MS) break
                previewSteering.value = 380f * sin(t / 8_000f * 2f * PI.toFloat())
                // Backing up 3 m in the 20 s, slowly.
                ParkingMotion.previewStep(-0.015f)
                // The ground the camera would film, five times a second like the real one.
                if ((t / 100f).toInt() % 2 == 0) ParkingMotion.pose.value?.let { GroundMemory.previewPaint(it) }
                // Something closing in behind, slightly right of the middle.
                val level = (10f - t / PREVIEW_MS * 9.5f).toInt().coerceIn(1, 10)
                previewRadar.value = Radar(
                    front = List(6) { null },
                    rear = listOf(null, (level + 4).clear(), (level + 1).clear(), level, (level + 3).clear(), null),
                    left = List(4) { null },
                    right = List(4) { null }
                )
                delay(100)
            }
            stopTrying()
        }
    }

    fun stopTrying() {
        previewJob?.cancel()
        previewJob = null
        if (_preview.value) ParkingMotion.previewEnd()
        _preview.value = false
        previewSteering.value = null
        previewRadar.value = null
    }

    /** How far the steering lines can be scaled: a fifth to eight times what the car says. */
    const val MIN_STEER = 0.2f
    const val MAX_STEER = 8f

    /** Beyond the farthest level a sensor sees nothing. */
    private fun Int.clear(): Int = if (this > Radar.MAX_LEVEL) 0 else this

    internal fun log(msg: String, e: Throwable? = null) = Log.w(TAG, msg, e)
}

/**
 * The car app's own guide lines on the camera: its moving lines (the global
 * KeyTrackSwitch, which also stops its steering broadcast) and its fixed ones
 * (persist.sys.trace_enable). Hidden, the angle is read from the car app's
 * log, where it writes every frame from the CAN box: 0x29 (0.1°, left
 * positive) around reverse, 0x7d 08 (whole degrees, right positive) whenever
 * the wheel turns. Reading another app's log takes READ_LOGS, granted here
 * through the root shell.
 */
internal object StockLines {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var reader: Job? = null
    private var process: Process? = null

    private val FRAMES = Regex("""fd 0?5 29 ([0-9a-f]{2}) ([0-9a-f]{2})|fd 0?6 7d 08 ([0-9a-f]{2}) ([0-9a-f]{2})""")

    suspend fun set(context: Context, hide: Boolean): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        runCatching {
            if (hide) {
                DockShell.shell(app, "pm grant ${app.packageName} ${Manifest.permission.READ_LOGS}")
                check(app.checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED) { "no log access" }
            }
            DockShell.shell(app, "setprop persist.sys.trace_enable ${!hide}")
            check(RomPopups.writeGlobals(app, mapOf("KeyTrackSwitch" to if (hide) 0 else 1))) { "switch unchanged" }
        }.onFailure { ReverseView.log("could not ${if (hide) "hide" else "show"} the car app's lines", it) }.isSuccess
    }

    fun readAngles(context: Context) {
        if (reader?.isActive == true) return
        if (context.checkSelfPermission(Manifest.permission.READ_LOGS) != PackageManager.PERMISSION_GRANTED) return
        reader = scope.launch {
            runCatching {
                // Only what's written from now on, only the car app's frames.
                val p = ProcessBuilder("logcat", "-v", "raw", "-T", "1", "[VehicleService]:D", "*:S").redirectErrorStream(true).start()
                process = p
                // stopReading ran between the launch and the start: it found no process
                // to end, and this one would have lived on, blocked on a quiet log.
                if (!isActive) {
                    p.destroy()
                    process = null
                    return@launch
                }
                BufferedReader(InputStreamReader(p.inputStream)).use { lines ->
                    while (isActive) {
                        val line = lines.readLine() ?: break
                        if (!line.contains("readdata")) continue
                        // A line can hold several frames: the last angle wins.
                        var deg: Float? = null
                        for (m in FRAMES.findAll(line)) {
                            val g = m.groupValues
                            deg = if (g[1].isNotEmpty()) -int16(g[1], g[2]) / 10f else int16(g[3], g[4]).toFloat()
                        }
                        deg?.let { CarBox.steeringFromLog(it) }
                    }
                }
            }.onFailure { ReverseView.log("log reader stopped", it) }
        }
    }

    fun stopReading() {
        reader?.cancel()
        reader = null
        process?.destroy()
        process = null
    }

    private fun int16(lo: String, hi: String): Int = ((hi.toInt(16) shl 8) or lo.toInt(16)).toShort().toInt()
}

// --- Geometry ---------------------------------------------------------------------------

/** How far the guide lines reach behind the bumper, in metres. */
private const val FAR_M = 3f
/** A made-up camera distance that gives the lines their perspective. */
private const val Z0 = 1f

/**
 * The ground behind the car on the camera picture: [at] puts a point [x]
 * metres right of the car's middle and [z] metres behind the bumper on screen.
 */
internal class Ground(w: Float, h: Float, c: ReverseCalibration) {
    private val cx = w * (0.5f + c.shift)
    private val bottom = h * c.bumper
    private val horizon: Float
    private val halfWidth = w * c.width / 2f
    private val lens = c.lens
    private val mid = Offset(w / 2f, h / 2f)
    private val halfDiagonal2 = (w * w + h * h) / 4f

    init {
        val k = Z0 / (FAR_M + Z0)
        horizon = (h * c.far - bottom * k) / (1f - k)
    }

    fun at(x: Float, z: Float): Offset {
        val f = Z0 / (z.coerceAtLeast(0f) + Z0)
        val p = Offset(cx + x / (CarShape.WIDTH / 2f) * halfWidth * f, horizon + (bottom - horizon) * f)
        if (lens == 0f) return p
        // The lens bends a point towards (or away from) the picture's middle, more the further out it is.
        val d = p - mid
        val bend = 1f + lens * (d.x * d.x + d.y * d.y) / halfDiagonal2
        return mid + d * bend.coerceAtLeast(0.2f)
    }
}

/** [n] points along the ground from ([x0], [z0]) to ([x1], [z1]): a straight line on the ground bends with the lens. */
private fun Ground.along(x0: Float, z0: Float, x1: Float, z1: Float, n: Int = 12): List<Offset> =
    (0..n).map { i -> val t = i / n.toFloat(); at(x0 + (x1 - x0) * t, z0 + (z1 - z0) * t) }

/**
 * Where the rear corner on [side] (-1 left, 1 right) goes as the car backs up
 * [reach] metres with the wheel at [steeringDeg]: (metres right, metres behind
 * the bumper where it started). The rear axle turns about a point level with
 * it, the wheelbase over the road wheels' angle away.
 */
private fun cornerPath(steeringDeg: Float, side: Int, reach: Float = 3.2f, n: Int = 32): List<Pair<Float, Float>> {
    val delta = Math.toRadians((steeringDeg / CarShape.STEERING_RATIO).toDouble())
    val a = side * CarShape.WIDTH / 2f
    val b = CarShape.REAR_OVERHANG
    return (0..n).map { i ->
        val s = reach * i / n
        if (abs(delta) < 1e-3) a to s
        else {
            val r = (CarShape.WHEELBASE / tan(delta)).toFloat()
            val phi = s / r
            val dx = a - r
            val x = r + dx * cos(phi) + b * sin(phi)
            val z = -dx * sin(phi) + b * cos(phi)
            x to z - b
        }
    }
}

// --- Drawing ----------------------------------------------------------------------------

/** Fixed colours: the camera picture is the same in every look. */
private object ReverseInk {
    val Red = Color(0xFFE5484D)
    val Amber = Color(0xFFF5A524)
    val Green = Color(0xFF46B36B)
    val Steer = Color(0xFFFFE14D)
    val Shadow = Color(0xB3000000)
    val Panel = Color(0xF2111315)
    val PanelSolid = Color(0xFF111315)
    val Text = Color(0xFFF1EFE8)
    val Dim = Color(0x40FFFFFF)
    val Chip = Color(0x99000000)
    val Selected = Color(0xFF378ADD)
    val Boot = Color(0xFFB794F6)
}

/** A sensor's colour like the radar alert's: red when close, amber, then green; null when clear. */
private fun levelInk(level: Int?): Color? = when {
    level == null || level !in 1..Radar.MAX_LEVEL -> null
    level <= 3 -> ReverseInk.Red
    level <= 6 -> ReverseInk.Amber
    else -> ReverseInk.Green
}

/** How many of a sensor's four bars are lit: all four when something is right there. */
private fun litBars(level: Int?): Int = when {
    level == null || level !in 1..Radar.MAX_LEVEL -> 0
    level <= 3 -> 4
    level <= 6 -> 3
    level <= 8 -> 2
    else -> 1
}

private fun DrawScope.outlined(path: Path, color: Color, width: Float, shadow: Boolean = true, ink: Boolean = true) {
    if (shadow) drawPath(path, ReverseInk.Shadow, style = Stroke(width + 5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    if (ink) drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun pathOf(points: List<Offset>): Path = Path().apply {
    points.firstOrNull()?.let { moveTo(it.x, it.y) }
    points.drop(1).forEach { lineTo(it.x, it.y) }
}

/**
 * The fixed lines: the car's width out to 3 m, red, amber then green, with
 * a tick at each change. Drawn in two passes around the steering lines
 * ([shadow] under them, the colours over them): with the wheel straight both
 * lie on the same spot, and the distance colours stay visible as a stripe in
 * the yellow.
 */
private fun DrawScope.fixedLines(g: Ground, shadow: Boolean) {
    val half = CarShape.WIDTH / 2f
    val bands = listOf(Triple(0f, 0.5f, ReverseInk.Red), Triple(0.5f, 1.5f, ReverseInk.Amber), Triple(1.5f, FAR_M, ReverseInk.Green))
    val w = 3.dp.toPx()
    for (side in listOf(-1f, 1f)) {
        for ((from, to, color) in bands) outlined(pathOf(g.along(side * half, from, side * half, to)), color, w, shadow, !shadow)
    }
    for ((z, color) in listOf(0.5f to ReverseInk.Red, 1.5f to ReverseInk.Amber, FAR_M to ReverseInk.Green)) {
        for (side in listOf(-1f, 1f)) {
            outlined(pathOf(g.along(side * half, z, side * (half - 0.35f), z, 3)), color, w + 1.dp.toPx(), shadow, !shadow)
        }
    }
}

/** The steering lines: where the rear corners will go, thicker than the fixed ones. */
private fun DrawScope.steeringLines(g: Ground, steeringDeg: Float) {
    for (side in listOf(-1, 1)) {
        val points = cornerPath(steeringDeg, side).takeWhile { it.second <= FAR_M }.filter { it.second >= 0f }.map { (x, z) -> g.at(x, z) }
        if (points.size > 1) outlined(pathOf(points), ReverseInk.Steer, 8.dp.toPx())
    }
}

/** How far the view from above shows the ground behind the car, in metres. */
private const val FAN_M = 3.5f

/**
 * The car from above, nose up, in its surroundings: behind it a half circle
 * of ground (3.5 m) as the camera films it, fading out at its edge; beside
 * it, dimmer, the ground it has already passed. On the ground: the distances
 * from the bumper (0.5, 1.5 and 3 m), each sensor's reading as a glow where
 * it sees something, what the sensors saw earlier, where the rear corners go
 * with the wheel as it is, and the tailgate's room.
 */
private fun DrawScope.fromAbove(radar: Radar?, steeringDeg: Float?, look: CarView?, lookStyle: CarLookStyle, above: Above) {
    // The scene in metres: the car, the half circle behind it, a little room in front (more with front sensors).
    val ahead = if (radar?.front.orEmpty().any { it != null }) 1.4f else 0.3f
    val sceneW = 2f * FAN_M + 0.4f
    val sceneH = ahead + CarShape.LENGTH + FAN_M + 0.2f
    val m = min(size.width / sceneW, size.height / sceneH)
    val cx = size.width / 2f
    val noseY = (size.height - sceneH * m) / 2f + ahead * m
    val tailY = noseY + CarShape.LENGTH * m
    val car = Rect(Offset(cx - CarShape.WIDTH / 2f * m, noseY), Size(CarShape.WIDTH * m, CarShape.LENGTH * m))
    val axleY = tailY - CarShape.REAR_OVERHANG * m
    /** A point of the car (metres right, metres ahead of the rear axle) on screen. */
    fun onScreen(c: Offset) = Offset(cx + c.x * m, axleY - c.y * m)

    if (above.ground) fadedGround(above.pose, cx, tailY, noseY, axleY, m)
    distanceRings(cx, tailY, m)
    sensorGlows(radar?.rear.orEmpty(), rear = true, ::onScreen, m)
    sensorGlows(radar?.front.orEmpty(), rear = false, ::onScreen, m)

    above.pose?.let { pose ->
        // What the sensors saw on the way, where it is now around the car: red when close to the body.
        for (s in ObstacleMemory.snapshot()) {
            val c = pose.toCar(s.at)
            val dx = (abs(c.x) - CarShape.WIDTH / 2f).coerceAtLeast(0f)
            val dy = when {
                c.y < -CarShape.REAR_OVERHANG -> -CarShape.REAR_OVERHANG - c.y
                c.y > CarShape.LENGTH - CarShape.REAR_OVERHANG -> c.y - (CarShape.LENGTH - CarShape.REAR_OVERHANG)
                else -> 0f
            }
            val gap = kotlin.math.hypot(dx, dy)
            val ink = when {
                gap < 0.3f -> ReverseInk.Red
                gap < 0.6f -> ReverseInk.Amber
                else -> ReverseInk.Text
            }
            val at = onScreen(c)
            drawCircle(ReverseInk.Shadow, 0.16f * m, at)
            drawCircle(ink, 0.11f * m, at)
        }
    }

    // Where the rear corners go.
    steeringDeg?.let { deg ->
        for (side in listOf(-1, 1)) {
            val pts = cornerPath(deg, side, reach = FAN_M - 0.3f).map { (x, z) -> Offset(cx + x * m, tailY + z * m) }
            outlined(pathOf(pts), ReverseInk.Steer, 0.07f * m)
        }
    }
    // Over the rest: it's a limit, not a reading.
    if (above.tailgate > 0f) {
        val y = tailY + above.tailgate * m
        drawLine(ReverseInk.Shadow, Offset(car.left, y), Offset(car.right, y), 0.09f * m, cap = StrokeCap.Round)
        drawLine(
            ReverseInk.Boot, Offset(car.left, y), Offset(car.right, y), 0.05f * m,
            cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.2f * m, 0.15f * m))
        )
    }

    // The car on its shadow.
    drawRoundRect(ReverseInk.Shadow, car.topLeft + Offset(0f, 0.12f * m), car.size, androidx.compose.ui.geometry.CornerRadius(0.5f * m))
    if (look != null) {
        drawCarView(look, lookStyle, fitCarOn(look, car), ReverseInk.Selected, ReverseInk.Red)
    } else {
        // The drawn car's body spans 35..105 x 35..225 of its 140 x 260 drawing.
        withTransform({
            translate(car.left - 35f * car.width / 70f, car.top - 35f * car.height / 190f)
            scale(car.width / 70f, car.height / 190f, Offset.Zero)
        }) {
            // In the paint the driver chose (CarPaint), else graphite on the dark panel.
            val (body, glass, edge) = CarPaintStore.paint.value.paint(Color(0xFF3A3D42), Color(0x4DF1EFE8), Color(0xFF9A9C9F))
            drawCar(body, glass, edge, ReverseInk.Red, 0f, 0f, 0f, 0f, 0f, 0f)
        }
    }
}

/**
 * The ground: behind the bumper, the half circle the camera sees right now
 * ([GroundMemory.live]), whole, fading out at its edge; beside the car, dimmer,
 * the ground it filmed earlier ([groundMap]), fading out towards the nose and
 * gone behind the bumper, so a picture laid a little off by the car's
 * measured movement never shows under the live one.
 */
private fun DrawScope.fadedGround(pose: Pose?, cx: Float, tailY: Float, noseY: Float, axleY: Float, m: Float) {
    val bounds = Rect(Offset.Zero, size)
    if (pose != null) {
        drawIntoCanvas { it.saveLayer(bounds, Paint()) }
        groundMap(pose, cx, axleY, m)
        // Beside the car: the remembered ground, dimmer, gone by the nose and just behind the bumper.
        val fade = 0.4f * m
        drawRect(
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.55f * (tailY - noseY) / (tailY + fade - noseY) to Color.Black.copy(alpha = 0.45f),
                (tailY - noseY) / (tailY + fade - noseY) to Color.Black,
                1f to Color.Transparent,
                startY = noseY, endY = tailY + fade
            ),
            blendMode = BlendMode.DstIn
        )
        // No wider than the half circle.
        drawRect(
            Brush.radialGradient(0f to Color.Black, 0.78f to Color.Black, 1f to Color.Transparent, center = Offset(cx, tailY), radius = FAN_M * m),
            blendMode = BlendMode.DstIn
        )
        drawIntoCanvas { it.restore() }
    }
    drawIntoCanvas { it.saveLayer(bounds, Paint()) }
    val r = GroundMemory.LIVE_M * m
    withTransform({
        translate(cx - r, tailY)
        scale(m * GroundMemory.RES, m * GroundMemory.RES, Offset.Zero)
    }) {
        drawImage(GroundMemory.live, alpha = 0.95f)
    }
    // The half circle's edge.
    drawRect(
        Brush.radialGradient(0f to Color.Black, 0.78f to Color.Black, 1f to Color.Transparent, center = Offset(cx, tailY), radius = FAN_M * m),
        blendMode = BlendMode.DstIn
    )
    drawIntoCanvas { it.restore() }
}

/** The distances from the bumper on the ground: the bumper's outline grown by 0.5, 1.5 and 3 m, dashed, with their labels. */
private fun DrawScope.distanceRings(cx: Float, tailY: Float, m: Float) {
    val half = CarShape.WIDTH / 2f * m
    val label = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = (0.26f * m).coerceAtLeast(11.dp.toPx())
        isFakeBoldText = true
    }
    for ((d, ink) in listOf(0.5f to ReverseInk.Red, 1.5f to ReverseInk.Amber, FAR_M to ReverseInk.Green)) {
        val r = d * m
        val ring = Path().apply {
            // Down the left corner's quarter circle, along behind the bumper, up the right corner's.
            arcTo(Rect(Offset(cx - half - r, tailY - r), Size(2 * r, 2 * r)), 180f, -90f, true)
            lineTo(cx + half, tailY + r)
            arcTo(Rect(Offset(cx + half - r, tailY - r), Size(2 * r, 2 * r)), 90f, -90f, false)
        }
        drawPath(ring, ReverseInk.Shadow, style = Stroke(0.06f * m))
        drawPath(ring, ink, style = Stroke(0.035f * m, pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.12f * m, 0.1f * m))))
        label.color = ink.toArgb()
        val text = if (d % 1f == 0f) "${d.toInt()} m" else String.format("%.1f m", d)
        drawIntoCanvas { it.nativeCanvas.drawText(text, cx + half + r * 0.75f + 4.dp.toPx(), tailY + r * 0.72f, label) }
    }
}

/**
 * Each sensor's reading as a glow on the ground, in its level's colour,
 * where the sensor sees something, with an arc at that distance across its
 * beam.
 */
private fun DrawScope.sensorGlows(levels: List<Int?>, rear: Boolean, onScreen: (Offset) -> Offset, m: Float) {
    for ((pos, dir, level) in ObstacleMemory.sensors(levels, rear)) {
        val ink = levelInk(level) ?: continue
        val d = ObstacleMemory.metres(level!!)
        val at = onScreen(Offset(pos.x + dir.x * d, pos.y + dir.y * d))
        drawCircle(Brush.radialGradient(listOf(ink.copy(alpha = 0.75f), ink.copy(alpha = 0f)), center = at, radius = 0.55f * m), 0.55f * m, at)
        // Screen angles run clockwise from the right with y down: the car's forward is up.
        val sensor = onScreen(pos)
        val angle = Math.toDegrees(kotlin.math.atan2(-dir.y.toDouble(), dir.x.toDouble())).toFloat()
        val r = d * m
        drawArc(ink, angle - 14f, 28f, false, Offset(sensor.x - r, sensor.y - r), Size(2 * r, 2 * r), style = Stroke(0.13f * m, cap = StrokeCap.Round))
    }
}

/** What the view from above shows besides the sensors: the manoeuvre's memory and the tailgate's room. */
private class Above(val pose: Pose?, val version: Int, val ground: Boolean, val tailgate: Float, val look: ReverseRadarLook)

/** The radar from above in the look the driver chose ([ReverseRadarLook]): the reverse view's own, or the parking radar alert's. */
@Composable
private fun RadarArea(modifier: Modifier, radar: Radar?, steering: Float?, top: CarView?, lookStyle: CarLookStyle, above: Above) {
    if (above.look == ReverseRadarLook.ALERT) {
        RadarFromAbove(radar ?: NO_RADAR, modifier)
    } else Canvas(modifier) { fromAbove(radar, steering, top, lookStyle, above) }
}

/** No sensor at all, for the alert's look before the car has sent any. */
private val NO_RADAR = Radar(emptyList(), emptyList(), emptyList(), emptyList())

/** The filmed ground under and around the car, turned with it, the car's rear axle at ([cx], [axleY]), [m] pixels a metre. */
private fun DrawScope.groundMap(pose: Pose, cx: Float, axleY: Float, m: Float) {
    val a = GroundMemory.originX - pose.x
    val b = GroundMemory.originY - pose.y
    val c = cos(pose.heading)
    val s = sin(pose.heading)
    withTransform({
        translate(cx + m * (a * c - b * s), axleY - m * (a * s + b * c))
        rotate(-Math.toDegrees(pose.heading.toDouble()).toFloat(), Offset.Zero)
        scale(m * GroundMemory.RES, m * GroundMemory.RES, Offset.Zero)
    }) {
        drawImage(GroundMemory.image, alpha = 0.9f)
    }
}

/** The tailgate's room on the camera picture: a dashed line where it would touch. */
private fun DrawScope.tailgateLine(g: Ground, metres: Float) {
    val half = CarShape.WIDTH / 2f
    val p = pathOf(g.along(-half, metres, half, metres))
    drawPath(p, ReverseInk.Shadow, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
    drawPath(p, ReverseInk.Boot, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 12f))))
}

/**
 * What the memory adds in words: the gap on a side the car has no sensor
 * for, once something is beside it, and whether the tailgate can still open.
 */
@Composable
private fun MemoryNotes(pose: Pose?, version: Int, tailgate: Float) {
    val p = pose ?: return
    val (left, right) = remember(p, version) { ObstacleMemory.sideGaps(p) }
    val behind = remember(p, version) { ObstacleMemory.behind(p) }
    val live = ReverseView.radar.collectAsState().value?.rear?.filterNotNull()?.filter { it in 1..Radar.MAX_LEVEL }?.minOrNull()?.let { ObstacleMemory.metres(it) }
    val closest = listOfNotNull(behind, live).minOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        left?.takeIf { it < SIDE_WARN_M }?.let { SideGap(stringResource(R.string.reverse_side_left, centimetres(it)), it) }
        right?.takeIf { it < SIDE_WARN_M }?.let { SideGap(stringResource(R.string.reverse_side_right, centimetres(it)), it) }
        if (tailgate > 0f && closest != null && closest < tailgate) {
            Note(stringResource(R.string.reverse_boot_blocked), ReverseInk.Boot)
        }
    }
}

/** Beside the car closer than this, the gap is shown. */
private const val SIDE_WARN_M = 0.8f

/** Rounded to 5 cm: the memory is no finer than that. */
private fun centimetres(m: Float): Int = ((m * 100f / 5f).toInt() * 5).coerceAtLeast(5)

@Composable
private fun SideGap(text: String, gap: Float) = Note(text, if (gap < 0.3f) ReverseInk.Red else if (gap < 0.6f) ReverseInk.Amber else ReverseInk.Text)

@Composable
private fun Note(text: String, ink: Color) {
    Row(
        Modifier.clip(RoundedCornerShape(14.dp)).background(ReverseInk.Chip).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(ink))
        Spacer(Modifier.width(10.dp))
        Text(text, color = ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
    }
}

// --- Screen -----------------------------------------------------------------------------

@Composable
private fun ReverseScreen() {
    val layout by ReverseView.layout.collectAsState()
    val calibration by ReverseView.calibration.collectAsState()
    val steeringNow by ReverseView.steering.collectAsState()
    val radar by ReverseView.radar.collectAsState()
    val adjusting by ReverseView.adjusting.collectAsState()
    val preview by ReverseView.preview.collectAsState()
    val ownCamera by ReverseView.ownCamera.collectAsState()
    val camera by ReverseCamera.state.collectAsState()
    val romPicture by ReverseCamera.romPicture.collectAsState()
    val own = ownCamera && !preview && camera != ReverseCamera.State.FAILED
    // Nothing over an empty screen: the lines come with the picture, Dashwheel's or the car app's.
    val pictureUp = preview || layout == ReverseLayout.RADAR || (if (own) camera == ReverseCamera.State.LIVE else romPicture)
    val look by MyCarLook.shown.collectAsState()
    val lookStyle by MyCarLook.style.collectAsState()
    // The car app sends the angle in steps: glide between them.
    val steering by animateFloatAsState(steeringNow ?: 0f, tween(180), label = "steering")
    val hasSteering = steeringNow != null
    val tailgate by ReverseView.tailgate.collectAsState()
    val pose by ParkingMotion.pose.collectAsState()
    // Redrawn as the memory and the ground map change.
    val memoryVersion by ObstacleMemory.version.collectAsState()
    val groundVersion by GroundMemory.version.collectAsState()
    val ground by GroundMemory.filled.collectAsState()
    val radarLook by ReverseView.radarLook.collectAsState()
    val above = Above(pose, memoryVersion + groundVersion, ground && radarLook == ReverseRadarLook.GROUND, tailgate, radarLook)
    val top = look?.top

    // Camera and radar side by side when the picture is Dashwheel's own (the car app's can't be moved).
    val split = layout == ReverseLayout.BOTH && pictureUp && !adjusting && (own || preview)

    BoxWithConstraints(Modifier.fillMaxSize().then(if (split) Modifier.background(ReverseInk.PanelSolid) else Modifier)) {
        val panels = SplitPanels(maxWidth, maxHeight)
        // Dashwheel's picture stays the same view whatever the layout: a new one would let go of the
        // camera and take it from the car app all over again, black meanwhile, and back and forth.
        if (own && layout != ReverseLayout.RADAR) {
            Box(if (split) panels.camera.background(Color.Black) else Modifier.fillMaxSize()) {
                // Black until Dashwheel's picture comes: the car app's screen never shows in between.
                if (camera != ReverseCamera.State.LIVE) Box(Modifier.fillMaxSize().background(Color.Black))
                ReverseCameraPicture(if (split) panels.picture.align(Alignment.Center) else Modifier.fillMaxSize())
            }
        }
        if (split) {
            SplitScreen(
                panels, radar, steering.takeIf { hasSteering }, top, lookStyle, above, calibration, tailgate,
                preview, live = camera == ReverseCamera.State.LIVE, pose = pose, memoryVersion = memoryVersion
            )
        } else FullScreen(
            layout, radar, steering.takeIf { hasSteering }, top, lookStyle, above, calibration, tailgate,
            preview, pictureUp, adjusting, failed = ownCamera && !preview && camera == ReverseCamera.State.FAILED,
            pose = pose, memoryVersion = memoryVersion
        )
    }
}

/**
 * The reverse view on the second screen ([ClusterScreen]), over its page while
 * reversing: the camera with its lines, the radar from above, or both side by
 * side. The picture is the copy of Dashwheel's own ([ReverseCamera.mirror]);
 * with the car app's picture there is none, and the radar shows instead.
 * Nothing to press there: no chips, no buttons.
 */
@Composable
internal fun ReverseSecondScreen() {
    val mode by ReverseView.secondScreenShown.collectAsState()
    val wanted = mode ?: return
    val calibration by ReverseView.calibration.collectAsState()
    val steeringNow by ReverseView.steering.collectAsState()
    val radar by ReverseView.radar.collectAsState()
    val preview by ReverseView.preview.collectAsState()
    val frame by ReverseCamera.mirror.collectAsState()
    val look by MyCarLook.shown.collectAsState()
    val lookStyle by MyCarLook.style.collectAsState()
    val steering by animateFloatAsState(steeringNow ?: 0f, tween(180), label = "steering")
    val shownSteering = steering.takeIf { steeringNow != null }
    val tailgate by ReverseView.tailgate.collectAsState()
    val pose by ParkingMotion.pose.collectAsState()
    val memoryVersion by ObstacleMemory.version.collectAsState()
    val groundVersion by GroundMemory.version.collectAsState()
    val ground by GroundMemory.filled.collectAsState()
    val radarLook by ReverseView.radarLook.collectAsState()
    val above = Above(pose, memoryVersion + groundVersion, ground && radarLook == ReverseRadarLook.GROUND, tailgate, radarLook)
    val top = look?.top
    val pictureUp = preview || frame != null
    val flips = ReverseCamera.flips(calibration)
    val shown = if (wanted != ReverseLayout.RADAR && !pictureUp) ReverseLayout.RADAR else wanted

    @Composable
    fun Picture(modifier: Modifier) {
        Box(modifier) {
            val f = frame
            // A copy of the picture as the camera gives it: turned here the way the head unit shows it.
            if (f != null && !preview) Image(
                f, contentDescription = null, contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = if (flips.first) -1f else 1f, scaleY = if (flips.second) -1f else 1f)
            )
            else Box(Modifier.fillMaxSize().background(Color(0xFF2B2C2E)))
            Canvas(Modifier.fillMaxSize()) {
                val g = Ground(size.width, size.height, calibration)
                fixedLines(g, shadow = true)
                if (shownSteering != null) steeringLines(g, shownSteering)
                fixedLines(g, shadow = false)
                if (tailgate > 0f) tailgateLine(g, tailgate)
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(ReverseInk.PanelSolid)) {
        when (shown) {
            ReverseLayout.RADAR -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Nearest(radar)
                RadarArea(Modifier.weight(1f).fillMaxWidth(), radar, shownSteering, top, lookStyle, above)
            }
            ReverseLayout.CAMERA -> Box(Modifier.fillMaxSize()) {
                Picture(Modifier.fillMaxSize())
                Box(Modifier.align(Alignment.TopStart).padding(16.dp)) { Nearest(radar) }
            }
            ReverseLayout.BOTH -> {
                val panels = SplitPanels(maxWidth, maxHeight)
                Column(panels.radar.background(ReverseInk.Chip).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Nearest(radar, compact = true)
                    RadarArea(Modifier.weight(1f).fillMaxWidth(), radar, shownSteering, top, lookStyle, above)
                }
                Box(panels.camera.background(Color.Black)) { Picture(panels.picture.align(Alignment.Center)) }
            }
        }
    }
}

/** One layout over the whole screen: the camera's picture (drawn underneath by [ReverseScreen]), or the radar. */
@Composable
private fun FullScreen(
    layout: ReverseLayout, radar: Radar?, steering: Float?, top: CarView?, lookStyle: CarLookStyle, above: Above,
    calibration: ReverseCalibration, tailgate: Float, preview: Boolean, pictureUp: Boolean, adjusting: Boolean,
    failed: Boolean, pose: Pose?, memoryVersion: Int
) {
    Box(Modifier.fillMaxSize()) {
        if (layout == ReverseLayout.RADAR) {
            RadarArea(Modifier.fillMaxSize().background(ReverseInk.PanelSolid).padding(24.dp), radar, steering, top, lookStyle, above)
        } else {
            if (preview) Box(Modifier.fillMaxSize().background(Color(0xFF2B2C2E)))
            if (pictureUp) Canvas(Modifier.fillMaxSize()) {
                val g = Ground(size.width, size.height, calibration)
                fixedLines(g, shadow = true)
                if (steering != null) steeringLines(g, steering)
                fixedLines(g, shadow = false)
                if (tailgate > 0f) tailgateLine(g, tailgate)
            }
            if (layout == ReverseLayout.BOTH && pictureUp && !adjusting) {
                // In the corner over the far end of the picture, the least useful part when backing up.
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    RadarArea(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(16.dp)
                            .width(maxWidth * 0.26f)
                            .height(maxHeight * 0.62f)
                            .padding(10.dp),
                        radar, steering, top, lookStyle, above
                    )
                }
            }
            val radarOver by ReverseView.radarOverPicture.collectAsState()
            if (layout == ReverseLayout.CAMERA && radarOver && pictureUp && !adjusting && radar?.closest != null) {
                // The parking radar's arcs over the picture, only while a sensor sees something (#125), where the driver put them.
                // Boxed on the right with a dark backing; see-through alone at 0.6 they were lost on a bright picture.
                val spot by ReverseView.radarSpot.collectAsState()
                val box = when (spot) {
                    RadarSpot.BOTTOM -> Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(1f / 3)
                    RadarSpot.RIGHT -> Modifier.align(Alignment.CenterEnd).padding(16.dp).fillMaxWidth(0.26f).fillMaxHeight(0.62f)
                    RadarSpot.BOTTOM_RIGHT -> Modifier.align(Alignment.BottomEnd).padding(16.dp).fillMaxWidth(0.26f).fillMaxHeight(0.45f)
                }
                val backed = if (spot == RadarSpot.BOTTOM) box else box.clip(DashShape.Large).background(Color.Black.copy(alpha = 0.45f)).padding(8.dp)
                RadarFromAbove(radar, backed.alpha(0.9f))
            }
        }
        // Everything along the top, over the far end of the picture: the bottom, right behind the bumper, stays clear.
        if (pictureUp) Column(Modifier.align(Alignment.TopStart).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Chips(layout, adjusting, preview)
            Nearest(radar)
            MemoryNotes(pose, memoryVersion, tailgate)
            if (failed) {
                Text(
                    stringResource(R.string.reverse_picture_failed), color = ReverseInk.Text, fontSize = 15.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(ReverseInk.Chip).padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }
        // On the right, in the radar's place: the lines and the left of the picture stay in sight while lining them up.
        if (adjusting && pictureUp) Box(Modifier.align(Alignment.TopEnd).padding(16.dp)) { AdjustPanel(calibration) }
        if (preview) {
            Text(
                stringResource(R.string.reverse_preview_badge), color = ReverseInk.Text, fontSize = 15.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).clip(RoundedCornerShape(50)).background(ReverseInk.Chip)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
    }
}

/**
 * Where the split layout's two panels sit on a [width] x [height] screen:
 * the radar on the left, on the driver's side, the camera on the right. The
 * picture keeps the full screen's shape as much as it can: the panel
 * squeezes it a little and crops a little off each side, the lines drawn in
 * the same box so they stay on the road. On an upright screen the camera
 * sits on top and the radar under it, the picture filling its panel.
 */
private class SplitPanels(width: Dp, height: Dp) {
    private val stacked = height > width
    private val cameraWidth = if (stacked) width - SPLIT_MARGIN * 2 else width - SPLIT_MARGIN * 3 - width * SPLIT_RADAR
    private val cameraHeight = if (stacked) height * SPLIT_CAMERA_UPRIGHT else height - SPLIT_MARGIN * 2
    private val radarWidth = if (stacked) cameraWidth else width * SPLIT_RADAR
    private val radarHeight = if (stacked) height - SPLIT_MARGIN * 3 - cameraHeight else cameraHeight
    private val pictureWidth = if (stacked) cameraWidth else (cameraWidth + cameraHeight * (width / height)) / 2f

    val radar: Modifier get() = Modifier
        .offset(SPLIT_MARGIN, if (stacked) SPLIT_MARGIN * 2 + cameraHeight else SPLIT_MARGIN)
        .size(radarWidth, radarHeight).clip(RoundedCornerShape(22.dp))
    val camera: Modifier get() = Modifier
        .offset(if (stacked) SPLIT_MARGIN else SPLIT_MARGIN * 2 + radarWidth, SPLIT_MARGIN)
        .size(cameraWidth, cameraHeight).clip(RoundedCornerShape(22.dp))
    /** The picture's box in the camera panel, centred. */
    val picture: Modifier get() = Modifier.requiredSize(pictureWidth, cameraHeight)
}

private const val SPLIT_CAMERA_UPRIGHT = 0.55f

private val SPLIT_MARGIN = 16.dp

/**
 * Camera and radar in two panels ([SplitPanels]): the radar with the nearest
 * reading over the car and the layout chips under it; over the camera's
 * picture (drawn underneath by [ReverseScreen]) only its lines, the notes
 * and Adjust / Close along its top.
 */
@Composable
private fun SplitScreen(
    panels: SplitPanels, radar: Radar?, steering: Float?, top: CarView?, lookStyle: CarLookStyle, above: Above,
    calibration: ReverseCalibration, tailgate: Float, preview: Boolean, live: Boolean,
    pose: Pose?, memoryVersion: Int
) {
    val layout by ReverseView.layout.collectAsState()
    Box(Modifier.fillMaxSize()) {
        Column(
            panels.radar.background(ReverseInk.Chip).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Nearest(radar, compact = true)
            RadarArea(Modifier.weight(1f).fillMaxWidth(), radar, steering, top, lookStyle, above)
            LayoutChips(layout)
        }
        Box(panels.camera) {
            Box(panels.picture.align(Alignment.Center)) {
                if (preview) Box(Modifier.fillMaxSize().background(Color(0xFF2B2C2E)))
                if (preview || live) Canvas(Modifier.fillMaxSize()) {
                    val g = Ground(size.width, size.height, calibration)
                    fixedLines(g, shadow = true)
                    if (steering != null) steeringLines(g, steering)
                    fixedLines(g, shadow = false)
                    if (tailgate > 0f) tailgateLine(g, tailgate)
                }
            }
            // The notes wrap beside the buttons rather than run under them.
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { MemoryNotes(pose, memoryVersion, tailgate) }
                Chip(stringResource(R.string.reverse_adjust), selected = false, icon = Icons.Filled.Tune) { ReverseView.adjusting.value = true }
                if (preview) Chip(stringResource(R.string.reverse_close), selected = false) { ReverseView.stopTrying() }
            }
            if (preview) {
                Text(
                    stringResource(R.string.reverse_preview_badge), color = ReverseInk.Text, fontSize = 15.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).clip(RoundedCornerShape(50)).background(ReverseInk.Chip)
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }
    }
}

/** The radar panel's share of the screen's width in the split layout. */
private const val SPLIT_RADAR = 0.32f

/** Camera and radar, Camera, Radar: wrapping in the narrow radar panel. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LayoutChips(layout: ReverseLayout) {
    val context = androidx.compose.ui.platform.LocalContext.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ReverseLayout.entries.forEach { l ->
            Chip(stringResource(l.titleRes), selected = l == layout, compact = true) { ReverseView.setLayout(context, l) }
        }
    }
}

/** The closest thing any sensor sees, in its colour: Stop, Close, or just there, in front or behind. */
@Composable
private fun Nearest(radar: Radar?, compact: Boolean = false) {
    val level = radar?.closest ?: return
    val ink = levelInk(level) ?: return
    fun nearest(levels: List<Int?>) = levels.filterNotNull().filter { it in 1..Radar.MAX_LEVEL }.minOrNull() ?: Int.MAX_VALUE
    val text = stringResource(
        when {
            level <= 3 -> R.string.reverse_near_stop
            level <= 6 -> R.string.reverse_near_close
            nearest(radar.front) < nearest(radar.rear) -> R.string.reverse_near_ahead
            else -> R.string.reverse_near_far
        }
    )
    Row(
        Modifier.clip(RoundedCornerShape(18.dp)).background(ReverseInk.Chip)
            .padding(horizontal = if (compact) 12.dp else 18.dp, vertical = if (compact) 6.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(if (compact) 14.dp else 18.dp).clip(CircleShape).background(ink))
        Spacer(Modifier.width(if (compact) 10.dp else 12.dp))
        Text(text, color = ink, fontSize = if (compact) 22.sp else 30.sp, fontWeight = FontWeight.Bold, lineHeight = if (compact) 24.sp else 34.sp)
    }
}

@Composable
private fun Chips(layout: ReverseLayout, adjusting: Boolean, preview: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        ReverseLayout.entries.forEach { l ->
            Chip(stringResource(l.titleRes), selected = l == layout) { ReverseView.setLayout(context, l) }
        }
        if (layout != ReverseLayout.RADAR && !adjusting) {
            Chip(stringResource(R.string.reverse_adjust), selected = false, icon = Icons.Filled.Tune) { ReverseView.adjusting.value = true }
        }
        if (preview) Chip(stringResource(R.string.reverse_close), selected = false) { ReverseView.stopTrying() }
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, icon: ImageVector? = null, compact: Boolean = false, onClick: () -> Unit) {
    val tap = rememberTapFeedback()
    Row(
        Modifier
            .heightIn(min = if (compact) 44.dp else 52.dp)
            .clip(RoundedCornerShape(50))
            .background(if (selected) ReverseInk.Selected else ReverseInk.Chip)
            .clickable { tap(); onClick() }
            .padding(horizontal = if (compact) 14.dp else 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon?.let {
            Icon(it, contentDescription = null, tint = ReverseInk.Text, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, color = ReverseInk.Text, fontSize = if (compact) 16.sp else 18.sp, fontWeight = FontWeight.Medium)
    }
}

/** Lining the lines up with the road, on the camera picture itself. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdjustPanel(c: ReverseCalibration) {
    val context = androidx.compose.ui.platform.LocalContext.current
    fun set(n: ReverseCalibration) = ReverseView.setCalibration(context, n)
    Column(
        Modifier
            .widthIn(max = 340.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(ReverseInk.Panel)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Stepper(stringResource(R.string.reverse_shift), { set(c.copy(shift = c.shift - 0.01f)) }, { set(c.copy(shift = c.shift + 0.01f)) })
        Stepper(stringResource(R.string.reverse_bumper), { set(c.copy(bumper = c.bumper - 0.01f)) }, { set(c.copy(bumper = c.bumper + 0.01f)) })
        Stepper(stringResource(R.string.reverse_far), { set(c.copy(far = c.far - 0.01f)) }, { set(c.copy(far = c.far + 0.01f)) })
        Stepper(stringResource(R.string.reverse_width), { set(c.copy(width = c.width - 0.01f)) }, { set(c.copy(width = c.width + 0.01f)) })
        Stepper(stringResource(R.string.reverse_lens), { set(c.copy(lens = c.lens - 0.02f)) }, { set(c.copy(lens = c.lens + 0.02f)) })
        // In steps of 15 %: a box that counts the wheel in other units can be several times off.
        Stepper(stringResource(R.string.reverse_steer), { set(c.copy(steer = c.steer / 1.15f)) }, { set(c.copy(steer = c.steer * 1.15f)) })
        val ownCamera by ReverseView.ownCamera.collectAsState()
        val camera by ReverseCamera.state.collectAsState()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Chip(stringResource(R.string.reverse_mirror), selected = c.mirror) { set(c.copy(mirror = !c.mirror)) }
            // Only Dashwheel's own picture can be turned: the car app's is its own.
            if (ownCamera && camera == ReverseCamera.State.LIVE) {
                Chip(stringResource(R.string.reverse_flip_picture), selected = c.flipPicture) { set(c.copy(flipPicture = !c.flipPicture)) }
            }
            Chip(stringResource(R.string.reverse_done), selected = true) { ReverseView.adjusting.value = false }
        }
    }
}

@Composable
private fun Stepper(label: String, less: () -> Unit, more: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = ReverseInk.Text, fontSize = 17.sp, modifier = Modifier.weight(1f))
        StepButton(Icons.Filled.Remove, less)
        Spacer(Modifier.width(8.dp))
        StepButton(Icons.Filled.Add, more)
    }
}

@Composable
private fun StepButton(icon: ImageVector, onStep: () -> Unit) {
    Box(
        Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(ReverseInk.Selected)
            .clickable { onStep() },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(30.dp))
    }
}
