package com.openauto.dash

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Work
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.maplibre.android.MapLibre
import org.maplibre.android.WellKnownTileServer
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponent
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.OnCameraTrackingChangedListener
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Point
import org.maplibre.navigation.android.navigation.ui.v5.route.NavigationMapRoute
import org.maplibre.navigation.core.models.DirectionsResponse
import org.maplibre.navigation.core.models.DirectionsRoute
import org.maplibre.navigation.core.models.RouteOptions
import java.util.Locale

// Free, no-key services by default: OpenFreeMap's dark / positron styles, Nominatim
// geocoding ([PlaceSearch]) and the public Valhalla router; the map style and the
// router can be pointed at the driver's own servers ([MapServers]).
private const val USER_AGENT = OVERPASS_AGENT

private val Accent = Color(0xFF8AB4F8)
private val OverlayBg = Color(0xE6141518)

/**
 * A free, open-source **GPS navigator** built on MapLibre GL:
 *  - map + your location (OpenFreeMap styles by default, no token/account/card),
 *  - type a destination (Nominatim geocoding) or tap the map,
 *  - home, work and the last destinations one tap away ([PlacesStore]),
 *  - route computed by a Valhalla server (the free public one by default), drawn on the map with ETA,
 *  - **Start** guides there on this map ([InAppNav]): next turn, voice, a
 *    new route when the car leaves it; or hands the destination to Google
 *    Maps / Waze ([NavHandoff]) when there is no route of our own.
 *
 * As a [wallpaper] (the Canvas theme's page) it is only the map and the
 * guided route: no search, no route panel, no gestures, a lower and steeper camera with the car in
 * the lower part of the screen, and at most [WALLPAPER_FPS] frames a second.
 */
