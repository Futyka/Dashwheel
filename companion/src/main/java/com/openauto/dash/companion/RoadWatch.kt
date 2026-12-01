package com.openauto.dash.companion

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.core.content.ContextCompat
import com.openauto.dash.link.RoadScene
import com.openauto.dash.link.RoadSketch
import com.openauto.dash.roadwatch.DrawnRoad
import com.openauto.dash.roadwatch.GroundPlace
import com.openauto.dash.roadwatch.LightColour
import com.openauto.dash.roadwatch.RoadPicture
import com.openauto.dash.roadwatch.Seen
import com.openauto.dash.roadwatch.Surroundings
import com.openauto.dash.roadwatch.Thing
import com.openauto.dash.roadwatch.ThingKind
import com.openauto.dash.roadwatch.ThingTracker
import com.openauto.dash.roadwatch.VehicleKind
import com.openauto.dash.roadwatch.WallPhoto
import com.openauto.dash.roadwatch.HorizonLearner
import com.openauto.dash.roadwatch.LaneFinder
import com.openauto.dash.roadwatch.Mount
import com.openauto.dash.roadwatch.PlacedVehicle
import com.openauto.dash.roadwatch.LaneState
import com.openauto.dash.roadwatch.LaneTracker
import com.openauto.dash.roadwatch.Lead
import com.openauto.dash.roadwatch.horizonLookAt
import com.openauto.dash.roadwatch.LeadTracker
import com.openauto.dash.roadwatch.Luma
import com.openauto.dash.roadwatch.RoadBand
import com.openauto.dash.roadwatch.RoadRules
import com.openauto.dash.roadwatch.RoadWarning
import com.openauto.dash.roadwatch.SignFinder
import com.openauto.dash.roadwatch.SignKind
import com.openauto.dash.roadwatch.Upright
import com.openauto.dash.roadwatch.VehicleTracker
import java.nio.ByteBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/*
 * Road watch on the phone: the camera's frames, read one at a time as they
 * come ([analyze], on the camera's own thread), turned into what the road
 * ahead holds (the lane from LaneFinder, the vehicle ahead from the detector
 * and LeadTracker), shown on the phone's screen and sent to the linked car
 * about ten times a second as a [RoadScene]. The car decides what to warn
 * about; with no car linked, the phone warns on its own screen, with a beep.
 */

/** What the phone's screen draws over the camera's picture. */
data class RoadView(
    /** The upright frame's shape, to place the drawing over the picture. */
    val frameW: Int = 4,
    val frameH: Int = 3,
    val band: RoadBand = RoadBand(),
    val lane: LaneState = LaneState(),
    val lead: Lead? = null,
    val warning: RoadWarning? = null,
    val vehicles: Boolean = false,
    val speedKmh: Float? = null,
    /** Frames read a second. */
    val fps: Int = 0,
    /** The driver has put the horizon line where it belongs, once: the hint to do so is no longer shown. */
    val horizonSet: Boolean = true,
    /** The speed limit last read off a sign, km/h. */
    val signKmh: Int? = null,
    /** The sign ending the limit was just passed: shown for a moment in the limit's place. */
    val signEnd: Boolean = false,
    /** The camera's view across the picture's height, degrees: where gravity puts the horizon in it. */
    val vfovDeg: Float = 46f,
    /** While the driver places the phone: where the dashboard starts and how much of the side the pillar covers ([Mount]). */
    val dashboardTop: Float? = null,
    val pillar: Float? = null,
    /** The road is dark (night): the camera is told to expose a little less, so oncoming lights don't wash out the car ahead's. */
    val dark: Boolean = false,
    /** Every vehicle found, placed on the road for the drawn view ([DrawnRoad]). */
    val placed: List<PlacedVehicle> = emptyList(),
    /** The road as the 3D road draws it ([DrawnScene]), while the car's Experimental features are on. */
    val picture: RoadPicture = RoadPicture()
)

class RoadWatch(context: Context) : ImageAnalysis.Analyzer {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile var band = RoadBand(horizonY = prefs.getFloat(KEY_HORIZON, 0.5f), bonnetY = prefs.getFloat(KEY_BONNET, RoadBand().bonnetY))
        private set
    /** The dashboard's top found when the phone was placed, not yet in [band], which the camera's thread alone writes. */
    @Volatile private var newBonnet: Float? = null
    /** The driver is placing the phone: the picture is looked at for the dashboard and the pillar. */
    @Volatile var placing = false
    private var dashboardTop: Float? = null
    private var pillar: Float? = null
    /** The horizon, learned from where the lane's lines meet while the car drives on; the driver's drag sets where it starts. */
    private val horizon = HorizonLearner(band.horizonY)
    /** A drag not yet handed to [horizon], which the camera's thread alone touches. */
    @Volatile private var dragged: Float? = null
    /**
     * The frame stands taller than wide: the phone upright in its holder.
     * Its width then spans the camera's narrower side, and the car sits
     * elsewhere in it, so the upright phone has its own view and its own
     * learned place in the lane.
     */
    private var tall = false
    private var lanes = LaneTracker(prefs.getFloat(KEY_CAR_X, 0.5f))
    private val leads = LeadTracker(prefs.getFloat(KEY_HFOV, DEFAULT_HFOV))
    @Volatile private var hfovWide = prefs.getFloat(KEY_HFOV, DEFAULT_HFOV)
    @Volatile private var hfovTall = prefs.getFloat(KEY_HFOV_TALL, DEFAULT_HFOV_TALL)
    private val rules = RoadRules()
    private var detector: RoadDetector? = null
    /** Speed-limit signs: found every few frames, their number read by ML Kit. */
    private val signs = SignReader(app, SignReader.dir(app))
    private var frameCount = 0L
    /** A sign was seen: until then, signs are looked for on every frame, not every few. */
    private var signBurstUntil = 0L
    /** How long each part of a frame takes, ms (running averages): for the speed report. */
    private val took = FloatArray(4)
    /** The detector looks at the horizon closely every other frame; the tracker carries each vehicle over the frames a look misses it. */
    private var horizonLook = false
    /** Night, from the road's brightness: on under [DARK_LUMA] for a while, off again over [LIGHT_LUMA]. */
    private var dark = false
    private var darkSince = -1L
    private var lightSince = -1L
    private val tracks = VehicleTracker()
    @Volatile private var detectorTried = false
    /**
     * The first frames time the vehicle finder on the graphics chip, the next
     * ones on the processor, and the faster stays: on the S25 in a warm car
     * the graphics chip took 106 ms a frame (2026-10-26), against 48 ms cool.
     */
    private var trial = Trial.GPU
    private var trialFrames = 0
    private var gpuMs = 0f
    private enum class Trial { GPU, CPU, DONE }

