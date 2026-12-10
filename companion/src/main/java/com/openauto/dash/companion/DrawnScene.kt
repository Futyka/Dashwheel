package com.openauto.dash.companion

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.openauto.dash.roadwatch.LightColour
import com.openauto.dash.roadwatch.OwnCar
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.openauto.dash.roadwatch.RoadLook
import com.openauto.dash.roadwatch.RoadPainter
import com.openauto.dash.roadwatch.RoadPicture
import com.openauto.dash.roadwatch.RoadShape
import com.openauto.dash.roadwatch.ThingKind
import com.openauto.dash.roadwatch.WallPhoto
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Road watch's screen: the camera's picture, the same with what is read in it lit up ([com.openauto.dash.roadwatch.RoadHud]), the road drawn
 * ([RoadDrawn]), the 3D road ([DrawnScene]), the 3D road from the driver's seat, or what the camera sees over the 3D map ([RoadMap3D]).
 */
enum class RoadViewKind { CAMERA, HUD, DRAWN, SCENE, SEAT, MAP }

/**
 * How the 3D road is made and painted (experimental, to try side by side): [FLAT], each face one colour, the farthest
 * first; [SOLID], painted in depth and lit smoothly ([com.openauto.dash.roadwatch.RoadRaster]); [LIVE], the flat
 * painting of what the camera alone sees, the map's roads and buildings left out.
 */
enum class RoadStyle { FLAT, SOLID, LIVE }

/**
 * Which of the drawn views the driver chose, kept from one drive to the next.
 * Both are experimental and offered only while the car's Experimental
 * features are on (or in a test at a desk); the drawn road is the one shown
 * until the driver picks the other.
 */
object RoadViewChoice {
    private const val PREFS = "road_watch"
    private const val KEY = "view"
    private const val KEY_CAR = "own_car"
    private const val KEY_STYLE = "style"

    private val _style = MutableStateFlow(RoadStyle.FLAT)
    val style: StateFlow<RoadStyle> = _style

    fun setStyle(context: Context, style: RoadStyle) {
        _style.value = style
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_STYLE, style.name).apply()
    }

    private val _kind = MutableStateFlow(RoadViewKind.DRAWN)
    val kind: StateFlow<RoadViewKind> = _kind

    private val _car = MutableStateFlow(true)
    /** The driver's own car shown on the 3D road. */
    val car: StateFlow<Boolean> = _car

    fun load(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        _kind.value = RoadViewKind.entries.firstOrNull { it.name == saved } ?: RoadViewKind.DRAWN
        _car.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CAR, true)
        val style = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STYLE, null)
        _style.value = RoadStyle.entries.firstOrNull { it.name == style } ?: RoadStyle.FLAT
        OwnCarPicture.load(context)
    }

    fun setCar(context: Context, on: Boolean) {
        _car.value = on
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_CAR, on).apply()
    }

    /** Shown now, not kept: a test's choice is not the driver's. */
    fun show(kind: RoadViewKind) {
        _kind.value = kind
    }

    fun set(context: Context, kind: RoadViewKind) {
        _kind.value = kind
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, kind.name).apply()
    }
}

/**
 * The driver's own car from behind, as the head unit's car pack has it
 * (OwnCarBack, sent when Road watch starts with the car linked): kept on the
 * phone, so it shows on later drives and in a test with no car.
 */
internal object OwnCarPicture {
    private const val FILE = "own_car_back.png"
    private val _picture = MutableStateFlow<android.graphics.Bitmap?>(null)
    val picture: StateFlow<android.graphics.Bitmap?> = _picture

    fun load(context: Context) {
        if (_picture.value == null) _picture.value = android.graphics.BitmapFactory.decodeFile(java.io.File(context.filesDir, FILE).path)
    }

    fun receive(context: Context, png: String) {
        val bytes = runCatching { java.util.Base64.getDecoder().decode(png) }.getOrNull() ?: return
        _picture.value = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
        runCatching { java.io.File(context.filesDir, FILE).writeBytes(bytes) }
    }
}

/**
 * The 3D road (experimental, issue 179): the road in the look of the issue's
 * two pictures, pale by day and blue by night, with what the camera sees on
 * it (vehicles, people, traffic lights, stop signs) and the map under it (the
 * road's bends, the roads that meet it, the buildings). [RoadPainter]'s
 * shapes, painted as they come; the head unit's Drawn road tile paints the
 * same list (DrawnRoadTile.kt there: the two apps share no Compose code).
 *
 * Between two of the camera's frames the view goes on moving, thirty times a
 * second at most: the lane's dashes pass under the car and each thing glides
 * to where it was last seen. Two fingers zoom. A red light ahead and a person
 * in the car's lane are also said in words, at the top.
 */
