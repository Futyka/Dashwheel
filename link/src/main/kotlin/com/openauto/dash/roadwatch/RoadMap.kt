package com.openauto.dash.roadwatch

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * The map under the drawn road (issue 179, stage 2): the roads and buildings
 * of the map tiles around the car, and from them what the drawing needs, in
 * the car's own frame: how the road it is on bends ahead, the roads that meet
 * it, the buildings beside it. Positions are kept in world units: the whole
 * Web Mercator map 0..1 across and down.
 */

/** A road's middle line, in world units. */
class MapRoad(val xs: DoubleArray, val ys: DoubleArray, val halfWidthM: Float, /** Driven one way only: one carriageway of two, a slip road. */ val oneWay: Boolean = false)

/** A building's outline, in world units, and its height. */
class MapBuilding(val xs: DoubleArray, val ys: DoubleArray, val heightM: Float, /** As the map says it is painted, RGB; 0 when it doesn't say. */ val colour: Int = 0)

/** A wood ([wood]) or a park's outline, in world units: trees are spread over it ([Props.scatter]). */
class MapGreen(val xs: DoubleArray, val ys: DoubleArray, val wood: Boolean)

/**
 * A street lamp, bench, tree, shrub or flowers ([Props]' kinds) at [x], [z] (as a [Block]'s ring), turned [turn]
 * degrees clockwise from the car's road ahead; [seed] gives its size and shade. A wall, fence or hedge's stretch runs
 * [len] metres across the way it faces, of [colour] (RGB, 0 its usual one).
 */
@Serializable
data class PropSpot(val kind: String, val x: Float, val z: Float, val turn: Float = 0f, val seed: Int = 0, val len: Float = 0f, val colour: Int = 0)

/** A road meeting or passing the car's own: its middle [line] as x, z pairs (metres right of the car, metres ahead). */
@Serializable
data class SideRoad(val line: List<Float>, val halfWidth: Float)

/** A roundabout: its ring's middle line [radius] metres round ([x], [z]) in the car's frame, the ring road [halfWidth] each side of it. */
@Serializable
data class RoadRing(val x: Float, val z: Float, val radius: Float, val halfWidth: Float)

/** A building: its outline [ring] as x, z pairs. */
@Serializable
data class Block(
    val ring: List<Float>, val height: Float,
    /** Its wall among [Facades.SAMPLES] (0: plain), and what it is known by from one drive to the next (0: not known). */
    val look: Int = 0, val id: Long = 0,
    /** The wall the phone holds a photo of ([WallPhoto]), or -1: the phone's own, not sent to the car. */
    val photo: Int = -1,
    /** Rebuilt as Gemini described its street ([BuildingStyle]): drawn so in place of [look] and [photo]. */
    val style: BuildingStyle? = null
)

/**
 * The map around the car, in its frame (x metres right, z metres ahead, the
 * car heading along its road): [path], the middle of its road ahead from
 * (0, 0), as x, z pairs; the other [roads]; the [buildings], nearest first.
 */