    private val _view = MutableStateFlow(RoadView())
    val view: StateFlow<RoadView> = _view

    /** The road recorder running beside it, when the driver turned it on: it gets the position, the frames' rotation, and the collision warning. */
    @Volatile var recorder: RoadRecorder? = null

    private var sentAt = 0L
    private var frames = 0
    private var framesSince = 0L
    private var fps = 0
    private var beeper: ToneGenerator? = null
    private var shownWarning: RoadWarning? = null

    @Volatile private var speedKmh: Float? = null
    @Volatile private var speedAt = 0L
    /** Where the GPS last put the car, for the map under the 3D road, and the way it was last heading. */
    @Volatile private var fix: Location? = null
    @Volatile private var bearing: Float? = null
    /** What the detector saw beside the vehicles in the last frame, and those things followed from frame to frame. */
    private val beside = ArrayList<Seen>()
    private val things = ThingTracker()
    private val oncoming = com.openauto.dash.roadwatch.Oncoming()
    private var travelledM = 0f
    /** A test with the phone standing still: a video is watched, not the road. */
    private var desk = false
    /** The lanes beside the car's own, learned from where traffic drives, and the stretch of road they are of. */
    private val laneLearner = com.openauto.dash.roadwatch.LaneLearner()
    private var lanesCell: String? = null
    /** The car is off the road, in a car park or a yard ([Surroundings.offRoad]), and since when the GPS has had it far from any. */
    @Volatile private var offRoad = false
    private var farSince = 0L
    private var lanesSector = -1
    private var frameAt = 0L
    private var sketchAt = 0L
    private var locations: LocationManager? = null
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            speedKmh = if (location.hasSpeed()) location.speed * 3.6f else null
            speedAt = SystemClock.elapsedRealtime()
            // The heading only while the car moves: standing still, the GPS's is noise.
            if (location.hasBearing() && location.speed > MOVING_MPS) bearing = location.bearing
            fix = location
            recorder?.location(location)
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    /** The camera's view across its long side ([wideDeg]) and its short one ([tallDeg]), once the camera is known. */
    fun fieldOfView(wideDeg: Float, tallDeg: Float) {
        hfovWide = wideDeg
        hfovTall = tallDeg
        prefs.edit().putFloat(KEY_HFOV, wideDeg).putFloat(KEY_HFOV_TALL, tallDeg).apply()
    }

    /** Which way gravity pointed in the phone when the driver last placed it; null until placed once. */
    fun placedUp(): FloatArray? =
        prefs.getString(KEY_PLACED_UP, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 3 }?.toFloatArray()

    /** The driver placed the phone with gravity pointing [up] in it: turned from there, it has moved. */
    fun placed(up: FloatArray) {
        prefs.edit().putString(KEY_PLACED_UP, up.joinToString(",")).apply()
        PhoneHeading.reference = up
    }

    /** Since when the phone has been turned in its holder past where it was placed; -1 while it sits as placed. */
    private var tiltedSince = -1L

    /** Where the dashboard starts in the picture, found when the phone was placed: the road's lines stop there. */
    fun setBonnet(y: Float) {
        newBonnet = y.coerceIn(0.6f, 0.95f)
        prefs.edit().putFloat(KEY_BONNET, newBonnet!!).apply()
    }

    /** The driver moved the horizon line on the screen. */
    fun setHorizon(y: Float) {
        band = band.copy(horizonY = y.coerceIn(0.25f, 0.7f))
        dragged = band.horizonY
        horizonSet = true
        prefs.edit().putFloat(KEY_HORIZON, band.horizonY).putBoolean(KEY_HORIZON_SET, true).apply()
    }

    @Volatile private var horizonSet = prefs.getBoolean(KEY_HORIZON_SET, false)