@Composable
fun MapLibrePanel(modifier: Modifier = Modifier, wallpaper: Boolean = false) {
    // Typing a destination waits until the car has stopped (the drive lock).
    val moving = LocalDriveLock.current.moving
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasLocation by remember { mutableStateOf(hasLocationPerm(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result -> hasLocation = result.values.any { it } }

    LaunchedEffect(Unit) {
        if (!hasLocation) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    // The fixes the puck follows are Dashwheel's own feed (enableLocation): held while the map shows.
    UseLocationFeed()
    val mapView = remember {
        // A Mapbox token lets mapbox:// styles, sprites and fonts load; without one, MapLibre's own defaults.
        val mapbox = ApiKeys.get(context, ApiService.MAPBOX)
        if (mapbox.isBlank()) MapLibre.getInstance(context) else MapLibre.getInstance(context, mapbox, WellKnownTileServer.Mapbox)
        val options = MapLibreMapOptions.createFromAttributes(context, null).textureMode(true)
        MapView(context, options).also { if (wallpaper) it.setMaximumFps(WALLPAPER_FPS) }
    }

    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    // On a page the pagers keep composed beside the one on screen nobody sees
    // the map, yet a camera following the car redrew it every frame: it runs
    // at [HIDDEN_FPS] there, and back at its own pace (uncapped, or the
    // wallpaper's cap) as soon as the page starts sliding in ([LocalPageActive]).
    // Paused or stopped it is not: a tile map put to sleep came back black.
    val pageActive = LocalPageActive.current
    // A wallpaper under a car standing still barely changes, yet each fix
    // animated it at full pace, and every map frame redrew the whole
    // dashboard over it (a third of the K706's CPU parked): [HIDDEN_FPS] then.
    // Parked is read for the map in a tile too: its fixes were never held back, so on the K706 it followed
    // every GPS wander, on screen or on the page beside it, its workers placing labels all the while (2026-11-30).
    val parked = !rememberMoving(enabled = true, demo = false).value
    val still = wallpaper && parked
    val stillNow by rememberUpdatedState(parked)
    LaunchedEffect(pageActive, still) {
        mapView.setMaximumFps(if (!pageActive || still) HIDDEN_FPS else if (wallpaper) WALLPAPER_FPS else Int.MAX_VALUE)
        if (pageActive) mapRef?.triggerRepaint()
    }

    var navRoute by remember { mutableStateOf<NavigationMapRoute?>(null) }
    var route by remember { mutableStateOf<DirectionsRoute?>(null) }
    var destination by remember { mutableStateOf<Point?>(null) }
    // What the destination is called: the address typed, a saved place's name; null for a spot picked on the map.
    var destinationName by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var info by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    fun clearRoute() {
        route = null; destination = null; destinationName = null; info = null; error = null
        navRoute?.removeRoute()
        mapRef?.markers?.forEach { mapRef?.removeMarker(it) }
    }

    fun routeTo(dest: Point) {
        // Destination is set regardless of GPS so "Start" (Google Maps handoff)
        // always works; the in-app route preview below just needs our own fix.
        destination = dest
        info = null
        val map = mapRef
        // The component throws until it's switched on (style loaded, location
        // allowed): a destination picked before that is "GPS not ready", not a crash.
        @SuppressLint("MissingPermission")
        val loc = runCatching { map?.locationComponent?.lastKnownLocation }.getOrNull()
        if (map == null || loc == null) {
            loading = false
            error = context.getString(R.string.info_map_gps_not_ready)
            return
        }
        val origin = Point.fromLngLat(loc.longitude, loc.latitude)
        error = null; loading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { valhallaRoute(origin, dest, InAppNav.locale(context).language) }
            }
            loading = false
            result.onSuccess { resp ->
                val first = resp.routes.firstOrNull()
                if (first == null) { error = context.getString(R.string.info_map_no_route); return@onSuccess }
                route = first
                navRoute?.addRoutes(resp.routes)
                info = formatEta(context, first.distance, first.duration)
                map.animateCamera(
                    CameraUpdateFactory.newLatLngZoom(LatLng(dest.latitude(), dest.longitude()), 13.0)
                )
            }.onFailure {
                error = it.message?.takeIf { m -> m.isNotBlank() }
                    ?.let { m -> context.getString(R.string.info_map_routing_failed_detail, m) }
                    ?: context.getString(R.string.info_map_routing_failed)
            }
        }
    }

    fun searchAndRoute() {
        val q = query.trim()
        if (q.isEmpty() || loading) return
        error = null; info = null; loading = true
        scope.launch {
            val found = withContext(Dispatchers.IO) { runCatching { PlaceSearch.find(q) } }
            val place = found.getOrNull()
            if (place == null) {
                loading = false
                // No answer at all is the connection, not the address.
                error = context.getString(if (found.isFailure) R.string.places_offline else R.string.info_map_address_not_found)
                return@launch
            }
            val ll = LatLng(place.lat, place.lng)
            mapRef?.addMarker(MarkerOptions().position(ll))
            mapRef?.animateCamera(CameraUpdateFactory.newLatLngZoom(ll, 14.0))
            loading = false
            routeTo(Point.fromLngLat(place.lng, place.lat))
            destinationName = place.name
        }
    }

    /** A saved place or a last destination, tapped: its route, ready to start. */
    fun routeToPlace(place: Place) {
        clearRoute()
        val ll = LatLng(place.lat, place.lng)
        mapRef?.addMarker(MarkerOptions().position(ll))
        routeTo(Point.fromLngLat(place.lng, place.lat))
        destinationName = place.name
    }

    /**
     * Start: guidance on this map along the route shown, or in the navigation
     * app ([inOtherApp], or no route of our own yet), and the destination
     * kept among the last ones.
     */
    fun startGuidance(dest: Point, inOtherApp: Boolean = false) {
        val lat = dest.latitude()
        val lng = dest.longitude()
        val name = destinationName
        val shown = route
        // A route the guidance refuses goes to the navigation app instead.
        if (!inOtherApp && shown != null && hasLocationPerm(context) && InAppNav.start(context, shown, dest, name)) {
            // Back to the car straight away, not after the preview's pause.
            mapRef?.let { followVehicle(it.locationComponent, null, userZooms[it]) }
        } else if (!NavHandoff.start(context, lat, lng, name.orEmpty())) {
            error = context.getString(R.string.places_no_nav_app)
            return
        }
        scope.launch {
            // A spot picked on the map is kept under its address.
            val known = name ?: withContext(Dispatchers.IO) { PlaceSearch.nameOf(lat, lng) } ?: PlaceSearch.coordinates(lat, lng)
            PlacesStore.visited(context, Place(known, lat, lng))
        }
    }

    DisposableEffect(lifecycleOwner) {
        mapView.onCreate(null)
        // The observer is replayed up to the lifecycle's current state when
        // added, so it alone forwards start / resume: calling them here as well
        // started the map twice. What it forwarded is tracked, so disposing
        // only undoes what was done.
        var started = false
        var resumed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!started) { started = true; mapView.onStart() }
                Lifecycle.Event.ON_RESUME -> if (!resumed) { resumed = true; mapView.onResume() }
                Lifecycle.Event.ON_PAUSE -> if (resumed) { resumed = false; mapView.onPause() }
                Lifecycle.Event.ON_STOP -> if (started) { started = false; mapView.onStop() }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // Low memory: the map drops its tile caches.
        val memory = object : ComponentCallbacks2 {
            @Suppress("DEPRECATION")
            override fun onTrimMemory(level: Int) {
                if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) mapView.onLowMemory()
            }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = mapView.onLowMemory()
        }
        context.applicationContext.registerComponentCallbacks(memory)
        onDispose {
            context.applicationContext.unregisterComponentCallbacks(memory)
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (resumed) runCatching { mapView.onPause() }
            if (started) runCatching { mapView.onStop() }
            runCatching { mapView.onDestroy() }
        }
    }

    // Map setup runs exactly once. It used to live in AndroidView's update
    // block, which re-runs on every recomposition (each search keystroke), so
    // the style reloaded and a new click listener stacked up every time.
    var styleReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        mapView.getMapAsync { map ->
            // No MapLibre wordmark on the dashboard. The attribution (i)
            // stays: OpenStreetMap's licence and the tile providers ask for it.
            map.uiSettings.isLogoEnabled = false
            // Under the dashboard nothing reaches the map by touch anyway.
            if (wallpaper) map.uiSettings.setAllGesturesEnabled(false)
            mapRef = map
        }
    }
    // The basemap follows the dashboard's dark or light version. Only the
    // style swaps on a change; the route line and click listener are set up
    // on the first load, and the location puck carries over by itself.
    val lightMap = DashColors.Light
    // The listener below is registered once; it reads the lock's latest state.
    val movingNow = rememberUpdatedState(moving)
    MapServers.load(context)
    val servers by MapServers.current.collectAsState()
    // The token is read once, as MapLibre itself takes it when the map view is made.
    val mapboxToken = remember { ApiKeys.get(context, ApiService.MAPBOX).isNotBlank() }
    val styleUrl = MapServers.style(servers, lightMap, mapboxToken)
    // The dark map's colours (Settings, Driving); dusk is also what Lab's experiments show.
    val colours by MapServers.colours.collectAsState()
    val palette = when {
        lightMap -> null
        colours == MapColours.COLOURFUL -> Colourful
        colours == MapColours.DUSK || Experiments.active() -> Dusk
        else -> null
    }
    LaunchedEffect(mapRef, styleUrl, palette, colours) {
        val map = mapRef ?: return@LaunchedEffect
        map.setStyle(Style.Builder().fromUri(styleUrl)) { style ->
            add3dBuildings(style, lightMap)
            if (palette != null) paint(style, palette)
            else if (!lightMap && colours != MapColours.ORIGINAL) clearerRoads(style, bright = colours == MapColours.BRIGHT)
            if (navRoute == null) {
                navRoute = NavigationMapRoute(mapView, map)
                // A destination is set by a long press, not a tap: a tap while
                // panning, or a knock on the screen in a bumpy lane, used to
                // drop the route being followed and start a new one. Never
                // while the car moves (the drive lock).
                map.addOnMapLongClickListener { latLng ->
                    if (movingNow.value) return@addOnMapLongClickListener true
                    clearRoute()
                    mapRef?.addMarker(MarkerOptions().position(latLng))
                    routeTo(Point.fromLngLat(latLng.longitude, latLng.latitude))
                    true
                }
            }
            styleReady = true
        }
    }
    // The guided route on every map, the tile's and the wallpaper's: drawn
    // when it starts or changes (a new route after leaving it), with its
    // travelled part and the next turn's arrow; gone when it ends.
    val guidance by InAppNav.guidance.collectAsState()
    // Under the dashboard, Maps' or Waze's guidance shows too: the route worked out
    // to its destination ([ShadowRoute]). Not on the map tile, where a route is being picked.
    val shadow by ShadowRoute.drawn.collectAsState()
    if (wallpaper) DisposableEffect(Unit) {
        ShadowRoute.mapsShown.update { it + 1 }
        onDispose { ShadowRoute.mapsShown.update { it - 1 } }
    }
    val guidedRoute = guidance?.route ?: shadow.takeIf { wallpaper }
    // The same line for the car's arrow to stay on ([shownFix]).
    val guidedLine = remember(guidedRoute) { guidedRoute?.geometry?.let { g -> runCatching { RouteProgress(Polyline.decode(g, 6)) }.getOrNull() } }
    val guidedLineNow = rememberUpdatedState(guidedLine)
    val navigation by InAppNav.navigation.collectAsState()
    var wasGuiding by remember { mutableStateOf(false) }
    LaunchedEffect(navRoute, guidedRoute) {
        val line = navRoute ?: return@LaunchedEffect
        if (guidedRoute != null) {
            // A long route the line cannot draw leaves the map without it, not the app dead.
            runCatching { line.addRoute(guidedRoute) }
                .onFailure { Log.w("MapLibrePanel", "guided route not drawn: ${it.message}") }
            wasGuiding = true
        } else if (wasGuiding) {
            wasGuiding = false
            clearRoute()
        }
    }
    DisposableEffect(navRoute, navigation) {
        val line = navRoute
        val nav = navigation
        if (line != null && nav != null) runCatching { line.addProgressChangeListener(nav) }
        onDispose { if (line != null && nav != null) runCatching { line.removeProgressChangeListener(nav) } }
    }

    // Location puck: enabled once the style is up, and again if the permission
    // is granted later from the runtime prompt.
    LaunchedEffect(hasLocation, styleReady) {
        if (!hasLocation || !styleReady) return@LaunchedEffect
        val map = mapRef ?: return@LaunchedEffect
        map.getStyle { style -> enableLocation(map, style, context, scope, if (wallpaper) mapView else null, { guidedLineNow.value }) { stillNow } }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // A layer of its own: each map frame re-records only this view, not the page over it.
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize().graphicsLayer())
        // The search and route panels belong to the map tile, not to a wallpaper.
        if (!wallpaper) {
            // Destination search bar. Searching from the IME key, the search button
            // or a hardware Enter all dismiss the keyboard first so the map is
            // visible while the route loads.
            val keyboard = LocalSoftwareKeyboardController.current
            val focusManager = LocalFocusManager.current
            fun submitSearch() {
                keyboard?.hide()
                focusManager.clearFocus()
                searchAndRoute()
            }
            val places by PlacesStore.places.collectAsState()
            LaunchedEffect(Unit) { PlacesStore.load(context) }
            // While guiding, the turn banner has the top of the map.
            if (guidance == null) Column(
                modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
            Surface(
                color = OverlayBg,
                shape = DashShape.Medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(modifier = Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(if (moving) R.string.dash_drive_lock_notice else R.string.info_map_where_to), color = Color(0xFF9AA0A6)) },
                        enabled = !moving,
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyUp &&
                                    (event.key == Key.Enter || event.key == Key.NumPadEnter)
                                ) {
                                    submitSearch(); true
                                } else false
                            },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Accent,
                            unfocusedBorderColor = Color(0xFF2A2D33),
                            cursorColor = Accent
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        // Head-unit keyboards label the action key differently; accept them all.
                        keyboardActions = KeyboardActions(
                            onSearch = { submitSearch() },
                            onDone = { submitSearch() },
                            onGo = { submitSearch() },
                            onSend = { submitSearch() }
                        )
                    )
                    Spacer(Modifier.width(6.dp))
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), color = Accent, strokeWidth = 3.dp)
                    } else {
                        IconButton(onClick = { submitSearch() }) {
                            Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.info_map_search), tint = Accent)
                        }
                    }
                    if (route != null) {
                        IconButton(onClick = { clearRoute() }) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.info_map_clear_route), tint = Color(0xFF9AA0A6))
                        }
                    }
                }
            }
            // Out of the way once a destination is set: the route is what matters then.
            if (destination == null) PlaceChips(places, onPick = { routeToPlace(it) })
            }

            val guiding = guidance
            if (guiding != null) {
                GuidancePanel(guiding, modifier = Modifier.align(Alignment.BottomStart).padding(10.dp))
                return@Box
            }
            // Route info / error + Start (on this map; or in Google Maps / Waze).
            val currentInfo = info
            val currentError = error
            val hasDest = destination != null
            if (currentInfo != null || currentError != null || hasDest) {
                Surface(
                    color = OverlayBg,
                    shape = DashShape.Medium,
                    modifier = Modifier.align(Alignment.BottomStart).padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = currentInfo ?: currentError ?: stringResource(R.string.info_map_ready),
                            color = if (currentError != null) Color(0xFFF28B82) else Color.White
                        )
                        if (hasDest) {
                            Button(
                                onClick = { destination?.let { startGuidance(it) } },
                                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF0B0C0F)),
                                modifier = Modifier.heightIn(min = DashSize.TouchPrimary)
                            ) {
                                Icon(Icons.Filled.Navigation, contentDescription = null, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.info_map_start))
                            }
                            // The same trip in Google Maps or Waze instead.
                            if (route != null) {
                                IconButton(onClick = { destination?.let { startGuidance(it, inOtherApp = true) } }) {
                                    Icon(Icons.Filled.OpenInNew, contentDescription = stringResource(R.string.info_map_other_app), tint = Color(0xFF9AA0A6))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Under the map while guiding: time, distance and arrival left, the voice switch and Stop. */
@Composable
private fun GuidancePanel(guidance: InAppNav.Guidance, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val voiceOn by InAppNav.voiceOn.collectAsState()
    Surface(color = OverlayBg, shape = DashShape.Medium, modifier = modifier) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = when {
                    guidance.arrived -> stringResource(R.string.info_map_arrived)
                    guidance.rerouting -> stringResource(R.string.info_map_rerouting)
                    else -> guidance.remaining.ifEmpty { stringResource(R.string.info_map_ready) }
                },
                color = Color.White
            )
            IconButton(
                onClick = { InAppNav.setVoice(context, !voiceOn) },
                modifier = Modifier.size(DashSize.TouchPrimary)
            ) {
                Icon(
                    if (voiceOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    contentDescription = stringResource(if (voiceOn) R.string.info_map_voice_off else R.string.info_map_voice_on),
                    tint = if (voiceOn) Accent else Color(0xFF9AA0A6)
                )
            }
            Button(
                onClick = { InAppNav.stop() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A2D33), contentColor = Color.White),
                modifier = Modifier.heightIn(min = DashSize.TouchPrimary)
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.info_map_stop))
            }
        }
    }
}

