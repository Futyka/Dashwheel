package com.openauto.dash.roadwatch

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sign
import kotlin.math.sin

/**
 * The street's furniture and plants for the 3D map: street lamps, benches, trees, shrubs, flowers, as a few extruded
 * shapes each ([parts]); flower beds, shrubberies and hedges as their own outline raised ([area]). Where they stand
 * comes from OpenStreetMap ([parseOverpass]), from what Gemini saw along the street ([onKerb]), and woods and parks
 * get trees spread over them ([scatter]).
 */
object Props {
    const val LAMP = "lamp"
    const val BENCH = "bench"
    const val TREE = "tree"
    const val SHRUB = "shrub"
    const val FLOWERS = "flowers"
    /** Those standing at a point, as Gemini is asked about them, one by one. */
    val KINDS = listOf(LAMP, BENCH, TREE, SHRUB, FLOWERS)
    const val WALL = "wall"
    const val FENCE = "fence"
    /** Those running along the pavement: drawn as stretches of a few metres ([segments]), each a [Point] with its length. */
    val LINES = listOf(WALL, FENCE, HEDGE)
    /** All Gemini is asked about. */
    val ASKED = KINDS + LINES

    /** Outlines from OpenStreetMap: raised as they are, or lined with trees ([TREE_ROW]). */
    const val FLOWERBED = "flowerbed"
    const val SHRUBBERY = "shrubbery"
    const val HEDGE = "hedge"
    const val TREE_ROW = "tree_row"

    /** One extruded shape: [ring] (metres east, north, in pairs) raised from [base] to [top] metres, of [colour] (RGB); [glow], a lamp's pool of light on the ground. */
    data class Part(val ring: List<Float>, val base: Float, val top: Float, val colour: Int, val glow: Boolean = false)

    /**
     * A prop of [kind] standing at the origin, turned to face [turnDeg] (clockwise from north: a bench's seat and a
     * lamp's arm face that way), its size and shade by [seed]; a lamp lit at [night]. A wall, fence or hedge ([LINES])
     * runs [lenM] across the way it faces, of [colour] (RGB) when it was seen, else its usual one.
     */
    fun parts(kind: String, turnDeg: Double, seed: Int, night: Boolean, lenM: Float = 0f, colour: Int = 0): List<Part> {
        val len = if (lenM > 0f) lenM else 2f
        val s = 0.8f + (abs(seed) % 5) * 0.12f
        val t = Math.toRadians(turnDeg)
        // (a to its right, b ahead of it) to (east, north).
        fun turned(a: Float, b: Float) = listOf((a * cos(t) + b * sin(t)).toFloat(), (-a * sin(t) + b * cos(t)).toFloat())
        fun box(w: Float, d: Float, a: Float = 0f, b: Float = 0f) =
            listOf(-w / 2 to -d / 2, w / 2 to -d / 2, w / 2 to d / 2, -w / 2 to d / 2).flatMap { (x, y) -> turned(a + x, b + y) }
        return when (kind) {
            TREE -> {
                val green = GREENS[abs(seed / 5) % GREENS.size]
                listOf(
                    Part(circle(0.18f * s, 6), 0f, 2.4f * s, TRUNK),
                    Part(circle(2.1f * s), 2.2f * s, 5.2f * s, green),
                    Part(circle(1.5f * s), 5.2f * s, 6.6f * s, lighter(green)),
                    Part(circle(0.8f * s), 6.6f * s, 7.3f * s, lighter(lighter(green)))
                )
            }
            LAMP -> listOfNotNull(
                // Some thicker than a real one's: seen from the map's 70 m, a real pole is a pixel.
                Part(circle(0.18f, 6), 0f, 6f, POLE),
                Part(box(0.2f, 1.3f, b = 0.65f), 5.8f, 6f, POLE),
                Part(box(0.7f, 0.5f, b = 1.3f), 5.5f, 5.85f, if (night) LIT else UNLIT),
                if (night) Part(circle(4.5f).chunked(2).flatMap { (e, n) -> turned(0f, 1.2f).let { o -> listOf(e + o[0], n + o[1]) } }, 0f, 0f, LIT, glow = true) else null
            )
            BENCH -> listOf(
                Part(box(1.8f, 0.5f), 0.42f, 0.5f, WOOD),
                Part(box(1.8f, 0.08f, b = -0.25f), 0.5f, 0.95f, WOOD),
                Part(box(0.08f, 0.5f, a = -0.8f), 0f, 0.42f, POLE),
                Part(box(0.08f, 0.5f, a = 0.8f), 0f, 0.42f, POLE)
            )
            SHRUB -> listOf(Part(circle(0.9f * s), 0f, 1.2f * s, SHRUB_GREEN), Part(circle(0.55f * s), 1.2f * s, 1.5f * s, lighter(SHRUB_GREEN)))
            FLOWERS -> listOf(Part(circle(0.6f), 0f, 0.18f, SHRUB_GREEN), Part(circle(0.45f), 0.18f, 0.38f, BLOOMS[abs(seed) % BLOOMS.size]))
            WALL -> {
                val stone = if (colour != 0) colour else STONE
                listOf(Part(box(len, 0.3f), 0f, 1.8f, stone), Part(box(len + 0.05f, 0.4f), 1.8f, 1.9f, lighter(stone)))
            }
            FENCE -> {
                val posts = (len / 2.5f).toInt().coerceAtLeast(1)
                listOf(Part(box(len, 0.05f), 0.05f, 1.5f, if (colour != 0) colour else FENCE_GREEN)) +
                    (0..posts).map { k -> Part(box(0.08f, 0.08f, a = -len / 2 + len * k / posts), 0f, 1.55f, POLE) }
            }
            HEDGE -> listOf(Part(box(len, 0.9f), 0f, 1.6f, HEDGE_GREEN), Part(box(maxOf(len - 0.2f, 0.2f), 0.6f), 1.6f, 1.85f, lighter(HEDGE_GREEN)))
            else -> emptyList()
        }
    }