    @SuppressLint("MissingPermission")
    fun start() {
        BuildingLooks.load(app)
        BuildingWalls.load(app)
        RoadLanes.load(app)
        val ok = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val lm = app.getSystemService(LocationManager::class.java)
        if (ok && lm != null && locations == null) {
            runCatching { lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, Looper.getMainLooper()) }
                .onSuccess { locations = lm }
        }
        PhoneHeading.reference = placedUp()
        PhoneHeading.start(app)
    }

    /** The camera stopped: nothing more goes to the car, and the car's warnings end with the scenes. */
    fun stop() {
        locations?.let { runCatching { it.removeUpdates(listener) } }
        locations = null
        RoadSigns.clear()
        PhoneHeading.stop(app)
        // The horizon only once learned: a few seconds of single sightings would start the next drive
        // there, and a wrong start keeps away the lines that would correct it. A drag saves itself.
        val edit = prefs.edit().putFloat(carXKey(tall), lanes.carX)
        if (horizon.settled) edit.putFloat(KEY_HORIZON, band.horizonY)
        edit.apply()
        rules.clear()
        lanes.reset()
        mapHeld = null
        lean = 0f
        tracks.forget()
        leads.forget()
        things.reset()
        oncoming.reset()
        laneLearner.reset()
        lanesCell = null
        beeper?.release()
        beeper = null
        shownWarning = null
    }

    /** Called again (the camera's thread) once the model arrives: the next frame opens it. */
    fun modelArrived() {
        detectorTried = false
    }

    fun close() {
        stop()
        detector?.close()
        detector = null
        signs.close()
    }

    override fun analyze(image: ImageProxy) {
        try {
            val plane = image.planes[0]
            read(plane.buffer, image.width, image.height, plane.rowStride, image.imageInfo.rotationDegrees)
        } finally {
            image.close()
        }
    }

    /**
     * Road watch tried at a desk, with no car: the camera pointed at a road video on a screen, or a video file in the
     * camera's place ([RoadWatchActivity]). The car is taken to drive at [TEST_KMH] (the phone's GPS stands still), the
     * phone's tilt holds nothing back, and the drawn views are offered without a car to say so.
     */
    @Volatile var test = false

    /**
     * In a test, the angle the picture is taken to span: the video's own camera's (a dashcam's is wide, 100° and more),
     * narrowed by how much of the phone's picture the video fills, not the phone's lens's. With the phone's 66° a car
     * 20 m ahead in such a video reads 80 m, and past 120 m nothing is drawn.
     */
    @Volatile var testHfov = TEST_HFOV

    /** A frame of the video under test: RGBA, upright, on the frames' thread like the camera's. */
    fun videoFrame(rgba: ByteBuffer, width: Int, height: Int, rowStride: Int) = read(rgba, width, height, rowStride, 0)

    private fun read(buffer: ByteBuffer, w: Int, h: Int, rowStride: Int, rotation: Int) {
        val now = SystemClock.elapsedRealtime()
        val started = SystemClock.elapsedRealtimeNanos()
        newBonnet?.let {
            band = band.copy(bonnetY = it)
            newBonnet = null
        }
        val band = band
        if (!detectorTried) {
            detectorTried = true
            detector?.close()
            detector = RoadDetector.open(app)
            trial = if (detector?.onGpu == true) Trial.GPU else Trial.DONE
            trialFrames = 0
        }
        val uprightW = Upright.width(w, h, rotation)
        val uprightH = Upright.height(w, h, rotation)
        // The phone turned upright, or back: the other view, and the other learned place in the lane.
        val isTall = uprightH > uprightW
        if (isTall != tall) {
            prefs.edit().putFloat(carXKey(tall), lanes.carX).apply()
            tall = isTall
            lanes = LaneTracker(prefs.getFloat(carXKey(tall), 0.5f))
            tracks.forget()
            leads.forget()
        }
        // A test taken on the road: the GPS says the phone moves, so the lens, the speed and the map are the real ones.
        desk = test && speedKmh?.takeIf { now - speedAt < SPEED_FRESH_MS }?.let { it > MOVING_MPS * 3.6f } != true
        val hfov = if (desk) testHfov else if (tall) hfovTall else hfovWide
        leads.hfovDeg = hfov
        leads.aspect = uprightH.toFloat() / uprightW
        recorder?.rotation(rotation)

        val luma = Luma.fromRgba(buffer, w, h, rowStride, rotation, LUMA_WIDTH)
        night(luma, band, now)
        if (placing && frameCount % PLACING_EVERY == 0L) {
            dashboardTop = Mount.dashboardTop(luma, band.horizonY)
            pillar = Mount.pillar(luma, band.horizonY)
        } else if (!placing) {
            dashboardTop = null
            pillar = null
        }
        val speed = if (desk) TEST_KMH else speedKmh?.takeIf { now - speedAt < SPEED_FRESH_MS }
        val steady = speed != null && speed >= LEARN_KMH
        val vehicles = detector
        val beforeVehicles = SystemClock.elapsedRealtimeNanos()
        // The vehicles first: the lane is looked for around them, not on them.
        val found = vehicles?.detect(buffer, w, h, rowStride, rotation, (band.horizonY + band.bonnetY) / 2, band.horizonY.takeIf { horizonLook }, beside.also { it.clear() }.takeIf { RoadTelemetry.experimental.value })
            ?.let { tracks.update(it, now) }
        horizonLook = horizonLookAt(frameCount + 1)
        if (vehicles != null && trial != Trial.DONE && ++trialFrames >= TRIAL_FRAMES) {
            trialFrames = 0
            if (trial == Trial.GPU) {
                gpuMs = vehicles.runMs
                vehicles.close()
                detector = RoadDetector.open(app, onGpu = false)
                trial = Trial.CPU
            } else {
                // The processor's time against the graphics chip's: back to the chip if it was faster.
                if (gpuMs < vehicles.runMs) {
                    vehicles.close()
                    detector = RoadDetector.open(app, onGpu = true)
                }
                RoadStats.trial(gpuMs, vehicles.runMs)
                trial = Trial.DONE
            }
        }
        val beforeSigns = SystemClock.elapsedRealtimeNanos()
        // A round red sign big enough to read: the biggest one goes to the reader. Once one is seen, every
        // frame is looked at for a while: at 80 km/h a sign is big enough to read for under a second.
        // The sign that ends a limit needs no reading: seen, it goes to the reader's count straight away.
        if (frameCount++ % SIGN_EVERY == 0L || now < signBurstUntil) {
            val spots = SignFinder.find(buffer, w, h, rowStride, rotation, band.bonnetY)
                .filter { it.kind == SignKind.END || it.sidePx >= SignFinder.MIN_SIDE_PX }
            if (spots.isNotEmpty()) signBurstUntil = now + SIGN_BURST_MS
            spots.filter { it.kind == SignKind.LIMIT }.maxByOrNull { it.sidePx }?.let { signs.read(buffer, w, h, rowStride, rotation, it) }
            if (spots.any { it.kind == SignKind.END }) signs.sawEnd()
        }
        val beforeLane = SystemClock.elapsedRealtimeNanos()
        // Only the sure vehicles hide the road from the lane finder: a doubtful box would take a line with it.
        val sighting = LaneFinder.find(luma, band, lanes.carX, hfov, found.orEmpty().filter { it.score >= VehicleTracker.HIGH }.map { it.box })
        val lane = lanes.update(sighting, now, learn = steady && lanes.laneWidth > 0f)
        dragged?.let {
            horizon.set(it)
            dragged = null
        }
        this.band = band.copy(horizonY = horizon.update(sighting, now, learn = steady))
        // Learned: the driver no longer needs telling to drag the line.
        if (horizon.settled && !horizonSet) {
            horizonSet = true
            prefs.edit().putFloat(KEY_HORIZON, band.horizonY).putBoolean(KEY_HORIZON_SET, true).apply()
        }
        val lead = found?.let { leads.update(it, lane, band, lanes.carX, now) }

        val scene = RoadScene(
            offset = lane.offset,
            lines = lane.lines,
            leadM = lead?.distanceM,
            closingMps = lead?.closingMps,
            ttcS = lead?.ttcS,
            leadKind = lead?.kind?.name?.lowercase(),
            speedKmh = speed,
            vehicles = vehicles != null,
            signKmh = RoadSigns.fresh(SIGN_SEND_MS, now),
            signEnd = RoadSigns.endFresh(SIGN_SEND_MS, now),
            // By the frame before's picture: the lights are read after the scene is made.
            greenAhead = _view.value.picture.greenAhead
        )
        if (now - sentAt >= SEND_EVERY_MS) {
            sentAt = now
            LinkServer.send(scene)
        }
        // The phone turned in its holder since it was placed: the picture no longer shows the road as set up,
        // so nothing is warned of until it sits as placed again (the guide comes up once the car stands).
        // Gravity also leans with braking, pulling away and bends, so the hold only starts once the
        // gyroscope saw the phone itself turn (half the angle: what it saw fades over two seconds).
        val tilted = (PhoneHeading.tiltDeg ?: 0f) > Mount.MOVED_DEG
        val turned = (PhoneHeading.turnedDeg ?: 0f) >= Mount.MOVED_DEG / 2
        tiltedSince = if (!tilted) -1L else if (tiltedSince >= 0) tiltedSince else if (turned) now else -1L
        val held = !test && tiltedSince >= 0 && now - tiltedSince >= HELD_AFTER_MS
        if (held) rules.clear()
        val warning = if (held) null else rules.update(scene, null, false, now)
        warnHere(warning)

        // The 3D road, while the car's Experimental features are on: the vehicles where the drawn road puts them, what stands
        // beside them put on the road in metres, a traffic light's lit lamp read off the frame, and the map under it all.
        travelledM = (travelledM + (speed ?: 0f) / 3.6f * ((now - frameAt).coerceIn(0L, 500L) / 1000f)) % 9_000f
        frameAt = now
        // The car's own bonnet or dashboard, taken for a vehicle (low in the picture, or wide and at its foot): not drawn,
        // or the 3D road shows a second car on the driver's own.
        val own = found.orEmpty().filter { (it.box.top + it.box.bottom) / 2 > band.bonnetY || (it.box.width > 0.6f && it.box.bottom > 0.97f) }.map { it.id }.toSet()
        val placed = DrawnRoad.place(found.orEmpty(), lead, band, lanes.carX, hfov).filter { it.id !in own }
        val picture = if (!RoadTelemetry.experimental.value) RoadPicture() else {
            val aspect = uprightH.toFloat() / uprightW
            val boxes = found.orEmpty().associateBy { it.id }
            val seen = beside.filter { it.plausible(aspect) }.mapNotNull { s ->
                when (s.kind) {
                    // Someone in or on a vehicle (a rider, a driver through the glass) is drawn with it, not standing on the road.
                    ThingKind.PERSON -> s.takeIf { found.orEmpty().none { v -> s.box.centerX in v.box.left..v.box.right && (s.box.top + s.box.bottom) / 2 in v.box.top..v.box.bottom } }
                    ThingKind.TRAFFIC_LIGHT -> s.copy(light = LightColour.of { fx, fy ->
                        val u = ((s.box.left + fx * s.box.width) * uprightW).toInt().coerceIn(0, uprightW - 1)
                        val v = ((s.box.top + fy * s.box.height) * uprightH).toInt().coerceIn(0, uprightH - 1)
                        val i = Upright.index(u, v, w, h, rowStride, rotation)
                        ((buffer.get(i).toInt() and 255) shl 16) or ((buffer.get(i + 1).toInt() and 255) shl 8) or (buffer.get(i + 2).toInt() and 255)
                    })
                    else -> s
                }
            }
            // At a desk the speed is a guess, and the video's car may well drive slower: half of it, so a car that comes is not
            // taken for a parked one.
            val ownMps = (speed ?: 0f) / 3.6f * if (desk) 0.5f else 1f
            val mapNow = mapAround(speed, now)
            val drawn = RoadPicture(
                placed.map { p ->
                    // Aside by the lane's own lines where they are seen: the bearing times the distance puts a car a lane off
                    // as soon as the camera is turned a little. The vehicle the warnings follow is in the lane by definition.
                    val lined = boxes[p.id]?.let { GroundPlace.aside(it.box, band, lane) }
                    // Straight on where the map's road has bent well away, it stands beside the road (in a drive, on a verge):
                    // not the vehicle ahead, and drawn where it stands rather than on the bend.
                    val bend = if (p.lead && lined == null) mapNow?.bendAt(p.aheadM) ?: 0f else 0f
                    val leads = p.lead && kotlin.math.abs(bend) <= OFF_BEND_M
                    val side = lined ?: if (leads) 0f else if (p.lead) -bend else p.sideM
                    // The vehicle ahead is taken to come only when it closes much faster than a stopped one would.
                    // Turned across the road (crossing, turning off, parked aslant), by how wide its outline is.
                    val kind = ThingKind.of(p.kind)
                    val turn = boxes[p.id]?.let { oncoming.turn(p.id, kind, it.box.width / (it.box.height * aspect) * kind.heightM, side, p.aheadM, now) } ?: 0f
                    // Its distance was read off its width as a tail's: turned, it shows more, and is that much further.
                    val wider = if (leads) 1f else com.openauto.dash.roadwatch.Turned.wider(kind, turn)
                    val ahead = p.aheadM * wider
                    // Aside by its bearing, it is that much further aside too: a bus side-on across a car park is not in the car's lane.
                    val aside = if (lined == null) side * wider else side
                    // Off the road, in a car park, nothing is traffic: none comes, none is the vehicle ahead.
                    val towards = oncoming.update(p.id, ahead, aside, if (leads) (speed ?: 0f) / 3.6f * 1.5f else ownMps, now) && !offRoad
                    val van = p.kind == VehicleKind.CAR && boxes[p.id]?.let { oncoming.tall(p.id, it.box.height / it.box.width * aspect, it.box.left < 0.01f || it.box.right > 0.99f) } == true
                    // One that comes drives the other lane, wherever its small far box seemed to stand; it is not the vehicle ahead.
                    // (Not one seen side-on: it crosses the road where it is.)
                    val lane = towards && kotlin.math.abs(turn) < 0.5f
                    Thing(if (van) ThingKind.VAN else kind, if (lane) minOf(aside, -RoadPicture.LANE_M) else aside, ahead, lead = leads && !towards && !offRoad, oncoming = towards, turn = turn, id = p.id)
                } + things.update(
                    // A person whose height and feet give different distances is not one to draw on the road.
                    seen.map { it to GroundPlace.of(it.box, it.kind, band, lane, lanes.carX, hfov, aspect) }.filter { (s, at) -> s.kind != ThingKind.PERSON || at.sure },
                    null, now
                ),
                lane.offset, lane.left != null, lane.right != null, warning, travelledM,
                around = mapNow?.let { map ->
                    val half = Math.tan(Math.toRadians(hfov / 2.0)).toFloat()
                    val view = WallPhoto.View(lanes.carX, band.horizonY, half, aspect)
                    // A photo only by day and while the GPS knows where the car is and which way it heads.
                    val clear = !dark && bearing != null && (fix?.takeIf { it.hasAccuracy() }?.accuracy ?: 99f) <= PHOTO_ACCURACY_M
                    map.copy(buildings = map.buildings.map { b ->
                        if (clear && b.id != 0L) WallPhoto.best(b, view)?.let { p ->
                            // Wider than the one held, and no vehicle before the wall.
                            if (BuildingWalls.wanted(b.id, p.width) && found.orEmpty().none { it.box.right > p.left && it.box.left < p.right && it.box.bottom > p.top && it.box.top < p.bottom }) {
                                BuildingWalls.save(b.id, p.wall, p.width, WallPhoto.sample(b, p.wall, view) { u, v ->
                                    val i = Upright.index((u * uprightW).toInt().coerceIn(0, uprightW - 1), (v * uprightH).toInt().coerceIn(0, uprightH - 1), w, h, rowStride, rotation)
                                    ((buffer.get(i).toInt() and 255) shl 16) or ((buffer.get(i + 1).toInt() and 255) shl 8) or (buffer.get(i + 2).toInt() and 255)
                                })
                            }
                        }
                        // Its colour is asked of the camera only where the map doesn't give it.
                        if (b.id != 0L && b.look == 0 && BuildingLooks.of(b.id) == 0) {
                            // Where the map puts it in the camera's picture: its middle, two metres above the camera.
                            val x = b.ring.filterIndexed { i, _ -> i % 2 == 0 }.average().toFloat()
                            val z = b.ring.filterIndexed { i, _ -> i % 2 == 1 }.average().toFloat()
                            val u = lanes.carX + x / (z * 2 * half)
                            val v = band.horizonY - 2f / (z * 2 * half) / aspect
                            // Near enough to fill some of the picture, in it, and no vehicle in front of it.
                            if (z in LOOK_FROM_M..LOOK_TO_M && u in 0.04f..0.96f && v > 0.04f && found.orEmpty().none { u in it.box.left..it.box.right && v in it.box.top..it.box.bottom }) {
                                var r = 0; var g = 0; var bl = 0
                                for (dy in -1..1) for (dx in -1..1) {
                                    val i = Upright.index(((u + dx * 0.01f) * uprightW).toInt().coerceIn(0, uprightW - 1), ((v + dy * 0.01f) * uprightH).toInt().coerceIn(0, uprightH - 1), w, h, rowStride, rotation)
                                    r += buffer.get(i).toInt() and 255; g += buffer.get(i + 1).toInt() and 255; bl += buffer.get(i + 2).toInt() and 255
                                }
                                BuildingLooks.saw(b.id, (r / 9 shl 16) or (g / 9 shl 8) or (bl / 9))
                            }
                        }
                        b.copy(look = if (b.look != 0) b.look else BuildingLooks.of(b.id), photo = BuildingWalls.wallOf(b.id))
                    })
                }.let { steadied(it, lane, Math.tan(Math.toRadians(hfov / 2.0)).toFloat(), speed, now) }
            )
            // The road's lanes, with or without lines on it: where vehicles were seen to drive, remembered by stretch of road.
            val heading = bearing
            val cell = if (desk || heading == null) null else fix?.let { RoadLanes.key(it.latitude, it.longitude, heading) }
            if (cell != null && cell != lanesCell) {
                // Turned onto another road: what the last one had does not hold here.
                val sector = RoadLanes.sector(heading!!)
                if (sector != lanesSector) laneLearner.reset()
                lanesSector = sector
                lanesCell = cell
                RoadLanes.of(cell)?.let { laneLearner.known(it.first, it.second) }
            }
            laneLearner.update(if (offRoad) emptyList() else drawn.things.filter { it.kind.vehicle && (it.oncoming || oncoming.drives(it.id, ownMps)) }, now)
            if (cell != null) RoadLanes.learned(cell, laneLearner.lanes(-1), laneLearner.lanes(1))
            drawn.copy(lanesLeft = laneLearner.lanes(-1), lanesRight = laneLearner.lanes(1), lanesLearned = true)
        }
        // To the recorder, for a clip to hold the drawing beside the video.
        if (RoadTelemetry.experimental.value) recorder?.picture(picture, band.horizonY, lanes.carX, hfov)
        // To the linked car's Drawn road tile, a few times a second.
        if (RoadTelemetry.experimental.value && now - sketchAt >= SKETCH_EVERY_MS && LinkServer.state.value is LinkState.Connected) {
            sketchAt = now
            // Without the walls' photos: they are the phone's.
            LinkServer.send(RoadSketch(picture.copy(around = picture.around?.let { a -> a.copy(buildings = a.buildings.map { it.copy(photo = -1) }) })))
        }

        val done = SystemClock.elapsedRealtimeNanos()
        val parts = floatArrayOf((beforeSigns - beforeVehicles) / 1e6f, (beforeLane - beforeSigns) / 1e6f, (done - beforeLane) / 1e6f, (done - started) / 1e6f)
        for (k in took.indices) took[k] = if (took[k] == 0f) parts[k] else took[k] * 0.9f + parts[k] * 0.1f
        frames++
        if (now - framesSince >= 1_000L) {
            fps = frames
            frames = 0
            framesSince = now
            RoadStats.update(fps, vehicles, took) { app.getSystemService(PowerManager::class.java)?.currentThermalStatus ?: -1 }
        }
        _view.value = RoadView(
            frameW = uprightW, frameH = uprightH,
            band = band, lane = lane, lead = lead, warning = warning,
            vehicles = vehicles != null, speedKmh = speed, fps = fps, horizonSet = horizonSet,
            signKmh = RoadSigns.kmh,
            signEnd = RoadSigns.endFresh(SIGN_SHOW_MS, now),
            vfovDeg = if (tall) hfovWide else hfovTall,
            dashboardTop = dashboardTop,
            pillar = pillar,
            dark = dark,
            placed = placed,
            picture = picture
        )
    }

    /** Whether it is night, from the road's mean brightness between the horizon and the bonnet, held a few seconds either way. */
    private fun night(luma: Luma, band: RoadBand, now: Long) {
        val top = (band.horizonY * luma.h).toInt().coerceIn(0, luma.h - 1)
        val bottom = (band.bonnetY * luma.h).toInt().coerceIn(top + 1, luma.h)
        var sum = 0L
        for (y in top until bottom) for (x in 0 until luma.w) sum += luma[x, y]
        val mean = sum / ((bottom - top) * luma.w)
        darkSince = if (mean < DARK_LUMA) (if (darkSince < 0) now else darkSince) else -1L
        lightSince = if (mean > LIGHT_LUMA) (if (lightSince < 0) now else lightSince) else -1L
        if (!dark && darkSince >= 0 && now - darkSince >= NIGHT_FOR_MS) dark = true
        if (dark && lightSince >= 0 && now - lightSince >= NIGHT_FOR_MS) dark = false
    }

    /**
     * The map about the car, in its frame. The GPS says where once a second:
     * between two fixes the car is carried on along its heading at its speed,
     * so the buildings pass smoothly.
     */
    /** The map last drawn and when, and how the camera's lane has been leaning. */
    private var mapHeld: Surroundings? = null
    private var mapHeldAt = 0L
    private var lean = 0f

    /**
     * The road never snaps straight: the map as just read; when it drops out for a moment, the last one moved on by
     * what the car drove since; with no map at all (a test at a desk, no GPS), the bend the lane's lines show.
     */
    private fun steadied(fresh: Surroundings?, lane: LaneState, half: Float, speedKmh: Float?, now: Long): Surroundings? {
        // The lines' lean is followed all along, slowly: one frame's lines shake.
        val l = lane.left
        val r = lane.right
        val seen = if (l != null && r != null) Surroundings.meet(l, r)?.let { (it - lanes.carX) * 2 * half } else null
        lean += ((seen ?: 0f) - lean) * if (seen != null) LEAN_EASE else LEAN_EASE / 4
        if (fresh != null) {
            mapHeld = fresh
            mapHeldAt = now
            return fresh
        }
        mapHeld?.takeIf { now - mapHeldAt < MAP_HOLD_MS }?.let { return it.movedOn((speedKmh ?: 0f) / 3.6f * (now - mapHeldAt) / 1000f) }
        return if (kotlin.math.abs(lean) > LEAN_MIN) Surroundings.bending(lean) else null
    }

    private fun mapAround(speedKmh: Float?, now: Long): Surroundings? {
        // At a desk the map is not the video's road.
        if (desk) return null
        val at = fix ?: return null
        val age = now - speedAt
        if (age > FIX_FRESH_MS) return null
        var lat = at.latitude
        var lon = at.longitude
        val heading = bearing
        if (heading != null && speedKmh != null) {
            val moved = speedKmh / 3.6 * (age.coerceAtMost(2_000L) / 1000.0)
            val rad = Math.toRadians(heading.toDouble())
            lat += moved * Math.cos(rad) / 110_574.0
            lon += moved * Math.sin(rad) / (111_320.0 * Math.cos(Math.toRadians(lat)))
        }
        val map = RoadTiles.around(app, lat, lon) ?: return null
        val on = map.around(lat, lon, heading)
        // Off the road: slow, and further from any road than the GPS can be wrong, for a moment. Back on it as soon as the car is near one.
        val far = on == null || on.away > on.halfWidth + OFF_ROAD_M + (at.takeIf { it.hasAccuracy() }?.accuracy ?: OFF_ROAD_M)
        if (far && (speedKmh ?: 0f) < OFF_ROAD_KMH) {
            if (farSince == 0L) farSince = now
            if (now - farSince > OFF_ROAD_AFTER_MS) offRoad = true
        } else {
            farSince = 0L
            if (!far) offRoad = false
        }
        return if (offRoad) map.around(lat, lon, heading, off = true) else on
    }

    /** No car linked: the phone beeps for itself as a warning comes up. A linked car sounds its own. */
    private fun warnHere(warning: RoadWarning?) {
        val before = shownWarning
        shownWarning = warning
        if (warning == null || warning == before) return
        // A collision warning is a moment the recorder keeps, whoever sounds it.
        if (warning == RoadWarning.COLLISION) recorder?.keep("collision")
        if (LinkServer.state.value is LinkState.Connected) return
        val tone = beeper ?: runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 90) }.getOrNull()?.also { beeper = it } ?: return
        when (warning) {
            RoadWarning.COLLISION -> tone.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 1_200)
            RoadWarning.LANE_LEFT, RoadWarning.LANE_RIGHT -> tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 300)
            RoadWarning.TOO_CLOSE, RoadWarning.MOVED_OFF, RoadWarning.GREEN_LIGHT -> tone.startTone(ToneGenerator.TONE_PROP_ACK, 300)
        }
    }

    /** Where the car's place in the lane is kept: the upright phone's apart from the sideways one's. */
    private fun carXKey(tall: Boolean) = if (tall) KEY_CAR_X_TALL else KEY_CAR_X

    private companion object {
        const val PREFS = "road_watch"
        const val KEY_HORIZON = "horizon"
        const val KEY_HORIZON_SET = "horizon_set"
        const val KEY_BONNET = "bonnet"
        const val KEY_PLACED_UP = "placed_up"
        /** While the phone is being placed, the picture is looked at on every this many frames. */
        const val PLACING_EVERY = 5L
        const val KEY_CAR_X = "car_x"
        const val KEY_CAR_X_TALL = "car_x_tall"
        const val KEY_HFOV = "hfov"
        const val KEY_HFOV_TALL = "hfov_tall"
        /** A phone's main camera across its wide side, and its short one, near enough until the camera says. */
        const val DEFAULT_HFOV = 66f
        const val DEFAULT_HFOV_TALL = 51f
        /** The lane is looked for in a picture this wide: plenty for lines, and quick. */
        const val LUMA_WIDTH = 160
        const val SEND_EVERY_MS = 100L
        const val SPEED_FRESH_MS = 3_000L
        /** The speed a test at a desk is taken to be driven at: enough for the lane and the horizon to be learned. */
        const val TEST_KMH = 70f
        const val TEST_HFOV = 115f
        /** A place older than this is no place to draw a map around. */
        const val FIX_FRESH_MS = 5_000L
        /** Off the road: this much further from its middle than the road is wide and the GPS unsure, slower than this, for this long. */
        const val OFF_ROAD_M = 8f
        /** The road bent this far from straight on, a lane and a half: what the camera has straight ahead there is not on it. */
        const val OFF_BEND_M = 5.25f
        const val OFF_ROAD_KMH = 20f
        const val OFF_ROAD_AFTER_MS = 2_000L
        const val MOVING_MPS = 2f
        /** The drawing goes to the car this often: enough to look alive, light on the link. */
        const val SKETCH_EVERY_MS = 200L
        /** The map dropped out: the last one is kept this long, moved on with the car. */
        const val MAP_HOLD_MS = 4_000L
        /** How fast the drawn bend follows the lane lines' lean, and the lean under which the road is drawn straight. */
        const val LEAN_EASE = 0.08f
        const val LEAN_MIN = 0.02f
        /** A building's colour is taken while it is this far ahead: large in the picture, not yet beside the car. */
        /** A wall's photo is taken while the GPS says it is no further off than this. */
        const val PHOTO_ACCURACY_M = 10f
        const val LOOK_FROM_M = 12f
        const val LOOK_TO_M = 70f
        /** Driving steadily on: where the car is in its lane is where the driver keeps it. */
        const val LEARN_KMH = 50f
        /** Signs are looked for on every this many frames: a sign stays in view for a second or more. */
        const val SIGN_EVERY = 3L
        /** A sign's limit goes to the car for this long after it is read; so does the end of one. */
        const val SIGN_SEND_MS = 2_000L
        /** The end sign stays on the phone's screen this long, where the limit was. */
        const val SIGN_SHOW_MS = 4_000L
        /** Once a sign is seen, every frame is looked at for this long. */
        const val SIGN_BURST_MS = 1_500L
        /** Frames the vehicle finder is timed on each of the graphics chip and the processor. */
        const val TRIAL_FRAMES = 40
        /** Turned this long: moved in its holder, not shaken over a bump. */
        const val HELD_AFTER_MS = 1_000L
        /** The road's mean brightness (0..255) under which it is night, and over which it is day again. */
        const val DARK_LUMA = 50
        const val LIGHT_LUMA = 80
        /** Either way for this long: a tunnel or a bright shop front doesn't flip the exposure. */
        const val NIGHT_FOR_MS = 5_000L
    }
}

