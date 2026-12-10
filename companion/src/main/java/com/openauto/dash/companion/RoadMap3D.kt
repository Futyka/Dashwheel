package com.openauto.dash.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.DisplayMetrics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.openauto.dash.roadwatch.Block
import com.openauto.dash.roadwatch.Facades
import com.openauto.dash.roadwatch.MapCamera
import com.openauto.dash.roadwatch.Props
import com.openauto.dash.roadwatch.RoadMap
import com.openauto.dash.roadwatch.Roofs
import com.openauto.dash.roadwatch.rebuilt
import org.maplibre.android.MapLibre
import org.maplibre.android.WellKnownTileServer
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.light.Position
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import com.openauto.dash.roadwatch.MapTile
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.MultiPolygon
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.cos
import kotlin.math.ln

/**
 * The driver's Mapbox token, as the head unit sends it when Road watch starts
 * (MapboxToken, from its Your API keys): kept on the phone for later drives.
 */
internal object MapboxTokenStore {
    private const val PREFS = "road_watch"
    private const val KEY = "mapbox_token"

    fun get(context: Context): String = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()

    fun receive(context: Context, token: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, token.trim()).apply()
    }
}

/**
 * Road watch's 3D map: the map under the car, tilted as MapLibre tilts it, turned the way the car heads and looking
 * [camera]'s distance ahead of the phone. Mapbox's map with the driver's token; without one, OpenFreeMap's (no key).
 * The road painter draws what the camera sees over it by the same camera ([MapCamera]).
 */
@Composable
internal fun RoadMap3D(place: DoubleArray, camera: MapCamera, dark: Boolean, modifier: Modifier = Modifier, road: List<Double>? = null, roadHalfM: Float = 0f) {
    val context = LocalContext.current
    val token = remember { MapboxTokenStore.get(context) }
    val mapView = remember {
        if (token.isBlank()) MapLibre.getInstance(context) else MapLibre.getInstance(context, token, WellKnownTileServer.Mapbox)
        MapView(context, MapLibreMapOptions.createFromAttributes(context, null).textureMode(true))
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        mapView.onCreate(null)
        mapView.getMapAsync { m ->
            // Only the drive moves it: the driver's fingers zoom the road over it.
            m.uiSettings.setAllGesturesEnabled(false)
            m.setMinZoomPreference(0.0)
            // Low behind the car where this MapLibre lets its camera tilt that far.
            LowCameraAllowed.value = org.maplibre.android.maps.LowCamera.allow(m, LOW_PITCH_DEG.toDouble())
            map = m
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }
    val style = when {
        token.isNotBlank() -> if (dark) "mapbox://styles/mapbox/dark-v11" else "mapbox://styles/mapbox/light-v11"
        else -> if (dark) "https://tiles.openfreemap.org/styles/dark" else "https://tiles.openfreemap.org/styles/positron"
    }
    var loaded by remember { mutableStateOf<Style?>(null) }
    LaunchedEffect(map, style) {
        loaded = null
        map?.setStyle(Style.Builder().fromUri(style)) { addBuildings(it, dark); addProps(it); addOwnRoad(it, dark); loaded = it }
    }
    // The buildings again as the car goes, and as Gemini describes new streets.
    val looks by StreetLooks.version.collectAsState()
    val props by StreetProps.version.collectAsState()
    // Where and when the buildings were last taken, and how many: none yet, the tiles are loading, so again soon.
    val refreshedAt = remember { DoubleArray(4) { Double.NaN } }
    LaunchedEffect(Unit) { StreetLooks.load(context); BuildingLooks.load(context) }
    LaunchedEffect(loaded, looks, props) { refreshedAt[0] = Double.NaN }
    loaded?.let { s ->
        val now = android.os.SystemClock.elapsedRealtime().toDouble()
        val stale = refreshedAt[0].isNaN() || StreetGeo.metres(refreshedAt[0], refreshedAt[1], place[0], place[1]) > REFRESH_M ||
            (refreshedAt[3] == 0.0 && now - refreshedAt[2] > 1_000.0)
        if (stale) SideEffect {
            refreshedAt[0] = place[0]
            refreshedAt[1] = place[1]
            refreshedAt[2] = now
            val own = OwnRoad.of(place, road, roadHalfM)
            refreshedAt[3] = refreshBuildings(s, dark, own).toDouble()
            StreetProps.need(context, place[0], place[1])
            refreshProps(s, place[0], place[1], dark, own)
        }
    }
    // The car's road over the map's: its corners rounded, bent as the car drives it, as the 3D road draws it.
    loaded?.let { s -> SideEffect { ownRoad(s, road, roadHalfM, place[0]) } }
    val m = map
    if (m != null) SideEffect {
        val (lat, lon, heading) = place
        val bearing = if (heading.isNaN()) m.cameraPosition.bearing else heading
        val rad = Math.toRadians(bearing)
        val target = LatLng(
            lat + camera.aheadM * cos(rad) / METRES_PER_DEGREE,
            lon + camera.aheadM * kotlin.math.sin(rad) / (METRES_PER_DEGREE * cos(Math.toRadians(lat)))
        )
        val heightDp = mapView.height / context.resources.displayMetrics.density
        // The point looked at [MapCamera.centreY] down the screen: the middle of what is left under the padding.
        val top = (mapView.height * (2 * camera.centreY - 1)).toDouble().coerceAtLeast(0.0)
        val zoom = zoomFor(camera.distM, lat, heightDp)
        if (heightDp > 0f) {
            if (camera.pitchDeg > MAX_JAVA_PITCH_DEG) org.maplibre.android.maps.LowCamera.jump(m, target, zoom, camera.pitchDeg.toDouble(), bearing, doubleArrayOf(0.0, top, 0.0, 0.0))
            else m.moveCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder().target(target).bearing(bearing).tilt(camera.pitchDeg.toDouble()).zoom(zoom).padding(0.0, top, 0.0, 0.0).build()
                )
            )
        }
    }
    AndroidView(factory = { mapView }, modifier = modifier)
}