@SuppressLint("MissingPermission")
private fun enableLocation(
    map: MapLibreMap,
    style: Style,
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    /** Set when the map is a wallpaper: the camera sits lower and the car low on it. */
    wallpaper: MapView? = null,
    /** The route being followed, if any: the arrow stays on its line. */
    route: () -> RouteProgress? = { null },
    /** Whether the car stands still: a fix that only wanders a few metres then is not worth a camera move. */
    still: () -> Boolean = { false }
) {
    if (!hasLocationPerm(context)) return
    val lc = map.locationComponent
    runCatching {
        if (!lc.isLocationComponentActivated) {
            // Tracking gestures management: a two-finger pinch zooms around the
            // car and keeps following it, instead of counting as a pan.
            // The fixes are Dashwheel's own ([LocationFeed]), not a second GPS
            // listener of the map's: parked, GPS wander of a metre or two would
            // otherwise animate the camera and the puck after every fix, and
            // keep the map's workers placing labels for a picture that does not change.
            lc.activateLocationComponent(
                LocationComponentActivationOptions.builder(context, style)
                    .locationComponentOptions(
                        LocationComponentOptions.builder(context)
                            .trackingGesturesManagement(true)
                            .build()
                    )
                    .useDefaultLocationEngine(false)
                    .build()
            )
            scope.launch {
                var last: android.location.Location? = null
                LocationFeed.location.collect { loc ->
                    if (loc == null) return@collect
                    val l = last
                    if (l != null && isWander(still(), loc.distanceTo(l), loc.accuracy)) return@collect
                    last = loc
                    runCatching { lc.forceLocationUpdate(shownFix(loc, route(), LocationFeed.headingDeg.value)) }
                    // The first fix: tracking was turned on below with nowhere to fly to
                    // yet, so the camera only followed from where the style left it (the
                    // whole world). Now there is a car to close in on, however long the
                    // GPS took to find it.
                    if (l == null) followVehicle(lc, wallpaper, userZooms[map])
                }
            }
            // The zoom the driver picks by hand is the one tracking comes back
            // to; route previews and search hits don't change it.
            var byGesture = false
            map.addOnCameraMoveStartedListener { reason ->
                byGesture = reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE
            }
            map.addOnCameraIdleListener {
                if (byGesture) userZooms[map] = map.cameraPosition.zoom
                byGesture = false
            }
            // Any gesture or programmatic camera move (route preview, search hit)
            // drops the component out of tracking mode. In a car the map has to
            // come back to the vehicle by itself, so tracking resumes a few
            // seconds after the last interruption.
            var resume: Job? = null
            lc.addOnCameraTrackingChangedListener(object : OnCameraTrackingChangedListener {
                override fun onCameraTrackingDismissed() {
                    resume?.cancel()
                    resume = scope.launch {
                        delay(TRACKING_RESUME_MS)
                        followVehicle(lc, wallpaper, userZooms[map])
                    }
                }

                override fun onCameraTrackingChanged(currentMode: Int) {
                    if (currentMode != CameraMode.NONE) resume?.cancel()
                }
            })
        }
        lc.isLocationComponentEnabled = true
        // Directional puck; the camera follows position AND heading (map rotates
        // with the car) at a close zoom with pitch for the driving-nav look.
        // The arrow takes the GPS heading: a head unit's compass is missing or
        // sits in a metal dash, and pointed the arrow sideways (Topway TS18).
        lc.renderMode = RenderMode.GPS
        // With a fix already known (the permission granted later, the style
        // swapped) the camera goes to it now; else the first fix above takes it
        // there. Through the component either way: a plain animateCamera would
        // count as a developer move and cancel tracking straight away.
        followVehicle(lc, wallpaper, userZooms[map])
    }
}

