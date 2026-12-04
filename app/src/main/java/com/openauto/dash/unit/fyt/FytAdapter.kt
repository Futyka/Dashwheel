package com.openauto.dash.unit.fyt

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.openauto.dash.BuildConfig
import com.openauto.dash.CameraControl
import com.openauto.dash.link.CallState
import com.openauto.dash.Cap
import com.openauto.dash.CapClaim
import com.openauto.dash.DockShell
import com.openauto.dash.IgnitionEvent
import com.openauto.dash.IgnitionSource
import com.openauto.dash.KeySource
import com.openauto.dash.LauncherTakeover
import com.openauto.dash.MediaBridge
import com.openauto.dash.Need
import com.openauto.dash.PhoneBridge
import com.openauto.dash.PhoneCall
import com.openauto.dash.PopupTakeover
import com.openauto.dash.R
import com.openauto.dash.Radar
import com.openauto.dash.SignalCatalogue
import com.openauto.dash.SleepSurvival
import com.openauto.dash.SysProps
import com.openauto.dash.UnitAdapter
import com.openauto.dash.UnitCaps
import com.openauto.dash.UnitKeyPress
import com.openauto.dash.UnitPlatform
import com.openauto.dash.VehicleBusSource
import com.openauto.dash.CarProfileStore
import com.openauto.dash.unitBusOutsideTemp
import com.openauto.dash.unitBusRpm
import com.openauto.dash.unitBusSpeed
import com.openauto.dash.unitBusVolts
import com.openauto.dash.vehicle.K
import com.openauto.dash.vehicle.Publisher
import com.openauto.dash.VolumeControl
import com.openauto.unitproto.UnitFamily
import com.openauto.unitproto.fyt.FytBt
import com.openauto.unitproto.fyt.FytCanbus
import com.openauto.unitproto.fyt.FytFrames
import com.openauto.unitproto.fyt.FytKey
import com.openauto.unitproto.fyt.FytMain
import com.openauto.unitproto.fyt.FytModules
import com.openauto.unitproto.fyt.FytProtocol
import com.openauto.unitproto.fyt.FytSound
import com.openauto.unitproto.fyt.FytVw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/*
 * The FYT / SYU firmware (Joying, Atoto, Mekede, Junsun, Teyes...; UIS7862,
 * UIS8581a, SC9853i): everything goes through its toolkit service
 * ([FytToolkit]). The car's data is module CANBUS (speed, revs and whatever
 * the car's CAN decoder sends under its own codes), the wheel keys module
 * MAIN once the unit is told to hand them over, and the Bluetooth phone module
 * BT. The ignition comes as broadcasts. Worked out by the community from
 * decompiled firmware, not by the maker: what is unconfirmed is said so.
 */
internal class FytAdapter(context: Context) : UnitAdapter {
    private val app = context.applicationContext
    private val toolkit = FytToolkit(app)
    private val hasServer = UnitPlatform.hasPackage(app, FytProtocol.PACKAGE)

    override val family = UnitFamily.FYT

    override val ignition: IgnitionSource = FytIgnition
    override val bus: VehicleBusSource? = if (hasServer) FytCanbusSource(toolkit) else null
    override val keys: KeySource? = if (hasServer) FytKeys(app, toolkit) else null
    override val phone: PhoneBridge? = if (hasServer) FytPhone(toolkit) else null
    override val media: MediaBridge? = null
    override val volume: VolumeControl? = null
    override val launcher: LauncherTakeover? = null
    override val popups: PopupTakeover? = null
    override val survival: SleepSurvival? = null
    override val camera: CameraControl? = null

    override val caps: UnitCaps = UnitCaps(
        buildList {
            add(CapClaim(Cap.IGNITION))
            if (hasServer) {
                add(CapClaim(Cap.VEHICLE_BUS))
                add(CapClaim(Cap.SPEED_RPM))
                add(CapClaim(Cap.RADAR))
                add(CapClaim(Cap.HEADLIGHTS))
                add(CapClaim(Cap.UNIT_KEYS, Need.SHELL, R.string.unit_fyt_keys_note))
                add(CapClaim(Cap.PHONE_BRIDGE))
            }
        }
    )

