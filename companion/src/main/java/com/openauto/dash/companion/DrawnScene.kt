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

/** Road watch's screen: the camera's picture, the road drawn ([RoadDrawn]), the 3D road ([DrawnScene]), or the 3D road from the driver's seat. */
enum class RoadViewKind { CAMERA, DRAWN, SCENE, SEAT }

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

    private val _kind = MutableStateFlow(RoadViewKind.DRAWN)
    val kind: StateFlow<RoadViewKind> = _kind

    private val _car = MutableStateFlow(true)
    /** The driver's own car shown on the 3D road. */
    val car: StateFlow<Boolean> = _car

    fun load(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        _kind.value = RoadViewKind.entries.firstOrNull { it.name == saved } ?: RoadViewKind.DRAWN
        _car.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_CAR, true)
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
internal fun DrawnScene(view: RoadView, modifier: Modifier = Modifier, seat: Boolean = false) {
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
            for (s in RoadPainter.paint(motion.shown(view.picture, label), size.width, size.height, look, zoom, own, seat)) when (s) {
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
                is RoadShape.Label -> {
                    val text = measurer.measure(s.text, style)
                    val padX = 12.dp.toPx()
                    val padY = 5.dp.toPx()
                    val plate = Size(text.size.width + 2 * padX, text.size.height + 2 * padY)
                    val at = Offset(s.x - plate.width / 2, s.y - plate.height)
                    drawRoundRect(Color(s.argb), at, plate, CornerRadius(plate.height / 2))
                    drawText(text, Color(s.textArgb), Offset(at.x + padX, at.y + padY))
                }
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
    /** The car in its lane, as drawn now: the lane's reading steps from frame to frame. */
    private var offset: Float? = null
    /** By thing: metres aside, metres ahead, as drawn now. */
    private val at = HashMap<Int, FloatArray>()

    fun step(picture: RoadPicture, mps: Float, dt: Float) {
        // A new frame brings its own distance travelled: what was rolled on since the last one starts again.
        if (picture !== of) { of = picture; rolled = 0f } else rolled = (rolled + mps * dt).coerceAtMost(mps * 0.5f)
        val k = 1f - exp(-dt / EASE_S)
        offset = picture.offset?.let { to -> offset?.let { it + (to - it) * k / 3 } ?: to }
        val seen = HashSet<Int>()
        for (t in picture.things) {
            if (t.id == 0) continue
            seen += t.id
            val p = at[t.id]
            if (p == null) at[t.id] = floatArrayOf(t.x, t.z) else { p[0] += (t.x - p[0]) * k; p[1] += (t.z - p[1]) * k }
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
private const val MIN_ZOOM = 0.6f
private const val MAX_ZOOM = 1.6f
private const val HINT_MS = 6_000L
private const val RED_WITHIN_M = 90f
private const val PERSON_WITHIN_M = 45f