/**
 * Where the arrow is drawn for [loc], as on the second screen's map: on the
 * [route]'s line with the road's heading while the car follows it (a fix
 * wanders 5 to 20 m off the road); else where the GPS says, facing the way
 * the car last drove ([parkedHeading]) when it is too slow for the GPS to tell.
 */
private fun shownFix(loc: android.location.Location, route: RouteProgress?, parkedHeading: Float?): android.location.Location {
    val driving = loc.hasBearing() && loc.speed > 1f
    val on = route?.snap(loc.latitude, loc.longitude, loc.bearing.takeIf { driving })
    if (on == null && (driving || parkedHeading == null)) return loc
    return android.location.Location(loc).apply {
        if (on != null) { latitude = on.lat; longitude = on.lon }
        bearing = on?.headingDeg ?: parkedHeading!!
    }
}

/** Seconds of free panning before the camera snaps back to the vehicle. */
private const val TRACKING_RESUME_MS = 10_000L

/** A fix this close to the last one shown, with the car standing still, is GPS wander: the map keeps the last. */
private const val STILL_WANDER_M = 3f

/**
 * Whether a fix [movedM] from the last one shown is only GPS wander: the car stands [still] and the fix
 * moved less than its own [accuracyM] says it can be off by (10 m on the K706), [STILL_WANDER_M] at least.
 */