    /** How high an outline of [kind] stands and its colour ([seed] for a flower bed's): null for one not raised. */
    fun area(kind: String, seed: Int): Pair<Float, Int>? = when (kind) {
        FLOWERBED -> 0.3f to BLOOMS[abs(seed) % BLOOMS.size]
        SHRUBBERY -> 1.3f to SHRUB_GREEN
        else -> null
    }

    /** A stretch of a wall, fence or hedge: its middle ([e], [n]), the way it faces ([turnDeg], across it) and its length. */
    data class Segment(val e: Double, val n: Double, val turnDeg: Double, val lenM: Double)

    /** A wall, fence or hedge along [line] (metres east, north in pairs) as stretches of at most [maxM]. */
    fun segments(line: List<Double>, maxM: Double = SEGMENT_M): List<Segment> = (0 until line.size / 2 - 1).flatMap { i ->
        val (e0, n0, e1, n1) = listOf(line[i * 2], line[i * 2 + 1], line[i * 2 + 2], line[i * 2 + 3])
        val len = hypot(e1 - e0, n1 - n0)
        if (len < 0.2) return@flatMap emptyList()
        // Facing a quarter turn left of the way it runs: [parts] lays its length across the way it faces.
        val turn = Math.toDegrees(kotlin.math.atan2(e1 - e0, n1 - n0)) - 90.0
        val pieces = kotlin.math.ceil(len / maxM).toInt()
        (0 until pieces).map { k ->
            val f = (k + 0.5) / pieces
            Segment(e0 + (e1 - e0) * f, n0 + (n1 - n0) * f, turn, len / pieces)
        }
    }