/** Whether the 3D map's camera may tilt to [LOW_PITCH_DEG]: the scene then looks from low behind the car. */
internal val LowCameraAllowed = kotlinx.coroutines.flow.MutableStateFlow(false)

/** How far the 3D map's camera tilts from straight down when it may go past MapLibre's 60°. */
internal const val LOW_PITCH_DEG = 75f
private const val MAX_JAVA_PITCH_DEG = 60f

/**
 * The zoom at which MapLibre's camera stands [distM] metres from what it looks at, on a map [heightDp] tall:
 * it stands 1.5 heights away, and a 512-wide tile spans the world at zoom 0.
 */
internal fun zoomFor(distM: Float, lat: Double, heightDp: Float): Double =
    ln(EARTH_M * cos(Math.toRadians(lat)) * MapCamera.FOCAL_HEIGHTS * heightDp / (512.0 * distM)) / ln(2.0)

private const val EARTH_M = 40_075_016.686
private const val METRES_PER_DEGREE = 111_320.0

/** The map's buildings, as our own source and layers ([refreshBuildings] fills them): windows on every wall, lit at night. */
private fun addBuildings(style: Style, dark: Boolean) {
    runCatching {
        style.light?.apply {
            anchor = Property.ANCHOR_MAP
            position = Position(1.3f, 210f, 35f)
            intensity = 0.45f
        }
        style.addImage(DEFAULT_PATTERN, facadePattern(if (dark) DEFAULT_DARK else DEFAULT_LIGHT, dark))
        style.addSource(GeoJsonSource(BUILDINGS_SOURCE))
        style.addLayer(
            FillExtrusionLayer(BUILDINGS_LAYER, BUILDINGS_SOURCE).withProperties(
                PropertyFactory.fillExtrusionPattern(Expression.get("pattern")),
                PropertyFactory.fillExtrusionHeight(Expression.get("h")),
                PropertyFactory.fillExtrusionBase(Expression.get("b")),
                PropertyFactory.fillExtrusionVerticalGradient(true)
            ).withFilter(Expression.has("pattern"))
        )
        // A described building's roof in its colour: slabs as [Roofs.slices] cuts it.
        style.addLayer(
            FillExtrusionLayer(ROOFS_LAYER, BUILDINGS_SOURCE).withProperties(
                PropertyFactory.fillExtrusionColor(Expression.toColor(Expression.get("roof"))),
                PropertyFactory.fillExtrusionBase(Expression.get("rb")),
                PropertyFactory.fillExtrusionHeight(Expression.get("rt"))
            ).withFilter(Expression.has("roof"))
        )
    }
}

