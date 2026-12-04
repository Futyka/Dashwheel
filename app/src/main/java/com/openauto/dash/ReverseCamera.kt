package com.openauto.dash

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.openauto.dash.vehicle.reversingNow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * EXPERIMENTAL: the reversing camera's picture shown by Dashwheel itself,
 * instead of drawing over the ROM's camera app (com.qf.backcar).
 *
 * That app runs at the top priority (-800), so Android never hands its camera
 * to Dashwheel: it has to let go of it. It still opens first on every reverse
 * (it switches the video chip to the camera input and waits for the signal),
 * then Dashwheel, as root, plays it a reverse stop meant for it alone. It
 * ignores a stop while the system says reverse is engaged, so that flag
 * (sys.qf.backcar_state) is cleared for the moment of the stop. Its camera
 * closed, Dashwheel opens it (verified on the K706, 2026-10-01). If anything
 * fails, the ROM app is played a reverse start and shows its picture again.
 *
 * A unit with a front (or right) camera shows it for a few seconds after
 * reverse: on that stop the ROM app would switch the video chip to it and keep
 * its camera open. Those two settings are turned off for the moment of the
 * stop, and back on right after ([RomAfterReverse]).
 */
internal object ReverseCamera {
    private const val TAG = "ReverseCamera"
    /** The firmware's own camera app and picture ([UnitPlatform.adapter]); the QF firmware's com.qf.backcar. */
    private val rom: CameraControl? get() = UnitPlatform.adapter.camera
    private val ROM_APP: String get() = rom?.romApp ?: "com.qf.backcar"
    /** The car app's reversing camera on the K706 (camera 0 is the other input); the driver may pick another ([LearnedSignals.cameraId]). */
    private val CAMERA_ID: String get() = LearnedSignals.cameraId.value ?: rom?.defaultCameraId ?: "1"
    /** The ROM app's 1080p stream (AHD_1080P25), asked for when the camera offers it ([pictureSize]). */
    internal const val WIDTH = 1920
    internal const val HEIGHT = 1080
    /** The video chip's input switch: 2 is the reversing camera. */
    private const val INPUT_SWITCH = "/sys/class/tp9950_class/tp9950_class_dev/auxvideo_backcvbs_switch"
    /** The ROM app opens the camera about 0.5 s after the reverse key; past this, it's stopped anyway. */
    private const val ROM_OPEN_WAIT_MS = 2_500L
    /** The ROM app closes its camera within about 0.1 s. */
    private const val CLOSE_WAIT_MS = 1_500L
    /** The longest the ROM app is given to take a stop before the reverse flag is put back. */
    private const val ROM_STOP_MS = 300L
    /** Dashwheel's own close ([close]) waits for the camera's driver: a second or more on some units (#109). */
    private const val OWN_CLOSE_WAIT_MS = 3_000L
    /** The ROM app's picture shows about this long after it opened the camera (its signal check). */
    private const val ROM_PICTURE_MS = 700L
    /** The camera's first frame came within a second on the K706; past this, it's not coming. */
    private const val FIRST_FRAME_MS = 3_500L
    /** The copy of the picture the ground map is read from. */
    private const val FRAME_W = 320
    private const val FRAME_H = 180
    private const val SAMPLE_MS = 100L
    /**
     * A picture that stays black this long after its first frame has no
     * signal behind it: the camera Dashwheel opened is not the one the video
     * chip feeds, or the chip was never switched to it (a TS10, which Dashwheel
     * has no switch for). The car app's picture is put back.
     */
    private const val BLACK_GIVE_UP_MS = 3_000L
    private const val BLACK_CHECK_MS = 300L
    private const val CHECK_W = 64
    private const val CHECK_H = 36
    /** The copy the second screen shows ([mirror]): enough for its stream, at its pace. */
    private const val MIRROR_W = 960
    private const val MIRROR_H = 540
    private const val MIRROR_MS = 80L
    /** The car app's setting for turning the picture ([romMirror]). */
    private const val ROM_MIRROR = "persist.sys.backcar_mirror"