@Serializable
data class Surroundings(
    val path: List<Float> = emptyList(), val roads: List<SideRoad> = emptyList(), val buildings: List<Block> = emptyList(),
    /** Half the width of the car's own road, metres (0: not known): how many lanes it has room for. */
    val halfWidth: Float = 0f,
    /** How far from its road's middle the GPS put the car, metres: far off, it is in a car park or a yard, not on the road. */
    val away: Float = 0f,
    /** The car is off the road: no road is its own (no [path]), all the map is where it stands around the car. */
    val offRoad: Boolean = false,
    /** The car's own road is driven one way only (one carriageway of two): every lane of it goes the car's way. */
    val oneWay: Boolean = false,
    /** The street's lamps, benches and plants about the car, nearest first. */
    val props: List<PropSpot> = emptyList(),
    /** The roundabouts about the car ([RoadRings]): drawn as a ring round an island, not as a road bending. */
    val rings: List<RoadRing> = emptyList(),
    /**
     * Where this frame stands on the Earth, on the phone only (not sent): its origin, the car's road's middle by the car
     * (latitude, longitude), and the way its z axis heads (degrees from north). NaN when not known.
     */
    @Transient val originLat: Double = Double.NaN,
    @Transient val originLon: Double = Double.NaN,
    @Transient val frameDeg: Double = Double.NaN
) {
    /** How far right the car's road has bent [ahead] metres on, along its [path]; none without one. */
    fun bendAt(ahead: Float): Float {
        if (path.size < 4 || ahead <= 0f) return 0f
        var i = 0
        while (true) {
            val x0 = path[i]; val z0 = path[i + 1]; val x1 = path[i + 2]; val z1 = path[i + 3]
            val last = i + 4 >= path.size
            // A point given twice (where two of the map's roads meet): on past it.
            if (z1 == z0 && x1 == x0 && !last) { i += 2; continue }
            // Turning back on itself (a hairpin, round a roundabout): no further than where it turns.
            if (z1 <= z0) return x0
            if (ahead <= z1 || last) return x0 + (x1 - x0) * ((ahead - z0) / (z1 - z0)).coerceAtMost(if (last) 4f else 1f)
            i += 2
        }
    }

    /**
     * Whether a road the map says is driven one way has the other way's carriageway close on its left, running beside
     * it: a street split round an island or a median, driven both ways all the same. Not a dual carriageway, whose
     * other half is further off (7 to 10 m on 26 clips, 2026-12-04; a split street's 2 to 6 m), nor one of a motorway's
     * or a trunk road's class.
     */
    fun splitLeft(): Boolean {
        if (!oneWay || halfWidth <= 0f || halfWidth > SPLIT_HALF_M) return false
        return roads.any { r ->
            r.halfWidth >= halfWidth - 0.5f && r.line.chunked(2).zipWithNext().any { (a, b) ->
                val dx = b[0] - a[0]
                val dz = b[1] - a[1]
                val len = hypot(dx, dz)
                // From the car's road's middle there, on a bend too.
                val x = (a[0] + b[0]) / 2 - bendAt(((a[1] + b[1]) / 2).coerceAtLeast(0f))
                len >= 5f && abs(dx) <= len * 0.25f && maxOf(a[1], b[1]) > -5f && minOf(a[1], b[1]) < SPLIT_AHEAD_M && x in -SPLIT_M..-1f
            }
        }
    }

    /**
     * The same map with its road's near end bent to the curve the car is driving: [curvature] (1/m, right positive) from
     * the phone's gyroscope and speed. The map's line through a bend is often gentler than the road (its points 50 m
     * apart on a country lane): within [TURN_NEAR_M] the road follows the car's own arc, by [TURN_FAR_M] the map's again.
     */
    fun turning(curvature: Float): Surroundings {
        if (path.size < 4 || abs(curvature) < MIN_CURVATURE) return this
        // Less a little: steering within the lane is not the road's curve.
        val k = (curvature - kotlin.math.sign(curvature) * STEER_CURVATURE).coerceIn(-MAX_CURVATURE, MAX_CURVATURE)
        // The road's middle every few metres as far as the arc reaches, then the map's own points.
        val near = (1..(TURN_FAR_M / TURN_STEP_M).toInt()).map { it * TURN_STEP_M }
        val far = path.chunked(2).filter { it[1] > TURN_FAR_M }
        val out = arrayListOf(path[0], path[1])
        for (z in near) {
            val mapX = bendAt(z)
            // The car's arc z metres on, the road's middle as far aside from the car as at its start.
            val kz = (k * z).coerceIn(-0.95f, 0.95f)
            val arcX = (1 - kotlin.math.sqrt(1 - kz * kz)) / k + path[0]
            // Eased in and out: the arc holds the road's curve only near, where the car drives it.
            val lin = ((TURN_FAR_M - z) / (TURN_FAR_M - TURN_NEAR_M)).coerceIn(0f, 1f)
            val w = lin * lin * (3 - 2 * lin)
            out += arcX * w + mapX * (1 - w); out += z
        }
        far.forEach { out += it[0]; out += it[1] }
        return copy(path = out)
    }

    /**
     * The same map once the car has driven [m] metres on: for the moment the map drops out (the GPS between two
     * roads at a junction, a tile still coming), so the road keeps its bend rather than snapping straight.
     */
    fun movedOn(m: Float): Surroundings {
        fun on(line: List<Float>) = line.mapIndexed { i, v -> if (i % 2 == 1) v - m else v }
        // The road ahead from where the car now is on it: the stretch driven dropped, the rest set off from the car.
        var i = 0
        while (i + 3 < path.size && path[i + 3] <= m) i += 2
        val rest = path.drop(i)
        val start = if (rest.size >= 4 && rest[3] > rest[1]) rest[0] + (rest[2] - rest[0]) * ((m - rest[1]) / (rest[3] - rest[1])).coerceIn(0f, 1f) else rest.getOrElse(0) { 0f }
        val ahead = listOf(0f, 0f) + rest.drop(2).chunked(2).filter { it[1] > m }.flatMap { listOf(it[0] - start, it[1] - m) }
        return copy(path = ahead, roads = roads.map { it.copy(line = on(it.line)) }, buildings = buildings.map { it.copy(ring = on(it.ring)) }, rings = rings.map { it.copy(z = it.z - m) })
    }

    companion object {
        /** Gentler than a 250 m radius: going straight, or steering within the lane. */
        private const val MIN_CURVATURE = 0.004f
        private const val STEER_CURVATURE = 0.002f
        /** Tighter than a 12 m radius is a gyroscope's jolt, not a road. */
        private const val MAX_CURVATURE = 1f / 12f
        private const val TURN_NEAR_M = 6f
        private const val TURN_FAR_M = 28f
        private const val TURN_STEP_M = 2.5f

        /**
         * The road ahead as the camera alone shows it, when there is no map: bending the way the lane's two lines
         * lean. [slope]: how far aside the lines meet, as metres aside a metre ahead (from [LaneLine]s: where they
         * cross, less the car's own line, times the picture's width in metres at one metre).
         */
        fun bending(slope: Float): Surroundings {
            val k = slope.coerceIn(-MAX_SLOPE, MAX_SLOPE) / (2 * LINES_M)
            return Surroundings((0..8).flatMap { val z = it * 15f; listOf(k * z * z, z) })
        }

        /** Where two lane lines meet, in the frame's width, or null when they run side by side. */
        fun meet(left: LaneLine, right: LaneLine): Float? {
            val closing = (left.bottomX - left.topX) - (right.bottomX - right.topX)
            if (kotlin.math.abs(closing) < 0.01f) return null
            return left.xAt((right.topX - left.topX) / closing)
        }

        /** The lane's lines are read over about this far ahead: where they lean is the road's heading there. */
        private const val LINES_M = 25f
        /** The other way's carriageway within this of the car's road's middle, alongside within [SPLIT_AHEAD_M], up to this class of road. */
        const val SPLIT_M = 7f
        const val SPLIT_AHEAD_M = 60f
        const val SPLIT_HALF_M = 4.5f
        private const val MAX_SLOPE = 0.3f
    }
}