    override val catalogue = SignalCatalogue(
        broadcasts = setOf(FytProtocol.ACTION_ACC_ON, FytProtocol.ACTION_ACC_OFF, FytProtocol.ACTION_EXTERNAL_COMMAND),
        propPrefixes = setOf("ro.fyt.", "sys.fyt.", "ro.build.fyt", FytProtocol.PROP_CARLINK_TYPE)
    )

    override val vendorPackages: Set<String> = FytProtocol.PACKAGES
}

/** ACC on and off as the firmware broadcasts them; nothing to read in between. */
internal object FytIgnition : IgnitionSource {
    /** When ACC last came on (uptime), for what the firmware does by itself right after it. */
    @Volatile var onAt = 0L
        private set

    override fun read(): Boolean? = null
    override val actions: Set<String> = setOf(FytProtocol.ACTION_ACC_ON, FytProtocol.ACTION_ACC_OFF)
    override fun decode(intent: Intent): IgnitionEvent? = when (intent.action) {
        FytProtocol.ACTION_ACC_ON -> { onAt = SystemClock.elapsedRealtime(); IgnitionEvent.ON }
        FytProtocol.ACTION_ACC_OFF -> IgnitionEvent.OFF
        else -> null
    }
}

/**
 * Module CANBUS: the generic codes every FYT unit has ([FytCanbus.GENERIC])
 * plus the per-car codes the driver taught with the Signal Finder
 * ([watch]); while the finder's sniffer is open, the whole range ([sniff]),
 * so the finder can see which code moved with a door. Every update is
 * handed to the finder as raw values; speed and revs go to the dashboard.
 * The codes a VW's decoder was seen to send ([FytVw]) are listened to on
 * every car, and decoded only on one set up as a VW.
 */
internal class FytCanbusSource(private val toolkit: FytToolkit) : VehicleBusSource {
    private val _listening = MutableStateFlow(false)
    override val listening: StateFlow<Boolean> = _listening

    /**
     * The module calls back on every change of a code it was asked for, and the generic codes (speed, revs, the
     * decoder id) move whenever the car does: half a minute of nothing is a car that is off or a module that is gone.
     * What speed and revs it put would have aged out after 10 s anyway.
     */
    override val silenceMs: Long = 30_000L

    private var out: Publisher? = null
    private var raw: ((String, String) -> Unit)? = null
    private var module: FytToolkit.FytModule? = null
    private var mainModule: FytToolkit.FytModule? = null
    private val watched = LinkedHashSet<Int>()
    private val registered = HashSet<Int>()
    private val mainWatched = LinkedHashSet<Int>()
    private val mainRegistered = HashSet<Int>()
    private var sniffing = false
    @Volatile private var canbusId: Int? = null

    private val callback by lazy { FytToolkit.FytCallback(toolkit.feed, ::onUpdate) }
    private val mainCallback by lazy { FytToolkit.FytCallback(toolkit.feed, ::onMainUpdate) }

    /** Lights on seen once: the input is wired, so its "off" is believed too (an unwired one says 0 for ever). */
    private var illWired = false
    private var front: List<Int?> = emptyList()
    private var rear: List<Int?> = emptyList()
    private var radarAt = 0L

    override fun start(context: Context, publisher: Publisher, raw: (String, String) -> Unit) {
        if (out != null) return
        out = publisher
        this.raw = raw
        toolkit.onConnection { up -> if (up) subscribe() else dropped() }
        toolkit.connect()
    }

    override fun stop() = Unit

    // On the feed thread.
    private fun subscribe() {
        val m = toolkit.module(FytModules.CANBUS) ?: run { Log.w(TAG, "no CANBUS module"); return }
        module = m
        registered.clear()
        register(m, FytCanbus.GENERIC.toList() + FytVw.CODES.toList() + watched + if (sniffing) FytCanbus.SNIFF_RANGE.toList() else emptyList())
        mainRegistered.clear()
        mainModule = toolkit.module(FytModules.MAIN)?.also {
            registerMain(it, listOf(FytMain.U_ILL) + mainWatched + if (sniffing) FytMain.SNIFF_RANGE.toList() else emptyList())
        }
        _listening.value = true
    }

