package com.openauto.dash.roadwatch

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** The drawn road's two looks: the issue's first picture by day, its second by night. */
enum class RoadLook { DAY, NIGHT }

/** The driver's own car on the 3D road: left out, drawn as any car, or the screen's own picture of it from behind. */
enum class OwnCar { HIDDEN, DRAWN, PICTURE }

/**
 * A map drawn under the road ([RoadPainter.paint]'s `map`): its camera, as MapLibre's, looks [pitchDeg] down from
 * straight down (MapLibre's tilt) at the ground [aheadM] metres ahead of the phone, from [distM] metres away, with
 * MapLibre's field of view. Only what the camera sees is painted then, the map draws the ground, roads and buildings.
 * [centreY]: where on the screen, from its top (0) to its foot (1), that point is (MapLibre's padding moves it): low,
 * the car sits low and the road runs away up the screen, as if from behind it, MapLibre's tilt going no further than 60°.
 */
data class MapCamera(val pitchDeg: Float = 60f, val distM: Float = 70f, val aheadM: Float = 20f, val centreY: Float = 0.5f) {
    companion object {
        /** MapLibre's camera is 1.5 screen heights from the point it looks at: its field of view, 36.87° tall. */
        const val FOCAL_HEIGHTS = 1.5f
    }
}

/** What a screen paints, in its own pixels, in the order given. Colours are ARGB. */
sealed interface RoadShape {
    /** A filled outline, [points] as x, y pairs; shaded from [argb] at its top to [argbBelow] at its bottom. */
    /**
     * For a screen that paints in depth ([RoadRaster]; [RoadPainter.paint]'s `solid`): [depth], how far from the eye each
     * corner is, metres; [normals], which way the surface faces at each corner (x right, y up, z away from the eye), when
     * it is a rounded one to be lit as it is painted, [argb] then its colour before the light; [gloss]: how it shines.
     */
    class Poly(val points: FloatArray, val argb: Int, val argbBelow: Int = argb, val depth: FloatArray? = null, val normals: FloatArray? = null, val gloss: Float = 0f) : RoadShape
    class Disc(val x: Float, val y: Float, val r: Float, val argb: Int, val ringArgb: Int = 0, val ringWidth: Float = 0f, val depth: Float = 0f) : RoadShape
    /** Words on a rounded plate, its bottom middle at ([x], [y]). */
    class Label(val x: Float, val y: Float, val text: String, val argb: Int, val textArgb: Int) : RoadShape
    /**
     * The photo the screen holds of building [id]'s wall [wall] ([WallPhoto]), stretched over [points]: the wall's top at
     * its first corner, its top at its second, its foot at its second, its foot at its first. A screen without the photo
     * paints nothing: the plain wall is under it.
     */
    class Photo(val points: FloatArray, val id: Long, val wall: Int) : RoadShape
    /** The screen's picture of the driver's car from behind ([OwnCar.PICTURE]): [w] pixels wide, the middle of its foot at ([x], [y]). */
    class Car(val x: Float, val y: Float, val w: Float) : RoadShape
}

/**
 * A [RoadPicture] as shapes for a screen [w] x [h] pixels: the road seen from
 * behind and above the car, everything on it a plain box, far things fading
 * into the haze. No drawing library here, so the phone and the head unit can
 * paint the same list and the geometry is tested on the JVM.
 */
object RoadPainter {
    /**
     * [zoom]: 1 the usual view; less shows more of the road around the car, more brings the car nearer.
     * [seat]: the road as the driver sees it over the dashboard, the car itself out of the picture.
     */
    /** [solid]: for a screen that paints in depth ([RoadRaster]): each shape with how far it is, rounded bodies left unlit with the way they face. */
    fun paint(picture: RoadPicture, w: Float, h: Float, look: RoadLook, zoom: Float = 1f, own: OwnCar = OwnCar.DRAWN, seat: Boolean = false, solid: Boolean = false, map: MapCamera? = null): List<RoadShape> =
        Scene(picture, w, h, if (look == RoadLook.DAY) DAY else NIGHT, zoom.coerceIn(0.5f, 2f), if (seat) OwnCar.HIDDEN else own, seat && map == null, solid, map).shapes()

    private const val LANE = RoadPicture.LANE_M
    /** The car's tail this far from the eye, and the car this long: things [z] metres ahead stand at ZC + CAR + z. */
    private const val ZC = 20f
    private const val CAR = 4.4f
    /**
     * The camera looks from the windscreen, this far behind the car's nose: a distance is the camera's, so on the road
     * a thing stands that much nearer the drawn car's nose, or every gap would show two metres too long.
     */
    private const val NOSE = 1.8f
    /** Where the phone stands from the eye: a map's camera ([MapCamera]) is placed from it. */
    private const val PHONE_Z = ZC + CAR - NOSE

    /** Where a thing the camera has [z] metres ahead stands, from the eye. */
    private fun ahead(z: Float): Float = ZC + CAR + maxOf(z - NOSE, 0.5f)
    private const val NEAR = 5f
    /** From the seat: the eye this high, the road drawn from this near it, and nothing drawn nearer the eye than [CLIP]. */
    private const val SEAT_M = 1.3f
    private const val SEAT_NEAR = 1f
    private const val CLIP = 0.5f
    private const val FAR = 330f
    /** A map's road up to this half width (a primary road) is taken for two-way: drawn as wide as the map has it. */
    private const val TWO_WAY_HALF_M = 4.5f
    /** Things further than this are not drawn. */
    private const val MAX_AHEAD = DrawnRoad.FAR_M
    /** The shoulder beside the road, and how far apart its marker posts stand, metres. */
    private const val SHOULDER = 1.1f
    /** Buildings are kept off the road from this far behind the car. */
    private const val CLEAR_FROM_M = -15f
    private const val POST_EVERY = 25f
    /** A vehicle in the next lane nearer than this is close alongside. */
    private const val BESIDE_WITHIN_M = 7f
    /** A vehicle this far beyond the outermost lane is parked along the road (further, off it); its half width and a little. */
    private const val PARKED_M = RoadComposer.KERB_M + RoadComposer.OFF_KERB_M
    private const val PARKED_HALF_M = 1.1f
    /** A camera colour whose channels spread less than this share of the brightest is a grey. */
    private const val GREY_SPREAD = 0.3f
    private const val DASH_EVERY = 9f
    private const val DASH = 3.2f
    /** A lorry's load, and its cab, in metres of its length and height. */
    private const val TRAILER = 7.8f
    private const val CAB = 2.3f
    private const val CAB_TOP = 2.9f

    private class Colours(
        val sky0: Int, val sky1: Int, val ground: Int, val road: Int, val fog: Int, val line: Int, val vehicle: Int, val glass: Int,
        val own: Int, val path: Int, val pathAlpha: Float, val crit: Int, val warn: Int, val chip: Int, val chipText: Int,
        val shadow: Int, val tail: Int, val person: Int, val personIn: Int, val pole: Int, val block: Int,
        /** Night: lamps glow and the car lights its way. */
        val lit: Boolean
    )

    private val DAY = Colours(
        0xFFE9EDF2.toInt(), 0xFFCFD5DE.toInt(), 0xFFC3C9D2.toInt(), 0xFFAEB5C0.toInt(), 0xFFCFD5DE.toInt(), 0xFFFFFFFF.toInt(),
        0xFFE4E7EC.toInt(), 0xFF8A94A4.toInt(), 0xFFD63F38.toInt(), 0xFF2F6BFF.toInt(), 0.34f, 0xFFE03A3A.toInt(), 0xFFE8A200.toInt(),
        0xFFFFFFFF.toInt(), 0xFF18202E.toInt(), 0xFF5A6373.toInt(), 0xFFD8433C.toInt(), 0xFF7B8494.toInt(), 0xFFE03A3A.toInt(), 0xFF8A93A2.toInt(), 0xFFD3D8E0.toInt(), false
    )
    // Dark as other cars' driving views are by night (2026-12-02): a near-black, neutral world, colour kept for what it
    // means (blue the car's way, red danger, amber a warning). It was the issue's second picture's bright blue.
    private val NIGHT = Colours(
        0xFF0A0D13.toInt(), 0xFF171D29.toInt(), 0xFF10141C.toInt(), 0xFF202734.toInt(), 0xFF171D29.toInt(), 0xFFE6EBF3.toInt(),
        0xFF8E99AB.toInt(), 0xFF2B3444.toInt(), 0xFFF2F5FA.toInt(), 0xFF3D8BFF.toInt(), 0.5f, 0xFFFF4D4D.toInt(), 0xFFFFC53D.toInt(),
        0xFF202734.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFFF5A4A.toInt(), 0xFF35E0A0.toInt(), 0xFFFF4D4D.toInt(), 0xFF8A93A2.toInt(), 0xFF242C3A.toInt(), true
    )
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val BLACK = 0xFF000000.toInt()
    private const val HOUSING = 0xFF181C24.toInt()
    private const val LAMP_OFF = 0xFF3C424E.toInt()
    private const val TYRE = 0xFF15181E.toInt()
    private const val HEADLAMP = 0xFFFFF6D8.toInt()
    private const val LIT_WINDOW = 0xFFFFE9A8.toInt()
    /** Windows are drawn on buildings less hazed than this: those within some 70 m. */
    private const val WINDOWS_FOG = 0.7f
    private const val OPAQUE = 0xFF000000.toInt()
    /** A rebuilt building's windows by day, a glass wall's glass, an unlit window at night, a shop's window, how tall a shop is. */
    private const val WINDOW_GLASS = 0xFF3A4655.toInt()
    private const val GLASS_WALL = 0xFF5F7C96.toInt()
    private const val NIGHT_GLASS = 0xFF1C222C.toInt()
    private const val SHOP_GLASS = 0xFF2C3A48.toInt()
    private const val SHOP_M = 3.8f
    private const val OWN_TAIL = 0xFFFF8A70.toInt()
    private const val STOP_RED = 0xFFD42A20.toInt()
    /** A roundabout's island: the ground greened a little; drawn round in this many pieces, its kerb this wide (m). */
    private const val GRASS = 0xFF6E9A5A.toInt()
    private const val RING_STEPS = 48
    private const val KERB_W = 0.4f
    /** Within this of a ring's road (m), the car is on the roundabout. */
    private const val ON_RING_M = 3f
    private val LAMPS = intArrayOf(0xFFFF463C.toInt(), 0xFFFFBE28.toInt(), 0xFF3CE182.toInt())