    /** TAKING: the car app's picture is still up; OPENING: it's gone, Dashwheel's not there yet. */
    enum class State { OFF, TAKING, OPENING, LIVE, FAILED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(State.OFF)
    val state: StateFlow<State> = _state.asStateFlow()

    private var thread: HandlerThread? = null
    // Written on the camera's thread, let go of on the main one.
    @Volatile private var device: CameraDevice? = null
    @Volatile private var session: CameraCaptureSession? = null
    @Volatile private var surface: Surface? = null
    /**
     * Counts the tries at the picture: [close] ends one, so an answer from the
     * camera that comes back later (its surface gone with the view) is told apart.
     */
    @Volatile private var attempt = 0
    private var opening: Job? = null
    private var watchdog: Job? = null
    private var sampler: Job? = null
    private var blackCheck: Job? = null
    private var frame: Bitmap? = null
    private val _cameraFree = MutableStateFlow(true)
    /** The last [close] has run through on the camera's thread: its device is let go of. */
    private val _closed = MutableStateFlow(true)
    private val _romPicture = MutableStateFlow(false)
    /** The ROM app's picture is on screen: the lines can go over it ([ReverseView]). */
    val romPicture: StateFlow<Boolean> = _romPicture.asStateFlow()
    private var romPictureJob: Job? = null
    private var watching = false

    private val mirrorWanted = MutableStateFlow(false)
    private val _mirror = MutableStateFlow<ImageBitmap?>(null)
    /** Dashwheel's picture copied for the second screen, about 12 times a second while it's wanted; null otherwise. */
    val mirror: StateFlow<ImageBitmap?> = _mirror.asStateFlow()
    private var mirrorJob: Job? = null
    private var liveView: TextureView? = null

    private val _romMirror = MutableStateFlow(0)
    /** How the car app turns its picture ([romMirror]), read as each reverse starts. */
    val romTurn: StateFlow<Int> = _romMirror.asStateFlow()

    /**
     * Whether Dashwheel's picture is turned (left to right, upside down): as
     * the car app turns its own, the driver's left-right flip on top
     * ([ReverseCalibration.flipPicture]).
     */
    fun flips(c: ReverseCalibration): Pair<Boolean, Boolean> {
        val rom = _romMirror.value
        return ((rom and 1 != 0) != c.flipPicture) to (rom and 2 != 0)
    }

    private fun readRomMirror() {
        val setting = systemProperty(ROM_MIRROR)?.trim()?.toIntOrNull() ?: 0
        _romMirror.value = rom?.turn(setting) ?: setting.takeIf { it in 0..3 } ?: 0
    }

    /** The second screen shows the camera ([ReverseView.secondScreenShown]): [mirror] is kept up to date. */
    fun setMirror(on: Boolean) {
        mirrorWanted.value = on
        if (on) liveView?.let { startMirror(it) } else stopMirror()
    }

    private fun startMirror(view: TextureView) {
        if (!mirrorWanted.value || mirrorJob?.isActive == true) return
        mirrorJob = scope.launch {
            // Three copies in turn: the one the second screen draws is never the one being written.
            val copies = Array(3) { Bitmap.createBitmap(MIRROR_W, MIRROR_H, Bitmap.Config.ARGB_8888) }
            var next = 0
            while (isActive && _state.value == State.LIVE) {
                val b = copies[next]
                next = (next + 1) % copies.size
                if (view.width > 0 && runCatching { view.getBitmap(b) }.isSuccess) _mirror.value = b.asImageBitmap()
                delay(MIRROR_MS)
            }
            _mirror.value = null
        }
    }

    private fun stopMirror() {
        mirrorJob?.cancel()
        mirrorJob = null
        _mirror.value = null
    }

