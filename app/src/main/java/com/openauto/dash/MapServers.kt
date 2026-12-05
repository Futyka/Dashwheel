package com.openauto.dash

import android.content.Context
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * Where the map's tiles and the routes come from. By default the free public
 * services: OpenFreeMap's styles (free, no key, no usage cap) and the public
 * Valhalla router of FOSSGIS (a community server meant for light use). Heavy
 * users and resellers point these at their own servers here: any MapLibre
 * style URL, any Valhalla /route endpoint, and an Overpass server of their
 * own for the road data (speed limits, cameras, station names), asked
 * before the public ones ([Overpass]).
 */
object MapServers {
    const val DEFAULT_STYLE_DARK = "https://tiles.openfreemap.org/styles/dark"
    const val DEFAULT_STYLE_LIGHT = "https://tiles.openfreemap.org/styles/positron"
    /** Mapbox's own styles: drawn instead of the free defaults once a Mapbox token is in Your API keys. */
    const val MAPBOX_STYLE_DARK = "mapbox://styles/mapbox/dark-v11"
    const val MAPBOX_STYLE_LIGHT = "mapbox://styles/mapbox/light-v11"
    const val DEFAULT_ROUTING = "https://valhalla1.openstreetmap.de/route"
    /** The public Overpass servers ([Overpass.SERVERS]): nothing of the driver's own. */
    const val DEFAULT_OVERPASS = ""

    data class Servers(
        val styleDark: String = DEFAULT_STYLE_DARK,
        val styleLight: String = DEFAULT_STYLE_LIGHT,
        val routing: String = DEFAULT_ROUTING,
        val overpass: String = DEFAULT_OVERPASS
    ) {
        val isDefault: Boolean get() = this == Servers()
    }

    private const val PREFS = "map_servers"
    private const val KEY_DARK = "style_dark"
    private const val KEY_LIGHT = "style_light"
    private const val KEY_ROUTING = "routing"
    private const val KEY_OVERPASS = "overpass"
    private const val KEY_COLOURS = "colours"

    private val _colours = MutableStateFlow(MapColours.CLEAR)
    /** How the dark map is coloured (Settings, Driving): issue 190. */
    val colours: StateFlow<MapColours> = _colours

    fun saveColours(context: Context, colours: MapColours) {
        _colours.value = colours
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_COLOURS, colours.name).apply()
    }

    private val _current = MutableStateFlow(Servers())
    val current: StateFlow<Servers> = _current
    private var loaded = false

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _current.value = Servers(
            styleDark = p.getString(KEY_DARK, null)?.takeIf(::usableStyle) ?: DEFAULT_STYLE_DARK,
            styleLight = p.getString(KEY_LIGHT, null)?.takeIf(::usableStyle) ?: DEFAULT_STYLE_LIGHT,
            routing = p.getString(KEY_ROUTING, null)?.takeIf(::usable) ?: DEFAULT_ROUTING,
            overpass = p.getString(KEY_OVERPASS, null)?.takeIf(::usable) ?: DEFAULT_OVERPASS
        )
        _colours.value = MapColours.entries.firstOrNull { it.name == p.getString(KEY_COLOURS, null) } ?: MapColours.CLEAR
    }

    /** Keeps [servers], each blank or unusable address falling back to its default. */
    fun save(context: Context, servers: Servers) {
        val s = Servers(
            styleDark = servers.styleDark.trim().takeIf(::usableStyle) ?: DEFAULT_STYLE_DARK,
            styleLight = servers.styleLight.trim().takeIf(::usableStyle) ?: DEFAULT_STYLE_LIGHT,
            routing = servers.routing.trim().takeIf(::usable) ?: DEFAULT_ROUTING,
            overpass = servers.overpass.trim().takeIf(::usable) ?: DEFAULT_OVERPASS
        )
        _current.value = s
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_DARK, s.styleDark).putString(KEY_LIGHT, s.styleLight).putString(KEY_ROUTING, s.routing)
            .putString(KEY_OVERPASS, s.overpass)
            .apply()
    }

    /** The style the map draws: Mapbox's in place of a free default when [mapboxToken]; a style of the driver's own as it is. */
    fun style(servers: Servers, light: Boolean, mapboxToken: Boolean): String = when {
        light -> servers.styleLight.takeUnless { mapboxToken && it == DEFAULT_STYLE_LIGHT } ?: MAPBOX_STYLE_LIGHT
        else -> servers.styleDark.takeUnless { mapboxToken && it == DEFAULT_STYLE_DARK } ?: MAPBOX_STYLE_DARK
    }

    /** A web address the map or the router can be asked: http or https, with a host. */
    internal fun usable(url: String): Boolean {
        val u = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        return (u.scheme == "https" || u.scheme == "http") && !u.host.isNullOrBlank()
    }

    /** [usable], or a mapbox://styles/… address, loaded with the Mapbox token of Your API keys. */
    internal fun usableStyle(url: String): Boolean =
        usable(url) || url.trim().let { it.startsWith("mapbox://styles/") && it.length > "mapbox://styles/".length }
}

/** The dark map's colour sets: its style's own, its streets in clear or bright greys, in colour, a city at dusk. */
enum class MapColours(val label: Int) {
    ORIGINAL(R.string.map_colours_original),
    CLEAR(R.string.map_colours_clear),
    BRIGHT(R.string.map_colours_bright),
    COLOURFUL(R.string.map_colours_colourful),
    DUSK(R.string.map_colours_dusk)
}

/** Settings → Expert → Map and route servers: the four addresses, and the free defaults back. */
@Composable
internal fun MapServersSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    MapServers.load(context)
    var dark by remember { mutableStateOf(MapServers.current.value.styleDark) }
    var light by remember { mutableStateOf(MapServers.current.value.styleLight) }
    var routing by remember { mutableStateOf(MapServers.current.value.routing) }
    var overpass by remember { mutableStateOf(MapServers.current.value.overpass) }
    fun close() {
        MapServers.save(context, MapServers.Servers(dark, light, routing, overpass))
        onDismiss()
    }
    SettingsSheet(
        title = stringResource(R.string.map_servers_title),
        onDismiss = ::close,
        actions = {
            SheetButton(stringResource(R.string.map_servers_reset), primary = false) {
                val d = MapServers.Servers()
                dark = d.styleDark; light = d.styleLight; routing = d.routing; overpass = d.overpass
            }
            SheetButton(stringResource(R.string.ai_done), onClick = ::close)
        }
    ) {
        Text(stringResource(R.string.map_servers_explanation), color = DashColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
        Label(stringResource(R.string.map_servers_style_dark))
        UrlField(dark, MapServers::usableStyle) { dark = it }
        Label(stringResource(R.string.map_servers_style_light))
        UrlField(light, MapServers::usableStyle) { light = it }
        Label(stringResource(R.string.map_servers_routing))
        UrlField(routing) { routing = it }
        Label(stringResource(R.string.map_servers_overpass))
        Text(stringResource(R.string.map_servers_overpass_detail), color = DashColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
        UrlField(overpass) { overpass = it }
    }
}

@Composable
private fun UrlField(value: String, valid: (String) -> Boolean = MapServers::usable, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        isError = value.isNotBlank() && !valid(value),
        modifier = Modifier.fillMaxWidth(),
        colors = fieldColors()
    )
}
