package com.openauto.dash.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import com.openauto.dash.link.BuildingLook
import com.openauto.dash.link.PhotoAnswer
import com.openauto.dash.link.PhotoQuestion
import com.openauto.dash.roadwatch.BuildingStyle
import com.openauto.dash.roadwatch.FacadeMatch
import com.openauto.dash.roadwatch.Props
import com.openauto.dash.roadwatch.RoadMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * What the buildings of the streets driven look like, for Road watch's 3D map: while driving by day, now and then a
 * picture of the street ahead goes to the car, whose Gemini says the colour of the walls and roofs and the floors on
 * either side ([BuildingLook]). Each answer is kept at the two sides of the spot looked at, and colours the map's
 * buildings near it ([near]). Rough on purpose: a street's look, not a wall's, so the GPS being metres off does not matter.
 * The pictures are kept nowhere; only the colours and floors stay on the phone.
 */
internal object StreetLooks {
    private class Spot(val lat: Double, val lon: Double, val look: BuildingLook)

    private val spots = ArrayList<Spot>()
    /** [spots] by square of the map ([cell]), and each building's style once looked up: both made again at each answer. */
    private val grid = HashMap<Long, ArrayList<Spot>>()
    private val styles = HashMap<Long, BuildingStyle?>()
    private var file: File? = null
    /** The buildings Gemini described one by one, by their map id (RoadMap.buildingId), and where they are kept. */
    private val byId = HashMap<Long, BuildingLook>()
    private var idFile: File? = null
    private var pendingSeen: List<FacadeMatch.InView> = emptyList()
    /** The photo's middle line across it, and the tangent of half its angle across: where its props stand ([Props.onKerb]). */
    private var pendingView = floatArrayOf(0.5f, 0.6f)
    /** The map about the car when the photo was taken: its road's width and bend, along which the props stand. */
    private var pendingRoad: com.openauto.dash.roadwatch.Surroundings? = null
    private val ids = AtomicLong(System.currentTimeMillis())
    private var pending: Long? = null
    private var pendingPlace: DoubleArray? = null
    private var askedAt = -ASK_EVERY_MS
    private var waitMs = ASK_EVERY_MS

    private val _version = MutableStateFlow(0)
    /** Bumped at each answer kept: the map colours its buildings again. */
    val version: StateFlow<Int> = _version

    @Synchronized
    fun load(context: Context) {
        if (file != null) return
        StreetProps.load(context)
        val f = File(context.applicationContext.filesDir, "street_looks.txt")
        file = f
        runCatching {
            f.takeIf { it.exists() }?.readLines()?.takeLast(MAX_SPOTS)?.forEach { line ->
                val p = line.split(',')
                // Six fields before roofs and materials were asked.
                if (p.size == 6) spots += Spot(p[0].toDouble(), p[1].toDouble(), BuildingLook(p[2], p[3], p[4], p[5].toInt()))
                if (p.size == 11) spots += Spot(
                    p[0].toDouble(), p[1].toDouble(),
                    BuildingLook(p[2], p[3], p[4], p[5].toInt(), p[6], p[7], p[8].toFloat(), p[9] == "1", p[10] == "1")
                )
            }
        }
        val g = File(context.applicationContext.filesDir, "street_buildings.txt")
        idFile = g
        runCatching {
            g.takeIf { it.exists() }?.readLines()?.takeLast(MAX_SPOTS)?.forEach { line ->
                val p = line.split(',')
                if (p.size == 9) byId[p[0].toLong()] = BuildingLook("", p[1], p[2], p[3].toInt(), p[4], p[5], p[6].toFloat(), p[7] == "1", p[8] == "1")
            }
        }
        regrid()
    }

    /** Whether to look at the street ahead of [place] (lat, lon, heading) now: none asked lately, and this spot not known. */
    @Synchronized
    fun due(place: DoubleArray, now: Long = SystemClock.elapsedRealtime()): Boolean {
        if (place[2].isNaN() || now - askedAt < waitMs) return false
        if (LinkServer.state.value !is LinkState.Connected) return false
        if (pending != null) pending = null // never answered: the link dropped, or a car too old to know the question
        val (lat, lon) = StreetGeo.offset(place[0], place[1], place[2], AHEAD_M, 0.0)
        return around(lat, lon).none { StreetGeo.metres(lat, lon, it.lat, it.lon) < KNOWN_M }
    }

