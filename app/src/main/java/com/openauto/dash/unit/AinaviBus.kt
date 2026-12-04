package com.openauto.dash.unit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import com.openauto.dash.Cap
import com.openauto.dash.UnitPlatform
import com.openauto.dash.UnitSignals
import com.openauto.dash.VehicleBusSource
import com.openauto.dash.unitBusSpeed
import com.openauto.dash.unitBusOutsideTemp
import com.openauto.dash.vehicle.Publisher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Experimental read-only Choiceway GT6 feed. Broadcast names and the speed digest
 * are documented in armeehn/device-reveng (CarEvents.kt). No UART access, no
 * commands, no CAN box protocol changes. The local firmware must still be tested.
 * Raw bytes are diagnostic only until their meanings on this vehicle are proven.
 */
internal object AinaviBus : VehicleBusSource {
    private const val TAG = "AinaviBus"
    val PACKAGES = setOf("com.szchoiceway.eventcenter", "com.szchoiceway.canbus2")
    internal const val DIGEST = "com.szchoiceway.eventcenter.EventUtils.MCU_CAR_CAN_INFO"
    internal const val RAW = "com.choiceway.eventcenter.EventUtils.MCU_MSG_CAN_ALL_INFO"
    internal const val TEMP = "com.choiceway.eventcenter.CanUtils.CAN_CAR_OUT_SIDE_TEMP_EVT"
    internal const val DOORS = "com.szchoiceway.eventcenter.EventUtils.ACCORD_DOOR_INFO"
    internal const val RADAR = "com.szchoiceway.eventcenter.EventUtils.MCU_CAR_CAN_RADAR_INFO"
    internal const val DATA = "EventUtils.CAR_CAN_DATA"
    internal const val DOOR_DATA = "EventUtils.CAR_DOOR_DATA"
    internal const val TEMP_DATA = "com.choiceway.eventcenter.CanUtils.CAN_CAR_OUT_SIDE_TEMP_EVT_EXTRA_STR"
    val ACTIONS = setOf(DIGEST, RAW, TEMP, DOORS, RADAR)

    private val _listening = MutableStateFlow(false)
    override val listening: StateFlow<Boolean> = _listening
    private var app: Context? = null
    private var out: Publisher? = null
    private var capture: ((String, String) -> Unit)? = null

    override fun start(context: Context, publisher: Publisher, raw: (String, String) -> Unit) {
        if (app != null) return
        val ctx = context.applicationContext
        out = publisher
        capture = raw
        val result = runCatching {
            ContextCompat.registerReceiver(ctx, receiver, IntentFilter().apply {
                ACTIONS.forEach { addAction(it) }
            }, ContextCompat.RECEIVER_EXPORTED)
        }
        if (result.isSuccess) {
            app = ctx
            _listening.value = true
        } else {
            out = null
            capture = null
            Log.w(TAG, "Cannot register Choiceway receiver", result.exceptionOrNull())
        }
    }

    override fun stop() {
        app?.let { runCatching { it.unregisterReceiver(receiver) } }
        app = null
        out = null
        capture = null
        _listening.value = false
    }

    internal fun speedOf(bytes: ByteArray): Float? =
        if (bytes.size == 3) (bytes[0].toInt() and 0xff).takeIf { it <= 250 }?.toFloat() else null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val publisher = out ?: return
            runCatching {
                when (intent.action) {
                    DIGEST, RAW, RADAR -> {
                        val data = intent.getByteArrayExtra(DATA) ?: return
                        if (data.isEmpty() || data.size > 256) return
                        val kind = when (intent.action) {
                            DIGEST -> "digest"
                            RAW -> "raw"
                            else -> "radar"
                        }
                        capture?.invoke("ainavi:$kind", data.joinToString(" ") { "%02X".format(it.toInt() and 0xff) })
                        UnitPlatform.markUsed(Cap.VEHICLE_BUS)
                        if (intent.action == DIGEST) {
                            speedOf(data)?.let { unitBusSpeed(publisher, it) }
                            capture?.invoke("ainavi:digest:rpm_candidate", if (data.size == 3)
                                (((data[1].toInt() and 0xff) shl 8) or (data[2].toInt() and 0xff)).toString()
                                else "unknown")
                        }
                    }
                    DOORS -> {
                        @Suppress("DEPRECATION")
                        val value = intent.extras?.get(DOOR_DATA) as? Number ?: return
                        capture?.invoke("ainavi:doors", (value.toInt() and 0xff).toString())
                        UnitPlatform.markUsed(Cap.VEHICLE_BUS)
                    }
                    TEMP -> {
                        val value = intent.getStringExtra(TEMP_DATA) ?: return
                        val temp = UnitSignals.parseOutsideTemp(value) ?: return
                        capture?.invoke("ainavi:outside_temp", temp.toString())
                        unitBusOutsideTemp(publisher, temp)
                        UnitPlatform.markUsed(Cap.VEHICLE_BUS)
                    }
                }
            }.onFailure { Log.w(TAG, "Invalid Choiceway broadcast", it) }
        }
    }
}