    /**
     * Follows who has the reversing camera: when the ROM app opens it,
     * Dashwheel can take it straight away, and the ROM app's picture is
     * known to be up a moment later.
     */
    fun watch(context: Context) {
        if (watching) return
        watching = true
        readRomMirror()
        val manager = context.applicationContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        runCatching {
            manager.registerAvailabilityCallback(object : CameraManager.AvailabilityCallback() {
                override fun onCameraAvailable(id: String) {
                    if (id != CAMERA_ID) return
                    _cameraFree.value = true
                    romPictureJob?.cancel()
                    _romPicture.value = false
                }

                override fun onCameraUnavailable(id: String) {
                    if (id != CAMERA_ID) return
                    _cameraFree.value = false
                    if (device != null) return
                    romPictureJob?.cancel()
                    romPictureJob = scope.launch {
                        delay(ROM_PICTURE_MS)
                        if (device == null) _romPicture.value = true
                    }
                }
            }, Handler(android.os.Looper.getMainLooper()))
        }.onFailure { Log.w(TAG, "can't follow the camera", it) }
    }

    /** The ROM app was stopped this reverse: on a failure, it has to be started again. */
    private var romStopped = false
    /** The reverse flag and the front camera settings being put back after a stop ([stopRomCamera]). */
    private var restoring: Job? = null
    /**
     * Dashwheel itself has the ROM's reverse flag off, from its stop until the flag is back: read off
     * meanwhile, it does not mean reverse ended ([ReverseReads]). The car app once took 5 s over the stop
     * (K706, 2026-11-30), and the reverse view closed on a car still reversing, the car app's picture stopped too.
     */
    @Volatile var flagHeldOff = false
        private set
    private var noteContext: Context? = null

    /**
     * A try ended before it gave a picture or gave up, [why]: neither leaves a line in the debug log, and a
     * report showed the car app opened and closed six times in six seconds with nothing of Dashwheel's between.
     */
    private fun noteDropped(why: String) {
        val state = _state.value
        if (state == State.TAKING || state == State.OPENING) {
            noteContext?.let { DebugLog.note(it, "Reverse picture dropped after ${sinceStart()} ms while $state ($why): ${took()}") }
        }
    }

    /** How long the last stop command took, for the debug log ([took]). */
    private var stopTookMs = 0L
    /** When this reverse's try at the picture began (uptime), for the debug log's account of it ([took]). */
    private var startedAt = 0L
    private var romHadAt = 0L
    private var romLetGoAt = 0L
    /** This reverse's second try at the picture, when and why ([openAgain]), for the debug log. */
    private var retried: String? = null
    private var picture = WIDTH to HEIGHT
    private var opened: String? = null

    fun hasPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** Reverse is over: the next reverse tries again. */
    fun reverseEnded() {
        romStopped = false
        flagHeldOff = false
        if (_state.value == State.FAILED) _state.value = State.OFF
    }