    /** A vehicle as two boxes: the body, and a cabin (or a rider) from [cabFrom] to [cabTo] metres along it, up to [cabTop]. */
    private class Body(val w: Float, val l: Float, val h: Float, val cabFrom: Float = 0f, val cabTo: Float = 0f, val cabTop: Float = 0f)

    private fun body(kind: ThingKind): Body = when (kind) {
        // A lorry: its cab ahead of a load of TRAILER metres.
        ThingKind.TRUCK -> Body(2.5f, 10.5f, 3.5f)
        ThingKind.VAN -> Body(1.95f, 4.9f, 1.05f, 0.25f, 3.9f, 1.9f)
        ThingKind.BUS -> Body(2.5f, 11f, 3f)
        ThingKind.MOTORCYCLE -> Body(0.7f, 2f, 1f, 0.5f, 1.3f, 1.7f)
        ThingKind.BICYCLE -> Body(0.5f, 1.8f, 0.9f, 0.5f, 1.1f, 1.7f)
        else -> Body(1.8f, CAR, 0.85f, 0.7f, 3f, 1.45f)
    }

    /**
     * One slice across a car, [t] of its length from its tail: half its width there as a share of the car's ([w]), the
     * height of its belt ([hb], where the glass begins) and of its roof ([hr]; the belt's again where there is no cabin).
     */
    private class Slice(val t: Float, val w: Float, val hb: Float, val hr: Float)

    /** A car rounded as the issue's pictures have them: a skin over these slices, tail to nose. */
    private val SALOON = arrayOf(
        Slice(0f, 0.74f, 0.74f, 0.74f), Slice(0.03f, 0.9f, 0.9f, 0.9f), Slice(0.1f, 0.98f, 0.97f, 0.97f), Slice(0.2f, 1f, 0.97f, 1.04f),
        Slice(0.36f, 1f, 0.95f, 1.44f), Slice(0.58f, 1f, 0.93f, 1.44f), Slice(0.75f, 1f, 0.9f, 0.95f), Slice(0.92f, 0.95f, 0.82f, 0.82f),
        Slice(0.98f, 0.86f, 0.72f, 0.72f), Slice(1f, 0.7f, 0.6f, 0.6f)
    )
    /** A van: upright ends, the roof all along. */
    private val VAN_SLICES = arrayOf(
        Slice(0f, 0.86f, 1.1f, 1.72f), Slice(0.03f, 0.97f, 1.15f, 1.88f), Slice(0.5f, 1f, 1.15f, 1.9f), Slice(0.74f, 1f, 1.12f, 1.86f),
        Slice(0.86f, 1f, 1.05f, 1.1f), Slice(0.97f, 0.93f, 0.92f, 0.92f), Slice(1f, 0.78f, 0.7f, 0.7f)
    )
    /** A bus: a van's shape, taller and longer, a band of windows along it. */
    private val BUS_SLICES = arrayOf(
        Slice(0f, 0.9f, 1.35f, 2.85f), Slice(0.015f, 1f, 1.4f, 3f), Slice(0.985f, 1f, 1.4f, 3f), Slice(1f, 0.9f, 1.3f, 2.85f)
    )
    /** How far off the ground a car's sill is, and from where its light comes (from above, behind the eye), a unit vector. */
    private const val SILL = 0.2f
    private const val SEAM = 1.06f
    private const val LX = -0.24f
    private const val LY = 0.86f
    private const val LZ = -0.45f