    /**
     * Sends the camera's frame (RGBA, as Road watch reads it) about [place] to the car; [inView], where the map's
     * buildings fall across it, to tell which Gemini describes; [carX] and [half], the photo's middle line and angle;
     * [road], the map about the car, so what it sees stands along its road's bend and width.
     */
    fun ask(context: Context, rgba: ByteBuffer, w: Int, h: Int, rowStride: Int, rotation: Int, place: DoubleArray, inView: List<FacadeMatch.InView>, carX: Float, half: Float, road: com.openauto.dash.roadwatch.Surroundings?) {
        load(context)
        val jpeg = runCatching { jpeg(rgba, w, h, rowStride, rotation) }.getOrNull()?.takeIf { it.size <= PhotoQuestion.MAX_BYTES } ?: return
        val id = ids.incrementAndGet()
        synchronized(this) {
            pending = id
            pendingPlace = place.copyOf()
            pendingSeen = inView
            pendingView = floatArrayOf(carX, half)
            pendingRoad = road
            askedAt = SystemClock.elapsedRealtime()
        }
        LinkServer.send(PhotoQuestion(id, PhotoQuestion.BUILDINGS, Base64.getEncoder().encodeToString(jpeg)))
    }

    fun answered(answer: PhotoAnswer) {
        val added = synchronized(this) {
            if (answer.id != pending) return
            val place = pendingPlace ?: return
            pending = null
            // No key, or offline: ask much less often, rather than every few seconds for nothing.
            waitMs = if (answer.ok) ASK_EVERY_MS else FAILED_WAIT_MS
            // Each map building Gemini described on its own: its own look.
            val placed = answer.buildings.filter { it.x0 >= 0f }
            val matched = FacadeMatch.match(pendingSeen, placed.map { it.x0 to it.x1 }).mapValues { placed[it.value] }
            byId += matched
            // Each side's widest as the street's look about the spot: for those it did not name, or the map has not yet.
            val new = answer.buildings.groupBy { it.side }.mapNotNull { (_, side) -> side.maxByOrNull { if (it.x0 >= 0f) it.x1 - it.x0 else 1f } }.map { look ->
                val right = if (look.side == BuildingLook.SIDE_LEFT) -SIDE_M else SIDE_M
                val (lat, lon) = StreetGeo.offset(place[0], place[1], place[2], AHEAD_M, right)
                Spot(lat, lon, look)
            }
            spots += new
            while (spots.size > MAX_SPOTS) spots.removeAt(0)
            regrid()
            // The lamps, benches and plants it saw, on the pavement at the angle it saw them; walls, fences and hedges along it.
            // From the map's road where it is known, not the GPS's place: a few metres off across the road, and
            // heading as the car does rather than as the road runs.
            val road = pendingRoad?.takeIf { !it.originLat.isNaN() && it.path.size >= 4 }
            val heading = road?.frameDeg ?: place[2]
            fun world(x: Float, z: Float): Pair<Double, Double> =
                if (road != null) StreetGeo.offset(road.originLat, road.originLon, road.frameDeg, z.toDouble(), (x + Props.fromMiddle(road)).toDouble())
                else StreetGeo.offset(place[0], place[1], place[2], z.toDouble(), x.toDouble())
            StreetProps.seen(answer.props.flatMap { p ->
                val side = when (p.side) { BuildingLook.SIDE_LEFT -> -1; BuildingLook.SIDE_RIGHT -> 1; else -> 0 }
                if (p.kind in Props.LINES) {
                    val colour = runCatching { android.graphics.Color.parseColor(p.colour) and 0xFFFFFF }.getOrDefault(0)
                    val line = Props.kerbLine(p.x0, p.x1, pendingView[0], pendingView[1], pendingRoad, side)?.map(Float::toDouble) ?: return@flatMap emptyList()
                    // (In the car's frame: x right as east, z ahead as north; turned to the world's by the heading.)
                    return@flatMap Props.segments(line).map { s ->
                        val (lat, lon) = world(s.e.toFloat(), s.n.toFloat())
                        Props.Point(p.kind, lat, lon, heading + s.turnDeg, s.lenM, colour)
                    }
                }
                (0 until p.count).mapNotNull { k ->
                    val u = p.x0 + (k + 0.5f) / p.count * (p.x1 - p.x0)
                    Props.onKerb(u, pendingView[0], pendingView[1], pendingRoad, side)?.let { (x, z) ->
                        val (lat, lon) = world(x, z)
                        // Turned to face the road.
                        Props.Point(p.kind, lat, lon, heading + if ((if (side != 0) side.toFloat() else x) > 0) -90.0 else 90.0)
                    }
                }
            })
            new to matched
        }.let { (spotsAdded, matched) ->
            runCatching {
                idFile?.appendText(matched.entries.joinToString("") { (id, l) ->
                    "$id,${l.facade},${l.roof},${l.floors},${l.roofShape},${l.material},${l.bayM},${if (l.shop) 1 else 0},${if (l.balconies) 1 else 0}\n"
                })
            }
            spotsAdded
        }
        if (added.isEmpty()) return
        runCatching {
            file?.appendText(added.joinToString("") {
                val l = it.look
                "${it.lat},${it.lon},${l.side},${l.facade},${l.roof},${l.floors},${l.roofShape},${l.material},${l.bayM},${if (l.shop) 1 else 0},${if (l.balconies) 1 else 0}\n"
            })
        }
        _version.value++
    }

