package com.openauto.dash.roadwatch

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The drawn road's two looks: the issue's first picture by day, its second by night. */
enum class RoadLook { DAY, NIGHT }

/** The driver's own car on the 3D road: left out, drawn as any car, or the screen's own picture of it from behind. */
enum class OwnCar { HIDDEN, DRAWN, PICTURE }

/** What a screen paints, in its own pixels, in the order given. Colours are ARGB. */
sealed interface RoadShape {
    /** A filled outline, [points] as x, y pairs; shaded from [argb] at its top to [argbBelow] at its bottom. */
    class Poly(val points: FloatArray, val argb: Int, val argbBelow: Int = argb) : RoadShape
    class Disc(val x: Float, val y: Float, val r: Float, val argb: Int, val ringArgb: Int = 0, val ringWidth: Float = 0f) : RoadShape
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
    fun paint(picture: RoadPicture, w: Float, h: Float, look: RoadLook, zoom: Float = 1f, own: OwnCar = OwnCar.DRAWN, seat: Boolean = false): List<RoadShape> =
        Scene(picture, w, h, if (look == RoadLook.DAY) DAY else NIGHT, zoom.coerceIn(0.5f, 2f), if (seat) OwnCar.HIDDEN else own, seat).shapes()

    private const val LANE = RoadPicture.LANE_M
    /** The car's tail this far from the eye, and the car this long: things [z] metres ahead stand at ZC + CAR + z. */
    private const val ZC = 20f
    private const val CAR = 4.4f
    /**
     * The camera looks from the windscreen, this far behind the car's nose: a distance is the camera's, so on the road
     * a thing stands that much nearer the drawn car's nose, or every gap would show two metres too long.
     */
    private const val NOSE = 1.8f