/**
 * The buildings of the map's tiles in our source: as tall as the map has them, or as many floors as Gemini counted
 * ([StreetLooks]), with windows on walls of the colour Gemini saw, or a plain colour where no street was described.
 * How many there are: none while the tiles load.
 */
private fun refreshBuildings(style: Style, dark: Boolean, own: OwnRoad?): Int =
    runCatching {
        val tiles = style.sources.firstOrNull { it is VectorSource } as? VectorSource ?: return 0
        val ours = style.getSourceAs<GeoJsonSource>(BUILDINGS_SOURCE) ?: return 0
        val seen = HashSet<String>()
        val roofs = ArrayList<Feature>()
        val out = tiles.querySourceFeatures(arrayOf("building"), null).mapNotNull { f ->
            val geometry = f.geometry() ?: return@mapNotNull null
            val first = when (geometry) {
                is Polygon -> geometry.coordinates().firstOrNull()?.firstOrNull()
                is MultiPolygon -> geometry.coordinates().firstOrNull()?.firstOrNull()?.firstOrNull()
                else -> null
            } ?: return@mapNotNull null
            // A building cut by two tiles comes twice: once is enough.
            if (!seen.add(geometry.toJson().hashCode().toString())) return@mapNotNull null
            fun num(vararg keys: String) = keys.firstNotNullOfOrNull { k -> f.getNumberProperty(k)?.toDouble() }
            val outer = when (geometry) {
                is Polygon -> geometry.coordinates().firstOrNull()
                is MultiPolygon -> geometry.coordinates().firstOrNull()?.firstOrNull()
                else -> null
            }.orEmpty()
            // The street's look on its buildings only, as the road's painter has it ([rebuilt]): a shed keeps the map's.
            // In metres east and north of its first corner, the ring's closing corner left out.
            val east = METRES_PER_DEGREE * cos(Math.toRadians(first.latitude()))
            val ring = outer.dropLast(1).flatMap { p ->
                listOf(((p.longitude() - first.longitude()) * east).toFloat(), ((p.latitude() - first.latitude()) * METRES_PER_DEGREE).toFloat())
            }
            val styled = StreetLooks.near(first.latitude(), first.longitude())?.let { l ->
                StreetLooks.styleOf(l)?.takeIf { st -> rebuilt(Block(ring, 0f), st).style != null }?.let { l to it }
            }
            // Off the car's road as drawn ([RoadClear]): moved aside, or left out where it lies across it.
            val (dLon, dLat) = own?.let { o -> o.degrees(o.push(outer.flatMap { listOf(o.x(it.latitude(), it.longitude()), o.z(it.latitude(), it.longitude())) }) ?: return@mapNotNull null) } ?: (0.0 to 0.0)
            fun moved(ring: List<Point>) = ring.map { Point.fromLngLat(it.longitude() + dLon, it.latitude() + dLat) }
            val look = styled?.first
            val base = num("render_min_height", "min_height") ?: 0.0
            // As tall as the road's painter draws it over the map ([BuildingStyle.heightM]).
            val height = styled?.let { base + it.second.heightM } ?: num("render_height", "height") ?: DEFAULT_HEIGHT_M
            // Its roof as Gemini described it: slabs narrowing up to the ridge, or a thin one on a flat roof.
            if (look != null) {
                val xs = FloatArray(ring.size / 2) { ring[it * 2] }
                val zs = FloatArray(ring.size / 2) { ring[it * 2 + 1] }
                val slabs = Roofs.slices(xs, zs, styled.second.roofShape).ifEmpty { listOf(Roofs.Slice(ring.toFloatArray(), 0f, 0.4f)) }
                for (slab in slabs) {
                    val corners = (0 until slab.ring.size / 2).map { i ->
                        Point.fromLngLat(first.longitude() + dLon + slab.ring[i * 2] / east, first.latitude() + dLat + slab.ring[i * 2 + 1] / METRES_PER_DEGREE)
                    }
                    roofs += Feature.fromGeometry(Polygon.fromLngLats(listOf(corners + corners.first()))).apply {
                        addNumberProperty("rb", height + slab.from)
                        addNumberProperty("rt", height + slab.to)
                        addStringProperty("roof", look.roof)
                    }
                }
            }
            // Else the wall the camera saw on it ([BuildingLooks]), known by where its outline starts: a tile may cut it elsewhere.
            val byCamera = if (look != null) null else outer.firstNotNullOfOrNull { p ->
                Facades.of(BuildingLooks.of(RoadMap.buildingIdAt(p.latitude(), p.longitude())))
            }
            val pattern = look?.let { "facade-" + it.facade } ?: byCamera?.let { "seen-" + Integer.toHexString(it.wall) } ?: DEFAULT_PATTERN
            if (style.getImage(pattern) == null) when {
                look != null -> style.addImage(pattern, facadePattern(android.graphics.Color.parseColor(look.facade), dark))
                byCamera != null -> style.addImage(pattern, facadePattern(byCamera.wall, dark))
            }
            val placed = when {
                dLon == 0.0 && dLat == 0.0 -> geometry
                geometry is Polygon -> Polygon.fromLngLats(geometry.coordinates().map(::moved))
                geometry is MultiPolygon -> MultiPolygon.fromLngLats(geometry.coordinates().map { it.map(::moved) })
                else -> geometry
            }
            Feature.fromGeometry(placed).apply {
                addNumberProperty("h", height)
                addNumberProperty("b", base)
                addStringProperty("pattern", pattern)
            }
        }
        ours.setGeoJson(FeatureCollection.fromFeatures(out + roofs))
        out.size
    }.getOrDefault(0)