    /** The look of the street nearest to ([lat], [lon]), when one was seen close enough. */
    @Synchronized
    fun near(lat: Double, lon: Double): BuildingLook? =
        around(lat, lon).map { it to StreetGeo.metres(lat, lon, it.lat, it.lon) }.filter { it.second < NEAR_M }.minByOrNull { it.second }?.first?.look

    /** Building [id] (RoadMap.buildingId) rebuilt as its street was described; null where none was. Every frame, so kept. */
    @Synchronized
    fun styleFor(id: Long): BuildingStyle? = styles.getOrPut(id) {
        (byId[id] ?: RoadMap.buildingAt(id).let { (lat, lon) -> near(lat, lon) })?.let(::styleOf)
    }

    /** Building [id]'s own description, when Gemini gave it one ([FacadeMatch]). */
    @Synchronized
    fun own(id: Long): BuildingLook? = byId[id]

    private fun cell(lat: Double, lon: Double): Long = kotlin.math.floor(lat / CELL_DEG).toLong() * 1_000_000L + kotlin.math.floor(lon / CELL_DEG).toLong()

    /** The spots in the squares about ([lat], [lon]): all those within [NEAR_M] and [KNOWN_M]. */
    private fun around(lat: Double, lon: Double): List<Spot> {
        val out = ArrayList<Spot>()
        for (dy in -1..1) for (dx in -1..1) grid[cell(lat + dy * CELL_DEG, lon + dx * CELL_DEG)]?.let(out::addAll)
        return out
    }

    private fun regrid() {
        grid.clear()
        styles.clear()
        for (s in spots) grid.getOrPut(cell(s.lat, s.lon)) { ArrayList() } += s
    }

    fun styleOf(l: BuildingLook): BuildingStyle? = runCatching {
        BuildingStyle(
            android.graphics.Color.parseColor(l.facade) and 0xFFFFFF, android.graphics.Color.parseColor(l.roof) and 0xFFFFFF,
            l.floors, l.roofShape, l.material, l.bayM, l.shop, l.balconies
        )
    }.getOrNull()

    /** The frame upright and small: the street's colours need no detail, and the link no big message. */
    private fun jpeg(rgba: ByteBuffer, w: Int, h: Int, rowStride: Int, rotation: Int): ByteArray {
        val src = rgba.duplicate().apply { rewind() }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (rowStride == w * 4) bitmap.copyPixelsFromBuffer(src) else {
            val packed = ByteBuffer.allocate(w * h * 4)
            val row = ByteArray(w * 4)
            for (y in 0 until h) {
                src.position(y * rowStride)
                src.get(row)
                packed.put(row)
            }
            packed.rewind()
            bitmap.copyPixelsFromBuffer(packed)
        }
        val scale = JPEG_SIDE.toFloat() / maxOf(w, h)
        val matrix = Matrix().apply { postScale(scale, scale); postRotate(rotation.toFloat()) }
        val small = Bitmap.createBitmap(bitmap, 0, 0, w, h, matrix, true)
        bitmap.recycle()
        return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 75, it); small.recycle() }.toByteArray()
    }

    /**
     * At most one picture this often: some 60 m apart in town, so each street's buildings are described ([NEAR_M] about
     * each spot); at 20 s, two thirds of a town drive stayed undescribed. 10 a minute at most, inside Gemini's free 15.
     */
    private const val ASK_EVERY_MS = 6_000L
    private const val FAILED_WAIT_MS = 10 * 60_000L
    /** The spot looked at, ahead of the car, and its two sides. */
    private const val AHEAD_M = 25.0
    private const val SIDE_M = 12.0
    /** A spot this close to one already seen is not asked about again. */
    private const val KNOWN_M = 60.0
    /** A building takes the look of the nearest spot this close; farther, none. */
    private const val NEAR_M = 45.0
    private const val MAX_SPOTS = 20_000
    /** A square of the map, degrees: some 100 m by 65 m in France, wider than [KNOWN_M] either way but north-south. */
    private const val CELL_DEG = 0.0009
    private const val JPEG_SIDE = 960
}

/** Flat-earth metres about a place: right for the few dozen metres a street's look spans. */
internal object StreetGeo {
    private const val M_PER_DEG = 111_320.0

    /** ([lat], [lon]) moved [aheadM] along [headingDeg] (clockwise from north) and [rightM] to its right. */
    fun offset(lat: Double, lon: Double, headingDeg: Double, aheadM: Double, rightM: Double): Pair<Double, Double> {
        val rad = Math.toRadians(headingDeg)
        val north = aheadM * cos(rad) - rightM * sin(rad)
        val east = aheadM * sin(rad) + rightM * cos(rad)
        return (lat + north / M_PER_DEG) to (lon + east / (M_PER_DEG * cos(Math.toRadians(lat))))
    }

    fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        hypot((lat2 - lat1) * M_PER_DEG, (lon2 - lon1) * M_PER_DEG * cos(Math.toRadians(lat1)))
}
