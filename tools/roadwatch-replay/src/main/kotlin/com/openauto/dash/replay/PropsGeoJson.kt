package com.openauto.dash.replay

import com.openauto.dash.roadwatch.Props
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * The 3D map's props along a recorded drive, as GeoJSON for a MapLibre page: OpenStreetMap's (an Overpass answer)
 * and those read off the film the way the car's Gemini reads them (lines `seconds,kind,left,right,count`), placed by
 * the app's own code ([Props.onKerb], [Props.parts]).
 *
 * Usage: PropsGeoJson <clip.json> <readings.csv: seconds,kind,left,right,count[,colour[,side]]> <osm.json> <half> <out.geojson> [greens.json: woods and parks, as the
 * map page found them: [{"wood": true, "ring": [lon, lat, ...]}], or -] [road.jsonl: the map the phone recorded, so
 * the props stand along its road's bend and width as on the phone]
 */
fun main(args: Array<String>) {
    val (clipPath, readingsPath, osmPath, halfText, outPath) = args
    val half = halfText.toFloat()
    val samples = Json.parseToJsonElement(File(clipPath).readText()).jsonObject["samples"]!!.jsonArray.map {
        val o = it.jsonObject
        Triple(o["offsetMs"]!!.jsonPrimitive.double / 1000, o["lat"]!!.jsonPrimitive.double, o["lng"]!!.jsonPrimitive.double)
    }
    val m = 111_320.0
    fun at(t: Double) = samples.minBy { kotlin.math.abs(it.first - t) }
    // The way the car heads at [t]: from where it was a second before to a second after.
    fun heading(t: Double): Double {
        val a = at(t - 1.5)
        val b = at(t + 1.5)
        return Math.toDegrees(atan2((b.third - a.third) * cos(Math.toRadians(a.second)), b.second - a.second))
    }
    fun offset(lat: Double, lon: Double, deg: Double, ahead: Double, right: Double): Pair<Double, Double> {
        val r = Math.toRadians(deg)
        val n = ahead * cos(r) - right * sin(r)
        val e = ahead * sin(r) + right * cos(r)
        return (lat + n / m) to (lon + e / (m * cos(Math.toRadians(lat))))
    }
    // The map about the car at each moment, as the phone had it.
    val lenient = Json { ignoreUnknownKeys = true }
    val maps = args.getOrNull(6)?.let { File(it).readLines() }.orEmpty().mapNotNull { line ->
        runCatching {
            val o = Json.parseToJsonElement(line).jsonObject
            val around = o["sketch"]!!.jsonObject["picture"]!!.jsonObject["around"] ?: return@runCatching null
            o["offsetMs"]!!.jsonPrimitive.double / 1000 to lenient.decodeFromJsonElement(com.openauto.dash.roadwatch.Surroundings.serializer(), around)
        }.getOrNull()
    }
    fun road(t: Double) = maps.minByOrNull { kotlin.math.abs(it.first - t) }?.takeIf { kotlin.math.abs(it.first - t) < 1.0 }?.second
    val points = ArrayList<Props.Point>()
    File(readingsPath).readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
        val p = line.split(',').map { it.trim() }
        val t = p[0].toDouble()
        val (x0, x1, count) = Triple(p[2].toFloat(), p[3].toFloat(), p[4].toInt())
        val (_, lat, lon) = at(t)
        val h = heading(t)
        // Optional last column: the street's side, as Gemini now says it.
        val side = when (p.getOrNull(6)) { "left" -> -1; "right" -> 1; else -> 0 }
        // A wall, fence or hedge: along the pavement from one end to the other, as StreetLooks lays Gemini's.
        if (p[1] in Props.LINES) {
            val colour = p.getOrNull(5)?.removePrefix("#")?.toIntOrNull(16) ?: 0
            Props.kerbLine(x0, x1, 0.5f, half, road(t), side)?.map(Float::toDouble)?.let { line ->
                Props.segments(line).forEach { sg ->
                    val (plat, plon) = offset(lat, lon, h, sg.n, sg.e)
                    points += Props.Point(p[1], plat, plon, h + sg.turnDeg, sg.lenM, colour)
                }
            }
            return@forEach
        }
        for (k in 0 until count) {
            val u = x0 + (k + 0.5f) / count * (x1 - x0)
            Props.onKerb(u, 0.5f, half, road(t), side)?.let { (x, z) ->
                val (plat, plon) = offset(lat, lon, h, z.toDouble(), x.toDouble())
                points += Props.Point(p[1], plat, plon, h + if ((if (side != 0) side.toFloat() else x) > 0) -90.0 else 90.0)
            }
        }
    }
    val (osm, outlines) = Props.parseOverpass(File(osmPath).readText())
    val features = ArrayList<String>()
    fun polygon(lat: Double, lon: Double, ring: List<Double>, base: Float, top: Float, colour: Int) {
        val k = cos(Math.toRadians(lat)) * m
        val coords = (ring.chunked(2) + listOf(ring.take(2))).joinToString(",") { (e, n) -> "[${lon + e / k},${lat + n / m}]" }
        features += """{"type":"Feature","properties":{"b":$base,"h":${maxOf(top, base + 0.05f)},"c":"#%06X"},"geometry":{"type":"Polygon","coordinates":[[$coords]]}}""".format(colour)
    }
    // OpenStreetMap's walls, fences and hedges as stretches, its tree rows as trees, as StreetProps lays them.
    val lined = outlines.filter { it.kind in Props.LINES || it.kind == Props.TREE_ROW }.flatMap { o ->
        val (lat0, lon0) = o.latLon[0] to o.latLon[1]
        val k = cos(Math.toRadians(lat0)) * m
        val line = o.latLon.chunked(2).flatMap { (y, x) -> listOf((x - lon0) * k, (y - lat0) * m) }
        if (o.kind == Props.TREE_ROW) Props.along(line, 8.0).map { (e, n) -> Props.Point(Props.TREE, lat0 + n / m, lon0 + e / k) }
        else Props.segments(line).map { sg -> Props.Point(o.kind, lat0 + sg.n / m, lon0 + sg.e / k, sg.turnDeg, sg.lenM) }
    }
    for (p in osm + lined + points) Props.parts(p.kind, p.turnDeg, ((p.lat * 1e5).toInt() + (p.lon * 1e5).toInt()), false, p.lenM.toFloat(), p.colour).forEach {
        polygon(p.lat, p.lon, it.ring.map(Float::toDouble), it.base, it.top, it.colour)
    }
    for (o in outlines) {
        val (lat0, lon0) = o.latLon[0] to o.latLon[1]
        val k = cos(Math.toRadians(lat0)) * m
        val line = o.latLon.chunked(2).flatMap { (y, x) -> listOf((x - lon0) * k, (y - lat0) * m) }
        Props.area(o.kind, o.latLon[0].hashCode())?.let { (top, colour) -> polygon(lat0, lon0, line, 0f, top, colour) }
    }
    // Every prop as a point too (kind, lat, lon, turn), for the replay's drawn road (--props).
    val everyProp = ArrayList<Props.Point>(osm + lined + points)
    // Trees over woods and parks near the drive, as the app spreads them.
    var trees = 0
    args.getOrNull(5)?.takeIf { it != "-" }?.let { greensPath ->
        val lat0 = samples[0].second
        val kw = cos(Math.toRadians(kotlin.math.round(lat0))) * m
        val track = samples.map { it.third * kw to it.second * m }
        val all = Json.parseToJsonElement(File(greensPath).readText()).jsonArray.map { it.jsonObject }
        fun ring(g: kotlinx.serialization.json.JsonObject) = g["ring"]!!.jsonArray.map { it.jsonPrimitive.double }.chunked(2).flatMap { (x, y) -> listOf(x * kw, y * m) }
        val roofs = Props.Footprints(all.filter { "building" in it }.map(::ring))
        for (g in all.filter { "wood" in it }) {
            val wood = g["wood"]!!.jsonPrimitive.content == "true"
            Props.scatter(ring(g), if (wood) 9.0 else 16.0, 4000) { e, n -> track.any { (te, tn) -> kotlin.math.hypot(e - te, n - tn) < 200 } && !roofs.covers(e, n) }.forEach { (e, n) ->
                val (lat, lon) = n / m to e / kw
                everyProp += Props.Point(Props.TREE, lat, lon)
                Props.parts(Props.TREE, 0.0, (e * 7.0 + n * 13.0).toInt(), false).forEach { polygon(lat, lon, it.ring.map(Float::toDouble), it.base, it.top, it.colour) }
                trees++
            }
        }
    }
    File(outPath.removeSuffix(".geojson") + ".points.csv").writeText(everyProp.joinToString("") { "${it.kind},${it.lat},${it.lon},${it.turnDeg},${it.lenM},${it.colour}\n" })
    File(outPath).writeText("""{"type":"FeatureCollection","features":[${features.joinToString(",")}]}""")
    println("${points.size} seen, ${osm.size} mapped, ${outlines.size} outlines, $trees trees in woods and parks, ${features.size} shapes")
}