@Composable
internal fun DrawnScene(view: RoadView, modifier: Modifier = Modifier, seat: Boolean = false, map: Boolean = false) {
    val look = if (view.dark) RoadLook.NIGHT else RoadLook.DAY
    val label = view.lead?.let { stringResource(R.string.road_lead_m, it.distanceM.roundToInt()) }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    // Shown until the first pinch, and no longer than a few seconds.
    var hint by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(HINT_MS); hint = false }

    val latest by rememberUpdatedState(view)
    val motion = remember { SceneMotion() }
    val showCar by RoadViewChoice.car.collectAsState()
    val carPicture by OwnCarPicture.picture.collectAsState()
    val own = if (!showCar) OwnCar.HIDDEN else if (carPicture != null) OwnCar.PICTURE else OwnCar.DRAWN
    // Over the 3D map once the GPS says where the car is; the drawn 3D road until then.
    val place = view.place?.takeIf { map }
    // Pinching nearer brings the map's camera nearer too.
    // From behind the car, as the 3D road: low on the screen, the road running away up it.
    // Where the map lets its camera tilt further: low, about the drawn road's eye, 4.5 m up and 13 m behind the phone.
    val low by LowCameraAllowed.collectAsState()
    val camera = place?.let {
        if (low) com.openauto.dash.roadwatch.MapCamera(LOW_PITCH_DEG, LOW_DIST_M / zoom, LOW_AHEAD_M, LOW_CENTRE_Y)
        else com.openauto.dash.roadwatch.MapCamera(distM = MAP_DIST_M / zoom, aheadM = MAP_AHEAD_M, centreY = MAP_CENTRE_Y)
    }
    val solid = camera == null && RoadViewChoice.style.collectAsState().value == RoadStyle.SOLID
    // Painted in depth on the processor: at a share of the screen's size, less while a frame takes too long.
    var share by remember { mutableFloatStateOf(SOLID_SHARE) }
    val wallMatrix = remember { android.graphics.Matrix() }
    val wallPaint = remember { android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG) }
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var shown = 0L
        while (true) {
            val t = withFrameNanos { it }
            if (t - shown < FRAME_NS) continue
            motion.step(latest.picture, (latest.speedKmh ?: 0f) / 3.6f, if (shown == 0L) 0f else (t - shown) / 1e9f)
            shown = t
            tick = t
        }
    }

    Box(modifier) {
        if (place != null && camera != null) RoadMap3D(place, camera, view.dark, Modifier.fillMaxSize(), view.road, view.roadHalfM)
        val path = remember { Path() }
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { _, _, change, _ ->
                    if (change != 1f) { zoom = (zoom * change).coerceIn(MIN_ZOOM, MAX_ZOOM); hint = false }
                }
            }
        ) {
            // Read so each step of the motion paints again.
            tick
            fun plate(s: RoadShape.Label, k: Float) {
                val text = measurer.measure(s.text, style)
                val padX = 12.dp.toPx()
                val padY = 5.dp.toPx()
                val plate = Size(text.size.width + 2 * padX, text.size.height + 2 * padY)
                val at = Offset(s.x * k - plate.width / 2, s.y * k - plate.height)
                drawRoundRect(Color(s.argb), at, plate, CornerRadius(plate.height / 2))
                drawText(text, Color(s.textArgb), Offset(at.x + padX, at.y + padY))
            }
            if (solid) {
                val rw = (size.width * share).toInt().coerceAtLeast(64)
                val rh = (size.height * share).toInt().coerceAtLeast(64)
                val started = System.nanoTime()
                // (The car drawn, not its picture: a picture has no depth to stand in.)
                val shapes = RoadPainter.paint(motion.shown(view.picture, label), rw.toFloat(), rh.toFloat(), look, zoom, if (own == OwnCar.HIDDEN) own else OwnCar.DRAWN, seat, solid = true)
                val raster = SolidPicture.of(rw, rh)
                raster.bitmap.setPixels(raster.raster.render(shapes), 0, rw, 0, 0, rw, rh)
                drawImage(raster.bitmap.asImageBitmap(), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
                for (s in shapes) if (s is RoadShape.Label) plate(s, size.width / rw)
                // Smaller when a frame took long, larger again when it is quick: steps, so it does not hunt.
                val ms = (System.nanoTime() - started) / 1e6f
                if (ms > SOLID_SLOW_MS && share > SOLID_SHARE_MIN) share -= 0.05f else if (ms < SOLID_QUICK_MS && share < SOLID_SHARE_MAX) share += 0.05f
            } else for (s in RoadPainter.paint(motion.shown(view.picture, label), size.width, size.height, look, zoom, own, seat, map = camera)) when (s) {
                is RoadShape.Poly -> {
                    // One path for every polygon of every repaint (thousands a second), its top and bottom found on the way.
                    val p = s.points
                    var top = p[1]
                    var bottom = p[1]
                    path.rewind()
                    path.moveTo(p[0], p[1])
                    for (i in 2 until p.size step 2) {
                        path.lineTo(p[i], p[i + 1])
                        if (p[i + 1] < top) top = p[i + 1]
                        if (p[i + 1] > bottom) bottom = p[i + 1]
                    }
                    path.close()
                    if (s.argb == s.argbBelow) drawPath(path, Color(s.argb))
                    else drawPath(path, Brush.verticalGradient(listOf(Color(s.argb), Color(s.argbBelow)), top, bottom))
                }
                is RoadShape.Disc -> {
                    if (s.argb != 0) drawCircle(Color(s.argb), s.r, Offset(s.x, s.y))
                    if (s.ringWidth > 0f) drawCircle(Color(s.ringArgb), s.r, Offset(s.x, s.y), style = Stroke(s.ringWidth))
                }
                is RoadShape.Photo -> BuildingWalls.bitmap(s.id)?.let { photo ->
                    // The square photo onto the wall's four corners, as the eye sees them.
                    wallMatrix.setPolyToPoly(WALL_SQUARE, 0, s.points, 0, 4)
                    drawIntoCanvas { it.nativeCanvas.drawBitmap(photo, wallMatrix, wallPaint) }
                }
                is RoadShape.Car -> carPicture?.let { car ->
                    val tall = s.w * car.height / car.width
                    drawImage(car.asImageBitmap(), dstOffset = IntOffset((s.x - s.w / 2).roundToInt(), (s.y - tall).roundToInt()), dstSize = IntSize(s.w.roundToInt(), tall.roundToInt()))
                }
                is RoadShape.Label -> plate(s, 1f)
            }
        }
        // What the driver should not miss, in words too.
        val things = view.picture.things
        val red = things.any { it.kind == ThingKind.TRAFFIC_LIGHT && it.light == LightColour.RED && it.z < RED_WITHIN_M }
        val person = things.any { it.kind == ThingKind.PERSON && abs(it.x) < RoadPicture.LANE_M / 2 && it.z < PERSON_WITHIN_M }
        // Under where a warning stands.
        val tall = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
        Row(Modifier.align(Alignment.TopCenter).padding(top = if (tall) 226.dp else 70.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (person) Chip(stringResource(R.string.road_chip_person), CompanionColors.Red)
            if (red) Chip(stringResource(R.string.road_chip_red), Color(0xFFFF463C))
            if (hint && !person && !red) Chip(stringResource(R.string.road_zoom_hint), null)
        }
    }
}

