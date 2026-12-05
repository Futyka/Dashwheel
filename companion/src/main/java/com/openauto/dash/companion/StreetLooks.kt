package com.openauto.dash.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import com.openauto.dash.link.BuildingLook
import com.openauto.dash.link.PhotoAnswer
import com.openauto.dash.link.PhotoQuestion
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
    private var file: File? = null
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
        val f = File(context.applicationContext.filesDir, "street_looks.txt")
        file = f
        runCatching {
            f.takeIf { it.exists() }?.readLines()?.takeLast(MAX_SPOTS)?.forEach { line ->
                val p = line.split(',')
                if (p.size == 6) spots += Spot(p[0].toDouble(), p[1].toDouble(), BuildingLook(p[2], p[3], p[4], p[5].toInt()))
            }
        }
    }

    /** Whether to look at the street ahead of [place] (lat, lon, heading) now: none asked lately, and this spot not known. */
    @Synchronized
    fun due(place: DoubleArray, now: Long = SystemClock.elapsedRealtime()): Boolean {
        if (place[2].isNaN() || now - askedAt < waitMs) return false
        if (LinkServer.state.value !is LinkState.Connected) return false
        if (pending != null) pending = null // never answered: the link dropped, or a car too old to know the question
        val (lat, lon) = StreetGeo.offset(place[0], place[1], place[2], AHEAD_M, 0.0)
        return spots.none { StreetGeo.metres(lat, lon, it.lat, it.lon) < KNOWN_M }
    }

    /** Sends the camera's frame (RGBA, as Road watch reads it) about [place] to the car. */
    fun ask(context: Context, rgba: ByteBuffer, w: Int, h: Int, rowStride: Int, rotation: Int, place: DoubleArray) {
        load(context)
        val jpeg = runCatching { jpeg(rgba, w, h, rowStride, rotation) }.getOrNull()?.takeIf { it.size <= PhotoQuestion.MAX_BYTES } ?: return
        val id = ids.incrementAndGet()
        synchronized(this) {
            pending = id
            pendingPlace = place.copyOf()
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
            val new = answer.buildings.map { look ->
                val right = if (look.side == BuildingLook.SIDE_LEFT) -SIDE_M else SIDE_M
                val (lat, lon) = StreetGeo.offset(place[0], place[1], place[2], AHEAD_M, right)
                Spot(lat, lon, look)
            }
            spots += new
            while (spots.size > MAX_SPOTS) spots.removeAt(0)
            new
        }
        if (added.isEmpty()) return
        runCatching {
            file?.appendText(added.joinToString("") { "${it.lat},${it.lon},${it.look.side},${it.look.facade},${it.look.roof},${it.look.floors}\n" })
        }
        _version.value++
    }

    /** The look of the street nearest to ([lat], [lon]), when one was seen close enough. */
    @Synchronized
    fun near(lat: Double, lon: Double): BuildingLook? =
        spots.map { it to StreetGeo.metres(lat, lon, it.lat, it.lon) }.filter { it.second < NEAR_M }.minByOrNull { it.second }?.first?.look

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

    /** At most one picture this often: a street is asked about once, and Gemini's free allowance lasts. */
    private const val ASK_EVERY_MS = 20_000L
    private const val FAILED_WAIT_MS = 10 * 60_000L
    /** The spot looked at, ahead of the car, and its two sides. */
    private const val AHEAD_M = 25.0
    private const val SIDE_M = 12.0
    /** A spot this close to one already seen is not asked about again. */
    private const val KNOWN_M = 60.0
    /** A building takes the look of the nearest spot this close; farther, none. */
    private const val NEAR_M = 45.0
    private const val MAX_SPOTS = 20_000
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
