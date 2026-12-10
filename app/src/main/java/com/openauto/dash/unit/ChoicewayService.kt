package com.openauto.dash.unit

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Read-only vendor Android gateway for Choiceway GT6.
 * Reference: https://github.com/armeehn/device-reveng/blob/main/AIDL_ORDINALS.md
 * The vendor owns the UART. Never issue raw MCU or CAN commands.
 * Binder transactions are experimental until checked on physical devices.
 */
internal object ChoicewayService {
    private const val TAG = "ChoicewayService"
    private const val PACKAGE = "com.szchoiceway.eventcenter"
    private const val SERVICE = "$PACKAGE.EventService"
    private const val DESCRIPTOR = "$PACKAGE.IEventService"
    private const val MCU_VERSION = 32
    private const val CAN_VERSION = 105
    private const val MAIN_VOLUME = 103
    private const val MUTE = 104
    private const val RADIO_FREQ = 12
    private const val MODE = 46
    private const val PLAYING = 65

    data class Diagnostics(
        val state: String = "IDLE",
        val mcu: String? = null,
        val can: String? = null,
        val volume: Int? = null,
        val muted: Boolean? = null,
        val radio: Int? = null,
        val mode: Int? = null,
        val playing: Boolean? = null,
        val replies: Long = 0,
        val broadcasts: Long = 0
    ) {
        // Technical diagnostic identifiers, not translated user-facing instructions.
        fun summary(): String = "Binder: $state | RX: $replies | BC: $broadcasts\n" +
            "MCU: ${mcu ?: "—"} | CAN: ${can ?: "—"}\n" +
            "VOL: ${volume ?: "—"} | MUTE: ${muted ?: "—"} | RF: ${radio ?: "—"} | SRC: ${mode ?: "—"} | PLAY: ${playing ?: "—"}"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _diagnostics = MutableStateFlow(Diagnostics())
    val diagnostics: StateFlow<Diagnostics> = _diagnostics
    private var app: Context? = null
    private var bound = false
    private var worker: Job? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            worker?.cancel()
            worker = scope.launch {
                try {
                    if (binder.interfaceDescriptor != DESCRIPTOR) {
                        _diagnostics.update { it.copy(state = "DESCRIPTOR_MISMATCH") }
                        return@launch
                    }
                    // A valid descriptor alone does not prove ordinal compatibility.
                    val version = read(binder, MCU_VERSION) { it.readString() }
                    if (version.isNullOrBlank()) {
                        _diagnostics.update { it.copy(state = "NO_MCU_VERSION") }
                        return@launch
                    }
                    _diagnostics.update { it.copy(state = "CONNECTED", mcu = version) }
                    while (isActive) {
                        val can = read(binder, CAN_VERSION) { it.readString() }
                        val volume = read(binder, MAIN_VOLUME) { it.readByte().toInt() and 0xff }
                        val mute = read(binder, MUTE) { it.readInt() != 0 }
                        val radio = read(binder, RADIO_FREQ) { it.readInt() }
                        val mode = read(binder, MODE) { it.readInt() }
                        val playing = read(binder, PLAYING) { it.readInt() != 0 }
                        if (!isActive) break
                        _diagnostics.update { it.copy(can = can, volume = volume, muted = mute, radio = radio, mode = mode, playing = playing) }
                        delay(2500)
                    }
                } catch (e: Exception) {
                    if (isActive) {
                        Log.w(TAG, "Choiceway Binder probe failed", e)
                        _diagnostics.update { it.copy(state = "READ_FAILED", mcu = null, can = null, volume = null, muted = null, radio = null, mode = null, playing = null) }
                    }
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = disconnected("DISCONNECTED")
        override fun onBindingDied(name: ComponentName) = disconnected("BINDING_DIED")
        override fun onNullBinding(name: ComponentName) = disconnected("NULL_BINDING")
    }

    private fun disconnected(state: String) {
        worker?.cancel()
        worker = null
        _diagnostics.update { Diagnostics(state = state, replies = it.replies, broadcasts = it.broadcasts) }
    }

    fun start(context: Context) {
        if (app != null) return
        val ctx = context.applicationContext
        app = ctx
        _diagnostics.value = Diagnostics(state = "BINDING")
        val intent = Intent(SERVICE).setClassName(PACKAGE, SERVICE)
        bound = runCatching { ctx.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
            .onFailure { Log.w(TAG, "Choiceway bind failed", it) }.getOrDefault(false)
        if (!bound) _diagnostics.update { it.copy(state = "BIND_FAILED") }
    }

    fun stop() {
        disconnected("IDLE")
        if (bound) app?.let { runCatching { it.unbindService(connection) } }
        bound = false
        app = null
    }

    fun heardBroadcast() {
        _diagnostics.update { it.copy(broadcasts = it.broadcasts + 1) }
    }

    fun heardVolume(value: Int) {
        _diagnostics.update { it.copy(volume = value and 0x7f, muted = value and 0x80 != 0) }
    }

    private fun <T> read(binder: IBinder, code: Int, decode: (Parcel) -> T): T {
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            request.writeInterfaceToken(DESCRIPTOR)
            check(binder.transact(code, request, reply, 0)) { "Unsupported Choiceway transaction $code" }
            reply.readException()
            val value = decode(reply)
            _diagnostics.update { it.copy(replies = it.replies + 1) }
            return value
        } finally {
            reply.recycle()
            request.recycle()
        }
    }
}
