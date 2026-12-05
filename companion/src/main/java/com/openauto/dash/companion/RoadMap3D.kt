package com.openauto.dash.companion

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import com.openauto.dash.roadwatch.MapCamera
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
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.VectorSource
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
internal fun RoadMap3D(place: DoubleArray, camera: MapCamera, dark: Boolean, modifier: Modifier = Modifier) {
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
    LaunchedEffect(map, style) {
        map?.setStyle(Style.Builder().fromUri(style)) { addBuildings(it, dark) }
    }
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
        if (heightDp > 0f) m.moveCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder().target(target).bearing(bearing).tilt(camera.pitchDeg.toDouble())
                    .zoom(zoomFor(camera.distM, lat, heightDp)).build()
            )
        )
    }
    AndroidView(factory = { mapView }, modifier = modifier)
}

/**
 * The zoom at which MapLibre's camera stands [distM] metres from what it looks at, on a map [heightDp] tall:
 * it stands 1.5 heights away, and a 512-wide tile spans the world at zoom 0.
 */
internal fun zoomFor(distM: Float, lat: Double, heightDp: Float): Double =
    ln(EARTH_M * cos(Math.toRadians(lat)) * MapCamera.FOCAL_HEIGHTS * heightDp / (512.0 * distM)) / ln(2.0)

private const val EARTH_M = 40_075_016.686
private const val METRES_PER_DEGREE = 111_320.0

/** The map's buildings stood up, as tall as the map has them: OpenMapTiles' render_height, or Mapbox Streets' height. */
private fun addBuildings(style: Style, dark: Boolean) {
    runCatching {
        val source = style.sources.firstOrNull { it is VectorSource }?.id ?: return
        style.addLayer(
            FillExtrusionLayer("road-3d-buildings", source).apply {
                sourceLayer = "building"
                setProperties(
                    PropertyFactory.fillExtrusionColor(android.graphics.Color.parseColor(if (dark) "#2B3242" else "#D5D8DE")),
                    PropertyFactory.fillExtrusionHeight(Expression.coalesce(Expression.get("render_height"), Expression.get("height"), Expression.literal(8))),
                    PropertyFactory.fillExtrusionBase(Expression.coalesce(Expression.get("render_min_height"), Expression.get("min_height"), Expression.literal(0))),
                    PropertyFactory.fillExtrusionOpacity(0.9f)
                )
                minZoom = 14f
            }
        )
    }
}