    /** Points every [everyM] along [line] (metres east, north in pairs), from half a step in: a row of trees. */
    fun along(line: List<Double>, everyM: Double): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        var next = everyM / 2
        var done = 0.0
        for (i in 0 until line.size / 2 - 1) {
            val (e0, n0, e1, n1) = listOf(line[i * 2], line[i * 2 + 1], line[i * 2 + 2], line[i * 2 + 3])
            val len = hypot(e1 - e0, n1 - n0)
            while (next <= done + len && len > 0) {
                val f = (next - done) / len
                out += (e0 + (e1 - e0) * f) to (n0 + (n1 - n0) * f)
                next += everyM
            }
            done += len
        }
        return out
    }

    /**
     * Where a prop Gemini saw at [u] across the photo stands, in the car's frame (x right, z ahead): on the pavement,
     * [kerbM] to the side, so its distance follows from its angle off the photo's middle line ([carX], [half] the
     * tangent of half the photo's angle across). Null near the middle line, where that angle says too little.
     */
    /**
     * Where a wall, fence or hedge Gemini saw from [u0] to [u1] across the photo runs along the pavement, its two ends
     * in the car's frame as [onKerb] places them, the far one no further than it can tell; null across the middle line.
     */
    fun kerbLine(u0: Float, u1: Float, carX: Float, half: Float, kerbM: Float = KERB_M): List<Float>? {
        if ((u0 - carX) * (u1 - carX) <= 0f) return null
        fun end(u: Float): List<Float> {
            val across = abs(u - carX) * 2 * half
            return listOf(sign(u - carX) * kerbM, (kerbM / across).coerceIn(MIN_Z_M, MAX_Z_M))
        }
        return end(u0) + end(u1)
    }

    fun onKerb(u: Float, carX: Float, half: Float, kerbM: Float = KERB_M): Pair<Float, Float>? {
        // shortcut: every road taken as some 7 m wide with a pavement; the road's own width would place them better.
        val across = (u - carX) * 2 * half
        if (abs(across) < 1e-3f) return null
        val z = kerbM / abs(across)
        return if (z > MAX_Z_M) null else sign(across) * kerbM to maxOf(z, MIN_Z_M)
    }

    /**
     * Trees over a wood or a park whose outline is [ring] (world metres east, north in pairs): one about every
     * [spacingM], each nudged by a hash of its square so the same trees stand there at every refresh; only those
     * [keep] wants, at most [max], and only within [box] (west, south, east, north) when given: a forest is kilometres.
     */
    fun scatter(ring: List<Double>, spacingM: Double, max: Int, box: DoubleArray? = null, keep: (Double, Double) -> Boolean): List<Pair<Double, Double>> {
        if (ring.size < 6) return emptyList()
        val es = ring.filterIndexed { i, _ -> i % 2 == 0 }
        val ns = ring.filterIndexed { i, _ -> i % 2 == 1 }
        val west = maxOf(es.min(), box?.get(0) ?: Double.NEGATIVE_INFINITY)
        val south = maxOf(ns.min(), box?.get(1) ?: Double.NEGATIVE_INFINITY)
        val east = minOf(es.max(), box?.get(2) ?: Double.POSITIVE_INFINITY)
        val north = minOf(ns.max(), box?.get(3) ?: Double.POSITIVE_INFINITY)
        val out = ArrayList<Pair<Double, Double>>()
        var i = floor(west / spacingM).toLong()
        while (i * spacingM <= east && out.size < max) {
            var j = floor(south / spacingM).toLong()
            while (j * spacingM <= north && out.size < max) {
                val h = (i * 73_856_093L) xor (j * 19_349_663L)
                val e = (i + 0.2 + 0.6 * ((h and 0xFF) / 255.0)) * spacingM
                val n = (j + 0.2 + 0.6 * (((h shr 8) and 0xFF) / 255.0)) * spacingM
                if (keep(e, n) && inside(ring, e, n)) out += e to n
                j++
            }
            i++
        }
        return out
    }

    /** Buildings' outlines (pairs of metres), to tell where a tree spread over a park would stand on a roof ([covers]). */
    class Footprints(rings: List<List<Double>>) {
        private val boxes = rings.filter { it.size >= 6 }.map { r ->
            doubleArrayOf(
                r.filterIndexed { i, _ -> i % 2 == 0 }.min(), r.filterIndexed { i, _ -> i % 2 == 1 }.min(),
                r.filterIndexed { i, _ -> i % 2 == 0 }.max(), r.filterIndexed { i, _ -> i % 2 == 1 }.max()
            ) to r
        }

        /** Whether a building, or [marginM] about it, covers ([e], [n]). */
        fun covers(e: Double, n: Double, marginM: Double = 2.0): Boolean = boxes.any { (b, r) ->
            e >= b[0] - marginM && e <= b[2] + marginM && n >= b[1] - marginM && n <= b[3] + marginM &&
                (inside(r, e, n) || (0 until 8).any { k -> val a = Math.PI * k / 4; inside(r, e + marginM * cos(a), n + marginM * sin(a)) })
        }
    }

    /** Whether ([e], [n]) lies inside [ring] (pairs), by the crossings of a line from it. */
    fun inside(ring: List<Double>, e: Double, n: Double): Boolean {
        var odd = false
        val k = ring.size / 2
        var j = k - 1
        for (i in 0 until k) {
            val (ei, ni, ej, nj) = listOf(ring[i * 2], ring[i * 2 + 1], ring[j * 2], ring[j * 2 + 1])
            if ((ni > n) != (nj > n) && e < (ej - ei) * (n - ni) / (nj - ni) + ei) odd = !odd
            j = i
        }
        return odd
    }

    /** A point of OpenStreetMap's: a [kind] at ([lat], [lon]), facing [turnDeg] when it says so. */
    data class Point(val kind: String, val lat: Double, val lon: Double, val turnDeg: Double = 0.0, val lenM: Double = 0.0, val colour: Int = 0)

    /** A line or outline of OpenStreetMap's: [kind], its points ([lat], [lon] in pairs). */
    data class Outline(val kind: String, val latLon: List<Double>)

    /** OpenStreetMap's trees, street lamps and benches, and its flower beds, shrubberies, hedges and tree rows, from an Overpass answer (`out geom`). */
    fun parseOverpass(text: String): Pair<List<Point>, List<Outline>> {
        val points = ArrayList<Point>()
        val outlines = ArrayList<Outline>()
        val elements = runCatching { Json.parseToJsonElement(text).jsonObject["elements"]!!.jsonArray }.getOrNull() ?: return points to outlines
        for (el in elements) {
            val o = el as? JsonObject ?: continue
            val tags = (o["tags"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.contentOrNull.orEmpty() } ?: continue
            val kind = when {
                tags["natural"] == "tree" -> TREE
                tags["highway"] == "street_lamp" -> LAMP
                tags["amenity"] == "bench" -> BENCH
                tags["landuse"] == "flowerbed" -> FLOWERBED
                tags["natural"] == "shrubbery" -> SHRUBBERY
                tags["barrier"] == "hedge" -> HEDGE
                tags["barrier"] == "wall" || tags["barrier"] == "retaining_wall" -> WALL
                tags["barrier"] == "fence" -> FENCE
                tags["natural"] == "tree_row" -> TREE_ROW
                else -> continue
            }
            when (o["type"]?.jsonPrimitive?.contentOrNull) {
                "node" -> {
                    val lat = o["lat"]?.jsonPrimitive?.doubleOrNull ?: continue
                    val lon = o["lon"]?.jsonPrimitive?.doubleOrNull ?: continue
                    if (kind in KINDS) points += Point(kind, lat, lon, tags["direction"]?.toDoubleOrNull() ?: 0.0)
                }
                "way" -> {
                    val geometry = (o["geometry"] ?: continue).jsonArray.mapNotNull { p ->
                        val q = p as? JsonObject ?: return@mapNotNull null
                        val lat = q["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                        val lon = q["lon"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                        listOf(lat, lon)
                    }.flatten()
                    if (geometry.size >= 4 && kind !in KINDS) outlines += Outline(kind, geometry)
                }
            }
        }
        return points to outlines
    }

    /** The Overpass query for all of them between [south], [west], [north], [east]. */
    fun overpassQuery(south: Double, west: Double, north: Double, east: Double): String {
        val box = "($south,$west,$north,$east)"
        return "[out:json][timeout:25];(" +
            "node[natural=tree]$box;node[highway=street_lamp]$box;node[amenity=bench]$box;" +
            "way[landuse=flowerbed]$box;way[natural=shrubbery]$box;way[barrier=hedge]$box;way[barrier~\"^(wall|retaining_wall|fence)\$\"]$box;way[natural=tree_row]$box;" +
            ");out geom;"
    }

    private fun circle(r: Float, n: Int = 8): List<Float> =
        (0 until n).flatMap { i -> val a = 2 * Math.PI * i / n; listOf((r * cos(a)).toFloat(), (r * sin(a)).toFloat()) }

    private fun lighter(c: Int): Int {
        fun up(v: Int) = (v + (255 - v) * 0.18f).toInt()
        return (up(c shr 16 and 255) shl 16) or (up(c shr 8 and 255) shl 8) or up(c and 255)
    }

    /** A lamp stands on the pavement this far from the middle of the car's road. */
    const val KERB_M = 5.5f
    private const val MAX_Z_M = 60f
    private const val MIN_Z_M = 3f
    private const val TRUNK = 0x6B4F3A
    private const val POLE = 0x5C6470
    private const val WOOD = 0x8A5A33
    private const val UNLIT = 0xD8DCE0
    private const val LIT = 0xFFD27A
    private const val SHRUB_GREEN = 0x4E7A3A
    private const val HEDGE_GREEN = 0x3F6B35
    private const val STONE = 0xC9BFA8
    private const val FENCE_GREEN = 0x3E5A44
    /** A wall is drawn in stretches this long at most, so the nearest of it is kept and the far end can go. */
    private const val SEGMENT_M = 8.0
    private val GREENS = listOf(0x4F8A3C, 0x5E9440, 0x3F7A3A, 0x6A9A45)
    private val BLOOMS = listOf(0xE0457B, 0xD8343A, 0xF2C230, 0x9B59B6, 0xF28C38)
}