internal fun isWander(still: Boolean, movedM: Float, accuracyM: Float): Boolean =
    still && movedM < maxOf(STILL_WANDER_M, accuracyM)

/** Zoom last set by a pinch on each map; tracking resumes at it instead of the default. */
private val userZooms = java.util.WeakHashMap<MapLibreMap, Double>()

/**
 * Follow position and heading with the driving-nav zoom and pitch, keeping
 * tracking on. A wallpaper looks further ahead: steeper, a little closer, and
 * the car pushed down to the lower part of the screen, between the panels.
 *
 * Turning tracking on flies to the car only when the component knows where
 * it is at that moment; asked for again once it does, setCameraMode returns
 * at once (same mode) and the camera stayed where the style had left it, the
 * world in view with the puck lost on it. Already following, the zoom and
 * the tilt are set on the tracking camera instead.
 */
private fun followVehicle(lc: LocationComponent, wallpaper: MapView? = null, zoom: Double? = null) {
    val close = zoom ?: if (wallpaper == null) 16.5 else 17.0
    val tilt = if (wallpaper == null) 45.0 else 60.0
    runCatching {
        if (lc.cameraMode == CameraMode.TRACKING_GPS) {
            if (lc.lastKnownLocation != null) {
                lc.zoomWhileTracking(close, 1000L)
                lc.tiltWhileTracking(tilt, 1000L)
            }
        } else {
            lc.setCameraMode(CameraMode.TRACKING_GPS, 1000L, close, null, tilt, null)
        }
        // Measured when called: at the first fix the view has its height, which at set-up it had not.
        if (wallpaper != null) lc.paddingWhileTracking(doubleArrayOf(0.0, wallpaper.height * 0.42, 0.0, 0.0))
    }
}