/**
 * One storey and two bays of a wall: the wall's colour, two windows, a darker band under them. At night the wall is
 * dark and most windows lit; by day the windows are glass, darker than the wall.
 */
private fun facadePattern(wall: Int, night: Boolean): Bitmap {
    val size = 64
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    // The pattern drawn at 2 pixels a map pixel: about one storey high on the map.
    bitmap.density = 2 * DisplayMetrics.DENSITY_DEFAULT
    val canvas = Canvas(bitmap)
    val paint = Paint()
    fun shade(c: Int, k: Float) = android.graphics.Color.rgb(
        (android.graphics.Color.red(c) * k).toInt().coerceIn(0, 255),
        (android.graphics.Color.green(c) * k).toInt().coerceIn(0, 255),
        (android.graphics.Color.blue(c) * k).toInt().coerceIn(0, 255)
    )
    canvas.drawColor(if (night) shade(wall, 0.35f) else wall)
    paint.color = shade(wall, if (night) 0.25f else 0.8f)
    canvas.drawRect(0f, 52f, 64f, 56f, paint)
    listOf(8f, 40f).forEachIndexed { i, x ->
        paint.color = when {
            !night -> android.graphics.Color.rgb(0x3A, 0x46, 0x55)
            i == 0 -> android.graphics.Color.rgb(0xFF, 0xD2, 0x7A)
            else -> android.graphics.Color.rgb(0x1C, 0x22, 0x2C)
        }
        canvas.drawRect(x, 14f, x + 16f, 46f, paint)
    }
    return bitmap
}

/** The street's lamps, benches and plants, as our own source: shapes raised, and lamps' light on the ground at night. */
private fun addProps(style: Style) {
    runCatching {
        style.addSource(GeoJsonSource(PROPS_SOURCE))
        style.addLayer(
            FillLayer(GLOW_LAYER, PROPS_SOURCE).withProperties(
                PropertyFactory.fillColor(Expression.toColor(Expression.get("c"))),
                PropertyFactory.fillOpacity(0.3f)
            ).withFilter(Expression.has("glow"))
        )
        style.addLayer(
            FillExtrusionLayer(PROPS_LAYER, PROPS_SOURCE).withProperties(
                PropertyFactory.fillExtrusionColor(Expression.toColor(Expression.get("c"))),
                PropertyFactory.fillExtrusionHeight(Expression.get("h")),
                PropertyFactory.fillExtrusionBase(Expression.get("b"))
            ).withFilter(Expression.not(Expression.has("glow")))
        )
    }
}

/**
 * The props about ([lat], [lon]) in our source ([StreetProps]): lamps, benches, trees, shrubs and flowers where they
 * stand, flower beds, shrubberies and hedges as their outlines, trees along tree rows and over the tiles' woods and parks.
 */