    private fun dropped() {
        module = null
        mainModule = null
        registered.clear()
        mainRegistered.clear()
        _listening.value = false
    }

    private fun register(m: FytToolkit.FytModule, codes: Collection<Int>) {
        for (code in codes) if (registered.add(code)) m.register(callback, code)
    }

    private fun registerMain(m: FytToolkit.FytModule, codes: Collection<Int>) {
        for (code in codes) if (mainRegistered.add(code)) m.register(mainCallback, code)
    }

    /**
     * The finder's learned keys: the CANBUS and MAIN codes among them are followed for good. MAIN because some
     * CAN decoders (Hiworld's Ford Focus, issue 181) say reverse there ("fyt:0:12#0") and nothing in CANBUS.
     */
    override fun watch(keys: Set<String>) {
        val parsed = keys.mapNotNull { FytKey.parse(it) }
        val codes = parsed.filter { it.module == FytModules.CANBUS }.map { it.code }
        val mainCodes = parsed.filter { it.module == FytModules.MAIN }.map { it.code }
        toolkit.feed.post {
            val new = codes.filter { watched.add(it) }
            module?.let { register(it, new) }
            val newMain = mainCodes.filter { mainWatched.add(it) }
            mainModule?.let { registerMain(it, newMain) }
        }
    }

    /** The sniffer is open: every code of each module's range is listened to, so what the car sends shows up. */
    override fun sniff(on: Boolean) {
        toolkit.feed.post {
            if (sniffing == on) return@post
            sniffing = on
            mainModule?.let { mm ->
                if (on) registerMain(mm, FytMain.SNIFF_RANGE.toList())
                else for (code in FytMain.SNIFF_RANGE) if (code != FytMain.U_ILL && code !in mainWatched) {
                    if (mainRegistered.remove(code)) mm.unregister(mainCallback, code)
                }
            }
            val m = module ?: return@post
            if (on) register(m, FytCanbus.SNIFF_RANGE.toList())
            else for (code in FytCanbus.SNIFF_RANGE) if (code !in watched && code !in FytCanbus.GENERIC && code !in FytVw.CODES) {
                if (registered.remove(code)) m.unregister(callback, code)
            }
        }
    }

    private fun onUpdate(code: Int, ints: IntArray?, flts: FloatArray?, strs: Array<String?>?) {
        val o = out ?: return
        val r = raw ?: return
        UnitPlatform.markUsed(Cap.VEHICLE_BUS)
        for ((k, v) in FytKey.values(FytModules.CANBUS, code, ints, flts, strs)) r(k, v)
        when (code) {
            FytCanbus.U_CANBUS_ID -> ints?.firstOrNull()?.let { id ->
                if (canbusId != id) {
                    canbusId = id
                    Log.i(TAG, "CAN decoder 0x${Integer.toHexString(id)}: box ${FytCanbus.decoderOf(id)}, car ${FytCanbus.carOf(id)}")
                }
            }
            FytCanbus.U_CUR_SPEED -> unitBusSpeed(o, FytCanbus.speedKmh(ints))
            FytCanbus.U_ENGINE_SPEED -> unitBusRpm(o, FytCanbus.rpm(ints))
            FytFrames.U_FRAMES -> onFrame(o, ints)
            else -> if (code in FytVw.CODES && FytVw.isVw(CarProfileStore.current.make)) onVw(o, code, ints)
        }
    }

    /**
     * A decoder frame of 1019: the parking sensors when it is a radar frame.
     * They are only sent while something is in range, so the sensors go back
     * to clear when the other frames (the clock, about every second) come
     * alone for a while.
     */
    private fun onFrame(o: Publisher, ints: IntArray?) {
        val now = SystemClock.elapsedRealtime()
        val levels = FytFrames.radarLevels(ints)
        if (levels == null) {
            if (radarAt != 0L && now - radarAt > RADAR_QUIET_MS) {
                radarAt = 0L
                front = front.map { l -> l?.let { 0 } }
                rear = rear.map { l -> l?.let { 0 } }
                o.put(K.RADAR, Radar(front, rear, emptyList(), emptyList()))
            }
            return
        }
        if (FytFrames.frameId(ints) == FytFrames.FRAME_REAR_RADAR) rear = levels else front = levels
        radarAt = now
        UnitPlatform.markUsed(Cap.RADAR)
        o.put(K.RADAR, Radar(front, rear, emptyList(), emptyList()))
    }

