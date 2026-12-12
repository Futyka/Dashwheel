package com.openauto.dash

import com.openauto.dash.vehicle.CarValueProof
import com.openauto.dash.vehicle.K
import com.openauto.dash.vehicle.Source
import com.openauto.dash.vehicle.SourceKind
import com.openauto.dash.vehicle.Vehicle

/**
 * Ainavi/Choiceway broadcasts mirror Raise UART frames from the CAN box.
 * Only decode the already specified 41/02 body: RPM BE16, speed BE16 / 100 km/h.
 * All other frames remain raw Signal Finder data; F1/F2/F3 are not standard TT.
 */
internal object ChoicewayTelemetry {
    private val publisher = Vehicle.bus.register(Source("choiceway.raise", SourceKind.CANBOX, "Ainavi CAN box"))
    private val speedProof = CarValueProof()

    /** The broadcast may contain several concatenated A5 2E frames. */
    fun accept(data: ByteArray) {
        var i = 0
        while (i < data.size - 4) {
            val prefix = if (u(data[i]) == 0xA5 && u(data[i + 1]) == 0x2E) 2
                else if (u(data[i]) == 0x2E) 1 else { i++; continue }
            if (i + prefix + 3 > data.size) break
            val cmd = u(data[i + prefix])
            val len = u(data[i + prefix + 1])
            val end = i + prefix + 2 + len + 1
            if (len > 64 || end > data.size) { i++; continue }
            var sum = cmd + len
            for (j in i + prefix + 2 until end) sum += u(data[j])
            if ((sum and 0xFF) != 0xFF) { i++; continue }
            val p = i + prefix + 2
            if (cmd == 0x41 && len == 13 && u(data[p]) == 0x02) {
                val rpm = (u(data[p + 1]) shl 8) or u(data[p + 2])
                val rawSpeed = (u(data[p + 3]) shl 8) or u(data[p + 4])
                if (rpm <= 12000) publisher.put(K.RPM, rpm.toDouble())
                if (rawSpeed <= 35000) {
                    val kmh = rawSpeed / 100f
                    publisher.put(K.VEHICLE_SPEED,
                        speedProof.believe(kmh)?.let { SpeedCorrection.corrected(it.toInt()).toDouble() })
                }
            }
            i = end
        }
    }

    private fun u(b: Byte): Int = b.toInt() and 0xFF
}