class RoadMap(val roads: List<MapRoad>, val buildings: List<MapBuilding>, val greens: List<MapGreen> = emptyList()) {
    /**
     * The map as the car at [lat], [lon] sees it, heading [bearingDeg]
     * (clockwise from north; null while not known, and the nearest road is
     * taken as it comes). Null when no road is near enough to be the car's. [props]: the street's lamps, benches and
     * plants known about it ([Props.Point]), placed with trees spread over the map's woods and parks.
     */
    fun around(lat: Double, lon: Double, bearingDeg: Float?, off: Boolean = false, props: List<Props.Point> = emptyList()): Surroundings? {
        val x0 = worldX(lon)
        val y0 = worldY(lat)
        val scale = EARTH_M * cos(Math.toRadians(lat))
        val reach = REACH_M / scale
        fun east(x: Double) = ((x - x0) * scale).toFloat()
        fun north(y: Double) = (-(y - y0) * scale).toFloat()
        // A point within reach, or a stretch between two points that passes through it: a long straight
        // (a motorway, a country road) has its points further apart than the reach, and the car on it found no road.
        fun near(xs: DoubleArray, ys: DoubleArray): Boolean {
            for (i in xs.indices) {
                if (abs(xs[i] - x0) < reach && abs(ys[i] - y0) < reach) return true
                if (i > 0 && minOf(xs[i - 1], xs[i]) < x0 + reach && maxOf(xs[i - 1], xs[i]) > x0 - reach &&
                    minOf(ys[i - 1], ys[i]) < y0 + reach && maxOf(ys[i - 1], ys[i]) > y0 - reach
                ) return true
            }
            return false
        }
        val close = roads.filter { near(it.xs, it.ys) }

        // The car's road: the nearest stretch that runs the way the car is heading.
        val heading = bearingDeg?.let { Math.toRadians(it.toDouble()) }
        var best: MapRoad? = null
        var bestAt = 0
        var bestScore = Float.MAX_VALUE
        var bestAway = 0f
        for (road in close) for (i in 0 until road.xs.size - 1) {
            val ax = east(road.xs[i]); val ay = north(road.ys[i])
            val bx = east(road.xs[i + 1]); val by = north(road.ys[i + 1])
            val away = distanceToSegment(ax, ay, bx, by)
            if (away > MATCH_M) continue
            var turn = 0f
            if (heading != null) {
                // Either way along it: the map doesn't say which way the car drives it.
                val d = abs(wrap(atan2((bx - ax).toDouble(), (by - ay).toDouble()) - heading))
                turn = Math.toDegrees(if (d > PI / 2) PI - d else d).toFloat()
                if (turn > MATCH_DEG) continue
            }
            val score = away + turn * M_PER_DEG
            if (score < bestScore) { bestScore = score; best = road; bestAt = i; bestAway = away }
        }
        val own = best.takeIf { !off }
        if (own == null && !off) return null

        var fx = 0f
        var fy = 1f
        var forwards = true
        var ox = 0f
        var oy = 0f
        if (own == null) {
            // Off the road the car is where the GPS puts it, heading as it heads.
            if (heading != null) { fx = sin(heading).toFloat(); fy = cos(heading).toFloat() }
        } else {
            // Forward: along that stretch, the way the car heads.
            fx = east(own.xs[bestAt + 1]) - east(own.xs[bestAt])
            fy = north(own.ys[bestAt + 1]) - north(own.ys[bestAt])
            val len = hypot(fx, fy).coerceAtLeast(0.01f)
            fx /= len; fy /= len
            if (heading != null && fx * sin(heading) + fy * cos(heading) < 0) { fx = -fx; fy = -fy; forwards = false }
            // The car on the road's middle, not where the GPS puts it across the road.
            val t = -(east(own.xs[bestAt]) * (if (forwards) fx else -fx) + north(own.ys[bestAt]) * (if (forwards) fy else -fy))
            ox = east(own.xs[bestAt]) + (if (forwards) fx else -fx) * t.coerceIn(0f, len)
            oy = north(own.ys[bestAt]) + (if (forwards) fy else -fy) * t.coerceIn(0f, len)
            // Heading along the road's curve there, not its stretch: the map's points lie far apart on a bend (50 m on a
            // country lane), and a stretch's own heading would hold the road straight until the next, then jump.
            fun along(m: Float, up: Boolean): Pair<Float, Float> {
                var px = ox; var py = oy; var left = m
                var i = if (up) bestAt + 1 else bestAt
                while (i in own.xs.indices) {
                    val qx = east(own.xs[i]); val qy = north(own.ys[i])
                    val d = hypot(qx - px, qy - py)
                    if (d >= left) return px + (qx - px) * (left / d) to py + (qy - py) * (left / d)
                    left -= d; px = qx; py = qy
                    i += if (up) 1 else -1
                }
                return px to py
            }
            val (ax, ay) = along(TANGENT_M, forwards)
            val (bx, by) = along(TANGENT_M, !forwards)
            val tl = hypot(ax - bx, ay - by)
            if (tl > 1f) { fx = (ax - bx) / tl; fy = (ay - by) / tl }
        }
        fun carX(x: Double, y: Double) = (east(x) - ox) * fy - (north(y) - oy) * fx
        fun carZ(x: Double, y: Double) = (east(x) - ox) * fx + (north(y) - oy) * fy

        // Its middle line ahead, on along whichever road carries straightest on where one ends.
        val path = arrayListOf(0f, 0f)
        val used = HashSet<MapRoad>()
        var road: MapRoad = own ?: MapRoad(DoubleArray(0), DoubleArray(0), 0f)
        var at = if (forwards) bestAt + 1 else bestAt
        var step = if (forwards) 1 else -1
        var run = 0f
        while (own != null && run < PATH_M && used.add(road)) {
            while (at in road.xs.indices && run < PATH_M) {
                val x = carX(road.xs[at], road.ys[at])
                val z = carZ(road.xs[at], road.ys[at])
                run += hypot(x - path[path.size - 2], z - path[path.size - 1])
                path += x; path += z
                at += step
            }
            if (path.size < 4) break
            val ex = path[path.size - 2]; val ez = path[path.size - 1]
            val hx = ex - path[path.size - 4]; val hz = ez - path[path.size - 3]
            var next: MapRoad? = null
            var nextTurn = MAX_TURN
            for (r in close) {
                if (r in used || r.xs.size < 2) continue
                for (end in intArrayOf(0, r.xs.size - 1)) {
                    if (hypot(carX(r.xs[end], r.ys[end]) - ex, carZ(r.xs[end], r.ys[end]) - ez) > JOIN_M) continue
                    val to = if (end == 0) 1 else r.xs.size - 2
                    val turn = abs(wrap(atan2((carX(r.xs[to], r.ys[to]) - ex).toDouble(), (carZ(r.xs[to], r.ys[to]) - ez).toDouble()) - atan2(hx.toDouble(), hz.toDouble()))).toFloat()
                    if (turn < nextTurn) { nextTurn = turn; next = r; at = to; step = if (end == 0) 1 else -1 }
                }
            }
            road = next ?: break
        }

        val sides = ArrayList<SideRoad>()
        for (r in close) {
            if (r in used) continue
            // Cut to what the drawing shows: from just behind the car to the haze.
            var line = ArrayList<Float>()
            fun flush() { if (line.size >= 4) sides += SideRoad(line, r.halfWidthM); line = ArrayList() }
            for (i in 0 until r.xs.size - 1) {
                var ax = carX(r.xs[i], r.ys[i]); var az = carZ(r.xs[i], r.ys[i])
                var bx = carX(r.xs[i + 1], r.ys[i + 1]); var bz = carZ(r.xs[i + 1], r.ys[i + 1])
                if ((az < BEHIND_M && bz < BEHIND_M) || (az > AHEAD_M && bz > AHEAD_M)) { flush(); continue }
                fun cut(limit: Float) {
                    if ((az < limit) != (bz < limit)) {
                        val k = (limit - az) / (bz - az)
                        val cx = ax + (bx - ax) * k
                        if ((limit == BEHIND_M) == (az < limit)) { ax = cx; az = limit } else { bx = cx; bz = limit }
                    }
                }
                cut(BEHIND_M); cut(AHEAD_M)
                if (line.isEmpty() || line[line.size - 2] != round(ax) || line[line.size - 1] != round(az)) { flush(); line += round(ax); line += round(az) }
                line += round(bx); line += round(bz)
            }
            flush()
        }

        val blocks = buildings.filter { near(it.xs, it.ys) }.mapNotNull { b ->
            val ring = ArrayList<Float>(b.xs.size * 2)
            var nearest = Float.MAX_VALUE
            for (i in b.xs.indices) {
                val x = carX(b.xs[i], b.ys[i]); val z = carZ(b.xs[i], b.ys[i])
                // Not one that reaches behind the eye: its walls would turn inside out.
                if (z < BEHIND_M) return@mapNotNull null
                nearest = minOf(nearest, hypot(x, z))
                ring += round(x); ring += round(z)
            }
            // Known by where its outline starts on the map, to the metre.
            if (nearest > BUILDINGS_M) null else nearest to Block(ring, b.heightM, look = if (b.colour != 0) Facades.nearest(b.colour) else 0, id = buildingId(b.xs[0], b.ys[0]))
        }.sortedBy { it.first }.take(MAX_BUILDINGS).map { it.second }

        // The street's props in the car's frame, turned from the world's way to the road's; trees over woods and parks, on
        // squares of the world's metres so the same ones stand there frame after frame, none on a building.
        val roadDeg = Math.toDegrees(atan2(fx.toDouble(), fy.toDouble()))
        val spots = ArrayList<Pair<Float, PropSpot>>()
        fun keep(x: Float, z: Float) = z in PROPS_BEHIND_M..PROPS_AHEAD_M && abs(x) < PROPS_SIDE_M
        for (p in props) {
            val wx = worldX(p.lon); val wy = worldY(p.lat)
            val x = carX(wx, wy); val z = carZ(wx, wy)
            if (keep(x, z)) spots += hypot(x, z) to PropSpot(p.kind, round(x), round(z), round((p.turnDeg - roadDeg).toFloat()), seedOf(wx, wy), round(p.lenM.toFloat()), p.colour)
        }
        if (greens.isNotEmpty()) {
            val k = EARTH_M * cos(Math.toRadians(kotlin.math.round(lat)))
            fun metres(xs: DoubleArray, ys: DoubleArray) = xs.indices.flatMap { listOf(xs[it] * k, -ys[it] * k) }
            val roofs = Props.Footprints(buildings.filter { near(it.xs, it.ys) }.map { metres(it.xs, it.ys) })
            val box = doubleArrayOf(x0 * k - PROPS_AHEAD_M, -y0 * k - PROPS_AHEAD_M, x0 * k + PROPS_AHEAD_M, -y0 * k + PROPS_AHEAD_M)
            // Nor on a road: a wood's outline on the map often runs over the roads through it.
            val tarmac = close.map { r -> FloatArray(r.xs.size * 2) { i -> if (i % 2 == 0) carX(r.xs[i / 2], r.ys[i / 2]) else carZ(r.xs[i / 2], r.ys[i / 2]) } to r.halfWidthM + TREE_OFF_ROAD_M }
            fun onRoad(x: Float, z: Float) = tarmac.any { (l, half) ->
                (0 until l.size / 2 - 1).any { i -> distanceToSegment(l[i * 2] - x, l[i * 2 + 1] - z, l[i * 2 + 2] - x, l[i * 2 + 3] - z) < half }
            }
            for (g in greens.filter { near(it.xs, it.ys) }) {
                Props.scatter(metres(g.xs, g.ys), if (g.wood) WOOD_TREES_M else PARK_TREES_M, MAX_PROPS * 4, box) { e, n ->
                    val x = carX(e / k, -n / k); val z = carZ(e / k, -n / k)
                    keep(x, z) && !roofs.covers(e, n) && !onRoad(x, z)
                }.forEach { (e, n) ->
                    val x = carX(e / k, -n / k); val z = carZ(e / k, -n / k)
                    spots += hypot(x, z) to PropSpot(Props.TREE, round(x), round(z), 0f, seedOf(e / k, n / k))
                }
            }
        }
        val placed = spots.sortedBy { it.first }.take(MAX_PROPS).map { it.second }

        return Surroundings(
            if (own == null) emptyList() else curve(path).map(::round), sides, blocks, own?.halfWidthM ?: 0f, round(bestAway), own == null, own?.oneWay == true, placed,
            RoadRings.find(close.map { r -> FloatArray(r.xs.size * 2) { i -> if (i % 2 == 0) carX(r.xs[i / 2], r.ys[i / 2]) else carZ(r.xs[i / 2], r.ys[i / 2]) } to r.halfWidthM })
                .filter { it.z in BEHIND_M - it.radius..AHEAD_M && abs(it.x) < AHEAD_M }.map { it.copy(x = round(it.x), z = round(it.z), radius = round(it.radius)) },
            originLat = lat + oy / METRES_PER_DEG, originLon = lon + ox / (METRES_PER_DEG * cos(Math.toRadians(lat))), frameDeg = Math.toDegrees(atan2(fx.toDouble(), fy.toDouble()))
        )
    }