    private fun onMainUpdate(code: Int, ints: IntArray?, flts: FloatArray?, strs: Array<String?>?) {
        val o = out ?: return
        raw?.let { r -> for ((k, v) in FytKey.values(FytModules.MAIN, code, ints, flts, strs)) r(k, v) }
        if (code != FytMain.U_ILL) return
        val on = when (ints?.firstOrNull()) { 1 -> true; 0 -> false; else -> return }
        if (on && !illWired) { illWired = true; Log.i(TAG, "the lights input is wired: headlights from it") }
        if (!illWired) return
        UnitPlatform.markUsed(Cap.HEADLIGHTS)
        o.put(K.HEADLIGHTS, on)
    }

    private fun onVw(o: Publisher, code: Int, ints: IntArray?) {
        when (code) {
            FytVw.U_HANDBRAKE -> o.put(K.HANDBRAKE, FytVw.handbrake(ints))
            FytVw.U_VOLTS -> FytVw.volts(ints)?.let { unitBusVolts(o, it) }
            FytVw.U_ODOMETER -> o.put(K.ODOMETER, FytVw.odometerKm(ints))
            FytVw.U_SPEED -> unitBusSpeed(o, FytVw.speedKmh(ints))
            FytVw.U_ENGINE_SPEED -> unitBusRpm(o, FytVw.rpm(ints))
            FytVw.U_OUTSIDE_TEMP -> unitBusOutsideTemp(o, FytVw.outsideTemp(ints))
        }
    }

    companion object {
        private const val TAG = "FytCanbus"
        private const val RADAR_QUIET_MS = 1_500L
    }
}

/**
 * The wheel and panel keys through module MAIN, which the firmware only
 * hands to the app that took them (`sys.carlink.type` set to 2, as the
 * CarPlay app does). Opt-in, since the firmware's own apps lose those keys
 * meanwhile: Settings → Head unit or the wheel map ([setTaking], at once),
 * or the debug property on the emulator. The previous value is put back
 * when the keys are let go.
 */
internal class FytKeys(private val app: Context, private val toolkit: FytToolkit) : KeySource {
    override val vendor = "fyt"

    private val _listening = MutableStateFlow(false)
    override val listening: StateFlow<Boolean> = _listening

    private val _taking = MutableStateFlow(enabled(app))
    /** Whether the driver chose to take the keys ([setTaking]); [listening] once the firmware handed them over. */
    val taking: StateFlow<Boolean> = _taking

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var onKey: ((UnitKeyPress) -> Unit)? = null
    private var module: FytToolkit.FytModule? = null
    private var sound: FytToolkit.FytModule? = null
    private var lastMute: Int? = null
    private var volumeAt = 0L
    private var registeredAt = 0L
    /** Written by the take-over coroutine (IO), read by [release] on the feed thread. */
    @Volatile private var previousType: String? = null
    @Volatile private var takeJob: Job? = null
    /** When the last take gave up (uptime): a unit with no shell isn't asked again every few seconds. */
    @Volatile private var failedAt = 0L

    private val callback by lazy {
        FytToolkit.FytCallback(toolkit.feed) { code, ints, _, _ ->
            if (code != FytMain.U_KEY) return@FytCallback
            // Registering with the current value replays the last key pressed: not a press.
            if (SystemClock.elapsedRealtime() - registeredAt < REPLAY_MS) return@FytCallback
            val key = ints?.firstOrNull() ?: return@FytCallback
            UnitPlatform.markUsed(Cap.UNIT_KEYS)
            // The firmware gives CarPlay the same press: acted on here too, it fired twice (#152).
            if (carPlay()) { Log.d(TAG, "unit key $key left to CarPlay"); return@FytCallback }
            Log.d(TAG, "unit key $key")
            onKey?.invoke(UnitKeyPress(key, down = true))
        }
    }