private fun refreshProps(style: Style, lat: Double, lon: Double, dark: Boolean, own: OwnRoad?) {
    runCatching {
        val ours = style.getSourceAs<GeoJsonSource>(PROPS_SOURCE) ?: return
        val k = cos(Math.toRadians(lat)) * METRES_PER_DEGREE
        fun east(x: Double) = (x - lon) * k
        fun north(y: Double) = (y - lat) * METRES_PER_DEGREE
        fun polygon(ring: List<Double>, base: Float, top: Float, colour: Int, glow: Boolean = false) = Feature.fromGeometry(
            Polygon.fromLngLats(listOf((ring.chunked(2) + listOf(ring.take(2))).map { (e, n) -> Point.fromLngLat(lon + e / k, lat + n / METRES_PER_DEGREE) }))
        ).apply {
            addNumberProperty("b", base)
            addNumberProperty("h", maxOf(top, base + 0.05f))
            addStringProperty("c", String.format("#%06X", colour and 0xFFFFFF))
            if (glow) addBooleanProperty("glow", true)
        }
        val out = ArrayList<Feature>()
        fun prop(kind: String, e: Double, n: Double, turn: Double, len: Double = 0.0, colour: Int = 0) {
            val seed = (e * 7.0 + n * 13.0).toInt()
            for (p in Props.parts(kind, turn, seed, dark, len.toFloat(), colour)) out += polygon(p.ring.chunked(2).flatMap { (a, b) -> listOf(e + a, n + b) }, p.base, p.top, p.colour, p.glow)
        }
        val (points, outlines) = StreetProps.around(lat, lon, PROPS_RADIUS_M)
        // None on the car's road as drawn.
        for (p in points) if (own?.on(p.lat, p.lon) != true) prop(p.kind, east(p.lon), north(p.lat), p.turnDeg, p.lenM, p.colour)
        for (o in outlines) {
            val line = o.latLon.chunked(2).flatMap { (y, x) -> listOf(east(x), north(y)) }
            if (line.chunked(2).none { (e, n) -> kotlin.math.hypot(e, n) < PROPS_RADIUS_M }) continue
            Props.area(o.kind, o.latLon.first().hashCode())?.let { (top, colour) -> out += polygon(line, 0f, top, colour) }
        }
        // Trees over woods and parks, on squares of the whole world's, so the same trees stand there as the car moves.
        val tiles = style.sources.firstOrNull { it is VectorSource } as? VectorSource
        val green = Expression.any(
            Expression.eq(Expression.get("class"), "wood"), Expression.eq(Expression.get("class"), "forest"), Expression.eq(Expression.get("class"), "park")
        )
        var trees = 0
        val kw = cos(Math.toRadians(kotlin.math.round(lat))) * METRES_PER_DEGREE
        val here = lon * kw to lat * METRES_PER_DEGREE
        // Not on the buildings a park holds.
        val roofs = Props.Footprints(
            tiles?.querySourceFeatures(arrayOf("building"), null).orEmpty().flatMap { f ->
                when (val g = f.geometry()) {
                    is Polygon -> listOfNotNull(g.coordinates().firstOrNull())
                    is MultiPolygon -> g.coordinates().mapNotNull { it.firstOrNull() }
                    else -> emptyList()
                }
            }.map { ring -> ring.flatMap { listOf(it.longitude() * kw, it.latitude() * METRES_PER_DEGREE) } }
                .filter { r -> kotlin.math.hypot(r[0] - here.first, r[1] - here.second) < TREES_RADIUS_M + 100 }
        )
        // Nor on a road a car drives: a wood's outline on the map often runs over the roads through it.
        val tarmac = tiles?.querySourceFeatures(arrayOf("transportation"), null).orEmpty().flatMap { f ->
            val half = MapTile.HALF_WIDTH_M[if (f.hasProperty("class")) f.getStringProperty("class") else null] ?: return@flatMap emptyList()
            when (val g = f.geometry()) {
                is LineString -> listOf(g.coordinates())
                is MultiLineString -> g.coordinates()
                else -> emptyList()
            }.map { l -> l.flatMap { listOf(it.longitude() * kw, it.latitude() * METRES_PER_DEGREE) } to half + TREE_OFF_ROAD_M }
        }
        fun onRoad(e: Double, n: Double) = tarmac.any { (l, half) ->
            (0 until l.size / 2 - 1).any { i -> toSegment(e, n, l[i * 2], l[i * 2 + 1], l[i * 2 + 2], l[i * 2 + 3]) < half }
        }
        /** Whether a road runs through [ring] near the car: sampled every few metres along it. */
        fun crossed(ring: List<Double>) = tarmac.any { (l, _) ->
            (0 until l.size / 2 - 1).any { i ->
                val (e0, n0, e1, n1) = listOf(l[i * 2], l[i * 2 + 1], l[i * 2 + 2], l[i * 2 + 3])
                val steps = maxOf(1, (kotlin.math.hypot(e1 - e0, n1 - n0) / 8.0).toInt())
                (0..steps).any { s ->
                    val e = e0 + (e1 - e0) * s / steps; val n = n0 + (n1 - n0) * s / steps
                    kotlin.math.hypot(e - here.first, n - here.second) < TREES_RADIUS_M && Props.inside(ring, e, n)
                }
            }
        }
        tiles?.querySourceFeatures(arrayOf("landcover", "landuse", "park"), green)?.forEach { f ->
            val wood = f.getStringProperty("class") != "park"
            val rings = when (val g = f.geometry()) {
                is Polygon -> listOfNotNull(g.coordinates().firstOrNull())
                is MultiPolygon -> g.coordinates().mapNotNull { it.firstOrNull() }
                else -> emptyList()
            }
            for (ring in rings) {
                if (trees >= MAX_TREES) return@forEach
                val world = ring.flatMap { listOf(it.longitude() * kw, it.latitude() * METRES_PER_DEGREE) }
                val box = doubleArrayOf(here.first - TREES_RADIUS_M, here.second - TREES_RADIUS_M, here.first + TREES_RADIUS_M, here.second + TREES_RADIUS_M)
                val keep = { e: Double, n: Double -> kotlin.math.hypot(e - here.first, n - here.second) < TREES_RADIUS_M && !roofs.covers(e, n) && !onRoad(e, n) }
                val spacing = if (wood) WOOD_SPACING_M else PARK_SPACING_M
                // A road through it: trees beside the road, as one forest's block would stand over it.
                val few = if (crossed(world)) Props.scatter(world, spacing, MAX_TREES - trees, box, keep) else Props.treesOrForest(world, spacing, MAX_TREES - trees, box, keep)
                // Ten trees or more: one forest over the whole outline.
                if (few == null) {
                    val (top, colour) = Props.area(Props.FOREST, ring.first().hashCode())!!
                    out += polygon(world.chunked(2).flatMap { (e, n) -> listOf(east(e / kw), north(n / METRES_PER_DEGREE)) }, 0f, top, colour)
                    trees++
                }
                few?.forEach { (e, n) ->
                    prop(Props.TREE, east(e / kw), north(n / METRES_PER_DEGREE), 0.0)
                    trees++
                }
            }
        }
        ours.setGeoJson(FeatureCollection.fromFeatures(out))
    }
}