/** How Road watch last ran, for the driver's computer ([ClipServer], GET /roadwatch): its speed and where the model ran. */
object RoadStats {
    @Volatile private var fps = 0
    @Volatile private var runMs = 0f
    @Volatile private var gpu: Boolean? = null
    @Volatile private var at = 0L
    /** Vehicles, signs, lane and the rest, the whole frame, ms. */
    @Volatile private var took = FloatArray(4)
    /** The vehicle finder's time on the graphics chip and on the processor when Road watch started, ms. */
    @Volatile private var gpuMs = 0f
    @Volatile private var cpuMs = 0f
    /** The camera's zoom. */
    @Volatile var zoom = 1f
    private val minutes = RoadMinutes()

    fun trial(gpuMs: Float, cpuMs: Float) {
        this.gpuMs = gpuMs
        this.cpuMs = cpuMs
    }

    /** [heat]: the phone's thermal status, read once a minute. */
    fun update(fps: Int, detector: RoadDetector?, took: FloatArray, heat: () -> Int) {
        this.fps = fps
        runMs = detector?.runMs ?: 0f
        gpu = detector?.onGpu
        this.took = took.copyOf()
        at = System.currentTimeMillis()
        minutes.add(at) { RoadMinute(at, fps, runMs, took[3], detector?.onGpu, heat()) }
    }