    /**
     * Mute as the firmware set it: it keeps the wheel's mute key to itself,
     * so its going on and off is handed on as a made-up key the map can bind
     * (pause the podcast). The first value is the current one, not a press.
     */
    private val soundCallback by lazy {
        FytToolkit.FytCallback(toolkit.feed) { code, ints, _, _ ->
            val at = SystemClock.elapsedRealtime()
            if (code == FytSound.U_VOLUME) { volumeAt = at; return@FytCallback }
            if (code != FytSound.U_MUTE) return@FytCallback
            val now = ints?.firstOrNull() ?: return@FytCallback
            val before = lastMute
            lastMute = now
            if (before == null || before == now) return@FytCallback
            if (now == 0 && !FytSound.unmuteIsAPress(at - volumeAt, at - FytIgnition.onAt)) return@FytCallback
            onKey?.invoke(UnitKeyPress(if (now == 1) FytSound.KEY_MUTED else FytSound.KEY_UNMUTED, down = true))
        }
    }

    /** Binds the toolkit whatever the driver chose, so the keys can be taken the moment they are asked for ([setTaking]). */
    override fun start(context: Context, onKey: (UnitKeyPress) -> Unit) {
        if (this.onKey != null) return
        this.onKey = onKey
        toolkit.onConnection { up ->
            if (up) {
                lastMute = null
                sound = toolkit.module(FytModules.SOUND)?.also { it.register(soundCallback, FytSound.U_MUTE); it.register(soundCallback, FytSound.U_VOLUME, withValue = false) }
                if (_taking.value) subscribe()
            } else {
                module = null
                sound = null
                _listening.value = false
            }
        }
        toolkit.connect()
        watchJob?.cancel()
        watchJob = watch()
    }

    /** The watcher: it waits on the driver's choice, so it is ended by hand, not by its loop coming round. */
    private var watchJob: kotlinx.coroutines.Job? = null

    override fun stop() {
        onKey = null
        watchJob?.cancel()
        watchJob = null
        toolkit.feed.post { release() }
    }

    /**
     * The driver's choice, kept and acted on at once: the keys are taken from
     * the firmware, or given back to it, without a restart. Nothing happens
     * before [start], which then follows the choice.
     */
    fun setTaking(on: Boolean) {
        setEnabled(app, on)
        if (_taking.value == on) return
        _taking.value = on
        if (onKey == null) return
        toolkit.feed.post { if (on) subscribe() else release() }
    }

    // On the feed thread.
    private fun release() {
        module?.unregister(callback, FytMain.U_KEY)
        module = null
        _listening.value = false
        previousType?.let { back ->
            previousType = null
            scope.launch { runCatching { DockShell.shell(app, "setprop ${FytProtocol.PROP_CARLINK_TYPE} $back") } }
        }
    }

    // On the feed thread.
    private fun subscribe() {
        if (module != null) return
        val m = toolkit.module(FytModules.MAIN) ?: run { Log.w(TAG, "no MAIN module: no unit keys"); return }
        module = m
        registeredAt = SystemClock.elapsedRealtime()
        if (!m.register(callback, FytMain.U_KEY)) { module = null; Log.w(TAG, "MAIN module refused the key registration: no unit keys"); return }
        take()
    }

    private fun carPlay(): Boolean =
        FytProtocol.carPlayRunning(SysProps.get(FytProtocol.PROP_CARLINK_TYPE), SysProps.get(FytProtocol.PROP_CARPLAY_MEDIA))