/**
 * The car's road as this map draws it ([ownRoad]), in the car's frame (metres right of the car, metres ahead), to keep
 * the buildings and the props off it ([RoadClear]).
 */
private class OwnRoad(place: DoubleArray, road: List<Double>, private val halfM: Float) {
    private val lat0 = place[0]
    private val lon0 = place[1]
    private val sin = kotlin.math.sin(Math.toRadians(place[2]))
    private val cos = cos(Math.toRadians(place[2]))
    private val east = METRES_PER_DEGREE * cos(Math.toRadians(lat0))
    fun x(lat: Double, lon: Double) = ((lon - lon0) * east * cos - (lat - lat0) * METRES_PER_DEGREE * sin).toFloat()
    fun z(lat: Double, lon: Double) = ((lon - lon0) * east * sin + (lat - lat0) * METRES_PER_DEGREE * cos).toFloat()
    private val path = com.openauto.dash.roadwatch.Surroundings(road.chunked(2).flatMap { (la, lo) -> listOf(x(la, lo), z(la, lo)) })
    private val to = path.path.filterIndexed { i, _ -> i % 2 == 1 }.max()

    /** How far a building of [ring] moves to the car's right to clear the road; null: it lies across it. */
    fun push(ring: List<Float>): Float? = com.openauto.dash.roadwatch.RoadClear.push(ring, -halfM - MARGIN_M, halfM + MARGIN_M, BEHIND_M, to, path::bendAt)

    /** [push] metres to the car's right, as degrees of longitude and latitude. */
    fun degrees(push: Float): Pair<Double, Double> = push * cos / east to -push * sin / METRES_PER_DEGREE