    /** Where a thing the camera has [z] metres ahead stands, from the eye. */
    private fun ahead(z: Float): Float = ZC + CAR + maxOf(z - NOSE, 0.5f)
    private const val NEAR = 5f
    /** From the seat: the eye this high, the road drawn from this near it, and nothing drawn nearer the eye than [CLIP]. */
    private const val SEAT_M = 1.3f
    private const val SEAT_NEAR = 1f
    private const val CLIP = 0.5f
    private const val FAR = 330f
    /** Things further than this are not drawn. */
    private const val MAX_AHEAD = 160f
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
        0xFFE4E7EC.toInt(), 0xFF8A94A4.toInt(), 0xFFD63F38.toInt(), 0xFF2F6BFF.toInt(), 0.13f, 0xFFE03A3A.toInt(), 0xFFE8A200.toInt(),
        0xFFFFFFFF.toInt(), 0xFF18202E.toInt(), 0xFF5A6373.toInt(), 0xFFD8433C.toInt(), 0xFF7B8494.toInt(), 0xFFE03A3A.toInt(), 0xFF8A93A2.toInt(), 0xFFD3D8E0.toInt(), false
    )
    private val NIGHT = Colours(
        0xFF0A2A94.toInt(), 0xFF3F8CFF.toInt(), 0xFF1A52D6.toInt(), 0xFF1746BD.toInt(), 0xFF3A82F5.toInt(), 0xFFFFFFFF.toInt(),
        0xFFEDF2FF.toInt(), 0xFF27408F.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0.55f, 0xFFFF5A5A.toInt(), 0xFFFFD23F.toInt(),
        0xFF0C2D9C.toInt(), 0xFFFFFFFF.toInt(), 0xFF0A2377.toInt(), 0xFFFF6A5A.toInt(), 0xFF35E0A0.toInt(), 0xFFFF5A5A.toInt(), 0xFFCFE0FF.toInt(), 0xFF2A66E6.toInt(), true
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
    private const val STOP_RED = 0xFFD42A20.toInt()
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

    /** How long a vehicle of [kind] is drawn, metres. */
    fun lengthM(kind: ThingKind): Float = body(kind).l

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val x = a shr shift and 255
            return (x + ((b shr shift and 255) - x) * t).toInt().coerceIn(0, 255) shl shift
        }
        return BLACK or ch(16) or ch(8) or ch(0)
    }

    private fun alpha(argb: Int, a: Float): Int = (argb and 0xFFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

    private fun shade(argb: Int, k: Float): Int = mix(argb, if (k > 0) WHITE else BLACK, abs(k))

    private class Scene(val p: RoadPicture, val w: Float, val h: Float, val c: Colours, zoom: Float, val own: OwnCar, seat: Boolean) {
        private val out = ArrayList<RoadShape>()
        private val wide = w > h
        private val horizon = h * if (seat) (if (wide) 0.46f else 0.4f) else if (wide) 0.3f else 0.38f
        /** How far up the road the eye is: behind the car, or (from the seat) where the camera is in it. */
        private val back = if (seat) ZC + CAR - NOSE else 0f
        private val near = back + if (seat) SEAT_NEAR else NEAR
        /** From the seat the eye is where the car is in its lane. */
        private val aside = if (seat) (p.offset ?: 0f) * LANE else 0f
        /** The focal length, pixels: the car's lane is a fifth of a wide screen at the car, half of a tall one. */
        private val f = if (seat) (if (wide) 0.7f else 1.1f) * w * zoom else (if (wide) 0.2f else 0.5f) * w * ZC / LANE * zoom
        /** The eye's height, set so the car's tail sits low on the screen. */
        private val eye = if (seat) SEAT_M else (h * (if (wide) 0.8f else 0.82f) - horizon) * ZC / f

        /** The middle of the car's road ahead from the map, as x, z pairs from the car; without it the road is straight. */
        private val path = p.around?.path?.takeIf { it.size >= 4 }
        /** Off while the map's own roads and buildings are drawn: they are where they stand, not along the car's lane. */
        private var bent = true

        /** How far right the car's lane has bent, a scene z from the eye. */
        private fun bend(z: Float): Float {
            val path = path ?: return 0f
            val ahead = z - ZC - CAR
            if (!bent || ahead <= 0f) return 0f
            var i = 0
            while (true) {
                val x0 = path[i]; val z0 = path[i + 1]; val x1 = path[i + 2]; val z1 = path[i + 3]
                // Turning back on itself (a hairpin): drawn no further than where it turns.
                if (z1 <= z0) return x0
                val last = i + 4 >= path.size
                if (ahead <= z1 || last) return x0 + (x1 - x0) * ((ahead - z0) / (z1 - z0)).coerceAtMost(if (last) 4f else 1f)
                i += 2
            }
        }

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

        private fun sx(x: Float, z: Float) = w / 2 + f * (x + bend(z) + shift - aside) / (z - back)
        private fun sy(y: Float, z: Float) = horizon + f * (eye - y) / (z - back)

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
                pts[i * 2] = sx(xyz[i * 3], xyz[i * 3 + 2])
                pts[i * 2 + 1] = sy(xyz[i * 3 + 1], xyz[i * 3 + 2])
            }
            out += RoadShape.Poly(pts, argb, below)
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
            // Dressed as the camera saw it, toned towards the scene so it sits in it; by night only its windows tell.
            val face = Facades.of(b.look)
            val col = mix(if (face == null) c.block else mix(face.wall, c.block, if (c.lit) 0.75f else 0.1f), c.fog, fog)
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
            if (b.height < eye) {
                val roof = FloatArray(n * 3)
                for (i in 0 until n) { roof[i * 3] = r[i * 2]; roof[i * 3 + 1] = b.height; roof[i * 3 + 2] = r[i * 2 + 1] + ZC + CAR }
                poly(shade(col, 0.12f), *roof)
            }
        }

        private fun disc(x0: Float, y: Float, z0: Float, r: Float, argb: Int, ring: Int = 0, ringWidth: Float = 0f) {
            val x = if (ys == 0f) x0 else px + yc * (x0 - px) + ys * (z0 - pz)
            val z = if (ys == 0f) z0 else pz - ys * (x0 - px) + yc * (z0 - pz)
            out += RoadShape.Disc(sx(x, z), sy(y, z), r * f / (z - back), argb, ring, ringWidth * f / (z - back))
        }

        /** The three faces the eye sees of a box: the side towards the middle, the top, the back. */
        private fun box(x0: Float, x1: Float, y0: Float, y1: Float, z0: Float, z1: Float, col: Int, top: Int = col) {
            val xs = if (leftSeen((x0 + x1) / 2, z0)) x0 else x1
            poly(shade(col, -0.28f), xs, y0, z0, xs, y0, z1, xs, y1, z1, xs, y1, z0)
            poly(shade(top, 0.12f), x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1)
            poly(shade(col, -0.1f), x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0)
        }

        /** [yaw]: how far it is turned, radians, the end drawn nearest swinging to the left when positive. */
        private fun vehicle(kind: ThingKind, x: Float, zNear: Float, col: Int, fog: Float, oncoming: Boolean = false, yaw: Float = 0f, flipped: Boolean = false) {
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
            val glass = mix(mix(col, c.glass, 0.8f), c.fog, fog)
            val two = b.w < 1f
            poly(alpha(c.shadow, 0.34f * (1 - fog)), x0 - 0.3f, 0f, z - 0.5f, x1 + 0.3f, 0f, z - 0.5f, x1 + 0.3f, 0f, z + b.l + 0.3f, x0 - 0.3f, 0f, z + b.l + 0.3f)
            // The tyres first, so the body hides their tops.
            val xs = if (leftSeen(x, z)) x0 else x1
            if (two) disc(x, 0.32f, z, 0.32f, tyre)
            else for (a in floatArrayOf(x0 + 0.05f, x1 - 0.3f)) poly(tyre, a, 0f, z, a + 0.25f, 0f, z, a + 0.25f, 0.3f, z, a, 0.3f, z)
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
                    box(x0, x1, 0.25f, b.h, z, z + b.l, body)
                    poly(glass, x0 + 0.2f, if (oncoming) 1.15f else 1.6f, z, x1 - 0.2f, if (oncoming) 1.15f else 1.6f, z, x1 - 0.2f, b.h - 0.35f, z, x0 + 0.2f, b.h - 0.35f, z)
                    poly(glass, xs, 1.5f, z + 0.4f, xs, 1.5f, z + b.l - 0.4f, xs, b.h - 0.4f, z + b.l - 0.4f, xs, b.h - 0.4f, z + 0.4f)
                }
                // Two wheels: the machine, its rider, the rider's head.
                two -> {
                    box(x0, x1, 0.25f, b.h, z, z + b.l, shade(body, -0.35f))
                    box(x0 - 0.08f, x1 + 0.08f, b.h, b.cabTop, z + b.cabFrom, z + b.cabTo, body)
                    disc(x, b.cabTop + 0.1f, z + b.cabFrom, 0.15f, shade(body, -0.35f))
                }
                else -> {
                    box(x0, x1, 0.25f, b.h, z, z + b.l, body)
                    // A van's ends stand nearly upright, a car's lean; coming towards the car, the bonnet is the near end
                    // and the windscreen is what faces the eye.
                    val steep = if (kind == ThingKind.VAN) 0.2f else 0.55f
                    val slope = if (kind == ThingKind.VAN) 0.75f else 0.9f
                    if (oncoming) cabin(x0 + 0.12f, x1 - 0.12f, b.h, b.cabTop, z + b.l - b.cabTo, z + b.l - b.cabFrom, glass, body, slope, steep)
                    else cabin(x0 + 0.12f, x1 - 0.12f, b.h, b.cabTop, z + b.cabFrom, z + b.cabTo, glass, body, steep, slope)
                }
            }
            // Turned, it shows its flank: a wheel towards each end of it.
            if (abs(ys) > 0.5f) {
                val r = if (b.l > 8f) 0.5f else 0.32f
                for (a in floatArrayOf(0.18f, 0.82f)) disc(if (two) x else xs, r, z + b.l * a, r, tyre)
            }
            // Red lamps on a tail, white ones on a face.
            val lamp = if (oncoming) HEADLAMP else c.tail
            val tail = mix(lamp, c.fog, fog)
            val small = kind == ThingKind.CAR || kind == ThingKind.VAN
            val y = if (kind == ThingKind.CAR) 0.55f else if (kind == ThingKind.BUS) 0.75f else 0.62f
            if (two) {
                if (c.lit) disc(x, y + 0.1f, z, 0.3f, alpha(lamp, 0.3f * (1 - fog)))
                poly(tail, x - 0.15f, y, z, x + 0.15f, y, z, x + 0.15f, y + 0.2f, z, x - 0.15f, y + 0.2f, z)
            } else {
                for (a in floatArrayOf(x0 + 0.1f, x1 - 0.55f)) {
                    if (c.lit) disc(a + 0.22f, y + 0.1f, z, 0.3f, alpha(lamp, 0.22f * (1 - fog)))
                    poly(tail, a, y, z, a + 0.45f, y, z, a + 0.45f, y + 0.2f, z, a, y + 0.2f, z)
                }
                if (small) poly(mix(WHITE, c.fog, maxOf(fog, 0.15f)), x - 0.26f, 0.34f, z, x + 0.26f, 0.34f, z, x + 0.26f, 0.47f, z, x - 0.26f, 0.47f, z)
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
            // Two legs, a body, a head.
            box(x - 0.2f, x - 0.03f, 0f, 0.82f, z, z + 0.2f, shade(col, -0.12f))
            box(x + 0.03f, x + 0.2f, 0f, 0.82f, z, z + 0.2f, shade(col, -0.12f))
            box(x - 0.25f, x + 0.25f, 0.82f, 1.42f, z, z + 0.26f, col)
            disc(x, 1.62f, z, 0.16f, shade(col, 0.12f))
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
            rect(0f, 0f, w, horizon, c.sky0, c.sky1)
            rect(0f, horizon, w, h, c.ground)

            // The map's roads under the car's own, so a junction reads as one.
            bent = false
            p.around?.roads?.forEach(::sideRoad)
            bent = true
            // Off the road (a car park, a yard) there is no road under the car: open ground, and what stands on it.
            val onRoad = p.around?.offRoad != true
            val left = if (onRoad) p.lanesBeside(-1) else 0
            val right = if (onRoad) p.lanesBeside(1) else -1
            val xl = -LANE * (left + 0.5f)
            val xr = LANE * (right + 0.5f)
            if (onRoad) {
                strip((xl + xr) / 2, (xr - xl) / 2, near, FAR, c.road)
                strip(xl, 0.1f, near, FAR, alpha(c.line, 0.6f))
                strip(xr, 0.1f, near, FAR, alpha(c.line, 0.6f))
            }
            val phase = p.travelledM % DASH_EVERY
            for (i in (1 - left)..right) {
                val x = (i - 0.5f) * LANE
                val mine = i == 0 || i == 1
                val warned = (i == 0 && p.warning == RoadWarning.LANE_LEFT) || (i == 1 && p.warning == RoadWarning.LANE_RIGHT)
                if (warned) {
                    strip(x, 0.3f, near, 140f, alpha(c.warn, 0.3f))
                    strip(x, 0.11f, near, FAR, c.warn)
                    continue
                }
                // The car's own lines faint while the camera doesn't see them; the others are guessed from the vehicles there.
                val a = if (!mine) 0.6f else if (if (i == 0) p.leftSeen else p.rightSeen) 0.95f else 0.25f
                var z = near - phase
                while (z < 190f) {
                    if (z + DASH > near) strip(x, 0.09f, maxOf(z, near), z + DASH, alpha(c.line, a))
                    z += DASH_EVERY
                }
            }
            val things = p.things.filter { it.z <= MAX_AHEAD }.sortedByDescending { it.z }
            val lead = things.firstOrNull { it.lead }
            // The car's way, lit up to the vehicle ahead.
            val from = if (back > 0f) near else ZC + CAR + 0.8f
            val to = if (!onRoad) from else lead?.let { ahead(it.z) - 0.6f } ?: (ZC + CAR + 95f)
            // Strong at the car, fading up the road.
            var a = from
            while (a < to) {
                val e = minOf(to, a + 6f)
                strip(0f, 1.3f, a, e, alpha(if (danger) c.crit else c.path, c.pathAlpha * (if (back > 0f) 0.4f else 1f) * (1f - 0.7f * ((a - from) / 80f).coerceAtMost(1f))))
                a = e
            }
            // At night the car lights its way.
            if (c.lit && back == 0f) shaded(alpha(WHITE, 0f), alpha(WHITE, 0.2f), -0.9f, 0f, ZC + CAR, 0.9f, 0f, ZC + CAR, 3.4f, 0f, ZC + CAR + 30f, -3.4f, 0f, ZC + CAR + 30f)
            rect(0f, horizon, w, horizon + h * 0.14f, c.fog, alpha(c.fog, 0f))

            // Everything that stands, the farthest first: the map's buildings among what the camera sees.
            val standing = ArrayList<Pair<Float, () -> Unit>>()
            for (b in p.around?.buildings.orEmpty()) {
                val depth = b.ring.filterIndexed { i, _ -> i % 2 == 1 }.average().toFloat()
                standing += depth to { bent = false; block(b, (0.25f + depth / 160f).coerceIn(0.25f, 0.8f)); bent = true }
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
                    else -> vehicle(t.kind, t.x, z, if (t.lead && danger) c.crit else c.vehicle, fog, t.oncoming, if (t.oncoming) -t.turn else t.turn)
                }
                shift = 0f
                bent = true
            }
            standing.sortedByDescending { it.first }.forEach { it.second() }
            val x = (p.offset ?: 0f) * LANE
            when (own) {
                OwnCar.DRAWN -> vehicle(ThingKind.CAR, x, ZC, c.own, 0f)
                OwnCar.PICTURE -> {
                    poly(alpha(c.shadow, 0.34f), x - 1.2f, 0f, ZC - 0.5f, x + 1.2f, 0f, ZC - 0.5f, x + 1.2f, 0f, ZC + CAR, x - 1.2f, 0f, ZC + CAR)
                    out += RoadShape.Car(sx(x, ZC), sy(0f, ZC), 1.9f * f / ZC)
                }
                OwnCar.HIDDEN -> Unit
            }
            val text = p.leadLabel
            if (lead != null && text != null) {
                val b = body(lead.kind)
                val z = ahead(lead.z)
                out += RoadShape.Label(sx(lead.x, z), sy(maxOf(b.h, b.cabTop) + 0.6f, z), text, alpha(if (danger) c.crit else c.chip, 0.94f), if (danger) WHITE else c.chipText)
            }
            return out
        }
    }
}