/** The wallpaper map's frame cap: smooth enough for a car moving under it, half the work of 60. */
private const val WALLPAPER_FPS = 30

/**
 * A map's frame cap on a page off screen. The cap is a sleep after each frame
 * on the map's render thread, which lifting it does not cut short, and the
 * main thread waits it out when the map's view goes: a tenth of a second at
 * most, over by the time a sliding page shows much of the map.
 */
private const val HIDDEN_FPS = 10

/**
 * Adds extruded 3D buildings to the vector basemap, tinted for its [light] or dark
 * version. The building geometry lives in the style's vector source under the
 * OpenMapTiles `building` source-layer with `render_height` / `render_min_height`.
 * We detect the source id at runtime so this works regardless of what the style
 * names it, and skip silently if unavailable.
 */
private fun add3dBuildings(style: Style, light: Boolean) {
    runCatching {
        val sourceId = style.sources.firstOrNull { it is VectorSource }?.id ?: return
        if (style.getLayer("3d-buildings") != null) return
        val layer = FillExtrusionLayer("3d-buildings", sourceId).apply {
            sourceLayer = "building"
            setProperties(
                PropertyFactory.fillExtrusionColor(android.graphics.Color.parseColor(if (light) "#D5D8DE" else "#2B2F36")),
                // OpenMapTiles names the heights render_*, Mapbox Streets plain height and min_height.
                PropertyFactory.fillExtrusionHeight(Expression.coalesce(Expression.get("render_height"), Expression.get("height"))),
                PropertyFactory.fillExtrusionBase(Expression.coalesce(Expression.get("render_min_height"), Expression.get("min_height"))),
                PropertyFactory.fillExtrusionOpacity(0.85f)
            )
            setMinZoom(14f)
        }
        style.addLayer(layer)
    }
}

