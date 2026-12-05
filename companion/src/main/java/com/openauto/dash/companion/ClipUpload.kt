package com.openauto.dash.companion

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sends each kept clip to the driver's own WebDAV server (Nextcloud, a NAS,
 * `rclone serve webdav`), like a security camera: off the phone as soon as it
 * is whole, before the phone can be lost with it. Off until turned on.
 * A clip goes as `<base>/<clip name>-clip.json`, `-road.jsonl`, `-clip.mp4`
 * (flat, PUT only: Android's HTTP client can't send WebDAV's MKCOL to make a
 * folder, and a PUT into a missing folder fails on Nextcloud); once all are in, an [MARKER] file beside it says so. One that fails waits:
 * tried again at the next clip, when Road watch starts, and every
 * [RETRY_MINUTES] while it runs. The clip stays on the phone either way.
 */
object ClipUpload {
    private const val TAG = "ClipUpload"
    private const val PREFS = "clip_upload"
    const val MARKER = ".uploaded"
    private const val RETRY_MINUTES = 5L
    private val FILES = listOf("clip.json", ClipInfo.ROAD_FILE, "clip.mp4")

    data class Server(val on: Boolean = false, val url: String = "", val user: String = "", val password: String = "")

    private val _server = MutableStateFlow(Server())
    val server: StateFlow<Server> = _server

    /** The last try's outcome, for the card: null while all went well. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val queued = AtomicBoolean(false)

    fun load(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _server.value = Server(p.getBoolean("on", false), p.getString("url", "")!!, p.getString("user", "")!!, p.getString("password", "")!!)
    }

    /** Kept as typed; sending starts when the switch goes on, not at each keystroke of the address. */
    fun save(context: Context, server: Server) {
        val turnedOn = server.on && !_server.value.on
        _server.value = server
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("on", server.on).putString("url", server.url).putString("user", server.user).putString("password", server.password)
            .apply()
        if (turnedOn) kick(context)
    }

    /**
     * Where a password may go: https anywhere, plain http only to a Tailscale
     * name (`*.ts.net`), whose traffic Tailscale already encrypts. The
     * network security config lets the app reach those names in http.
     */
    internal fun allowed(url: String): Boolean {
        val u = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = u.host?.lowercase() ?: return false
        return when (u.scheme?.lowercase()) {
            "https" -> true
            "http" -> host.endsWith(".ts.net")
            else -> false
        }
    }

    /** A clip file's address on the server; the clip's name is the phone's own (`20261205-143012-impact`), never the user's. */
    internal fun target(base: String, clip: String, file: String): String = base.trim().trimEnd('/') + "/" + clip + "-" + file

    /** Sends every clip not yet on the server, off the caller's thread; a call while one is queued is folded into it. */
    fun kick(context: Context) {
        val app = context.applicationContext
        if (!queued.compareAndSet(false, true)) return
        worker.execute {
            queued.set(false)
            load(app)
            if (sendAll(app) == false && RoadRecorder.active != null) worker.schedule({ kick(app) }, RETRY_MINUTES, TimeUnit.MINUTES)
        }
    }

    /** True all went, false one failed, null nothing to do (off, or no address that may be used). */
    private fun sendAll(context: Context): Boolean? {
        val s = _server.value
        if (!s.on || !allowed(s.url)) return null
        // Whole clips only (both files: RoadRecorder.build names the video last), oldest first.
        val waiting = RoadClips.dir(context).listFiles { f ->
            File(f, "clip.mp4").isFile && File(f, "clip.json").isFile && !File(f, MARKER).exists()
        }?.sortedBy { it.name } ?: return null
        if (waiting.isEmpty()) return null
        for (clip in waiting) {
            try {
                send(s, clip)
                File(clip, MARKER).createNewFile()
                _error.value = null
            } catch (e: IOException) {
                Log.w(TAG, "could not upload ${clip.name}", e)
                _error.value = e.message ?: e.javaClass.simpleName
                RoadClips.refresh(context)
                return false
            }
        }
        RoadClips.refresh(context)
        return true
    }

    private fun send(s: Server, clip: File) {
        for (name in FILES) {
            val file = File(clip, name)
            if (file.isFile) put(s, target(s.url, clip.name, name), file)
        }
    }

    private fun put(s: Server, url: String, body: File) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "PUT"
            c.connectTimeout = 15_000
            c.readTimeout = 60_000
            if (s.user.isNotEmpty()) {
                val auth = Base64.getEncoder().encodeToString("${s.user}:${s.password}".toByteArray())
                c.setRequestProperty("Authorization", "Basic $auth")
            }
            c.doOutput = true
            c.setFixedLengthStreamingMode(body.length())
            c.setRequestProperty("Content-Type", if (body.name.endsWith(".mp4")) "video/mp4" else "application/json")
            c.outputStream.use { out -> body.inputStream().use { it.copyTo(out, 64 * 1024) } }
            val code = c.responseCode
            if (code !in 200..299) throw IOException("${body.name}: HTTP $code")
        } finally {
            c.disconnect()
        }
    }
}
