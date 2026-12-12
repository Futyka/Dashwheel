package com.openauto.dash.unit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import com.openauto.dash.Cap
import com.openauto.dash.CarProfileStore
import com.openauto.dash.SignalSources
import com.openauto.dash.UnitPlatform
import com.openauto.dash.UnitSignals
import com.openauto.dash.VehicleBusSource
import com.openauto.dash.unitBusSpeed
import com.openauto.dash.unitBusOutsideTemp
import com.openauto.dash.vehicle.K
import com.openauto.dash.vehicle.FUEL_HOLD_MS
import com.openauto.dash.vehicle.Publisher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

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
    internal const val RAW_DATA = "EventUtils.CAR_AIR_DATA"
    internal const val DOOR_DATA = "EventUtils.CAR_DOOR_DATA"
    internal const val TEMP_DATA = "com.choiceway.eventcenter.CanUtils.CAN_CAR_OUT_SIDE_TEMP_EVT_EXTRA_STR"
    internal const val VOLUME = "com.choiceway.eventcenter.EventUtils.MCU_MSG_MAIL_VOL"
    internal const val VOLUME_VALUE = "com.choiceway.eventcenter.EventUtils.MCU_MSG_MAIL_VOL_VAL"
    internal const val MESSAGE = "com.szchoiceway.eventcenter.ZXW_MESSAGE_TO_ICCOMMUNICATION"
    val ACTIONS = setOf(DIGEST, RAW, TEMP, DOORS, RADAR, VOLUME, MESSAGE)

    private val _listening = MutableStateFlow(false)
    override val listening: StateFlow<Boolean> = _listening
    private var app: Context? = null
    private var out: Publisher? = null
    private var capture: ((String, String) -> Unit)? = null
    private val frameKeys = linkedSetOf<String>()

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
            ChoicewayService.start(ctx)
        } else {
            out = null
            capture = null
            Log.w(TAG, "Cannot register Choiceway receiver", result.exceptionOrNull())
        }
    }

    override fun stop() {
        ChoicewayService.stop()
        frameKeys.clear()
        SignalSources.clearBus()
        app?.let { runCatching { it.unregisterReceiver(receiver) } }
        app = null
        out = null
        capture = null
        _listening.value = false
    }

    internal fun speedOf(bytes: ByteArray): Float? =
        if (bytes.size == 3) (bytes[0].toInt() and 0xff).takeIf { it <= 250 }?.toFloat() else null

    internal fun rpmOf(bytes: ByteArray): Int? =
        if (bytes.size == 3) ((u(bytes[1]) shl 8) or u(bytes[2])).takeIf { it <= 10000 } else null

    private fun u(b: Byte): Int = b.toInt() and 0xff

    /**
     * Experimental Smart 451 candidate: Choiceway frame 41:0D:02 byte 12
     * matched 33 L shown in the head unit's Car Info during one full-tank capture.
     * The capture alone does not prove this is a changing fuel level rather than
     * a configured tank capacity. Only convert it with an explicitly configured
     * tank size, and retain the raw field for later verification.
     */
    internal fun fuelPercentCandidate(fields: Map<String, String>, configuredTankL: Double?): Double? {
        val tank = configuredTankL?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val litres = fields["ainavi:frame:41:0D:02:b12"]?.toIntOrNull() ?: return null
        if (litres !in 0..255 || litres > tank * 1.1) return null
        return (litres / tank * 100.0).coerceIn(0.0, 100.0).roundToInt().toDouble()
    }

    /**
     * Opt-in Smart 451 CANBOX test frame, 41/03/F1 [F1, 608 D0, 60].
     * The checksum has already been verified by rawFields().
     * A raw 0x608 D0 reading is coolant C + 40 in this vehicle.
     */
    internal fun coolantCandidate(fields: Map<String, String>): Double? {
        val raw = fields["ainavi:frame:41:03:F1:b1"]?.toIntOrNull() ?: return null
        val marker = fields["ainavi:frame:41:03:F1:b2"]?.toIntOrNull()
        if (marker != 0x60 || raw !in 40..170) return null
        return (raw - 40).toDouble()
    }

    // A Choiceway broadcast can contain several 2E frames, with or without A5.
    // Publish individual numeric fields to Signal Finder, not guessed vehicle values.
    internal fun rawFields(bytes: ByteArray): Map<String, String> {
        val fields = linkedMapOf<String, String>()
        var i = 0
        var frameIndex = 0
        while (i + 3 < bytes.size) {
            if (u(bytes[i]) != 0x2e) { i++; continue }
            val type = u(bytes[i + 1])
            val size = u(bytes[i + 2])
            val end = i + 3 + size
            if (size == 0 || end >= bytes.size ||
                ((i + 1..end).sumOf { u(bytes[it]) } and 0xff) != 0xff) {
                i++
                continue
            }
            val payload = bytes.copyOfRange(i + 3, end)
            val prefix = "ainavi:frame:%02X:%02X:%02X".format(type, size, u(payload[0]))
            val hex = payload.joinToString(" ") { "%02X".format(u(it)) }
            fields[prefix] = hex
            // Preserve repeated frames within one broadcast for diagnostics.
            // Indexed keys do not change the existing Signal Finder keys.
            fields["ainavi:frame_index:$frameIndex:$prefix"] = hex
            for (j in payload.indices) {
                fields["$prefix:b$j"] = u(payload[j]).toString()
                fields["ainavi:frame_index:$frameIndex:$prefix:b$j"] = u(payload[j]).toString()
                for (bit in 0..7) {
                    val bitValue = (u(payload[j]) ushr bit) and 1
                    fields["$prefix:b$j:bit$bit"] = bitValue.toString()
                    fields["ainavi:frame_index:$frameIndex:$prefix:b$j:bit$bit"] = bitValue.toString()
                }
                if (j + 1 < payload.size) {
                    fields["$prefix:w$j"] = ((u(payload[j]) shl 8) or u(payload[j + 1])).toString()
                }
            }
            frameIndex++
            i = end + 1
        }
        return fields
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val publisher = out ?: return
            ChoicewayService.heardBroadcast()
            runCatching {
                when (intent.action) {
                    VOLUME -> {
                        if (intent.hasExtra(VOLUME_VALUE)) ChoicewayService.heardVolume(intent.getIntExtra(VOLUME_VALUE, 0))
                    }
                    MESSAGE -> {
                        // Vendor text events are counted, not published as vehicle telemetry.
                    }
                    DIGEST, RAW, RADAR -> {
                        val data = (if (intent.action == RAW) intent.getByteArrayExtra(RAW_DATA) ?: intent.getByteArrayExtra(DATA)
                            else intent.getByteArrayExtra(DATA)) ?: return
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
                            val rpm = rpmOf(data)
                            rpm?.let { publisher.put(K.RPM, it.toDouble()) }
                            capture?.invoke("ainavi:digest:rpm", rpm?.toString() ?: "unknown")
                        } else if (intent.action == RAW) {
                            val fields = rawFields(data)
                            fields.forEach { (key, value) ->
                                // Bound the number of diagnostic keys for a busy or noisy feed.
                                if (key in frameKeys || frameKeys.size < 8192) {
                                    frameKeys.add(key)
                                    capture?.invoke(key, value)
                                    // Retain the exact decoded Choiceway field as a selectable
                                    // Head Unit source. Vehicle meaning is deliberately not guessed.
                                    SignalSources.busValue(key, value)
                                }
                            }
                            // Separate opt-in 41/03/F1 from our Waveshare box.
                            // Do not reinterpret the stock 41/02 ambient field as coolant.
                            coolantCandidate(fields)?.let {
                                publisher.put(K.COOLANT_TEMP, it, ttlMs = 3_000L)
                            }
                            // The OBD fuel PID returns zero on this Smart; only use
                            // this experimental litres candidate with an explicit
                            // tank capacity, never a guessed default capacity.
                            fuelPercentCandidate(fields, CarProfileStore.current.tankL)?.let {
                                publisher.put(K.FUEL_LEVEL, it, ttlMs = FUEL_HOLD_MS)
                            }
                        }
                    }
                    DOORS -> {
                        @Suppress("DEPRECATION")
                        val value = intent.extras?.get(DOOR_DATA) as? Number ?: return
                        // Expose Choiceway door bits to Signal Finder without guessing
                        // the vehicle-specific meaning of each position.
                        val doorBits = value.toLong() and 0xffffffffL
                        capture?.invoke("ainavi:doors", doorBits.toString())
                        SignalSources.busValue("ainavi:doors", doorBits.toString())
                        for (bit in 0..31) {
                            val state = ((doorBits ushr bit) and 1L).toString()
                            capture?.invoke("ainavi:doors:bit$bit", state)
                            SignalSources.busValue("ainavi:doors:bit$bit", state)
                        }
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