    /** How long a vehicle of [kind] is drawn, metres. */
    fun lengthM(kind: ThingKind): Float = body(kind).l

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val x = a shr shift and 255
            return (x + ((b shr shift and 255) - x) * t).toInt().coerceIn(0, 255) shl shift
        }
        return BLACK or ch(16) or ch(8) or ch(0)
    }

    /** A colour off the camera, its hue brought out: under a grey sky a red car films a dull brown. */
    private fun vivid(rgb: Int): Int {
        val r = rgb shr 16 and 255
        val g = rgb shr 8 and 255
        val b = rgb and 255
        val mean = (r + g + b) / 3f
        // Little hue in it: a grey or silver car with the sky's or a wall's cast on it, drawn grey (silver cars were beige).
        if (maxOf(r, g, b) - minOf(r, g, b) < GREY_SPREAD * maxOf(r, g, b)) return BLACK or (mean.toInt() * 0x010101)
        fun ch(v: Int) = (mean + (v - mean) * 1.5f).toInt().coerceIn(0, 255)
        return BLACK or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    private fun alpha(argb: Int, a: Float): Int = (argb and 0xFFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

    private fun shade(argb: Int, k: Float): Int = mix(argb, if (k > 0) WHITE else BLACK, abs(k))

    private class Scene(val p: RoadPicture, val w: Float, val h: Float, val c: Colours, zoom: Float, val own: OwnCar, seat: Boolean, val solid: Boolean = false, val map: MapCamera? = null) {
        /** The next [shaded] shape's corners' facing and shine ([RoadShape.Poly.normals]), for a rounded body; taken once. */
        private var facing: FloatArray? = null
        private var gloss = 0f
        /** The map camera's tilt from straight down: its sine is how far behind, its cosine how high, the eye is. */
        private val sinP = map?.let { kotlin.math.sin(Math.toRadians(it.pitchDeg.toDouble())).toFloat() } ?: 0f
        private val cosP = map?.let { kotlin.math.cos(Math.toRadians(it.pitchDeg.toDouble())).toFloat() } ?: 1f
        /** The map camera's focal length, pixels. */
        private val mapF = MapCamera.FOCAL_HEIGHTS * h
        private val out = ArrayList<RoadShape>()
        private val wide = w > h
        private val horizon = h * if (seat) (if (wide) 0.46f else 0.4f) else if (wide) 0.3f else 0.38f
        /** How far up the road the eye is: behind the car, or (from the seat) where the camera is in it. */
        private val back = if (map != null) PHONE_Z + map.aheadM - map.distM * sinP else if (seat) ZC + CAR - NOSE else 0f
        private val near = back + if (seat) SEAT_NEAR else NEAR
        /** From the seat the eye is where the car is in its lane. */
        private val aside = if (seat) (p.offset ?: 0f) * LANE else 0f
        /** The focal length, pixels: the car's lane is a fifth of a wide screen at the car, half of a tall one. */
        private val f = if (seat) (if (wide) 0.7f else 1.1f) * w * zoom else (if (wide) 0.2f else 0.5f) * w * ZC / LANE * zoom
        /** The eye's height, set so the car's tail sits low on the screen. */
        private val eye = if (map != null) map.distM * cosP else if (seat) SEAT_M else (h * (if (wide) 0.8f else 0.82f) - horizon) * ZC / f

        /** The middle of the car's road ahead from the map, as x, z pairs from the car; without it the road is straight. */
        private val path = p.around?.path?.takeIf { it.size >= 4 }
        /**
         * Where the car's road ends, a scene z: at a roundabout's island ahead (the ring is drawn on from there), or on a
         * ring where it turns back round the island; far off otherwise. Drawn on straight, it ran through the island.
         */
        private val roadEnd: Float = p.around?.rings.orEmpty().fold(FAR) { end, r ->
            val m = if (hypot(r.x, r.z) <= r.radius + r.halfWidth + ON_RING_M) r.z + r.radius
            else if (r.z > 0f && abs(r.x - (p.around?.bendAt(r.z) ?: 0f)) < r.radius) r.z - r.radius + r.halfWidth
            else return@fold end
            minOf(end, m.coerceAtLeast(1f) + ZC + CAR)
        }

        /** Off while the map's own roads and buildings are drawn: they are where they stand, not along the car's lane. */
        private var bent = true

        /** How far right the car's lane has bent, a scene z from the eye. */
        private fun bend(z: Float): Float = if (bent) p.around?.bendAt(z - ZC - CAR) ?: 0f else 0f

        /** What stands on the car's road is moved aside whole by the bend where it stands, not bent along its length. */
        private var shift = 0f

        /** A vehicle turned off the road's direction is drawn as one that is not, each corner then turned about its middle ([px], [pz]): the turn's sine and cosine. */
        private var ys = 0f
        private var yc = 1f
        private var px = 0f
        private var pz = 0f

        /** Whether the eye sees the left side (rather than the right) of what has its middle at [x], [z] from the eye. */
        private fun leftSeen(x: Float, z: Float): Boolean =
            if (ys == 0f) x + bend(z) + shift > 0
            // Where the eye is in the turned vehicle's own frame.
            else x - px > yc * (aside - shift - px) - ys * (back - pz)

        private fun sx(x: Float, z: Float, y: Float = 0f) =
            if (map != null) w / 2 + mapF * (x + bend(z) + shift - aside) / depth(y, z) else w / 2 + f * (x + bend(z) + shift - aside) / (z - back)
        private fun sy(y: Float, z: Float) =
            if (map != null) h * map.centreY - mapF * ((y - eye) * sinP + (z - back) * cosP) / depth(y, z) else horizon + f * (eye - y) / (z - back)
        /** How far ahead of the eye, along the way it looks, a point is; level, its distance up the road. */
        private fun depth(y: Float, z: Float) = if (map != null) (z - back) * sinP - (y - eye) * cosP else z - back
        /** Pixels a metre measures [z] up the road. */
        private fun scale(y: Float, z: Float) = (if (map != null) mapF else f) / depth(y, z)

        /** [xyz]: corners as x (right), y (up), z (from the eye), metres. */
        private fun poly(argb: Int, vararg xyz: Float) = shaded(argb, argb, *xyz)

        /** As [poly], shaded from [argb] at its top on the screen to [below] at its bottom. */
        private fun shaded(argb: Int, below: Int, vararg corners: Float) {
            var xyz = corners
            if (ys != 0f) {
                xyz = corners.copyOf()
                for (i in 0 until xyz.size / 3) {
                    val dx = xyz[i * 3] - px
                    val dz = xyz[i * 3 + 2] - pz
                    xyz[i * 3] = px + yc * dx + ys * dz
                    xyz[i * 3 + 2] = pz - ys * dx + yc * dz
                }
            }
            // Cut where it passes behind the eye: a wall or a road beside the driver's seat.
            val cut = back + CLIP
            if ((2 until xyz.size step 3).any { xyz[it] < cut }) {
                val kept = ArrayList<Float>()
                val n = xyz.size / 3
                for (i in 0 until n) {
                    val j = (i + 1) % n
                    val az = xyz[i * 3 + 2]
                    val bz = xyz[j * 3 + 2]
                    if (az >= cut) { kept += xyz[i * 3]; kept += xyz[i * 3 + 1]; kept += az }
                    if ((az >= cut) != (bz >= cut)) {
                        val t = (cut - az) / (bz - az)
                        kept += xyz[i * 3] + (xyz[j * 3] - xyz[i * 3]) * t
                        kept += xyz[i * 3 + 1] + (xyz[j * 3 + 1] - xyz[i * 3 + 1]) * t
                        kept += cut
                    }
                }
                if (kept.size < 9) return
                xyz = kept.toFloatArray()
            }
            val pts = FloatArray(xyz.size / 3 * 2)
            for (i in 0 until xyz.size / 3) {
                pts[i * 2] = sx(xyz[i * 3], xyz[i * 3 + 2], xyz[i * 3 + 1])
                pts[i * 2 + 1] = sy(xyz[i * 3 + 1], xyz[i * 3 + 2])
            }
            // (Cut behind the eye its corners are no longer those its facing was given for: lit flat.)
            val n = facing?.takeIf { it.size == xyz.size }
            facing = null
            out += if (solid) RoadShape.Poly(pts, argb, below, FloatArray(xyz.size / 3) { depth(xyz[it * 3 + 1], xyz[it * 3 + 2]) }, n, gloss) else RoadShape.Poly(pts, argb, below)
        }

        private fun rect(x0: Float, y0: Float, x1: Float, y1: Float, argb: Int, below: Int = argb) {
            out += RoadShape.Poly(floatArrayOf(x0, y0, x1, y0, x1, y1, x0, y1), argb, below)
        }

        /** A strip of the car's road between two distances, in pieces where the road bends. */
        private fun strip(x: Float, half: Float, z0: Float, z1: Float, argb: Int) {
            var a = z0
            while (a < z1) {
                val e = if (path == null) z1 else minOf(z1, a + if (a < 110f) 5f else 30f)
                poly(argb, x - half, 0f, a, x + half, 0f, a, x + half, 0f, e, x - half, 0f, e)
                a = e
            }
        }

        /** A road of the map, flat on the ground along its middle line. */
        private fun sideRoad(road: SideRoad) {
            val l = road.line
            for (i in 0 until l.size / 2 - 1) {
                val ax = l[i * 2]; val az = l[i * 2 + 1] + ZC + CAR
                val bx = l[i * 2 + 2]; val bz = l[i * 2 + 3] + ZC + CAR
                val len = hypot(bx - ax, bz - az)
                if (len < 0.1f) continue
                val px = (bz - az) / len * road.halfWidth
                val pz = -(bx - ax) / len * road.halfWidth
                // Lengthened by its half width, so two stretches meet without a gap at a bend.
                val ex = (bx - ax) / len * road.halfWidth
                val ez = (bz - az) / len * road.halfWidth
                poly(c.road, ax + px - ex, 0f, az + pz - ez, ax - px - ex, 0f, az - pz - ez, bx - px + ex, 0f, bz - pz + ez, bx + px + ex, 0f, bz + pz + ez)
            }
        }

        /** A roundabout: its ring road, and the island in its middle edged by a kerb. */
        private fun roundabout(r: RoadRing) {
            val cz = r.z + ZC + CAR
            val inner = (r.radius - r.halfWidth).coerceAtLeast(1.5f)
            val outer = r.radius + r.halfWidth
            fun at(rad: Float, k: Int): Pair<Float, Float> {
                val a = 2 * PI.toFloat() * k / RING_STEPS
                return r.x + rad * cos(a) to cz + rad * sin(a)
            }
            val island = mix(c.ground, GRASS, 0.35f)
            for (k in 0 until RING_STEPS) {
                val (ax, az) = at(outer, k); val (bx, bz) = at(outer, k + 1)
                val (cx, cz2) = at(inner, k + 1); val (dx, dz) = at(inner, k)
                poly(c.road, ax, 0f, az, bx, 0f, bz, cx, 0f, cz2, dx, 0f, dz)
            }
            for (k in 0 until RING_STEPS) {
                val (ax, az) = at(inner, k); val (bx, bz) = at(inner, k + 1)
                val (kx, kz) = at(inner - KERB_W, k + 1); val (lx, lz) = at(inner - KERB_W, k)
                poly(alpha(c.line, 0.7f), ax, 0f, az, bx, 0f, bz, kx, 0f, kz, lx, 0f, lz)
                poly(island, lx, 0f, lz, kx, 0f, kz, r.x, 0f, cz)
            }
        }

        /** A building: the walls that face the eye, the farthest first, and its roof when the eye is above it. */
        private fun block(b: Block, fog: Float) {
            val r = b.ring
            val n = r.size / 2
            if (n < 3) return
            var area = 0f
            for (i in 0 until n) {
                val j = (i + 1) % n
                area += r[i * 2] * r[j * 2 + 1] - r[j * 2] * r[i * 2 + 1]
            }
            val turn = if (area > 0) 1f else -1f
            // Rebuilt as Gemini described its street, or dressed as the camera saw it; toned towards the scene so it sits
            // in it, and by night only its windows tell.
            val st = b.style
            val face = Facades.of(b.look)
            val seen = st?.wall?.let { it or OPAQUE } ?: face?.wall
            // A rebuilt one keeps its colour by day: it is the street's own, not a guess to tone down.
            val col = mix(if (seen == null) c.block else mix(seen, c.block, if (c.lit) 0.75f else if (st != null) 0f else 0.1f), c.fog, fog)
            val walls = ArrayList<Pair<Float, FloatArray>>()
            for (i in 0 until n) {
                val j = (i + 1) % n
                val ax = r[i * 2]; val az = r[i * 2 + 1] + ZC + CAR
                val bx = r[j * 2]; val bz = r[j * 2 + 1] + ZC + CAR
                val len = hypot(bx - ax, bz - az)
                if (len < 0.05f) continue
                // The wall's outward side, and whether the eye is on it.
                val nx = (bz - az) / len * turn
                val nz = -(bx - ax) / len * turn
                val mx = (ax + bx) / 2
                val mz = (az + bz) / 2
                if (nx * (aside - mx) + nz * (back - mz) <= 0f) continue
                walls += hypot(mx - aside, mz - back) to floatArrayOf(ax, az, bx, bz, nx, i.toFloat())
            }
            for ((_, wl) in walls.sortedByDescending { it.first }) {
                // Walls that face the road a little lighter than those that face the car.
                val wall = shade(col, -0.2f + 0.14f * abs(wl[4]))
                // Lighter towards the roof, where the sky's light falls.
                shaded(shade(wall, 0.14f), shade(wall, -0.1f), wl[0], 0f, wl[1], wl[2], 0f, wl[3], wl[2], b.height, wl[3], wl[0], b.height, wl[1])
                // The camera's own photo of this wall, by day, and the haze over it; no drawn windows on it then.
                if (wl[5].toInt() == b.photo && !c.lit && wl[1] > back + 1f && wl[3] > back + 1f) {
                    val top = minOf(b.height, WallPhoto.TOP_M)
                    out += RoadShape.Photo(
                        floatArrayOf(sx(wl[0], wl[1]), sy(top, wl[1]), sx(wl[2], wl[3]), sy(top, wl[3]), sx(wl[2], wl[3]), sy(0f, wl[3]), sx(wl[0], wl[1]), sy(0f, wl[1])),
                        b.id, b.photo
                    )
                    poly(alpha(c.fog, fog * 0.8f), wl[0], 0f, wl[1], wl[2], 0f, wl[3], wl[2], top, wl[3], wl[0], top, wl[1])
                    continue
                }
                if (st != null) {
                    if (fog <= WINDOWS_FOG) styledWall(st, wl, wall, fog, b.id)
                    continue
                }
                // Its windows, storey by storey, on the nearer buildings: far ones are too small to tell.
                // None invented on a building the camera photographed: its other walls stay plain rather than get windows it may not have.
                if (face == null || fog > WINDOWS_FOG || (b.photo >= 0 && !c.lit)) continue
                val len = hypot(wl[2] - wl[0], wl[3] - wl[1])
                // From the seat a wall is close and long: more of its windows, or each would be a shop front.
                val bays = (len / face.bayM).toInt().coerceAtMost(if (back > 0f) 14 else 6)
                val floors = (b.height / face.floorM).toInt().coerceAtMost(6)
                val glass = mix(if (c.lit) LIT_WINDOW else face.glass, c.fog, fog)
                for (fl in 0 until floors) for (k in 0 until bays) {
                    // By night some are lit, the same ones each frame.
                    if (c.lit && (fl * 7 + k * 3 + b.id.toInt()) % 3 != 0) continue
                    val t0 = (k + 0.25f) / bays
                    val t1 = (k + 0.75f) / bays
                    val y0 = fl * face.floorM + 1f
                    val y1 = y0 + face.floorM * 0.45f
                    val x0 = wl[0] + (wl[2] - wl[0]) * t0; val z0 = wl[1] + (wl[3] - wl[1]) * t0
                    val x1 = wl[0] + (wl[2] - wl[0]) * t1; val z1 = wl[1] + (wl[3] - wl[1]) * t1
                    poly(glass, x0, y0, z0, x1, y0, z1, x1, y1, z1, x0, y1, z0)
                }
            }
            if (st != null) styledRoof(st, b, fog)
            else if (b.height < eye) {
                val roof = FloatArray(n * 3)
                for (i in 0 until n) { roof[i * 3] = r[i * 2]; roof[i * 3 + 1] = b.height; roof[i * 3 + 2] = r[i * 2 + 1] + ZC + CAR }
                poly(shade(col, 0.12f), *roof)
            }
        }

        /**
         * A rebuilt building's wall [wl] (its ends' x, z), over its [wall] colour: the bands of its storeys as its
         * material has them, a shop front along the ground, its windows bay by bay, balconies under them.
         */
        private fun styledWall(st: BuildingStyle, wl: FloatArray, wall: Int, fog: Float, id: Long) {
            val len = hypot(wl[2] - wl[0], wl[3] - wl[1])
            val bays = (len / st.bayM).toInt().coerceIn(1, if (back > 0f) 14 else 10)
            fun at(t: Float) = (wl[0] + (wl[2] - wl[0]) * t) to (wl[1] + (wl[3] - wl[1]) * t)
            fun quad(argb: Int, t0: Float, t1: Float, y0: Float, y1: Float) {
                val (x0, z0) = at(t0)
                val (x1, z1) = at(t1)
                poly(argb, x0, y0, z0, x1, y0, z1, x1, y1, z1, x0, y1, z0)
            }
            val glass = mix(if (c.lit) LIT_WINDOW else if (st.material == BuildingStyle.GLASS) GLASS_WALL else WINDOW_GLASS, c.fog, fog)
            val dark = mix(if (c.lit) NIGHT_GLASS else WINDOW_GLASS, c.fog, fog)
            val ground = if (st.shop) SHOP_M else 0f
            val floors = st.floors.coerceAtMost(12)
            // The shop: one long window, lit at night, and its sign above it.
            if (st.shop) {
                quad(mix(if (c.lit) LIT_WINDOW else SHOP_GLASS, c.fog, fog), 0.04f, 0.96f, 0.3f, SHOP_M - 0.9f)
                quad(shade(wall, -0.45f), 0.04f, 0.96f, SHOP_M - 0.7f, SHOP_M - 0.1f)
            }
            for (fl in 0 until floors) {
                val y = ground + fl * st.floorM
                // The storey's band: brick's darker course, stone's pale cornice, concrete's joint.
                when (st.material) {
                    BuildingStyle.BRICK -> quad(shade(wall, -0.22f), 0f, 1f, y, y + 0.25f)
                    BuildingStyle.STONE -> quad(shade(wall, 0.25f), 0f, 1f, y + st.floorM - 0.3f, y + st.floorM)
                    BuildingStyle.CONCRETE -> quad(shade(wall, -0.3f), 0f, 1f, y, y + 0.08f)
                }
                if (st.shop && fl == 0) continue
                if (st.material == BuildingStyle.GLASS) {
                    // A glass wall: the storey all glass, its frames between the bays.
                    quad(glass, 0f, 1f, y + 0.6f, y + st.floorM - 0.2f)
                    for (k in 1 until bays) quad(shade(wall, -0.35f), k.toFloat() / bays - 0.006f, k.toFloat() / bays + 0.006f, y, y + st.floorM)
                    continue
                }
                for (k in 0 until bays) {
                    val t0 = (k + 0.27f) / bays
                    val t1 = (k + 0.73f) / bays
                    // By night some are lit, the same ones each frame.
                    val lit = !c.lit || (fl * 7 + k * 3 + id.toInt()) % 3 == 0
                    quad(if (lit) glass else dark, t0, t1, y + 0.9f, y + st.floorM * 0.78f)
                    if (st.balconies && (fl > 0 || !st.shop)) quad(shade(wall, -0.5f), t0 - 0.06f / bays * 4, t1 + 0.06f / bays * 4, y + 0.75f, y + 0.95f)
                }
            }
        }

        /** A rebuilt building's roof ([Roofs]): the faces the eye sees, the farthest first, lit from the sky's side. */
        private fun styledRoof(st: BuildingStyle, b: Block, fog: Float) {
            val n = b.ring.size / 2
            val xs = FloatArray(n) { b.ring[it * 2] }
            val zs = FloatArray(n) { b.ring[it * 2 + 1] + ZC + CAR }
            val cx = xs.average().toFloat()
            val cz = zs.average().toFloat()
            val roof = mix(mix(st.roof or OPAQUE, c.block, if (c.lit) 0.8f else 0.1f), c.fog, fog)
            val seen = Roofs.faces(xs, zs, b.height, st.roofShape).mapNotNull { f ->
                val k = f.size / 3
                // The face's normal, turned outwards and up, and whether the eye is on its side.
                var nx = (f[4] - f[1]) * (f[8] - f[2]) - (f[5] - f[2]) * (f[7] - f[1])
                var ny = (f[5] - f[2]) * (f[6] - f[0]) - (f[3] - f[0]) * (f[8] - f[2])
                var nz = (f[3] - f[0]) * (f[7] - f[1]) - (f[4] - f[1]) * (f[6] - f[0])
                var mx = 0f; var my = 0f; var mz = 0f
                for (i in 0 until k) { mx += f[i * 3]; my += f[i * 3 + 1]; mz += f[i * 3 + 2] }
                mx /= k; my /= k; mz /= k
                if (nx * (mx - cx) + ny + nz * (mz - cz) < 0f) { nx = -nx; ny = -ny; nz = -nz }
                if (nx * (aside - mx) + ny * (eye - my) + nz * (back - mz) <= 0f) return@mapNotNull null
                val norm = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-4f)
                hypot(mx - aside, mz - back) to (f to (ny / norm - 0.3f * nx / norm))
            }
            for ((_, face) in seen.sortedByDescending { it.first }) poly(shade(roof, (face.second - 0.6f) * 0.4f), *face.first)
        }

        private fun disc(x0: Float, y: Float, z0: Float, r: Float, argb: Int, ring: Int = 0, ringWidth: Float = 0f) {
            val x = if (ys == 0f) x0 else px + yc * (x0 - px) + ys * (z0 - pz)
            val z = if (ys == 0f) z0 else pz - ys * (x0 - px) + yc * (z0 - pz)
            out += RoadShape.Disc(sx(x, z, y), sy(y, z), r * scale(y, z), argb, ring, ringWidth * scale(y, z), depth(y, z))
        }

        /** The three faces the eye sees of a box: the side towards the middle, the top, the back. */
        private fun box(x0: Float, x1: Float, y0: Float, y1: Float, z0: Float, z1: Float, col: Int, top: Int = col) {
            val xs = if (leftSeen((x0 + x1) / 2, z0)) x0 else x1
            poly(shade(col, -0.28f), xs, y0, z0, xs, y0, z1, xs, y1, z1, xs, y1, z0)
            poly(shade(top, 0.12f), x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1)
            poly(shade(col, -0.1f), x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0)
        }

        /**
         * A street lamp, bench or plant ([Props.parts]): each part's sides that face the eye, the farthest first, and its
         * top (or its underside, above the eye); a lamp's light a pool on the ground.
         */
        private fun prop(s: PropSpot, fog: Float) {
            val z0 = s.z + ZC + CAR
            for (part in Props.parts(s.kind, s.turn.toDouble(), s.seed, c.lit, s.len, s.colour)) {
                val col = mix(part.colour or OPAQUE, c.fog, fog)
                val r = part.ring
                val n = r.size / 2
                if (part.glow) {
                    val pool = FloatArray(n * 3) { i -> when (i % 3) { 0 -> s.x + r[i / 3 * 2]; 1 -> 0.02f; else -> z0 + r[i / 3 * 2 + 1] } }
                    poly(alpha(col, 0.28f * (1f - fog)), *pool)
                    continue
                }
                var area = 0f
                for (i in 0 until n) { val j = (i + 1) % n; area += r[i * 2] * r[j * 2 + 1] - r[j * 2] * r[i * 2 + 1] }
                val turn = if (area > 0) 1f else -1f
                val sides = ArrayList<Pair<Float, FloatArray>>()
                for (i in 0 until n) {
                    val j = (i + 1) % n
                    val ax = s.x + r[i * 2]; val az = z0 + r[i * 2 + 1]
                    val bx = s.x + r[j * 2]; val bz = z0 + r[j * 2 + 1]
                    val len = hypot(bx - ax, bz - az)
                    if (len < 0.01f) continue
                    val nx = (bz - az) / len * turn
                    val nz = -(bx - ax) / len * turn
                    val mx = (ax + bx) / 2
                    val mz = (az + bz) / 2
                    if (nx * (aside - mx) + nz * (back - mz) <= 0f) continue
                    sides += hypot(mx - aside, mz - back) to floatArrayOf(ax, az, bx, bz, nx)
                }
                for ((_, sd) in sides.sortedByDescending { it.first }) {
                    val side = shade(col, -0.18f + 0.12f * abs(sd[4]))
                    shaded(shade(side, 0.08f), shade(side, -0.12f), sd[0], part.base, sd[1], sd[2], part.base, sd[3], sd[2], part.top, sd[3], sd[0], part.top, sd[1])
                }
                val cap = if (part.top < eye) part.top else if (part.base > eye) part.base else continue
                val lid = FloatArray(n * 3) { i -> when (i % 3) { 0 -> s.x + r[i / 3 * 2]; 1 -> cap; else -> z0 + r[i / 3 * 2 + 1] } }
                poly(shade(col, if (cap == part.top) 0.14f else -0.25f), *lid)
            }
        }

        /** A slice's outline at [z]: ten corners, up its right side, over the roof, down its left. */
        private fun ring(sl: Slice, x: Float, half: Float, z: Float, lean: Float): FloatArray {
            val w = sl.w * half
            val cab = sl.hr - sl.hb > 0.25f
            // The cabin leans in above the belt ([lean]: a car's much, a van's and a bus's little); a bonnet or a boot is only crowned.
            val wr = if (cab) w * lean else w * 0.86f
            val yr = if (cab) sl.hr - 0.07f else sl.hb + 0.05f
            val top = if (cab) sl.hr else sl.hb + 0.08f
            val xs = floatArrayOf(0.9f * w, w, w, wr, 0.5f * wr)
            val ys = floatArrayOf(SILL, SILL + 0.2f, sl.hb, yr, top)
            val r = FloatArray(30)
            for (k in 0..4) {
                r[k * 3] = x + xs[k]; r[k * 3 + 1] = ys[k]; r[k * 3 + 2] = z
                r[(9 - k) * 3] = x - xs[k]; r[(9 - k) * 3 + 1] = ys[k]; r[(9 - k) * 3 + 2] = z
            }
            return r
        }

        /**
         * A car as a rounded skin over [slices], its near end at [z] (its nose when [nose]), each face lit from above and
         * the farthest painted first; [lamp] its lamps' colour at that end.
         */
        private fun skin(slices: Array<Slice>, x: Float, z: Float, w: Float, l: Float, body: Int, glass: Int, nose: Boolean, lamp: Int) {
            val lean = if (slices === SALOON) 0.78f else 0.9f
            val rings = slices.map { ring(it, x, w / 2, z + l * if (nose) 1 - it.t else it.t, lean) }
            // Each face: its corners, and its colour before the light.
            class Face(val pts: FloatArray, val col: Int, val at: IntArray = IntArray(0))
            val faces = ArrayList<Face>()
            // Painted in depth, the skin is lit as it is painted, smoothly: which way it faces at each corner of each ring,
            // across what runs round the ring and what runs along the car there, turned as the car is.
            val out3 = if (!solid) null else Array(rings.size) { i ->
                FloatArray(30).also { n ->
                    val a = rings[maxOf(i - 1, 0)]; val b = rings[minOf(i + 1, rings.size - 1)]; val r = rings[i]
                    for (k in 0..9) {
                        val k0 = maxOf(k - 1, 0) * 3; val k1 = minOf(k + 1, 9) * 3
                        val ux = r[k1] - r[k0]; val uy = r[k1 + 1] - r[k0 + 1]
                        val vx = b[k * 3] - a[k * 3]; val vy = b[k * 3 + 1] - a[k * 3 + 1]; val vz = b[k * 3 + 2] - a[k * 3 + 2]
                        var nx = uy * vz; var ny = -ux * vz; var nz = ux * vy - uy * vx
                        if (nx * (r[k * 3] - x) + ny * (r[k * 3 + 1] - 0.7f) + nz * (r[k * 3 + 2] - (z + l / 2)) < 0) { nx = -nx; ny = -ny; nz = -nz }
                        val len = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
                        n[k * 3] = (yc * nx + ys * nz) / len; n[k * 3 + 1] = ny / len; n[k * 3 + 2] = (-ys * nx + yc * nz) / len
                    }
                }
            }
            for (i in 0 until slices.size - 1) {
                val a = rings[i]; val b = rings[i + 1]
                val cabA = slices[i].hr - slices[i].hb > 0.25f
                val cabB = slices[i + 1].hr - slices[i + 1].hb > 0.25f
                for (k in 0 until 9) {
                    // Glass: the side windows between two slices of the cabin, and the screens where it rises and falls.
                    val pane = if (cabA && cabB) k == 2 || k == 6 else (cabA != cabB) && k in 2..6
                    faces += Face(floatArrayOf(a[k * 3], a[k * 3 + 1], a[k * 3 + 2], a[k * 3 + 3], a[k * 3 + 4], a[k * 3 + 5], b[k * 3 + 3], b[k * 3 + 4], b[k * 3 + 5], b[k * 3], b[k * 3 + 1], b[k * 3 + 2]), if (pane) glass else body, intArrayOf(i, k, i, k + 1, i + 1, k + 1, i + 1, k))
                }
            }
            faces += Face(rings.first(), body)
            faces += Face(rings.last(), body)
            // The lamps on the near end, a bar each side as the pictures have them, and the number plate between.
            val cx = x; val cy = 0.7f; val cz = z + l / 2
            // The eye, in the car's own frame.
            val ex = aside - shift; val ez = back
            fun depth(f: Face): Float {
                var mx = 0f; var mz = 0f
                val n = f.pts.size / 3
                for (i in 0 until n) { mx += f.pts[i * 3]; mz += f.pts[i * 3 + 2] }
                mx /= n; mz /= n
                // Turned about the car's middle, as [shaded] turns it.
                val tx = px + yc * (mx - px) + ys * (mz - pz)
                val tz = pz - ys * (mx - px) + yc * (mz - pz)
                return (tx - ex) * (tx - ex) + (tz - ez) * (tz - ez)
            }
            for (f in faces.sortedByDescending(::depth)) {
                val q = f.pts
                // The face's normal, pointing out of the car.
                val ux = q[3] - q[0]; val uy = q[4] - q[1]; val uz = q[5] - q[2]
                val m = q.size - 3
                val vx = q[m] - q[0]; val vy = q[m + 1] - q[1]; val vz = q[m + 2] - q[2]
                var nx = uy * vz - uz * vy; var ny = uz * vx - ux * vz; var nz = ux * vy - uy * vx
                val len = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz)
                if (len < 1e-6f) continue
                var mx = 0f; var my = 0f; var mz = 0f
                for (i in 0 until q.size / 3) { mx += q[i * 3]; my += q[i * 3 + 1]; mz += q[i * 3 + 2] }
                val n = q.size / 3
                if (nx * (mx / n - cx) + ny * (my / n - cy) + nz * (mz / n - cz) < 0) { nx = -nx; ny = -ny; nz = -nz }
                // The light stays where it is as the car turns.
                val wx = yc * nx + ys * nz
                val wz = -ys * nx + yc * nz
                // Facing away from the eye, it is behind the faces that face it: not painted (half the work).
                val tx = px + yc * (mx / n - px) + ys * (mz / n - pz)
                val tz = pz - ys * (mx / n - px) + yc * (mz / n - pz)
                if (wx * (ex - tx) + ny * (eye - my / n) + wz * (ez - tz) < 0f) continue
                if (out3 != null && f.at.isNotEmpty()) {
                    facing = FloatArray(12) { j -> out3[f.at[j / 3 * 2]][f.at[j / 3 * 2 + 1] * 3 + j % 3] }
                    gloss = if (f.col == glass) 1f else 0.45f
                    poly(f.col, *q)
                    continue
                }
                val lit = ((wx * LX + ny * LY + wz * LZ) / len).coerceIn(-1f, 1f)
                // A little larger than it is, about its middle: no hairline of what is behind shows between two faces.
                val g = FloatArray(q.size)
                for (i in 0 until n) {
                    g[i * 3] = mx / n + (q[i * 3] - mx / n) * SEAM
                    g[i * 3 + 1] = my / n + (q[i * 3 + 1] - my / n) * SEAM
                    g[i * 3 + 2] = mz / n + (q[i * 3 + 2] - mz / n) * SEAM
                }
                poly(shade(f.col, -0.3f + 0.46f * maxOf(lit, 0f) + 0.1f * minOf(lit, 0f)), *g)
            }
            // The lamps on the near end, a bar each side as the pictures have them.
            val near = if (nose) slices.last() else slices.first()
            val hw = near.w * w / 2
            for (side in intArrayOf(-1, 1)) {
                val x0 = x + side * hw * 0.3f; val x1 = x + side * hw * 0.94f
                poly(lamp, x0, near.hb - 0.2f, z, x1, near.hb - 0.2f, z, x1, near.hb - 0.05f, z, x0, near.hb - 0.05f, z)
            }
        }

        /** [yaw]: how far it is turned, radians, the end drawn nearest swinging to the left when positive. */
        private fun vehicle(kind: ThingKind, x: Float, zNear: Float, col: Int, fog: Float, oncoming: Boolean = false, yaw: Float = 0f, flipped: Boolean = false, mine: Boolean = false) {
            val b = body(kind)
            ys = sin(yaw)
            yc = cos(yaw)
            // Turned, its nearest corner stays where it was seen.
            val z = if (ys == 0f) zNear else zNear + b.l / 2 * (abs(yc) - 1) + b.w / 2 * abs(ys)
            px = x
            pz = z + b.l / 2
            // Turned so far that its near end faces away from the eye: the same vehicle, seen from its other end.
            if (!flipped && ys != 0f && ys * (aside - shift - px) + yc * (back - pz) > 0f) return vehicle(kind, x, zNear, col, fog, !oncoming, -yaw, true)
            val x0 = x - b.w / 2
            val x1 = x + b.w / 2
            val body = mix(col, c.fog, fog)
            val tyre = mix(TYRE, c.fog, fog)
            // The driver's own car stands out: dark glass, as the pictures have it.
            val glass = if (mine) mix(HOUSING, col, 0.12f) else mix(mix(col, c.glass, 0.8f), c.fog, fog)
            val two = b.w < 1f
            poly(alpha(c.shadow, 0.34f * (1 - fog)), x0 - 0.3f, 0f, z - 0.5f, x1 + 0.3f, 0f, z - 0.5f, x1 + 0.3f, 0f, z + b.l + 0.3f, x0 - 0.3f, 0f, z + b.l + 0.3f)
            // The tyres first, so the body hides their tops.
            val xs = if (leftSeen(x, z)) x0 else x1
            if (two) disc(x, 0.32f, z, 0.32f, tyre)
            // At the axle, where the body is as wide as they stand: under a rounded tail they stood out like feet.
            else for (a in floatArrayOf(x0 + 0.02f, x1 - 0.26f)) poly(tyre, a, 0f, z + 0.5f, a + 0.24f, 0f, z + 0.5f, a + 0.24f, 0.3f, z + 0.5f, a, 0.3f, z + 0.5f)
            val dark = shade(body, -0.45f)
            when {
                // A lorry coming: its load behind, then the cab and its windscreen.
                kind == ThingKind.TRUCK && oncoming -> {
                    box(x0 + 0.25f, x1 - 0.25f, 0.4f, 0.95f, z + CAB, z + b.l, dark)
                    box(x0, x1, 0.95f, b.h, z + CAB + 0.4f, z + b.l, body)
                    box(x0, x1, 0.4f, CAB_TOP, z, z + CAB, body)
                    poly(glass, x0 + 0.15f, 1.75f, z, x1 - 0.15f, 1.75f, z, x1 - 0.15f, CAB_TOP - 0.3f, z, x0 + 0.15f, CAB_TOP - 0.3f, z)
                }
                // A lorry ahead: the cab beyond, the load on its frame, the two doors' seam.
                kind == ThingKind.TRUCK -> {
                    box(x0, x1, 0.4f, CAB_TOP, z + b.l - CAB, z + b.l, body)
                    box(x0 + 0.25f, x1 - 0.25f, 0.4f, 0.95f, z, z + TRAILER, dark)
                    box(x0, x1, 0.95f, b.h, z, z + TRAILER, body)
                    poly(shade(body, -0.3f), x - 0.03f, 1.05f, z, x + 0.03f, 1.05f, z, x + 0.03f, b.h - 0.1f, z, x - 0.03f, b.h - 0.1f, z)
                }
                // A bus's end window (its windscreen, taller, when it comes) and the band of windows along its side.
                kind == ThingKind.BUS -> {
                    skin(BUS_SLICES, x, z, b.w, b.l, body, glass, oncoming, mix(if (oncoming) HEADLAMP else c.tail, c.fog, fog))
                    poly(glass, x0 + 0.3f, if (oncoming) 1.3f else 1.7f, z, x1 - 0.3f, if (oncoming) 1.3f else 1.7f, z, x1 - 0.3f, b.h - 0.45f, z, x0 + 0.3f, b.h - 0.45f, z)
                }
                // Two wheels: the machine, its rider, the rider's head.
                two -> {
                    box(x0 + 0.1f, x1 - 0.1f, 0.3f, b.h - 0.1f, z, z + b.l, shade(body, -0.35f))
                    // The rider: hips on the saddle, shoulders wider, arms out to the bars, a helmet.
                    val zr = z + b.cabFrom
                    poly(shade(body, -0.12f), x - 0.3f, 1.3f, zr, x - 0.42f, 1.02f, zr, x - 0.34f, 0.98f, zr, x - 0.2f, 1.2f, zr)
                    poly(shade(body, -0.12f), x + 0.3f, 1.3f, zr, x + 0.42f, 1.02f, zr, x + 0.34f, 0.98f, zr, x + 0.2f, 1.2f, zr)
                    poly(body, x - 0.2f, b.h - 0.1f, zr, x + 0.2f, b.h - 0.1f, zr, x + 0.28f, 1.38f, zr, x + 0.16f, 1.48f, zr, x - 0.16f, 1.48f, zr, x - 0.28f, 1.38f, zr)
                    disc(x, b.cabTop - 0.02f, zr, 0.16f, shade(body, -0.3f))
                }
                // A car or a van: rounded, its lamps and all (coming towards the car, its nose is the near end).
                else -> skin(if (kind == ThingKind.VAN) VAN_SLICES else SALOON, x, z, b.w, b.l, body, glass, oncoming, if (mine) OWN_TAIL else mix(if (oncoming) HEADLAMP else c.tail, c.fog, fog))
            }
            // Turned, it shows its flank: a wheel towards each end of it.
            if (abs(ys) > 0.5f) {
                val r = if (b.l > 8f) 0.5f else 0.32f
                for (a in floatArrayOf(0.18f, 0.82f)) disc(if (two) x else xs, r, z + b.l * a, r, tyre)
            }
            // Red lamps on a tail, white ones on a face.
            val lamp = if (oncoming) HEADLAMP else c.tail
            val tail = mix(lamp, c.fog, fog)
            val small = kind == ThingKind.CAR || kind == ThingKind.VAN || kind == ThingKind.BUS
            val y = if (kind == ThingKind.CAR) 0.55f else if (kind == ThingKind.BUS) 0.75f else 0.62f
            if (small) {
                // Its lamps are on its skin; at night they glow.
                if (c.lit) for (a in floatArrayOf(x - b.w * 0.23f, x + b.w * 0.23f)) disc(a, if (kind == ThingKind.BUS) 1.22f else if (kind == ThingKind.VAN) 0.98f else 0.62f, z, 0.26f, alpha(lamp, 0.2f * (1 - fog)))
            } else if (two) {
                if (c.lit) disc(x, y + 0.1f, z, 0.3f, alpha(lamp, 0.3f * (1 - fog)))
                poly(tail, x - 0.15f, y, z, x + 0.15f, y, z, x + 0.15f, y + 0.2f, z, x - 0.15f, y + 0.2f, z)
            } else {
                for (a in floatArrayOf(x0 + 0.1f, x1 - 0.55f)) {
                    if (c.lit) disc(a + 0.22f, y + 0.1f, z, 0.3f, alpha(lamp, 0.22f * (1 - fog)))
                    poly(tail, a, y, z, a + 0.45f, y, z, a + 0.45f, y + 0.2f, z, a, y + 0.2f, z)
                }
            }
            ys = 0f
            yc = 1f
        }

        /** A car's cabin: narrower at the roof, its rear window leaning in, glass all round under a roof of the body's colour. */
        private fun cabin(x0: Float, x1: Float, y0: Float, y1: Float, z0: Float, z1: Float, glass: Int, roof: Int, near: Float = 0.55f, far: Float = 0.9f) {
            val left = leftSeen((x0 + x1) / 2, z0)
            val xs = if (left) x0 else x1
            val xt = if (left) x0 + 0.14f else x1 - 0.14f
            poly(shade(glass, -0.18f), xs, y0, z0, xs, y0, z1, xt, y1, z1 - far, xt, y1, z0 + near)
            poly(shade(roof, 0.12f), x0 + 0.14f, y1, z0 + near, x1 - 0.14f, y1, z0 + near, x1 - 0.14f, y1, z1 - far, x0 + 0.14f, y1, z1 - far)
            poly(glass, x0, y0, z0, x1, y0, z0, x1 - 0.14f, y1, z0 + near, x0 + 0.14f, y1, z0 + near)
        }

        private fun person(x: Float, z: Float, fog: Float) {
            // In the car's lane: in the way.
            val inWay = abs(x) < LANE / 2
            val col = mix(if (inWay) c.personIn else c.person, c.fog, fog)
            disc(x, 0f, z, 0.45f, alpha(c.shadow, 0.25f * (1 - fog)))
            // A figure as the pictures have them: legs narrowing to the feet, arms hanging, shoulders wider than the hips, a head.
            val dark = shade(col, -0.14f)
            for (side in intArrayOf(-1, 1)) {
                poly(dark, x + side * 0.02f, 0.86f, z, x + side * 0.19f, 0.86f, z, x + side * 0.15f, 0f, z, x + side * 0.05f, 0f, z)
                poly(dark, x + side * 0.25f, 1.4f, z, x + side * 0.34f, 1.36f, z, x + side * 0.31f, 0.8f, z, x + side * 0.24f, 0.8f, z)
            }
            poly(col, x - 0.19f, 0.84f, z, x + 0.19f, 0.84f, z, x + 0.27f, 1.38f, z, x + 0.16f, 1.47f, z, x - 0.16f, 1.47f, z, x - 0.27f, 1.38f, z)
            poly(dark, x - 0.06f, 1.44f, z, x + 0.06f, 1.44f, z, x + 0.06f, 1.54f, z, x - 0.06f, 1.54f, z)
            disc(x, 1.64f, z, 0.13f, shade(col, 0.1f))
            if (inWay) disc(x, 0f, z, 0.7f, 0, alpha(c.personIn, 0.8f * (1 - fog)), 0.08f)
        }

        private fun light(x: Float, z: Float, lit: LightColour?, fog: Float) {
            box(x - 0.07f, x + 0.07f, 0f, 3.3f, z, z + 0.14f, mix(c.pole, c.fog, fog))
            box(x - 0.24f, x + 0.24f, 3.3f, 4.5f, z, z + 0.3f, mix(HOUSING, c.fog, fog))
            for (i in 0..2) {
                val y = 4.25f - i * 0.36f
                val on = lit?.ordinal == i
                if (on) disc(x, y, z, 0.4f, alpha(LAMPS[i], 0.28f * (1 - fog)))
                disc(x, y, z, 0.13f, if (on) mix(LAMPS[i], c.fog, fog / 2) else LAMP_OFF)
            }
        }

        private fun stopSign(x: Float, z: Float, fog: Float) {
            box(x - 0.05f, x + 0.05f, 0f, 2.2f, z, z + 0.1f, mix(c.pole, c.fog, fog))
            // Eight-sided, white-edged, as the sign is.
            for ((r, col) in listOf(0.47f to mix(WHITE, c.fog, fog), 0.4f to mix(STOP_RED, c.fog, fog))) {
                val pts = FloatArray(24)
                for (k in 0 until 8) {
                    val a = Math.toRadians(22.5 + 45.0 * k)
                    pts[k * 3] = x + r * kotlin.math.cos(a).toFloat()
                    pts[k * 3 + 1] = 2.65f + r * kotlin.math.sin(a).toFloat()
                    pts[k * 3 + 2] = z
                }
                poly(col, *pts)
            }
        }

        fun shapes(): List<RoadShape> {
            val danger = p.warning == RoadWarning.COLLISION || p.warning == RoadWarning.TOO_CLOSE
            // Under a map the map is the ground, its roads and its buildings: only what the camera sees is painted.
            val ground = map == null
            if (ground) {
                rect(0f, 0f, w, horizon, c.sky0, c.sky1)
                rect(0f, horizon, w, h, c.ground)
                // The map's roads under the car's own, so a junction reads as one.
                bent = false
                p.around?.roads?.forEach(::sideRoad)
                p.around?.rings?.forEach(::roundabout)
                bent = true
            }
            // Off the road (a car park, a yard) there is no road under the car: open ground, and what stands on it.
            val onRoad = p.around?.offRoad != true
            val left = if (onRoad) p.lanesBeside(-1) else 0
            val right = if (onRoad) p.lanesBeside(1) else -1
            // As wide as the map has its road: a two-way road with no lines and no traffic yet is tarmac on the car's left too,
            // not one lane with the car in its middle. (Wider roads are one carriageway of two: the car may be in any lane.)
            val mapped = p.around?.halfWidth?.takeIf { onRoad && it > 0f && it <= TWO_WAY_HALF_M }?.let { LANE / 2 - 2 * it } ?: 0f
            // And wide enough for the cars parked along it, beyond its lanes (RoadComposer puts them at the kerb).
            val laneL = -LANE * (left + 0.5f)
            val laneR = LANE * (maxOf(right, 0) + 0.5f)
            val parked = p.things.filter { it.kind.vehicle && (it.x < laneL || it.x > laneR) && abs(it.x) < abs(if (it.x < 0) laneL else laneR) + PARKED_M }
            val xl = minOf(laneL, mapped, parked.filter { it.x < 0 }.minOfOrNull { it.x - PARKED_HALF_M } ?: 0f)
            val xr = maxOf(LANE * (right + 0.5f), parked.filter { it.x > 0 }.maxOfOrNull { it.x + PARKED_HALF_M } ?: 0f)
            if (onRoad && ground) {
                // A shoulder either side, between the road's tone and the ground's.
                strip((xl + xr) / 2, (xr - xl) / 2 + SHOULDER, near, roadEnd, mix(c.road, c.ground, 0.55f))
                strip((xl + xr) / 2, (xr - xl) / 2, near, roadEnd, c.road)
                strip(xl, 0.1f, near, roadEnd, alpha(c.line, 0.6f))
                strip(xr, 0.1f, near, roadEnd, alpha(c.line, 0.6f))
            }
            val phase = p.travelledM % DASH_EVERY
            if (ground) for (i in (1 - left)..right) {
                val x = (i - 0.5f) * LANE
                val mine = i == 0 || i == 1
                val warned = (i == 0 && p.warning == RoadWarning.LANE_LEFT) || (i == 1 && p.warning == RoadWarning.LANE_RIGHT)
                if (warned) {
                    strip(x, 0.3f, near, minOf(140f, roadEnd), alpha(c.warn, 0.3f))
                    strip(x, 0.11f, near, roadEnd, c.warn)
                    continue
                }
                // The car's own lines faint while the camera doesn't see them; the others are guessed from the vehicles there.
                val a = if (!mine) 0.6f else if (if (i == 0) p.leftSeen else p.rightSeen) 0.95f else 0.25f
                // A line read as solid is drawn solid.
                if ((i == 0 && p.leftSolid) || (i == 1 && p.rightSolid)) {
                    strip(x, 0.09f, near, minOf(190f, roadEnd), alpha(c.line, a))
                    continue
                }
                var z = near - phase
                while (z < minOf(190f, roadEnd)) {
                    if (z + DASH > near) strip(x, 0.09f, maxOf(z, near), minOf(z + DASH, roadEnd), alpha(c.line, a))
                    z += DASH_EVERY
                }
            }
            val things = p.things.filter { it.z <= MAX_AHEAD }.sortedByDescending { it.z }
            val lead = things.firstOrNull { it.lead }
            // The car's way, lit up to the vehicle ahead.
            val from = if (back > 0f) near else ZC + CAR + 0.8f
            val to = minOf(roadEnd, if (!onRoad) from else lead?.let { ahead(it.z) - 0.6f } ?: (ZC + CAR + 95f))
            // Strong at the car, fading up the road.
            // (As wide as the car, and gone to nothing far up the road, as other cars' driving views draw the way ahead.)
            var a = from
            while (a < to) {
                val e = minOf(to, a + 3f)
                val t = ((a - from) / 90f).coerceAtMost(1f)
                strip(0f, 1.05f, a, e, alpha(if (danger) c.crit else c.path, c.pathAlpha * (if (back > 0f) 0.4f else 1f) * (1f - t) * (1f - 0.5f * t)))
                a = e
            }
            // At night the car lights its way.
            if (c.lit && back == 0f && ground) shaded(alpha(WHITE, 0f), alpha(WHITE, 0.2f), -0.9f, 0f, ZC + CAR, 0.9f, 0f, ZC + CAR, 3.4f, 0f, ZC + CAR + 30f, -3.4f, 0f, ZC + CAR + 30f)
            if (ground) rect(0f, horizon, w, horizon + h * 0.14f, c.fog, alpha(c.fog, 0f))

            // Everything that stands, the farthest first: the map's buildings among what the camera sees.
            val standing = ArrayList<Pair<Float, () -> Unit>>()
            // Under a map, only the buildings rebuilt from Gemini's words: the map draws the others.
            for (b0 in p.around?.buildings.orEmpty()) {
                if (!ground && b0.style == null) continue
                // None on the car's road as drawn ([RoadClear]): moved aside, or left out where it lies across it.
                val b = if (!onRoad) b0 else {
                    val push = RoadClear.push(b0.ring, xl - SHOULDER, xr + SHOULDER, CLEAR_FROM_M, MAX_AHEAD) { p.around?.bendAt(it) ?: 0f } ?: continue
                    if (push == 0f) b0 else b0.copy(ring = b0.ring.mapIndexed { i, v -> if (i % 2 == 0) v + push else v })
                }
                val depth = b.ring.filterIndexed { i, _ -> i % 2 == 1 }.average().toFloat()
                // The haze that makes the plain blocks recede, light on a rebuilt one: its colour is what was seen.
                val fog = when {
                    !ground -> 0f
                    b.style != null -> (0.04f + depth / 300f).coerceIn(0.04f, 0.4f)
                    else -> (0.25f + depth / 160f).coerceIn(0.25f, 0.8f)
                }
                standing += depth to { bent = false; block(b, fog); bent = true }
            }
            // The street's lamps, benches and plants: under a map, the map draws them.
            if (ground) for (s in p.around?.props.orEmpty()) {
                if (s.z > MAX_AHEAD) continue
                // Nothing on the car's road as drawn (wider than the map's, or bent off it by the gyroscope): a tree, a lamp
                // or a bench there is left out.
                if (onRoad && s.x - (p.around?.bendAt(s.z) ?: 0f) in (xl - SHOULDER)..(xr + SHOULDER)) continue
                val fog = (0.04f + s.z / 300f).coerceIn(0.04f, 0.5f)
                standing += s.z to { bent = false; prop(s, fog); bent = true }
            }
            // In open country (no building on the map about the car), marker posts along the road's edges, passing by.
            if (onRoad && ground && back == 0f && p.around?.buildings.isNullOrEmpty()) {
                var zp = POST_EVERY - p.travelledM % POST_EVERY
                while (zp < 150f) {
                    val z = ahead(zp)
                    val fog = ((zp - 40f) / 70f).coerceIn(0f, 0.88f)
                    standing += zp to {
                        for (x in floatArrayOf(xl - SHOULDER * 0.7f, xr + SHOULDER * 0.7f)) {
                            box(x - 0.06f, x + 0.06f, 0f, 0.95f, z, z + 0.12f, mix(c.line, c.fog, fog))
                            poly(mix(if (x < 0) c.line else c.crit, c.fog, fog), x - 0.06f, 0.62f, z, x + 0.06f, 0.62f, z, x + 0.06f, 0.82f, z, x - 0.06f, 0.82f, z)
                        }
                    }
                    zp += POST_EVERY
                }
            }
            for (t in things) standing += t.z to {
                // Far things fade into the haze; a thing whose distance is a guess is fainter still.
                val fog = maxOf(((t.z - 40f) / 70f).coerceIn(0f, 0.88f), if (t.sure) 0f else 0.5f)
                val z = ahead(t.z)
                shift = bend(z)
                bent = false
                when (t.kind) {
                    ThingKind.PERSON -> person(t.x, z, fog)
                    ThingKind.TRAFFIC_LIGHT -> light(t.x, z, t.light, fog * 0.6f)
                    ThingKind.STOP_SIGN -> stopSign(t.x, z, fog * 0.6f)
                    // One that comes is drawn nose first: the same turn swings it the other way.
                    // In its own colour where the camera saw it, toned towards the drawing's so it sits in it.
                    else -> {
                        val own = if (t.colour == 0) c.vehicle else mix(vivid(t.colour), c.vehicle, if (c.lit) 0.45f else 0.3f)
                        // Colour for what it means: red the one a warning is about, a blue cast on the vehicle ahead, an
                        // amber one on a vehicle close alongside.
                        // (Not one parked beyond the lanes.)
                        val beside = !t.lead && !t.oncoming && t.z < BESIDE_WITHIN_M && abs(t.x) in LANE * 0.5f..LANE * 1.5f && t.x in laneL..laneR
                        val col = if (t.lead && danger) c.crit else if (t.lead) mix(own, c.path, 0.3f) else if (beside) mix(own, c.warn, 0.4f) else own
                        vehicle(t.kind, t.x, z, col, fog, t.oncoming, if (t.oncoming) -t.turn else t.turn)
                    }
                }
                shift = 0f
                bent = true
            }
            standing.sortedByDescending { it.first }.forEach { it.second() }
            val x = (p.offset ?: 0f) * LANE
            when (own) {
                OwnCar.DRAWN -> {
                    // A glow on the road under the car, in its way's colour.
                    for ((grow, al) in listOf(0.55f to 0.1f, 0.3f to 0.14f, 0.1f to 0.18f)) poly(alpha(if (danger) c.crit else c.path, al), x - 0.9f - grow, 0f, ZC - grow, x + 0.9f + grow, 0f, ZC - grow, x + 0.9f + grow, 0f, ZC + CAR + grow, x - 0.9f - grow, 0f, ZC + CAR + grow)
                    vehicle(ThingKind.CAR, x, ZC, c.own, 0f, mine = true)
                }
                OwnCar.PICTURE -> {
                    poly(alpha(c.shadow, 0.34f), x - 1.2f, 0f, ZC - 0.5f, x + 1.2f, 0f, ZC - 0.5f, x + 1.2f, 0f, ZC + CAR, x - 1.2f, 0f, ZC + CAR)
                    out += RoadShape.Car(sx(x, ZC), sy(0f, ZC), 1.9f * scale(0f, ZC))
                }
                OwnCar.HIDDEN -> Unit
            }
            val text = p.leadLabel
            if (lead != null && text != null) {
                val b = body(lead.kind)
                val z = ahead(lead.z)
                val top = maxOf(b.h, b.cabTop) + 0.6f
            out += RoadShape.Label(sx(lead.x, z, top), sy(top, z), text, alpha(if (danger) c.crit else c.chip, 0.94f), if (danger) WHITE else c.chipText)
            }
            return out
        }
    }
}