    /** The picture's view is on screen: once its surface is there, the camera is taken from the ROM app. */
    fun attach(context: Context, view: TextureView) {
        // The driver may have changed it in the car app's settings since.
        readRomMirror()
        if (_state.value == State.FAILED) return
        val app = context.applicationContext
        noteContext = app
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                // A try still going (a session on an earlier surface of this view) ends first.
                close()
                opening = scope.launch {
                    _state.value = State.TAKING
                    startedAt = SystemClock.elapsedRealtime()
                    romHadAt = 0L
                    romLetGoAt = 0L
                    stopTookMs = 0L
                    retried = null
                    opened = null
                    // The last reverse's camera may still be closing on its thread (#126): opened
                    // over it, the new device gets no picture, and the ROM app would be stopped
                    // before it even took the camera, the "in use" being Dashwheel's own.
                    withTimeoutOrNull(OWN_CLOSE_WAIT_MS) { _closed.first { it } }
                    // As soon as the ROM app has the camera, it's asked to let go of it.
                    withTimeoutOrNull(ROM_OPEN_WAIT_MS) { _cameraFree.first { !it } }
                    if (!_cameraFree.value) romHadAt = SystemClock.elapsedRealtime()
                    if (!stopRomCamera(app)) return@launch fail(app, "the car app's camera could not be stopped")
                    withTimeoutOrNull(CLOSE_WAIT_MS) { _cameraFree.first { it } }
                    if (_cameraFree.value) romLetGoAt = SystemClock.elapsedRealtime()
                    open(app, texture, retry = true)
                }
            }

            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                noteDropped("its view lost its surface")
                // Released by close itself, once the camera has let go of it.
                close(texture)
                return false
            }

            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {
                if (_state.value == State.OPENING && device != null) {
                    _state.value = State.LIVE
                    watchdog?.cancel()
                    DebugLog.note(app, "Reverse picture: ${took()}, first frame after ${sinceStart()} ms at ${picture.first}x${picture.second}")
                    sample(view)
                    checkBlack(app, view)
                    liveView = view
                    startMirror(view)
                }
            }
        }
    }

    /** The picture's view is gone (reverse is over): the camera goes with it. */
    fun detach() {
        noteDropped("the reverse view closed")
        close()
        if (_state.value != State.FAILED) _state.value = State.OFF
    }

    /**
     * Has the ROM app close its camera and its screen, as root; the input
     * left on the camera. The reverse flag is put back unless reverse really
     * ended meanwhile.
     */
    private suspend fun stopRomCamera(context: Context): Boolean = if (rom == null) {
        // No camera app Dashwheel knows how to stop on this firmware (Topway, FYT, HCN...):
        // the K706's commands mean nothing here, and its video switch isn't there to write.
        true
    } else runCatching {
        val after = RomAfterReverse(systemProperty(RomAfterReverse.FRONT_TIME), systemProperty(RomAfterReverse.RIGHT_CAMERA))
        try {
            // Noted before the shell runs: a stop that went through but whose answer
            // never came must still be undone on a failure ([fail]). A start the ROM
            // app didn't need is harmless; its picture missing is not.
            romStopped = true
            // The last stop's settings are back before this one turns them off again.
            restoring?.join()
            val held = !_cameraFree.value
            flagHeldOff = true
            val asked = SystemClock.elapsedRealtime()
            DockShell.shell(context, (after.off + "setprop sys.qf.backcar_state false" + "am broadcast -a com.qf.action.BACKCAR_STOP -p $ROM_APP").joinToString("; "))
            stopTookMs = SystemClock.elapsedRealtime() - asked
            // Its camera let go, the ROM app has taken the stop: no need to sit out the rest (#109).
            if (held) withTimeoutOrNull(ROM_STOP_MS) { _cameraFree.first { it } } else delay(ROM_STOP_MS)
        } catch (e: Throwable) {
            // The driver's front camera setting is never left off, nor the flag while still reversing:
            // the stop may have run out of time with the flag already cleared, and the ROM app ignores a start without it ([fail]).
            withContext(NonCancellable) {
                // Reverse ended while this stop was still starting: the flag is no longer ours to hold off.
                if (!reversingNow()) flagHeldOff = false
                val back = after.back + if (reversingNow()) listOf("setprop sys.qf.backcar_state true") else emptyList()
                if (back.isNotEmpty()) runCatching { DockShell.shell(context, back.joinToString("; ")) }
                    .onSuccess { flagHeldOff = false }
            }
            throw e
        }
        val still = reversingNow()
        if (!still) flagHeldOff = false
        // Put back alongside the camera's opening, not ahead of it: a root round trip the picture doesn't wait for (#109).
        restoring = scope.launch {
            runCatching { DockShell.shell(context, (after.back + if (still) listOf("setprop sys.qf.backcar_state true", "echo 2 > $INPUT_SWITCH") else listOf("true")).joinToString("; ")) }
                // Not put back, the flag stays held off: this reverse then ends on the car app's word alone.
                .onSuccess { flagHeldOff = false }
                .onFailure { Log.w(TAG, "could not put the car app's settings back", it) }
        }
        still
    }.onFailure {
        // Reverse ended meanwhile: not a failure of this try.
        if (it is CancellationException) throw it
        Log.w(TAG, "could not stop the car app's camera", it)
    }.getOrDefault(false)

    private fun systemProperty(name: String): String? = SysProps.get(name)

    @SuppressLint("MissingPermission")
    private fun open(context: Context, texture: SurfaceTexture, retry: Boolean) {
        if (!hasPermission(context)) return fail(context, "no camera permission")
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ids = runCatching { manager.cameraIdList.toList() }.getOrDefault(emptyList())
        val id = (if (CAMERA_ID in ids) CAMERA_ID else ids.lastOrNull()) ?: return fail(context, "no camera")
        // For the debug log: on a firmware not mapped yet (FYT), which camera was tried and which others there are.
        opened = "camera $id of ${ids.joinToString(",")}"
        // The size the camera offers, not the 1080p the ROM app streamed on the K706: the
        // driver may have set it to 720p in the car app, and a buffer of the wrong size
        // leaves the session unconfigured, with no picture from anyone (#108).
        val offered = runCatching {
            manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(SurfaceTexture::class.java)?.map { it.width to it.height }
        }.getOrNull().orEmpty()
        picture = pictureSize(offered)
        texture.setDefaultBufferSize(picture.first, picture.second)
        val t = thread ?: HandlerThread("ReverseCamera").also { it.start(); thread = it }
        val handler = Handler(t.looper)
        _state.value = State.OPENING
        val mine = attempt
        watchdog?.cancel()
        watchdog = scope.launch {
            delay(FIRST_FRAME_MS)
            if (_state.value != State.OPENING) return@launch
            // Apart from this watchdog, which [openAgain]'s close cancels.
            scope.launch { retryOrFail(context, texture, retry, "no picture") }
        }
        runCatching {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    // Reverse ended while the camera opened: its surface went with the view.
                    if (mine != attempt) return camera.close()
                    device = camera
                    runCatching {
                        // Inside the guard: a surface let go of this very moment throws here.
                        val s = Surface(texture).also { surface = it }
                        @Suppress("DEPRECATION")
                        camera.createCaptureSession(listOf(s), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(cs: CameraCaptureSession) {
                                if (mine != attempt) return cs.close()
                                session = cs
                                runCatching {
                                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(s) }.build()
                                    cs.setRepeatingRequest(request, null, handler)
                                }.onFailure { scope.launch { if (mine == attempt) fail(context, "preview refused: $it") } }
                            }

                            override fun onConfigureFailed(cs: CameraCaptureSession) {
                                scope.launch { if (mine == attempt) fail(context, "session failed") }
                            }
                        }, handler)
                    }.onFailure { scope.launch { if (mine == attempt) fail(context, "session refused: $it") } }
                    // Closed between the check and here: close() didn't see this camera.
                    if (mine != attempt) {
                        runCatching { camera.close() }
                        if (device === camera) device = null
                    }
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    // The ROM app took it back (its start came after the stop): stopped once more.
                    scope.launch { if (mine == attempt) retryOrFail(context, texture, retry, "camera taken back") }
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    // In use (the ROM app hadn't opened yet when it was stopped, and has since) or a
                    // device fault while it was letting go: once more, unless the camera is disabled.
                    val fatal = error == CameraDevice.StateCallback.ERROR_CAMERA_DISABLED
                    scope.launch { if (mine == attempt) retryOrFail(context, texture, retry && !fatal, "camera error $error") }
                }
            }, handler)
        }.onFailure { e ->
            // Refused at once: the ROM app opened the camera again in between. Once more.
            val busy = e is android.hardware.camera2.CameraAccessException && e.reason == android.hardware.camera2.CameraAccessException.CAMERA_IN_USE
            scope.launch { if (mine == attempt) retryOrFail(context, texture, retry && busy, "open refused: $e") }
        }
    }

    private suspend fun retryOrFail(context: Context, texture: SurfaceTexture, retry: Boolean, why: String) =
        if (retry) openAgain(context, texture, why) else fail(context, why)

    /**
     * The second and last try of this reverse, [why] the first went wrong:
     * Dashwheel's own device closed and let go of, the ROM app stopped once
     * more, the camera opened again on the same surface. Unless reverse ended
     * meanwhile.
     */
    private suspend fun openAgain(context: Context, texture: SurfaceTexture, why: String) {
        retried = "second try after ${sinceStart()} ms ($why)"
        close()
        val mine = attempt
        withTimeoutOrNull(OWN_CLOSE_WAIT_MS) { _closed.first { it } }
        val stopped = stopRomCamera(context)
        if (mine != attempt) return
        if (!stopped) return fail(context, "the car app's camera could not be stopped")
        withTimeoutOrNull(CLOSE_WAIT_MS) { _cameraFree.first { it } }
        if (mine == attempt) open(context, texture, retry = false)
    }

    /**
     * Gives up: the reverse view goes back to drawing over the ROM app's
     * picture, the ROM app started again if it was stopped.
     */
    private fun fail(context: Context, why: String) {
        if (_state.value == State.FAILED) return
        Log.w(TAG, "own picture given up: $why")
        DebugLog.note(context, "Reverse picture given up after ${sinceStart()} ms ($why): ${took()}")
        close()
        // Given up for this reverse. Once reverse is over (it ended while the
        // camera was being taken) there is nothing to give up, and "failed"
        // would only be met by the next reverse, which then didn't even try.
        _state.value = if (reversingNow()) State.FAILED else State.OFF
        if (rom == null && reversingNow()) {
            // A firmware whose camera app Dashwheel can't stop or restart (FYT, Topway...): a try that
            // failed left the driver without a picture for seconds, so it isn't made again until asked for.
            ReverseView.setOwnCamera(context, false)
            android.widget.Toast.makeText(context, R.string.reverse_picture_failed, android.widget.Toast.LENGTH_LONG).show()
        }
        if (romStopped && reversingNow()) {
            romStopped = false
            scope.launch {
                // After the reverse flag is back: the ROM app ignores a start without it.
                restoring?.join()
                runCatching { DockShell.shell(context, "am broadcast -a com.qf.action.BACKCAR_START -p $ROM_APP") }
                    .onFailure { Log.w(TAG, "could not restart the car app's camera", it) }
            }
        }
    }

    /**
     * A small copy of the picture ten times a second while it's live, for
     * the ground map and the camera's measure of how far the car moved
     * ([GroundMemory], [ParkingMotion]).
     */
    private fun sample(view: TextureView) {
        sampler?.cancel()
        sampler = scope.launch {
            val pixels = IntArray(FRAME_W * FRAME_H)
            while (isActive && _state.value == State.LIVE) {
                delay(SAMPLE_MS)
                // Sampled even before the manoeuvre's pose: the live ground behind the car needs no pose.
                if (view.width == 0) continue
                val b = frame ?: Bitmap.createBitmap(FRAME_W, FRAME_H, Bitmap.Config.ARGB_8888).also { frame = it }
                if (runCatching { view.getBitmap(b) }.isFailure) continue
                b.getPixels(pixels, 0, FRAME_W, 0, 0, FRAME_W, FRAME_H)
                val w = view.width.toFloat()
                val h = view.height.toFloat()
                val cal = ReverseView.calibration.value
                // The copy comes as the camera gives it: turned like the picture on screen, under the lines.
                val (flipX, flipY) = flips(cal)
                turnPixels(pixels, FRAME_W, FRAME_H, flipX, flipY)
                withContext(Dispatchers.Default) {
                    GroundMemory.onFrame(pixels, FRAME_W, FRAME_H, w, h, cal) { step ->
                        step?.let { ParkingMotion.cameraStep(it) }
                        ParkingMotion.pose.value
                    }
                }
            }
        }
    }

    /**
     * Watches the first seconds of the live picture: black all along, it is
     * given up ([BLACK_GIVE_UP_MS]); one frame with something in it and the
     * watch ends.
     */
    private fun checkBlack(context: Context, view: TextureView) {
        blackCheck?.cancel()
        val mine = attempt
        blackCheck = scope.launch {
            val small = Bitmap.createBitmap(CHECK_W, CHECK_H, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(CHECK_W * CHECK_H)
            val liveAt = SystemClock.elapsedRealtime()
            try {
                while (isActive && mine == attempt && _state.value == State.LIVE) {
                    delay(BLACK_CHECK_MS)
                    if (view.width == 0 || runCatching { view.getBitmap(small) }.isFailure) continue
                    small.getPixels(pixels, 0, CHECK_W, 0, 0, CHECK_W, CHECK_H)
                    if (!isBlackPicture(pixels)) return@launch
                    if (SystemClock.elapsedRealtime() - liveAt >= BLACK_GIVE_UP_MS) {
                        if (mine == attempt) fail(context, "the picture stayed black: no signal on camera $CAMERA_ID")
                        return@launch
                    }
                }
            } finally {
                small.recycle()
            }
        }
    }

    private fun sinceStart() = SystemClock.elapsedRealtime() - startedAt

    /** How this reverse's take went so far, for the debug log. */
    private fun took(): String {
        val had = if (romHadAt == 0L) "car app never took the camera" else "car app took the camera after ${romHadAt - startedAt} ms"
        val let = if (romLetGoAt == 0L) "never let go" else "let go after ${romLetGoAt - startedAt} ms"
        // A slow stop is the car app's, or the root shell's queue: told apart from a slow camera.
        val stop = if (stopTookMs >= 1_000) "stop command took $stopTookMs ms" else null
        return listOfNotNull(opened, had, let, stop, retried).joinToString(", ")
    }

    /** Ends this try at the picture; [texture], the view's surface when it is going, is released once the camera is closed. */
    private fun close(texture: SurfaceTexture? = null) {
        attempt++
        stopMirror()
        liveView = null
        sampler?.cancel()
        sampler = null
        blackCheck?.cancel()
        blackCheck = null
        opening?.cancel()
        opening = null
        watchdog?.cancel()
        watchdog = null
        val s = session
        val d = device
        val sf = surface
        session = null
        device = null
        surface = null
        if (s == null && d == null && sf == null) {
            // On the camera's thread, behind a close still running there: its surface wraps this texture.
            val t = texture ?: return
            thread?.let { Handler(it.looper).post { t.release() } } ?: t.release()
            return
        }
        // Closing the camera waits for its driver, a second or more on some units:
        // on the camera's own thread, or the screen hangs on the last frame after
        // reverse ends (#109). The next open waits for it ([_closed]).
        _closed.value = false
        val release = Runnable {
            runCatching { s?.close() }
            runCatching { d?.close() }
            sf?.release()
            texture?.release()
            _closed.value = true
        }
        thread?.let { Handler(it.looper).post(release) } ?: release.run()
    }
}