    fun json(): org.json.JSONObject = org.json.JSONObject()
        .put("fps", fps)
        .put("modelMs", runMs.toDouble())
        .put("gpu", gpu)
        .put("signKmh", RoadSigns.kmh)
        .put("signEndAgoMs", if (RoadSigns.endAt == 0L) null else SystemClock.elapsedRealtime() - RoadSigns.endAt)
        .put("vehiclesMs", took[0].toDouble())
        .put("signsMs", took[1].toDouble())
        .put("laneMs", took[2].toDouble())
        .put("frameMs", took[3].toDouble())
        .put("trialGpuMs", gpuMs.toDouble())
        .put("trialCpuMs", cpuMs.toDouble())
        .put("zoom", zoom.toDouble())
        .put("at", at)
        .put("minutes", org.json.JSONArray(minutes.all().map { m ->
            org.json.JSONObject()
                .put("at", m.at)
                .put("fps", m.fps)
                .put("modelMs", m.modelMs.toDouble())
                .put("frameMs", m.frameMs.toDouble())
                .put("gpu", m.gpu)
                .put("heat", m.heat)
        }))
}

/** One minute of Road watch: does the model slow down as the phone heats up? [heat]: PowerManager's thermal status, 0 none to 6 shutdown. */
class RoadMinute(val at: Long, val fps: Int, val modelMs: Float, val frameMs: Float, val gpu: Boolean?, val heat: Int)

/** At most one reading a minute, the latest [KEEP] (three hours). */
class RoadMinutes {
    private val kept = ArrayDeque<RoadMinute>()
    private var lastAt = Long.MIN_VALUE

    @Synchronized
    fun add(now: Long, reading: () -> RoadMinute) {
        if (lastAt != Long.MIN_VALUE && now - lastAt < EVERY_MS) return
        lastAt = now
        kept.addLast(reading())
        if (kept.size > KEEP) kept.removeFirst()
    }

    @Synchronized
    fun all(): List<RoadMinute> = kept.toList()

    private companion object {
        const val EVERY_MS = 60_000L
        const val KEEP = 180
    }
}
