package com.openauto.dash

import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.SystemClock
import androidx.core.content.FileProvider
import com.openauto.dash.vehicle.K
import com.openauto.dash.vehicle.Vehicle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Diagnostic-only, read-only recording of Head Unit raw messages and OBD values.
 * Both sources use the same monotonic clock (ms since boot) so the exported
 * CSV can be aligned even when the head unit clock is wrong.
 *
 * This does NOT change any saved Car Signal mapping, source preference or gauge.
 */
internal object DualSourceRecorder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    @Volatile var active: Boolean = false
        private set
    private var sink: Channel<String>? = null
    private var writer: Job? = null
    private var obd: Job? = null
    private var state: Job? = null
    private var holds: List<com.openauto.dash.vehicle.Hold> = emptyList()
    private var lastFile: File? = null

    fun start(context: Context): Boolean = synchronized(lock) {
        if (active) return@synchronized false
        val directory = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        if (!directory.exists() && !directory.mkdirs()) return@synchronized false
        val file = File(directory, "dashwheel-obd-headunit-${System.currentTimeMillis()}.csv")
        val queue = Channel<String>(Channel.UNLIMITED)
        sink = queue
        lastFile = file
        active = true
        writer = scope.launch {
            file.bufferedWriter().use { output ->
                output.appendLine("elapsed_ms,epoch_ms,source,key,value")
                for (line in queue) output.appendLine(line)
            }
        }
        // Demand all standard OBD values during recording, even when no tile
        // currently uses them. The existing OBD poller remains the only reader.
        holds = listOf(K.RPM, K.VEHICLE_SPEED, K.COOLANT_TEMP, K.INTAKE_TEMP,
            K.BATTERY_VOLTS, K.FUEL_LEVEL, K.THROTTLE, K.ENGINE_LOAD,
            K.FUEL_FLOW, K.OUTSIDE_TEMP).map(Vehicle.bus::hold)
        obd = scope.launch {
            ObdBluetoothManager.data.collect { d ->
                event("OBD", "readings", "rpm=${d.rpm};speed_kmh=${d.speedKmh};coolant_c=${d.coolantTempC};intake_c=${d.intakeTempC};battery_v=${d.voltage};battery_ecu=${d.voltageFromEcu};fuel_pct=${d.fuelLevelPct};throttle_pct=${d.throttlePct};load_pct=${d.engineLoadPct};fuel_flow_lh=${d.fuelFlowLh ?: ""};outside_c=${d.ambientTempC ?: ""}")
            }
        }
        state = scope.launch {
            ObdBluetoothManager.connectionState.collect { event("OBD", "connection", it.name) }
        }
        event("META", "start", "Head Unit raw plus OBD; zero OBD values may mean unsupported or not yet read")
        true
    }

    /** Called at reception time, rather than sampling a 250 ms sniffer snapshot. */
    fun raw(source: String, key: String, value: String) {
        if (active) event(source, key, value)
    }

    private fun event(source: String, key: String, value: String) {
        val line = listOf(
            SystemClock.elapsedRealtime().toString(), System.currentTimeMillis().toString(),
            source, key, value
        ).joinToString(",") { csv(it) }
        sink?.trySend(line)
    }

    private fun csv(s: String): String = "\"" + s.replace("\"", "\"\"").replace("\r", " ").replace("\n", " ") + "\""

    /** Flush completely before sharing, so the last captured messages are present. */
    suspend fun stop(): File? {
        val result: File?
        val waiting: Job?
        synchronized(lock) {
            if (!active) return lastFile
            event("META", "stop", "recording finished")
            active = false
            obd?.cancel()
            state?.cancel()
            obd = null
            state = null
            holds.forEach { it.close() }
            holds = emptyList()
            sink?.close()
            sink = null
            waiting = writer
            writer = null
            result = lastFile
        }
        waiting?.join()
        return result
    }

    fun share(context: Context, file: File? = lastFile): Boolean {
        if (file == null || !file.isFile) return false
        return runCatching {
            val uri = FileProvider.getUriForFile(context,
                "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Share OBD + Head Unit log")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }
}