/**
 * The picture size asked of the camera: [wantW] x [wantH] (the ROM app's
 * 1080p stream) when [offered]; else the largest offered that fits in it,
 * the car app's resolution setting having put the stream at 720p or 480p;
 * else the smallest offered. Nothing offered (an older driver that lists no
 * sizes): what was wanted, as before.
 */
internal fun pictureSize(offered: List<Pair<Int, Int>>, wantW: Int = ReverseCamera.WIDTH, wantH: Int = ReverseCamera.HEIGHT): Pair<Int, Int> {
    if (offered.isEmpty() || (wantW to wantH) in offered) return wantW to wantH
    return offered.filter { it.first <= wantW && it.second <= wantH }.maxByOrNull { it.first * it.second }
        ?: offered.minByOrNull { it.first * it.second }!!
}

/** The camera's picture, full screen under the lines, turned the way the car app turns it. */
@Composable
internal fun ReverseCameraPicture(modifier: Modifier = Modifier) {
    val calibration by ReverseView.calibration.collectAsState()
    // Read again as each reverse starts (attach): the picture follows.
    ReverseCamera.romTurn.collectAsState().value
    val (flipX, flipY) = ReverseCamera.flips(calibration)
    AndroidView(
        factory = { ctx -> TextureView(ctx).also { ReverseCamera.attach(ctx, it) } },
        modifier = modifier,
        update = { view ->
            view.scaleX = if (flipX) -1f else 1f
            view.scaleY = if (flipY) -1f else 1f
        },
        onRelease = { ReverseCamera.detach() }
    )
}