    /** How far the car (at 0, 0) is from the stretch a..b, metres. */
    private fun distanceToSegment(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 <= 0f) 0f else (-(ax * dx + ay * dy) / l2).coerceIn(0f, 1f)
        return hypot(ax + dx * t, ay + dy * t)
    }

    companion object {
        const val EARTH_M = 40_075_016.686
        fun worldX(lon: Double): Double = lon / 360.0 + 0.5
        fun worldY(lat: Double): Double = 0.5 - ln(tan(PI / 4 + Math.toRadians(lat) / 2)) / (2 * PI)

        /** An angle brought into -π..π. */
        private fun wrap(a: Double): Double {
            var x = a % (2 * PI)
            if (x > PI) x -= 2 * PI
            if (x < -PI) x += 2 * PI
            return x
        }

        /** A prop's size and shade from where it stands, so it looks the same from one frame to the next. */
        private fun seedOf(x: Double, y: Double): Int = ((x * ID_UNITS).toLong() xor (y * ID_UNITS).toLong() * 31).toInt() and 0x7FFF_FFFF

        /** Props from a little behind the car to this far ahead, and this far either side; at most [MAX_PROPS], the nearest. */
        private const val PROPS_BEHIND_M = -10f
        private const val PROPS_AHEAD_M = 140f
        private const val PROPS_SIDE_M = 60f
        private const val MAX_PROPS = 160
        /** About one tree this often over a wood, and over a park. */
        private const val WOOD_TREES_M = 9.0
        private const val PARK_TREES_M = 16.0
        /** A tree over a wood stands at least this far past a road's edge. */
        private const val TREE_OFF_ROAD_M = 2f

        /**
         * The road's middle as a curve along the map's points ([line], x, z pairs from the car at 0, 0): each corner
         * rounded over up to [ROUND_M] either side (half its stretches, no more), the straights kept straight, a point
         * every [CURVE_STEP_M] or so round a bend. The map's points lie far apart on bends (50 m on a country lane):
         * drawn as they are, the road runs straight on, then turns at once.
         */
        fun curve(line: List<Float>): List<Float> {
            val pts = ArrayList<Pair<Float, Float>>()
            for (q in line.chunked(2)) if (pts.isEmpty() || hypot(q[0] - pts.last().first, q[1] - pts.last().second) > 0.5f) pts += q[0] to q[1]
            if (pts.size < 3) return pts.flatMap { listOf(it.first, it.second) }
            val out = arrayListOf(pts[0].first, pts[0].second)
            for (i in 1 until pts.size - 1) {
                val (ax, az) = pts[i - 1]; val (vx, vz) = pts[i]; val (bx, bz) = pts[i + 1]
                val la = hypot(vx - ax, vz - az); val lb = hypot(bx - vx, bz - vz)
                // The first stretch from the car: all of it may round, the car is already on it.
                val r = minOf(ROUND_M, if (i == 1) la else la / 2, lb / 2)
                val sx = vx + (ax - vx) * r / la; val sz = vz + (az - vz) * r / la
                val ex = vx + (bx - vx) * r / lb; val ez = vz + (bz - vz) * r / lb
                out += sx; out += sz
                val n = ceil(2 * r / CURVE_STEP_M).toInt().coerceIn(1, 20)
                for (k in 1..n) {
                    val t = k.toFloat() / n
                    val u = 1 - t
                    out += u * u * sx + 2 * u * t * vx + t * t * ex
                    out += u * u * sz + 2 * u * t * vz + t * t * ez
                }
            }
            out += pts.last().first; out += pts.last().second
            return out
        }
        /** A corner of the map's road is rounded over this far either side of it. */
        private const val ROUND_M = 25f
        private const val CURVE_STEP_M = 5f
        /** The car heads along the road from this far behind it to this far ahead: its curve's way there. */
        private const val TANGENT_M = 10f

        private const val METRES_PER_DEG = 111_320.0

        /** To the decimetre: plenty for a drawing, and short to send to the car. */
        private fun round(v: Float): Float = (v * 10).roundToInt() / 10f

        /** Only what is within this of the car is looked at. */
        private const val REACH_M = 320.0
        /** The car's road is no further from the GPS's place than this, and heads no more than [MATCH_DEG] off the car's heading. */
        private const val MATCH_M = 30f
        private const val MATCH_DEG = 40f
        /** A degree off the heading counts as this many metres away. */
        private const val M_PER_DEG = 0.5f
        private const val PATH_M = 260f
        /** Two roads whose ends are this near are one road going on. */
        private const val JOIN_M = 3f
        /** The road goes on along the one that turns least, and no more than this (radians): past that it is a junction's side road. */
        private const val MAX_TURN = 0.9f
        private const val BEHIND_M = -15f
        private const val AHEAD_M = 260f
        private const val BUILDINGS_M = 220f
        /** The world is this many steps across for a building's id: under a metre each. */
        const val ID_UNITS = 67_108_864.0

        /**
         * A building's id from where its outline starts, [x] and [y] in 0..1 across the world: the two step
         * counts side by side (26 bits each), so no two places share one. Summed with a small factor, as it was,
         * a neighbour some 18 m down the street and a step across took the same id, and with it the same look and wall photo.
         */
        fun buildingId(x: Double, y: Double): Long = ((x * ID_UNITS).toLong() shl 26) or ((y * ID_UNITS).toLong() and 0x3FF_FFFFL)

        /** Where the outline of building [id] ([buildingId]) starts: latitude and longitude, to the metre. */
        fun buildingAt(id: Long): Pair<Double, Double> {
            val x = (id ushr 26) / ID_UNITS
            val y = (id and 0x3FF_FFFFL) / ID_UNITS
            val lat = Math.toDegrees(2 * kotlin.math.atan(kotlin.math.exp((0.5 - y) * 2 * PI)) - PI / 2)
            return lat to (x - 0.5) * 360.0
        }

        /**
         * The id ([buildingId]) of a building whose outline starts at [lat], [lon] as another map reader gives it
         * (MapLibre): the tiles' corners are whole steps, so the nearest step is that corner's.
         */
        fun buildingIdAt(lat: Double, lon: Double): Long {
            fun step(v: Double) = Math.round(v * ID_UNITS) / ID_UNITS
            return buildingId(step(worldX(lon)), step(worldY(lat)))
        }
        /** The nearest buildings drawn and sent to the car. */
        private const val MAX_BUILDINGS = 60
    }
}
