package com.openauto.dash.companion

import android.content.Context
import android.os.SystemClock
import com.openauto.dash.roadwatch.Props
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.floor

/**
 * The street lamps, benches, trees, shrubs and flowers about the car, for Road watch's 3D map: OpenStreetMap's where
 * it has them (asked of Overpass a square of the map at a time, kept on the phone a month), and those the car's Gemini
 * saw along streets driven ([seen]) where OpenStreetMap has none of that kind near.
 */
internal object StreetProps {
    private class Square(val points: List<Props.Point>, val outlines: List<Props.Outline>)

    private val squares = HashMap<Long, Square>()
    private val asking = HashSet<Long>()
    private var failedAt = -FAILED_WAIT_MS
    private val seen = ArrayList<Props.Point>()
    private var seenFile: File? = null
    private var dir: File? = null
    private val worker = Executors.newSingleThreadExecutor()

    private val _version = MutableStateFlow(0)
    /** Bumped when props are added: the map draws them again. */
    val version: StateFlow<Int> = _version

    @Synchronized
    fun load(context: Context) {
        if (dir != null) return
        dir = File(context.applicationContext.filesDir, "osm_props").apply { mkdirs() }
        val f = File(context.applicationContext.filesDir, "street_props.txt")
        seenFile = f
        runCatching {
            f.takeIf { it.exists() }?.readLines()?.takeLast(MAX_SEEN)?.forEach { line ->
                val p = line.split(',')
                if (p.size == 4) seen += Props.Point(p[0], p[1].toDouble(), p[2].toDouble(), p[3].toDouble())
                if (p.size == 6) seen += Props.Point(p[0], p[1].toDouble(), p[2].toDouble(), p[3].toDouble(), p[4].toDouble(), p[5].toInt())
            }
        }
    }

    /** OpenStreetMap's squares about ([lat], [lon]): from the phone's own copy, or asked of Overpass, one at a time. */
    fun need(context: Context, lat: Double, lon: Double) {
        load(context)
        for (dy in -1..1) for (dx in -1..1) {
            val key = key(lat + dy * SQUARE_DEG, lon + dx * SQUARE_DEG)
            synchronized(this) {
                if (key in squares || key in asking) return@synchronized
                if (SystemClock.elapsedRealtime() - failedAt < FAILED_WAIT_MS) return
                asking += key
                worker.execute { fetch(key) }
            }
        }
    }

    private fun fetch(key: Long) {
        val file = File(dir, "$key.json")
        val south = (key shr 32) * SQUARE_DEG
        val west = (key and 0xFFFF_FFFFL).toInt() * SQUARE_DEG
        val text = runCatching {
            file.takeIf { it.exists() && System.currentTimeMillis() - it.lastModified() < KEEP_MS }?.readText()
                ?: ask(Props.overpassQuery(south, west, south + SQUARE_DEG, west + SQUARE_DEG)).also { file.writeText(it) }
        }.getOrNull()
        synchronized(this) {
            asking -= key
            if (text == null) failedAt = SystemClock.elapsedRealtime()
            else Props.parseOverpass(text).let { (points, outlines) -> squares[key] = Square(points, outlines) }
        }
        if (text != null) _version.value++
    }

    private fun ask(query: String): String {
        val connection = URL(OVERPASS).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 40_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("User-Agent", "Dashwheel")
            connection.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray()) }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw java.io.IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** What Gemini saw: kept, but not twice the same. */
    fun seen(points: List<Props.Point>) {
        val added = synchronized(this) {
            points.filter { p -> seen.none { it.kind == p.kind && StreetGeo.metres(it.lat, it.lon, p.lat, p.lon) < SAME_M } }.also {
                seen += it
                while (seen.size > MAX_SEEN) seen.removeAt(0)
            }
        }
        if (added.isEmpty()) return
        runCatching { seenFile?.appendText(added.joinToString("") { "${it.kind},${it.lat},${it.lon},${it.turnDeg},${it.lenM},${it.colour}\n" }) }
        _version.value++
    }

    /**
     * The props within [radiusM] of ([lat], [lon]), and the flower beds' and shrubberies' outlines of the squares about
     * it: OpenStreetMap's (its walls, fences and hedges as stretches, its tree rows as trees), and Gemini's where
     * OpenStreetMap has none of that kind within [OSM_FIRST_M] (or none of that kind in the square at all).
     */
    @Synchronized
    fun around(lat: Double, lon: Double, radiusM: Double): Pair<List<Props.Point>, List<Props.Outline>> {
        val near = (-1..1).flatMap { dy -> (-1..1).mapNotNull { dx -> squares[key(lat + dy * SQUARE_DEG, lon + dx * SQUARE_DEG)] } }
        val k = 111_320.0 * kotlin.math.cos(Math.toRadians(lat))
        val lined = near.flatMap { it.outlines }.filter { it.kind in Props.LINES || it.kind == Props.TREE_ROW }.flatMap { o ->
            val line = o.latLon.chunked(2).flatMap { (y, x) -> listOf((x - lon) * k, (y - lat) * 111_320.0) }
            fun point(kind: String, e: Double, n: Double, turn: Double = 0.0, len: Double = 0.0) = Props.Point(kind, lat + n / 111_320.0, lon + e / k, turn, len)
            if (o.kind == Props.TREE_ROW) Props.along(line, TREE_ROW_M).map { (e, n) -> point(Props.TREE, e, n) }
            else Props.segments(line).map { s -> point(o.kind, s.e, s.n, s.turnDeg, s.lenM) }
        }
        val osm = (near.flatMap { it.points } + lined).filter { StreetGeo.metres(lat, lon, it.lat, it.lon) < radiusM }
        val mapped = osm.map { it.kind }.toSet()
        val ours = seen.filter { p ->
            StreetGeo.metres(lat, lon, p.lat, p.lon) < radiusM &&
                (p.kind !in mapped || osm.none { it.kind == p.kind && StreetGeo.metres(it.lat, it.lon, p.lat, p.lon) < OSM_FIRST_M })
        }
        return (osm + ours) to near.flatMap { it.outlines }.filter { it.kind !in Props.LINES && it.kind != Props.TREE_ROW }
    }

    private fun key(lat: Double, lon: Double): Long = (floor(lat / SQUARE_DEG).toLong() shl 32) or (floor(lon / SQUARE_DEG).toLong() and 0xFFFF_FFFFL)

    private const val OVERPASS = "https://overpass-api.de/api/interpreter"
    /** A square of the map asked at once: some 550 by 360 m in France. */
    private const val SQUARE_DEG = 0.005
    private const val KEEP_MS = 30L * 24 * 3600 * 1000
    private const val FAILED_WAIT_MS = 2 * 60_000L
    private const val MAX_SEEN = 20_000
    /** Two of Gemini's of a kind this close are one seen twice. */
    private const val SAME_M = 4.0
    /** Gemini's are left out where OpenStreetMap has one of the same kind this close. */
    private const val OSM_FIRST_M = 15.0
    private const val TREE_ROW_M = 8.0
}