/**
 * How the car app turns the camera's picture (its BaseBackCarView.AdjustMirror):
 * 0 as it comes, 1 left to right, 2 upside down, 3 both, from its [setting]
 * (persist.sys.backcar_mirror). On the Unisoc [platform]s, the K706's among
 * them, the left-right half counts the other way: 0 there is turned left to
 * right, the way a reversing camera is looked at.
 */
internal fun romMirror(setting: Int, platform: String): Int {
    val turn = setting.takeIf { it in 0..3 } ?: 0
    return if (UNISOC_PLATFORMS.any { it in platform }) turn xor 1 else turn
}

private val UNISOC_PLATFORMS = listOf("7862", "8581", "7861", "7870")

/**
 * Whether a picture's [pixels] (ARGB) are a camera with no signal: every one
 * of them all but black. A dark scene at night still has the reversing
 * lights, the sensor's noise and the camera's own date stamp in it.
 */
internal fun isBlackPicture(pixels: IntArray, threshold: Int = 16): Boolean = pixels.all { p ->
    val r = (p shr 16) and 0xFF
    val g = (p shr 8) and 0xFF
    val b = p and 0xFF
    maxOf(r, g, b) <= threshold
}

/** Turns a [w] x [h] picture's [pixels] in place: left to right with [flipX], upside down with [flipY]. */
internal fun turnPixels(pixels: IntArray, w: Int, h: Int, flipX: Boolean, flipY: Boolean) {
    if (flipX) for (y in 0 until h) {
        var a = y * w
        var b = a + w - 1
        while (a < b) {
            val t = pixels[a]; pixels[a] = pixels[b]; pixels[b] = t
            a++; b--
        }
    }
    if (flipY) for (y in 0 until h / 2) {
        val top = y * w
        val bottom = (h - 1 - y) * w
        for (x in 0 until w) {
            val t = pixels[top + x]; pixels[top + x] = pixels[bottom + x]; pixels[bottom + x] = t
        }
    }
}

/**
 * The ROM app's views after reverse, as its settings hold them: the front
 * camera for a few seconds ([frontTime] above 0, persist.sys.foresight_time)
 * and the right camera ([rightCamera]). Either makes its reverse stop switch
 * the video chip away and keep the camera, so Dashwheel turns them [off] for
 * its own stop and puts them [back] right after.
 */
internal class RomAfterReverse(frontTime: String?, rightCamera: String?) {
    private val front = frontTime?.trim()?.toIntOrNull()?.takeIf { it > 0 }
    private val right = rightCamera?.trim() == "true"

    val off: List<String> = listOfNotNull(
        front?.let { "setprop $FRONT_TIME 0" },
        if (right) "setprop $RIGHT_CAMERA false" else null
    )
    val back: List<String> = listOfNotNull(
        front?.let { "setprop $FRONT_TIME $it" },
        if (right) "setprop $RIGHT_CAMERA true" else null
    )

    companion object {
        const val FRONT_TIME = "persist.sys.foresight_time"
        const val RIGHT_CAMERA = "persist.sys.right.camera"
    }
}