/** The picture the 3D style paints into, kept while its size is. */
private class SolidPicture(w: Int, h: Int) {
    val raster = com.openauto.dash.roadwatch.RoadRaster(w, h)
    val bitmap: android.graphics.Bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)

    companion object {
        private var last: SolidPicture? = null
        fun of(w: Int, h: Int): SolidPicture = last?.takeIf { it.raster.w == w && it.raster.h == h } ?: SolidPicture(w, h).also { last = it }
    }
}

/** The 3D style's picture as a share of the screen's size: where it starts, how far it goes, and the frame times that move it. */
private const val SOLID_SHARE = 0.35f
private const val SOLID_SHARE_MIN = 0.2f
private const val SOLID_SHARE_MAX = 0.6f
private const val SOLID_SLOW_MS = 30f
private const val SOLID_QUICK_MS = 14f

@Composable
private fun Chip(text: String, dot: Color?) {
    Surface(color = Color.Black.copy(alpha = 0.6f), shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (dot != null) {
                Box(Modifier.size(10.dp).background(dot, CircleShape))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * What moves between two of the camera's frames: the road under the car, and
 * each followed thing easing to where it was last seen, so nothing jumps.
 */
private class SceneMotion {
    private var of: RoadPicture? = null
    private var rolled = 0f
    /** Seconds since the camera's last picture came. */
    private var age = 0f
    /** The car in its lane, as drawn now: the lane's reading steps from frame to frame. */
    private var offset: Float? = null
    /**
     * By thing: metres aside and ahead as drawn now; where the last picture had it; and how fast that moves, m/s aside
     * and ahead. The phone reads a few pictures a second: eased to each, a vehicle went in steps, so between them it
     * goes on at its own pace.
     */
    private val at = HashMap<Int, FloatArray>()

    fun step(picture: RoadPicture, mps: Float, dt: Float) {
        // A new frame brings its own distance travelled: what was rolled on since the last one starts again.
        val fresh = picture !== of
        val gap = age + dt
        if (fresh) { of = picture; rolled = 0f; age = 0f } else { rolled = (rolled + mps * dt).coerceAtMost(mps * 0.5f); age += dt }
        val k = 1f - exp(-dt / EASE_S)
        offset = picture.offset?.let { to -> offset?.let { it + (to - it) * k / 3 } ?: to }
        val seen = HashSet<Int>()
        val coast = age.coerceAtMost(COAST_S)
        for (t in picture.things) {
            if (t.id == 0) continue
            seen += t.id
            val p = at[t.id]
            if (p == null) { at[t.id] = floatArrayOf(t.x, t.z, t.x, t.z, 0f, 0f); continue }
            if (fresh && gap > MIN_GAP_S) {
                p[4] += ((t.x - p[2]) / gap).coerceIn(-MAX_ASIDE_MPS, MAX_ASIDE_MPS).minus(p[4]) * PACE_SHARE
                p[5] += ((t.z - p[3]) / gap).coerceIn(-MAX_AHEAD_MPS, MAX_AHEAD_MPS).minus(p[5]) * PACE_SHARE
                p[2] = t.x
                p[3] = t.z
            }
            p[0] += (p[2] + p[4] * coast - p[0]) * k
            p[1] += (p[3] + p[5] * coast - p[1]) * k
        }
        at.keys.retainAll(seen)
    }

    fun shown(picture: RoadPicture, label: String?): RoadPicture = picture.copy(
        things = picture.things.map { t -> at[t.id]?.let { t.copy(x = it[0], z = it[1]) } ?: t },
        travelledM = picture.travelledM + if (picture === of) rolled else 0f,
        offset = offset ?: picture.offset,
        leadLabel = label
    )
}

/** Thirty pictures a second: smooth to the eye, light on a phone that is also filming and looking. */
private const val FRAME_NS = 33_000_000L
/** A wall's photo by its corners: top left, top right, bottom right, bottom left. */
private val WALL_SQUARE = WallPhoto.SIZE.toFloat().let { floatArrayOf(0f, 0f, it, 0f, it, it, 0f, it) }
/** A thing covers most of the way to where it was last seen in this long. */
private const val EASE_S = 0.12f
/** Carried on at its pace this long at most past the last picture: a late picture does not send a vehicle off. */
private const val COAST_S = 0.35f
/** Pictures closer than this give no pace; how much of each new one's pace is taken; the most believed, m/s. */
private const val MIN_GAP_S = 0.04f
private const val PACE_SHARE = 0.5f
private const val MAX_ASIDE_MPS = 6f
private const val MAX_AHEAD_MPS = 45f
private const val MIN_ZOOM = 0.6f
/** How far the 3D map's camera stands from the road it looks at, unzoomed, metres. */
private const val MAP_DIST_M = 20f
private const val MAP_AHEAD_M = 2f
private const val MAP_CENTRE_Y = 0.88f
/** Tilted [LOW_PITCH_DEG]: the eye 4.5 m up, 16.8 m short of what it looks at, so 13.5 m behind the phone; the horizon a third down the screen. */
private const val LOW_DIST_M = 17.4f
private const val LOW_AHEAD_M = 3.3f
private const val LOW_CENTRE_Y = 0.70f
private const val MAX_ZOOM = 1.6f
private const val HINT_MS = 6_000L
private const val RED_WITHIN_M = 90f
private const val PERSON_WITHIN_M = 45f