/**
 * A whole look for the dark map: ground, water, green, buildings and each
 * class of road. Only colours of layers the style already has (OpenMapTiles'
 * source layers), so a style of the driver's own with other layers is left as it is.
 */
private class MapPalette(
    val ground: String, val water: String, val green: String, val building: String,
    val road: String, val secondary: String, val primary: String, val trunk: String, val motorway: String,
    val towerLow: String, val towerMid: String, val towerHigh: String
)

/** Issue 177: a city at dusk. Deep blue, the big roads in sodium light, the towers paler the taller they stand. */
private val Dusk = MapPalette(
    ground = "#070B16", water = "#0B2A4D", green = "#0B1A20", building = "#141C30",
    road = "#33405E", secondary = "#6F7FA6", primary = "#B58A5E", trunk = "#D49A5A", motorway = "#E0A35A",
    towerLow = "#1B2540", towerMid = "#2E3F6E", towerHigh = "#5A6FB5"
)

/**
 * Issue 190: in colour, after the night navigation maps drivers know: slate
 * ground, blue water, green parks, every building lit enough to tell apart,
 * and the roads told apart by colour as well as width.
 */
private val Colourful = MapPalette(
    ground = "#1D2531", water = "#1F4E79", green = "#24412F", building = "#38455A",
    road = "#66768C", secondary = "#C9D3E0", primary = "#F2D27A", trunk = "#F5B54A", motorway = "#F08A3C",
    towerLow = "#3A485E", towerMid = "#4D5F7D", towerHigh = "#6F86AD"
)

private fun paint(style: Style, p: MapPalette) {
    fun c(hex: String) = Expression.color(android.graphics.Color.parseColor(hex))
    runCatching {
        for (layer in style.layers) when (layer) {
            is BackgroundLayer -> layer.setProperties(PropertyFactory.backgroundColor(c(p.ground)))
            is FillLayer -> when (layer.sourceLayer) {
                "water" -> layer.setProperties(PropertyFactory.fillColor(c(p.water)))
                "park", "landcover", "landuse" -> layer.setProperties(PropertyFactory.fillColor(c(p.green)))
                // Below zoom 14 the flat buildings are the only ones drawn: near black, they were not seen.
                "building" -> layer.setProperties(PropertyFactory.fillColor(c(p.building)))
            }
            is LineLayer -> when (layer.sourceLayer) {
                "waterway" -> layer.setProperties(PropertyFactory.lineColor(c(p.water)))
                "transportation" -> {
                    layer.setProperties(
                        PropertyFactory.lineColor(
                            Expression.match(
                                Expression.get("class"), c(p.road),
                                Expression.stop("motorway", c(p.motorway)),
                                Expression.stop("trunk", c(p.trunk)),
                                Expression.stop("primary", c(p.primary)),
                                Expression.stop("secondary", c(p.secondary))
                            )
                        )
                    )
                    // A tunnel shows as the road under the ground: fainter than the road in the open.
                    if ("tunnel" in layer.id) layer.setProperties(PropertyFactory.lineOpacity(0.45f))
                }
            }
            is FillExtrusionLayer -> if (layer.id == "3d-buildings") layer.setProperties(
                PropertyFactory.fillExtrusionColor(
                    Expression.interpolate(
                        Expression.linear(), Expression.toNumber(Expression.coalesce(Expression.get("render_height"), Expression.get("height"), Expression.literal(0))),
                        Expression.stop(0, c(p.towerLow)), Expression.stop(40, c(p.towerMid)), Expression.stop(150, c(p.towerHigh))
                    )
                ),
                PropertyFactory.fillExtrusionVerticalGradient(true),
                PropertyFactory.fillExtrusionOpacity(0.95f)
            )
        }
    }.onFailure { Log.w("MapLibrePanel", "map palette not applied: ${it.message}") }
}

