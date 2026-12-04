package com.openauto.dash

import android.app.NotificationManager
import android.content.Context
import android.widget.Toast
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.BrightnessAuto
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DesktopAccessDisabled
import androidx.compose.material.icons.filled.DoNotDisturbOn
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material.icons.filled.VoiceOverOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Do Not Disturb: by Android's own Do Not Disturb access when the driver gave
 * it, else through the shell; with neither, that access is asked for.
 */
private suspend fun setDoNotDisturb(context: Context, on: Boolean): Boolean {
    val nm = context.getSystemService(NotificationManager::class.java)
    if (nm != null && nm.isNotificationPolicyAccessGranted) {
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        return true
    }
    return try {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            DockShell.shell(context, "cmd notification set_dnd ${if (on) "on" else "off"}")
        } else {
            // Android 9 has no set_dnd: the shell gives Dashwheel the access, then Android's own call does it.
            DockShell.shell(context, "cmd notification allow_dnd ${context.packageName}")
            if (nm == null || !nm.isNotificationPolicyAccessGranted) error("no Do Not Disturb access")
            nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        }
        true
    } catch (e: Exception) {
        Log.w("QuickSwitches", "do not disturb refused: ${e.message}")
        runCatching {
            context.startActivity(
                android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        false
    }
}

private fun doNotDisturbOn(context: Context): Boolean =
    context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter.let {
        it != null && it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

/**
 * Do Not Disturb as the system has it, kept current: read once, the switch went on showing
 * the old state after a change from Android's own shade, a schedule or its other copy
 * (the tile, the bar's panel), and the next tap then set the opposite of what was meant.
 */
@Composable
private fun rememberDoNotDisturb(context: Context): androidx.compose.runtime.MutableState<Boolean> {
    val on = remember { mutableStateOf(doNotDisturbOn(context)) }
    DisposableEffect(Unit) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { on.value = doNotDisturbOn(context) }
        }
        // Android's own broadcast: nothing another app may send.
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                context, receiver, android.content.IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return on
}

private fun mobileDataOn(context: Context): Boolean =
    android.provider.Settings.Global.getInt(context.contentResolver, "mobile_data", 0) == 1

/** The SIM's data as the system says it, kept current while [watch]. */
@Composable
private fun rememberMobileData(context: Context, watch: Boolean): Boolean {
    var on by remember { mutableStateOf(false) }
    DisposableEffect(watch) {
        if (!watch) return@DisposableEffect onDispose { }
        on = mobileDataOn(context)
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { on = mobileDataOn(context) }
        }
        context.contentResolver.registerContentObserver(android.provider.Settings.Global.getUriFor("mobile_data"), false, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return on
}

/** Mobile data through the shell; with none, the system's own mobile network page. */
private suspend fun setMobileData(context: Context, on: Boolean) {
    if (PrivilegedShell.access.value.shell) {
        try {
            DockShell.shell(context, "svc data ${if (on) "enable" else "disable"}")
            return
        } catch (e: Exception) {
            Log.w("QuickSwitches", "mobile data refused: ${e.message}")
        }
    }
    runCatching {
        context.startActivity(Intent(android.provider.Settings.ACTION_DATA_ROAMING_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/** The QF firmware's screen key: the screen goes dark as with the unit's own button. */
internal suspend fun screenOff(context: Context) {
    try {
        DockShell.shell(context, "input keyevent 315")
    } catch (e: Exception) {
        Log.w("QuickSwitches", "screen off refused: ${e.message}")
    }
}

/** The switches the driver picked for the tile that this unit can work, kept current. */
@Composable
private fun rememberShownSwitches(): List<QuickSwitch> {
    val context = LocalContext.current
    // Once per process: the store keeps what it read.
    QuickSwitchStore.load(context)
    val chosen by QuickSwitchStore.chosen.collectAsState()
    val access by PrivilegedShell.access.collectAsState()
    val family by UnitPlatform.family.collectAsState()
    val available = remember(access, family) { QuickSwitchStore.available(context) }
    return remember(chosen, available) { QuickSwitchStore.shown(chosen, available) }
}

/** Wi-Fi and Bluetooth followed only while one of them is shown. */
@Composable
private fun FollowRadios(shown: List<QuickSwitch>) {
    val context = LocalContext.current
    val radios = QuickSwitch.WIFI in shown || QuickSwitch.BLUETOOTH in shown
    DisposableEffect(radios) {
        if (radios) RadioSwitches.start(context)
        onDispose { if (radios) RadioSwitches.stop(context) }
    }
}

/** One switch as it stands now: what to draw and what a tap does. [line] is its state in a word, null where it isn't known. */
internal class QuickSwitchUi(
    val icon: ImageVector, val name: String, val on: Boolean, val line: String?,
    val strength: (@Composable (Modifier) -> Unit)? = null, val onClick: () -> Unit
)

/** The switches the driver picked, from Quiet to Screen off ([QuickSwitch]), for the tile and the bar's quick panel (QuickPanel.kt). */
@Composable
internal fun quickSwitchUis(): List<QuickSwitchUi> {
    val context = LocalContext.current
    val quiet by CarVoice.quietState.collectAsState()
    val scope = rememberCoroutineScope()
    val shown = rememberShownSwitches()
    FollowRadios(shown)
    val wifi by RadioSwitches.wifi.collectAsState()
    val bt by RadioSwitches.bluetooth.collectAsState()
    var look by remember { mutableStateOf(DashThemeStore.loadAppearance(context)) }
    LaunchedEffect(Unit) { DashThemeStore.appearanceAsked.collect { look = it } }
    var dnd by rememberDoNotDisturb(context)
    val reporting by DebugLog.reporting.collectAsState()
    val data = rememberMobileData(context, QuickSwitch.MOBILE_DATA in shown)
    // The signal strengths only for the switches that draw them.
    val signals = QuickSwitch.WIFI in shown || QuickSwitch.MOBILE_DATA in shown
    LaunchedEffect(signals) { if (signals) Radios.start(context) }
    val wifiSignal by Radios.wifi.collectAsState()
    val cellBars by Radios.cellBars.collectAsState()
    // Each state in a word under the name, as the Wi-Fi and Bluetooth tile does: tint alone said nothing.
    val onWord = stringResource(R.string.apps_radio_on)
    val offWord = stringResource(R.string.apps_radio_off)
    val switching = stringResource(R.string.apps_radio_switching)
    fun word(on: Boolean) = if (on) onWord else offWord
    fun radioLine(s: RadioSwitches.State) = when {
        s.busy -> switching
        !s.on -> offWord
        s.detail != null -> s.detail
        else -> onWord
    }
    // Muted is a music volume at zero; where the keys set it (MediaVolume) the level isn't known.
    val audio = remember { MediaVolume.audio(context) }
    // Followed (a receiver and a slow poll) only while Mute is among the switches.
    val volume = if (QuickSwitch.MUTE in shown) rememberMusicVolume(audio).intValue else 1
    val byKeys by MediaVolume.byKeys.collectAsState()
    val muted = !byKeys && volume == 0
    return shown.map { s ->
        when (s) {
                QuickSwitch.QUIET -> QuickSwitchUi(Icons.Filled.VoiceOverOff, stringResource(s.label), on = quiet, line = word(quiet)) {
                    CarVoice.quiet = !quiet
                    if (quiet) HandsFree.say(context, R.string.voice_quiet_off)
                }
                QuickSwitch.MUTE -> QuickSwitchUi(Icons.Filled.VolumeOff, stringResource(s.label), on = muted, line = if (byKeys) null else word(muted)) {
                    MediaVolume.toggleMute(context)
                }
                QuickSwitch.LOOK -> QuickSwitchUi(lookIcon(look), stringResource(s.label), on = look != DashAppearance.AUTO, line = stringResource(look.titleRes)) {
                    val next = DashAppearance.entries[(look.ordinal + 1) % DashAppearance.entries.size]
                    look = next
                    DashThemeStore.askAppearance(context, next)
                }
                QuickSwitch.DND -> QuickSwitchUi(
                    if (dnd) Icons.Filled.DoNotDisturbOn else Icons.Filled.NotificationsActive,
                    stringResource(s.label), on = dnd, line = word(dnd), 
                ) {
                    scope.launch {
                        // From the system's state at the tap, not the one drawn.
                        setDoNotDisturb(context, !doNotDisturbOn(context))
                        delay(500)
                        dnd = doNotDisturbOn(context)
                    }
                }
                QuickSwitch.WIFI -> QuickSwitchUi(if (wifi.on) Icons.Filled.Wifi else Icons.Filled.WifiOff, stringResource(s.label), on = wifi.on, line = radioLine(wifi),
                    strength = if (wifi.on && wifiSignal.connected) { m -> WifiStrength(wifiLit(wifiSignal.bars), DashColors.Accent, m) } else null) {
                    RadioSwitches.toggleWifi(context)
                }
                QuickSwitch.BLUETOOTH -> QuickSwitchUi(if (bt.on) Icons.Filled.Bluetooth else Icons.Filled.BluetoothDisabled, stringResource(s.label), on = bt.on, line = radioLine(bt)) {
                    RadioSwitches.toggleBluetooth(context)
                }
                QuickSwitch.MOBILE_DATA -> QuickSwitchUi(dataIcon(data), stringResource(s.label), on = data, line = word(data),
                    strength = if (data && cellBars != null) { m -> CellStrength(cellBars ?: 0, DashColors.Accent, m) } else null) {
                    scope.launch { setMobileData(context, !data) }
                }
                // One tap and the screen is dark: there is no state to show under it.
                QuickSwitch.SCREEN_OFF -> QuickSwitchUi(Icons.Filled.DesktopAccessDisabled, stringResource(s.label), on = false, line = null) {
                    scope.launch { screenOff(context) }
                }
                QuickSwitch.REPORT -> QuickSwitchUi(Icons.Filled.BugReport, stringResource(s.label), on = reporting, line = null) {
                    scope.launch { reportProblem(context) }
                }
        }
    }
}

/** The tile: the picked switches in a row, one tap each. */
@Composable
internal fun QuickSwitchesCard(modifier: Modifier = Modifier) {
    val switches = quickSwitchUis()
    Card(modifier = modifier) {
        Row(modifier = Modifier.fillMaxSize().padding(DashSpace.Md), horizontalArrangement = Arrangement.spacedBy(DashSpace.Sm)) {
            for (u in switches) Switch(u.icon, u.name, on = u.on, line = u.line, modifier = Modifier.weight(1f).fillMaxHeight(), strength = u.strength, onClick = u.onClick)
        }
    }
}

private fun lookIcon(look: DashAppearance): ImageVector = when (look) {
    DashAppearance.AUTO -> Icons.Filled.BrightnessAuto
    DashAppearance.DARK -> Icons.Filled.DarkMode
    DashAppearance.LIGHT -> Icons.Filled.LightMode
}

/** The driver's problem report ([DebugLog.reportProblem]), said done with where it went. */
private suspend fun reportProblem(context: Context) {
    // Already under way: lit on the button, its own toast still to come.
    if (DebugLog.reporting.value) return
    val name = DebugLog.reportProblem(context) {
        Toast.makeText(context, R.string.widgets_switch_report_listening, Toast.LENGTH_LONG).show()
    }
    val text = if (name != null) context.getString(R.string.settings_log_saved, name) else context.getString(R.string.settings_log_save_failed)
    Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}

private fun dataIcon(on: Boolean): ImageVector = if (on) Icons.Filled.SignalCellularAlt else Icons.Filled.SignalCellularOff

/** One switch: icon, name and, under it, its state in a word ([line], or nothing where the state isn't known). */
@Composable
private fun Switch(
    icon: ImageVector, name: String, on: Boolean, line: String?, modifier: Modifier,
    strength: (@Composable (Modifier) -> Unit)? = null, onClick: () -> Unit
) {
    val tap = rememberTapFeedback()
    Box(
        modifier = modifier.clip(DashShape.Medium)
            .background(if (on) DashColors.Accent.copy(alpha = 0.22f) else DashColors.CardHi)
            .clickable(role = Role.Button, onClickLabel = name) { tap(); onClick() }
            .padding(DashSpace.Xs),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // The signal, as a phone shows it, in place of the icon when there is one.
            if (strength != null) strength(Modifier.size(28.dp))
            else Icon(icon, contentDescription = null, tint = if (on) DashColors.Accent else DashColors.TextPrimary, modifier = Modifier.size(28.dp))
            Spacer(Modifier.height(4.dp))
            Text(name, color = DashColors.TextPrimary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line != null) {
                Text(line, color = if (on) DashColors.AccentInk else DashColors.TextSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * The order the small face keeps its few buttons in (designs draw two or
 * three): the radios before the look and Do Not Disturb, as it always drew.
 */
private val FACE_ORDER = listOf(
    QuickSwitch.QUIET, QuickSwitch.MUTE, QuickSwitch.WIFI, QuickSwitch.BLUETOOTH, QuickSwitch.MOBILE_DATA, QuickSwitch.SCREEN_OFF, QuickSwitch.DND, QuickSwitch.LOOK, QuickSwitch.REPORT
)

@Composable
internal fun quickSwitchesFace(): WidgetFace {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shown = rememberShownSwitches()
    FollowRadios(shown)
    val wifi by RadioSwitches.wifi.collectAsState()
    val bt by RadioSwitches.bluetooth.collectAsState()
    val data = rememberMobileData(context, QuickSwitch.MOBILE_DATA in shown)
    var look by remember { mutableStateOf(DashThemeStore.loadAppearance(context)) }
    LaunchedEffect(Unit) { DashThemeStore.appearanceAsked.collect { look = it } }
    var dnd by rememberDoNotDisturb(context)
    val reporting by DebugLog.reporting.collectAsState()
    // Each radio's state in a word, as the tile itself says it: a tinted button alone said nothing.
    val onWord = stringResource(R.string.apps_radio_on)
    val offWord = stringResource(R.string.apps_radio_off)
    fun word(on: Boolean) = if (on) onWord else offWord
    val name = QuickSwitch.entries.associateWith { stringResource(it.label) }
    val radios = buildList {
        if (QuickSwitch.WIFI in shown) add(Triple(name.getValue(QuickSwitch.WIFI), wifi.on, wifi.detail))
        if (QuickSwitch.BLUETOOTH in shown) add(Triple(name.getValue(QuickSwitch.BLUETOOTH), bt.on, null))
        if (QuickSwitch.MOBILE_DATA in shown) add(Triple(name.getValue(QuickSwitch.MOBILE_DATA), data, null))
    }
    val actions = FACE_ORDER.filter { it in shown }.map { s ->
        val label = name.getValue(s)
        when (s) {
            QuickSwitch.QUIET -> FaceAction(Icons.Filled.VoiceOverOff, label, onClick = { CarVoice.quiet = !CarVoice.quiet }, primary = CarVoice.quiet)
            QuickSwitch.MUTE -> FaceAction(Icons.Filled.VolumeOff, label, onClick = { MediaVolume.toggleMute(context) })
            QuickSwitch.WIFI -> FaceAction(if (wifi.on) Icons.Filled.Wifi else Icons.Filled.WifiOff, label, onClick = { RadioSwitches.toggleWifi(context) }, primary = wifi.on)
            QuickSwitch.BLUETOOTH -> FaceAction(if (bt.on) Icons.Filled.Bluetooth else Icons.Filled.BluetoothDisabled, label, onClick = { RadioSwitches.toggleBluetooth(context) }, primary = bt.on)
            QuickSwitch.MOBILE_DATA -> FaceAction(dataIcon(data), label, onClick = { scope.launch { setMobileData(context, !data) } }, primary = data)
            QuickSwitch.SCREEN_OFF -> FaceAction(Icons.Filled.DesktopAccessDisabled, label, onClick = { scope.launch { screenOff(context) } })
            QuickSwitch.REPORT -> FaceAction(Icons.Filled.BugReport, label, onClick = { scope.launch { reportProblem(context) } }, primary = reporting)
            QuickSwitch.DND -> FaceAction(
                if (dnd) Icons.Filled.DoNotDisturbOn else Icons.Filled.NotificationsActive, label,
                onClick = {
                    scope.launch {
                        setDoNotDisturb(context, !doNotDisturbOn(context))
                        delay(500)
                        dnd = doNotDisturbOn(context)
                    }
                },
                primary = dnd
            )
            QuickSwitch.LOOK -> FaceAction(
                lookIcon(look), label,
                onClick = {
                    val next = DashAppearance.entries[(look.ordinal + 1) % DashAppearance.entries.size]
                    look = next
                    DashThemeStore.askAppearance(context, next)
                },
                primary = look != DashAppearance.AUTO
            )
        }
    }
    return WidgetFace(
        icon = Icons.Filled.BrightnessAuto,
        title = BuiltinKind.QUICK_SWITCHES.label,
        value = "",
        caption = radios.joinToString(" · ") { (n, on, _) -> "$n ${word(on)}" },
        stats = radios.map { (n, on, detail) -> FaceStat(n, if (on) detail ?: onWord else offWord) },
        actions = actions
    )
}
