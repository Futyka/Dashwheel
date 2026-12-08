package com.openauto.dash

import java.nio.ByteBuffer
import java.nio.ByteOrder

/*
 * gs_usb, the USB protocol of candleLight firmware: CANable, CANable 2.0 and
 * their clones as they often ship (the DSD Tech SH-C30A among them), and Linux's
 * gs_usb driver on the other side. Not a serial port: settings go as vendor
 * control requests to the interface, each frame heard comes as one bulk packet
 * of little-endian fields:
 *
 *     u32 echo_id   0xFFFFFFFF for a frame heard (others echo what was sent)
 *     u32 can_id    the id, with Linux's EFF (29-bit), RTR and ERR flags on top
 *     u8  dlc, u8 channel, u8 flags, u8 reserved
 *     u8  data[8]   (then a u32 time stamp, when asked for: never here)
 *
 * The pure half: what is sent and what a packet means. Unit-tested.
 */
object GsUsb {
    /** The ids Linux's gs_usb driver takes: candleLight (old and new), CES CANext FD, ABE CANdebugger FD, Xylanta SAINT3. */
    val DEVICES = setOf(
        0x1d50 to 0x606f, 0x1209 to 0x2323, 0x1cd2 to 0x606f, 0x16d0 to 0x10b8, 0x16d0 to 0x0f30
    )

    const val OUT = 0x41 // host to device, vendor, interface
    const val IN = 0xC1

    const val BREQ_HOST_FORMAT = 0
    const val BREQ_BITTIMING = 1
    const val BREQ_MODE = 2
    const val BREQ_BT_CONST = 4

    const val MODE_RESET = 0
    const val MODE_START = 1
    const val FLAG_LISTEN_ONLY = 1

    /** The host's byte order, as Linux sends it first; candleLight speaks little-endian whatever it is told. */
    const val HOST_FORMAT = 0x0000beef

    const val BT_CONST_SIZE = 40
    const val FRAME_SIZE = 20

    private const val EFF = 0x80000000.toInt()
    private const val RTR = 0x40000000
    private const val ERR = 0x20000000
    private const val ECHO_RX = -1

    /** What the adapter says of its CAN clock and timing limits (gs_device_bt_const). */
    data class Limits(
        val listenOnly: Boolean, val clock: Int,
        val tseg1Min: Int, val tseg1Max: Int, val tseg2Min: Int, val tseg2Max: Int,
        val sjwMax: Int, val brpMin: Int, val brpMax: Int, val brpInc: Int
    )

    /** A bit rate as the adapter takes it: tseg1 = prop + phase1. */
    data class Timing(val prop: Int, val phase1: Int, val phase2: Int, val sjw: Int, val brp: Int)

    fun limits(bytes: ByteArray): Limits? {
        if (bytes.size < BT_CONST_SIZE) return null
        val b = le(bytes)
        val v = IntArray(10) { b.getInt(it * 4) }
        return Limits(v[0] and 1 != 0, v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9].coerceAtLeast(1))
    }

    /**
     * [bps] on the adapter's clock, its sample point as near 87.5% (CiA's) as
     * the limits allow; null when no prescaler divides the clock exactly.
     */
    fun timing(limits: Limits, bps: Int): Timing? {
        var best: Timing? = null
        var bestError = Int.MAX_VALUE
        var brp = limits.brpMin.coerceAtLeast(1)
        while (brp <= limits.brpMax) {
            val perBit = brp.toLong() * bps
            if (limits.clock % perBit == 0L) {
                val quanta = (limits.clock / perBit).toInt()
                // 1 quantum of sync, then tseg1, then tseg2.
                val tseg2 = ((quanta + 4) / 8).coerceIn(limits.tseg2Min, limits.tseg2Max)
                val tseg1 = quanta - 1 - tseg2
                if (tseg1 in limits.tseg1Min..limits.tseg1Max) {
                    val error = kotlin.math.abs((quanta - tseg2) * 1000 / quanta - 875)
                    // The first prescaler is the smallest: more quanta per bit, finer timing.
                    if (error < bestError) {
                        val prop = tseg1 / 2
                        best = Timing(prop, tseg1 - prop, tseg2, minOf(limits.sjwMax, tseg2).coerceAtLeast(1), brp)
                        bestError = error
                    }
                }
            }
            brp += limits.brpInc
        }
        return best
    }

    fun timingBytes(t: Timing): ByteArray = ints(t.prop, t.phase1, t.phase2, t.sjw, t.brp)

    fun modeBytes(mode: Int, flags: Int): ByteArray = ints(mode, flags)

    fun hostFormatBytes(): ByteArray = ints(HOST_FORMAT)

    /** One bulk packet as a frame heard; null for an echo, a remote request, an error frame or a short packet. */
    fun frame(packet: ByteArray, length: Int = packet.size): CanFrame? {
        if (length < FRAME_SIZE) return null
        val b = le(packet)
        if (b.getInt(0) != ECHO_RX) return null
        val canId = b.getInt(4)
        if (canId and (RTR or ERR) != 0) return null
        val dlc = packet[8].toInt() and 0xFF
        if (dlc > 8) return null
        val extended = canId and EFF != 0
        val id = if (extended) canId and 0x1FFFFFFF else canId and 0x7FF
        return CanFrame(id, extended, List(dlc) { packet[12 + it].toInt() and 0xFF })
    }

    private fun le(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private fun ints(vararg v: Int): ByteArray {
        val b = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        v.forEach { b.putInt(it) }
        return b.array()
    }
}