/**
 * Issue 190: OpenFreeMap's dark style draws the streets near black (#181818)
 * on black, too faint to read at a glance. Its road layers, by id, in greys
 * that stand out, [bright] ones nearly white; a style of the driver's own,
 * with other layer ids, is left as it is.
 */
private fun clearerRoads(style: Style, bright: Boolean) {
    val (path, minor, major, motorway) =
        if (bright) listOf("#5A5E64", "#7C8189", "#A9AEB6", "#D2D6DC") else listOf("#34373C", "#44474D", "#5A5E66", "#767B84")
    val casing = if (bright) "#3A3D42" else "#2A2C30"
    val greys = mapOf(
        "highway_path" to path, "highway_minor" to minor,
        "highway_major_inner" to major, "highway_major_subtle" to major, "highway_major_casing" to casing,
        "highway_motorway_inner" to motorway, "highway_motorway_subtle" to motorway, "highway_motorway_casing" to casing
    )
    runCatching {
        for ((id, hex) in greys) style.getLayerAs<LineLayer>(id)
            ?.setProperties(PropertyFactory.lineColor(android.graphics.Color.parseColor(hex)))
    }.onFailure { Log.w("MapLibrePanel", "clearer roads not applied: ${it.message}") }
}

private fun hasLocationPerm(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

/**
 * Home, work and the last destinations as buttons under the search bar: one
 * tap shows the route, moving or not, where typing has to wait for a stop.
 */
@Composable
private fun PlaceChips(places: Places, onPick: (Place) -> Unit) {
    val home = stringResource(R.string.places_home)
    val work = stringResource(R.string.places_work)
    val chips = remember(places, home, work) {
        listOfNotNull(
            places.home?.let { Triple(Icons.Filled.Home, home, it) },
            places.work?.let { Triple(Icons.Filled.Work, work, it) }
        ) + places.recent.map { Triple(Icons.Filled.History, it.name, it) }
    }
    if (chips.isEmpty()) return
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        chips.forEach { (icon, label, place) ->
            Surface(onClick = { onPick(place) }, color = OverlayBg, shape = DashShape.Pill) {
                Row(
                    modifier = Modifier.heightIn(min = DashSize.TouchPrimary).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(icon, contentDescription = null, tint = Accent, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(label, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
                }
            }
        }
    }
}

/** Fetches a driving route from a free Valhalla server (OSRM-format response). */
internal fun valhallaRoute(origin: Point, dest: Point, language: String): DirectionsResponse {
    val body = mapOf(
        "format" to "osrm",
        "costing" to "auto",
        "banner_instructions" to true,
        "voice_instructions" to true,
        "language" to language,
        // The spoken and written instructions in the driver's unit; the route's own figures stay in metres.
        "directions_options" to mapOf("units" to if (Units.current.value.imperial) "miles" else "kilometers"),
        "locations" to listOf(
            mapOf("lon" to origin.longitude(), "lat" to origin.latitude(), "type" to "break"),
            mapOf("lon" to dest.longitude(), "lat" to dest.latitude(), "type" to "break")
        )
    )
    val json = Gson().toJson(body)
    val routingUrl = MapServers.current.value.routing
    val request = Request.Builder()
        .header("User-Agent", USER_AGENT)
        .url(routingUrl)
        .post(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    Http.client.newCall(request).execute().use { resp ->
        if (!resp.isSuccessful) error("HTTP ${resp.code}")
        val rb = resp.body?.string() ?: error("Empty routing response")
        // Valhalla doesn't echo the request back, and the navigation refuses a
        // route without it (its spoken turns need voice and banner instructions).
        val options = RouteOptions(
            baseUrl = routingUrl,
            user = "valhalla",
            profile = "auto",
            coordinates = listOf(origin, dest),
            language = language,
            geometries = "polyline6",
            steps = true,
            voiceInstructions = true,
            bannerInstructions = true
        )
        val parsed = DirectionsResponse.fromJson(rb)
        return parsed.copy(routes = parsed.routes.map { it.copy(routeOptions = options) })
    }
}

private fun formatEta(context: Context, distanceMeters: Double?, durationSeconds: Double?): String {
    val units = Units.current.value
    val d = units.distance((distanceMeters ?: 0.0) / 1000.0)
    val mins = ((durationSeconds ?: 0.0) / 60.0).toInt()
    val dist = (if (d >= 10) "%.0f %s" else "%.1f %s").format(d, units.distanceUnit)
    val time = if (mins >= 60) context.getString(R.string.info_map_duration_hm, mins / 60, mins % 60)
    else context.getString(R.string.info_map_duration_min, mins)
    return "$dist · $time"
}