    /** Sets `sys.carlink.type` to ours, a few tries; one at a time. Not over CarPlay: [watch] takes them once it ends. */
    private fun take() {
        if (takeJob?.isActive == true) return
        takeJob = scope.launch {
            if (carPlay()) return@launch
            val was = SysProps.get(FytProtocol.PROP_CARLINK_TYPE).orEmpty()
            if (was == FytProtocol.CARLINK_TAKE_KEYS) {
                // Taken by the process before this one (sys.* outlives it): what was there then is not known, the firmware's 0 is given back.
                if (previousType == null) previousType = "0"
                _listening.value = true
                Log.i(TAG, "the unit's keys were already ours")
                return@launch
            }
            // sys.* is gone after every reboot, and the root shell may not be up yet at boot: a few tries.
            repeat(TAKE_TRIES) { attempt ->
                val out = runCatching { DockShell.shell(app, "setprop ${FytProtocol.PROP_CARLINK_TYPE} ${FytProtocol.CARLINK_TAKE_KEYS}") }
                    .getOrElse { "shell failed: ${it.message}" }
                val ok = SysProps.get(FytProtocol.PROP_CARLINK_TYPE) == FytProtocol.CARLINK_TAKE_KEYS
                // Turned off while the shell was busy: [release] has already run with nothing to put back, so it is done here.
                if (!_taking.value) {
                    if (ok) runCatching { DockShell.shell(app, "setprop ${FytProtocol.PROP_CARLINK_TYPE} ${(previousType ?: was).ifEmpty { "0" }}") }
                    previousType = null
                    return@launch
                }
                if (ok) {
                    // Taken back from another app: the value to put back is still the one from before the first take.
                    if (previousType == null) previousType = was.ifEmpty { "0" }
                    _listening.value = true
                    Log.i(TAG, "took the unit's keys (${FytProtocol.PROP_CARLINK_TYPE} was \"$was\")")
                    return@launch
                }
                Log.w(TAG, "could not take the unit's keys (try ${attempt + 1}): ${out.trim().ifEmpty { "no answer" }}")
                delay(TAKE_RETRY_MS)
            }
            failedAt = SystemClock.elapsedRealtime()
            _listening.value = false
        }
    }

    /**
     * The firmware's phone-link app sets `sys.carlink.type` back (0 when it
     * opens, closes or a session ends, 1 for CarPlay), and a take at boot can
     * miss the toolkit (#152): while the driver wants the keys, they are looked
     * at every [WATCH_MS] and taken again. CarPlay keeps them while it runs:
     * written over, the two apps undid each other all session long.
     */
    private fun watch() = scope.launch {
        while (onKey != null) {
            // Not wanted (the usual case): nothing to look at each second, the next look waits for the driver's choice.
            _taking.first { it }
            delay(WATCH_MS)
            if (!_taking.value || takeJob?.isActive == true) continue
            if (failedAt != 0L && SystemClock.elapsedRealtime() - failedAt < FAILED_WAIT_MS) continue
            if (module == null) {
                if (toolkit.connected.value) toolkit.feed.post { if (_taking.value) subscribe() }
                continue
            }
            if (carPlay()) {
                if (_listening.value) { _listening.value = false; Log.i(TAG, "CarPlay is running: the unit's keys are left to it") }
                continue
            }
            val now = SysProps.get(FytProtocol.PROP_CARLINK_TYPE).orEmpty()
            if (now == FytProtocol.CARLINK_TAKE_KEYS) {
                // Ours again after CarPlay played over our own value.
                _listening.value = true
                continue
            }
            Log.w(TAG, "lost the unit's keys (${FytProtocol.PROP_CARLINK_TYPE} is now \"$now\"); taking them back")
            _listening.value = false
            toolkit.feed.post { if (_taking.value && module != null) take() }
        }
    }

    /** Through module MAIN, which runs the key as a wheel key and so on to CarPlay; it comes back as a key left to CarPlay. */
    override fun sendMediaKey(keyCode: Int): Boolean {
        if (keyCode !in FytProtocol.CARLINK_MEDIA_KEYS || !toolkit.connected.value || !carPlay()) return false
        // The binder call waits for the firmware: not on the caller's (main) thread.
        toolkit.feed.post {
            val sent = toolkit.module(FytModules.MAIN)?.cmd(FytMain.U_KEY, intArrayOf(keyCode)) == true
            Log.d(TAG, "media key $keyCode to CarPlay${if (sent) "" else ": not taken"}")
        }
        return true
    }

    override fun nameRes(code: Int): Int? = when (code) {
        FytMain.KEY_VOICE -> R.string.wheel_unit_voice
        FytSound.KEY_MUTED -> R.string.wheel_unit_muted
        FytSound.KEY_UNMUTED -> R.string.wheel_unit_unmuted
        else -> null
    }