    fun on(lat: Double, lon: Double): Boolean = z(lat, lon).let { it in BEHIND_M..to && kotlin.math.abs(x(lat, lon) - path.bendAt(it)) < halfM + MARGIN_M }

    companion object {
        private const val MARGIN_M = 1f
        private const val BEHIND_M = -15f

        /** None without a road, its width or the car's heading. */
        fun of(place: DoubleArray, road: List<Double>?, halfM: Float): OwnRoad? =
            if (road == null || road.size < 4 || halfM <= 0f || place[2].isNaN()) null else OwnRoad(place, road, halfM)
    }
}

private const val OWN_ROAD_SOURCE = "road-own"
private const val OWN_ROAD_LAYER = "road-own-line"

/** The car's road, drawn over the map's own (whose corners on a bend are as sharp as its points are far apart). */
private fun addOwnRoad(style: Style, dark: Boolean) {
    runCatching {
        style.addSource(GeoJsonSource(OWN_ROAD_SOURCE))
        val line = LineLayer(OWN_ROAD_LAYER, OWN_ROAD_SOURCE).withProperties(
            PropertyFactory.lineColor(if (dark) "#4A4D52" else "#FFFFFF"),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
        )
        // Over the map's roads, under its names and the buildings, which stand in front of it.
        val names = style.layers.firstOrNull { it is org.maplibre.android.style.layers.SymbolLayer }?.id
        when {
            names != null -> style.addLayerBelow(line, names)
            style.getLayer(BUILDINGS_LAYER) != null -> style.addLayerBelow(line, BUILDINGS_LAYER)
            else -> style.addLayer(line)
        }
    }
}

/** The car's [road] (latitude, longitude pairs) in its layer, [halfM] either side of its middle; none: hidden. */
private fun ownRoad(style: Style, road: List<Double>?, halfM: Float, lat: Double) {
    val source = style.getSourceAs<GeoJsonSource>(OWN_ROAD_SOURCE) ?: return
    val layer = style.getLayer(OWN_ROAD_LAYER) ?: return
    if (road == null || road.size < 4 || halfM <= 0f) {
        layer.setProperties(PropertyFactory.visibility(Property.NONE))
        return
    }
    source.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(road.chunked(2).map { (la, lo) -> Point.fromLngLat(lo, la) })))
    // Its width in metres at every zoom: a 512-wide tile spans the world at zoom 0, the line's width is in density pixels.
    fun width(zoom: Double) = 2.0 * halfM * 512.0 * Math.pow(2.0, zoom) / (EARTH_M * cos(Math.toRadians(lat)))
    layer.setProperties(
        PropertyFactory.visibility(Property.VISIBLE),
        PropertyFactory.lineWidth(
            Expression.interpolate(Expression.exponential(2), Expression.zoom(), Expression.stop(10, width(10.0)), Expression.stop(22, width(22.0)))
        )
    )
}

private const val PROPS_SOURCE = "road-props"
private const val PROPS_LAYER = "road-3d-props"
private const val GLOW_LAYER = "road-props-glow"
private const val PROPS_RADIUS_M = 250.0
private const val TREES_RADIUS_M = 200.0
private const val MAX_TREES = 1_200
private const val WOOD_SPACING_M = 9.0
private const val PARK_SPACING_M = 16.0
/** A tree stands at least this far past a road's edge. */
private const val TREE_OFF_ROAD_M = 2.0

/** How far ([e], [n]) is from the stretch a..b, metres. */
private fun toSegment(e: Double, n: Double, ae: Double, an: Double, be: Double, bn: Double): Double {
    val de = be - ae; val dn = bn - an
    val l2 = de * de + dn * dn
    val t = if (l2 <= 0.0) 0.0 else (((e - ae) * de + (n - an) * dn) / l2).coerceIn(0.0, 1.0)
    return kotlin.math.hypot(ae + de * t - e, an + dn * t - n)
}

private const val BUILDINGS_SOURCE = "road-looks"
private const val BUILDINGS_LAYER = "road-3d-buildings"
private const val ROOFS_LAYER = "road-3d-roofs"
private const val DEFAULT_PATTERN = "facade-default"
private const val DEFAULT_LIGHT = 0xFFD5D8DE.toInt()
private const val DEFAULT_DARK = 0xFF4A5468.toInt()
private const val DEFAULT_HEIGHT_M = 8.0
/** The buildings are taken again from the tiles once the car has gone this far. */
private const val REFRESH_M = 60.0