    companion object {
        private const val TAG = "FytKeys"
        private const val PREFS = "unit_fyt"
        private const val KEY_TAKE = "take_keys"
        /** In debug builds the emulator harness turns the keys on with `setprop persist.dashwheel.fytkeys 1`. */
        private const val DEBUG_PROP = "persist.dashwheel.fytkeys"
        private const val REPLAY_MS = 800L
        private const val TAKE_TRIES = 4
        private const val TAKE_RETRY_MS = 10_000L
        /** A 0 hands the keys back to the firmware (voice opens its assistant) until the next look. */
        private const val WATCH_MS = 1_000L
        private const val FAILED_WAIT_MS = 120_000L

        fun enabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_TAKE, false) ||
                (BuildConfig.DEBUG && SysProps.get(DEBUG_PROP) == "1")

        fun setEnabled(context: Context, on: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_TAKE, on).apply()
        }
    }
}

/**
 * Calls on the unit's Bluetooth through module BT. Its state code 4 is a
 * ringing call and 2 the idle, connected phone (fyt-dialer); the codes in
 * between are unconfirmed, so a call is taken as answered when the state
 * leaves "ringing" for anything but "idle".
 */
internal class FytPhone(private val toolkit: FytToolkit) : PhoneBridge {
    private val _call = MutableStateFlow<PhoneCall?>(null)
    override val call: StateFlow<PhoneCall?> = _call

    /** Written on the feed thread, looked at by [dial] on the caller's. */
    @Volatile private var module: FytToolkit.FytModule? = null
    @Volatile private var phoneName: String? = null
    private var started = false

    private val callback by lazy { FytToolkit.FytCallback(toolkit.feed, ::onUpdate) }

    override fun start(context: Context) {
        if (started) return
        started = true
        toolkit.onConnection { up -> if (up) subscribe() else module = null }
        toolkit.connect()
    }

    private fun subscribe() {
        val m = toolkit.module(FytModules.BT) ?: run { Log.w(TAG, "no BT module"); return }
        module = m
        m.register(callback, FytBt.U_PHONE_NAME)
        m.register(callback, FytBt.U_PHONE_STATE)
    }

    private fun onUpdate(code: Int, ints: IntArray?, flts: FloatArray?, strs: Array<String?>?) {
        when (code) {
            FytBt.U_PHONE_NAME -> phoneName = strs?.lastOrNull { !it.isNullOrBlank() }
            FytBt.U_PHONE_STATE -> onState(ints?.firstOrNull() ?: return)
        }
    }

    private fun onState(state: Int) {
        val before = _call.value
        val now = SystemClock.elapsedRealtime()
        _call.value = when {
            state == FytBt.STATE_RINGING -> {
                UnitPlatform.markUsed(Cap.PHONE_BRIDGE)
                PhoneCall(CallState.Phase.RINGING, number = null, name = phoneName, photo = null, answeredAt = now, canControl = true, viaHeadUnit = true)
            }
            state == FytBt.STATE_CONNECTED || state < FytBt.STATE_CONNECTED -> null
            before != null -> if (before.phase == CallState.Phase.ACTIVE) before else before.copy(phase = CallState.Phase.ACTIVE, answeredAt = now)
            else -> null
        }
        Log.d(TAG, "phone state $state")
    }

    // Tapped on the main thread: the binder call waits for the firmware, so it is made on the feed thread.
    override fun accept() { toolkit.feed.post { module?.cmd(FytBt.C_PICKUP) } }
    override fun decline() { toolkit.feed.post { module?.cmd(FytBt.C_HANG) } }
    override fun hangUp() { toolkit.feed.post { module?.cmd(FytBt.C_HANG) } }

    /** The number as strs[0] of [FytBt.C_DIAL], the way fyt-dialer places a call. */
    override fun dial(number: String): Boolean {
        val m = module ?: return false
        // Tapped on the main thread, like the three above: the binder call is made on the feed thread.
        toolkit.feed.post { if (m.cmd(FytBt.C_DIAL, strs = arrayOf<String?>(number))) UnitPlatform.markUsed(Cap.PHONE_BRIDGE) }
        return true
    }

    companion object {
        private const val TAG = "FytPhone"
    }
}
