package com.openauto.dash.roadwatch

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * The road ahead as a drawing rather than the camera's picture (issue 179):
 * what the detector's boxes are, where each stands on the road in metres, and
 * the whole of it as a [RoadPicture] for [RoadPainter] to draw. Experimental:
 * one camera gives rough distances, and nothing beside or behind the car.
 */

/** What the drawn road can show, and about how big each is: the size a box is measured against. */
enum class ThingKind(val widthM: Float, val heightM: Float) {
    CAR(1.8f, 1.5f),
    TRUCK(2.5f, 3.3f),
    BUS(2.55f, 3.1f),
    MOTORCYCLE(0.8f, 1.6f),
    BICYCLE(0.6f, 1.6f),
    /** A car as tall as it is wide: a van, a people carrier, a big SUV. The detector calls it a car; its outline says which. */
    VAN(1.95f, 1.9f),
    PERSON(0.5f, 1.7f),
    /** The housing of three lamps, not its pole. */
    TRAFFIC_LIGHT(0.35f, 1f),
    STOP_SIGN(0.75f, 0.75f);

    val vehicle: Boolean get() = ordinal <= VAN.ordinal

    companion object {
        fun of(kind: VehicleKind): ThingKind = valueOf(kind.name)

        /** What stands at the roadside behind a class of the detector's list (0-based, 11 unused), or null: the vehicles are [VehicleKind.ofCoco]'s. */
        fun roadsideOfCoco(id: Int): ThingKind? = when (id) {
            0 -> PERSON
            9 -> TRAFFIC_LIGHT
            12 -> STOP_SIGN
            else -> null
        }
    }
}

enum class LightColour {
    RED, AMBER, GREEN;

    companion object {
        /**
         * Which lamp of a traffic light is lit, from the frame's colours inside
         * its box: [rgb] gives the colour (0xRRGGBB) at a place 0..1 across and
         * down the box. Null when no lamp is plainly lit (the light's back, a
         * lamp washed out to white).
         */
        fun of(rgb: (Float, Float) -> Int): LightColour? {
            val votes = IntArray(3)
            // How far down the box the amber-looking places are, summed.
            var amberDown = 0f
            for (j in 0 until ROWS) for (i in 0 until COLS) {
                val c = rgb((i + 0.5f) / COLS, (j + 0.5f) / ROWS)
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                if (max(r, max(g, b)) < LIT) continue
                when {
                    g > r * 1.2f && g > b * 0.9f -> votes[2]++
                    r >= g * 1.1f && g > b * 1.5f && g > r * 0.45f -> { votes[1]++; amberDown += (j + 0.5f) / ROWS }
                    r > g * 1.5f && r > b * 1.5f -> votes[0]++
                }
            }
            val best = votes.indices.maxByOrNull { votes[it] } ?: return null
            if (votes[best] < MIN_VOTES) return null
            // A red lamp glares orange in the camera, most of all against a low sun: amber by its colour, but lit at the
            // top of the housing, where the red lamp is, it is the red one.
            if (entries[best] == AMBER && amberDown / votes[1] < RED_ABOVE) return RED
            return entries[best]
        }

        private const val COLS = 8
        private const val ROWS = 16
        /** A lit lamp is at least this bright in its strongest colour. */
        private const val LIT = 170
        private const val MIN_VOTES = 3
        /** The red lamp fills the top third of the housing; the amber one is at its middle. */
        private const val RED_ABOVE = 0.36f
    }
}

/**
 * Whether a box the detector called a stop sign is one: red all over its middle, where a speed limit's ring is white
 * inside. The detector takes a round red-ringed sign for a stop sign as readily, and one was drawn in the road.
 */
object StopSign {
    /** [rgb]: the frame's colour (0xRRGGBB) at a place 0..1 across and down the box. */
    fun red(rgb: (Float, Float) -> Int): Boolean {
        var red = 0
        for (j in 0 until GRID) for (i in 0 until GRID) {
            val c = rgb(0.25f + i * 0.5f / (GRID - 1), 0.25f + j * 0.5f / (GRID - 1))
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            if (r > g * 1.4f && r > b * 1.4f) red++
        }
        return red >= GRID * GRID * 2 / 5
    }

    private const val GRID = 5
}

/** A box of the detector's and what it is; [light]: a traffic light's lit lamp, when one is plain. */
data class Seen(val box: Box, val kind: ThingKind, val light: LightColour? = null) {
    /**
     * Whether the box has the shape of what it is called ([aspect]: the frame's height over its width): a person and a
     * traffic light stand taller than wide, a stop sign is about square. The detector calls posts, signs and a hand in
     * the picture people and lights (the first test on a filmed video, 2026-11-28); most of those are the wrong shape.
     */
    fun plausible(aspect: Float): Boolean {
        val tall = box.height * aspect / box.width.coerceAtLeast(0.001f)
        return when (kind) {
            ThingKind.PERSON -> tall >= 1.5f
            ThingKind.TRAFFIC_LIGHT -> tall >= 1.4f
            ThingKind.STOP_SIGN -> tall in 0.6f..1.6f
            else -> true
        }
    }
}

/** Where a thing stands: [x] metres right of the car's lane's middle, [z] metres ahead; not [sure] when its two measures disagree. */
data class Placed(val x: Float, val z: Float, val sure: Boolean = true)

/**
 * A box in the frame to a place on the road. How far: from the thing's known
 * size against how big it looks, and, for what stands on the road, from how
 * far under the horizon its foot is (the camera about [CAMERA_HEIGHT_M] up).
 * The two together when they agree; when they don't, the size alone, marked
 * unsure. How far aside: from where it is in the frame against the lane's
 * middle at its row, or the car's own place while the lane isn't seen.
 */
object GroundPlace {
    const val CAMERA_HEIGHT_M = 1.3f

    /** [aspect]: the upright frame's height over its width. */
    fun of(box: Box, kind: ThingKind, band: RoadBand, lane: LaneState, carX: Float, hfovDeg: Float, aspect: Float): Placed {
        // The focal length, in frame widths.
        val focal = 1f / (2 * tan(Math.toRadians(hfovDeg.coerceIn(20f, 150f) / 2.0)).toFloat())
        val onRoad = kind.vehicle || kind == ThingKind.PERSON
        val bySize = if (kind.vehicle) kind.widthM * focal / max(box.width, 0.005f) else kind.heightM * focal / max(box.height * aspect, 0.005f)
        val drop = (box.bottom - band.horizonY) * aspect
        val byFoot = if (onRoad && drop > 0.01f) CAMERA_HEIGHT_M * focal / drop else null
        // Cut by the frame's side, a vehicle looks narrower than it is: its foot says more.
        val cut = kind.vehicle && (box.left < 0.01f || box.right > 0.99f)
        var sure = true
        val z = when {
            byFoot == null -> bySize
            cut -> byFoot
            byFoot / bySize in 0.5f..2f -> sqrt(byFoot * bySize)
            else -> { sure = false; bySize }
        }.coerceIn(0.5f, 200f)
        val l = lane.left
        val r = lane.right
        val middle = if (l != null && r != null) {
            val s = band.s(if (onRoad) box.bottom else band.topY).coerceIn(0f, 1f)
            (l.xAt(s) + r.xAt(s)) / 2
        } else carX
        return Placed((box.centerX - middle) * z / focal, z, sure)
    }

    /**
     * How far right of its lane's middle what stands at [box]'s foot is, metres, read off the lane's two lines at that
     * row: a lane is [RoadPicture.LANE_M] wide there, so the share of it the box is off the middle is metres. True
     * whichever way the camera points and whatever its angle, which the distance times the bearing is not: a camera
     * turned a few degrees put the car ahead a lane aside. Null without both lines.
     */
    fun aside(box: Box, band: RoadBand, lane: LaneState): Float? {
        val l = lane.left ?: return null
        val r = lane.right ?: return null
        val s = band.s(box.bottom).coerceIn(0f, 1.2f)
        val width = r.xAt(s) - l.xAt(s)
        if (width < MIN_LANE_SHARE) return null
        return ((box.centerX - (l.xAt(s) + r.xAt(s)) / 2) / width * RoadPicture.LANE_M).coerceIn(-MAX_ASIDE_M, MAX_ASIDE_M)
    }

    /**
     * How wide the lane between [lane]'s two lines is on the ground, metres, by where they cross the bonnet's row and how
     * far under the horizon that row is; null without both lines.
     */
    fun laneWidthM(band: RoadBand, lane: LaneState, aspect: Float): Float? {
        val l = lane.left ?: return null
        val r = lane.right ?: return null
        val drop = (band.bonnetY - band.horizonY) * aspect
        return if (drop > 0.01f) (r.bottomX - l.bottomX) * CAMERA_HEIGHT_M / drop else null
    }

    /**
     * [lane] where its two lines are a lane's, a lane's width apart; without its lines where they are not. On a road with
     * no lines painted the finder takes a kerb, a wet gleam, a tyre's track: lines a car's width apart, which put the car
     * off its road and every vehicle twice as far aside.
     */
    fun trusted(band: RoadBand, lane: LaneState, aspect: Float): LaneState {
        val width = laneWidthM(band, lane, aspect) ?: return lane
        return if (width in LANE_FROM_M..LANE_TO_M) lane else lane.copy(left = null, right = null)
    }

    /** A lane is between these wide, the camera's height being a guess. */
    const val LANE_FROM_M = 2.4f
    const val LANE_TO_M = 5.2f

    /** Narrower than this share of the frame, the lane's lines have all but met: no telling aside from them. */
    private const val MIN_LANE_SHARE = 0.02f
    private const val MAX_ASIDE_M = 14f
}

/** A thing on the drawn road, [x] metres right of the car's lane's middle and [z] ahead. [lead]: the vehicle ahead in the car's lane, the one the warnings are about. */
@Serializable
data class Thing(
    val kind: ThingKind,
    val x: Float,
    val z: Float,
    val sure: Boolean = true,
    val light: LightColour? = null,
    val lead: Boolean = false,
    /** A vehicle coming towards the car: drawn facing it. */
    val oncoming: Boolean = false,
    /** How far a vehicle is turned off the road's direction, radians, its nose to the right when positive: 0 seen from behind (or in front), a quarter turn seen side-on. */
    val turn: Float = 0f,
    /** The same from frame to frame while the thing is followed, for a screen to move it smoothly; 0 when not followed. */
    val id: Int = 0,
    /** A vehicle's own colour as the camera saw it, 0xRRGGBB; 0 while not known: the drawing's own. */
    val colour: Int = 0
)

/**
 * The frames' sightings held steady for the drawing: each thing followed from
 * frame to frame by how its box overlaps the last, its place smoothed, and
 * kept a moment after the detector last saw it, so nothing flickers.
 */
class ThingTracker {
    private class Track(val id: Int, var box: Box, val kind: ThingKind, var x: Float, var z: Float, var sure: Boolean, var light: LightColour?, var seenAt: Long) {
        var hits = 1
    }

    private val tracks = ArrayList<Track>()
    private var made = 0

    /** [seen] with where each stands, in the frame at [now] (ms); [lead]: LeadTracker's, drawn at its own steadier distance. */
    fun update(seen: List<Pair<Seen, Placed>>, lead: Lead?, now: Long): List<Thing> {
        val free = tracks.toMutableList()
        for ((s, place) in seen) {
            val old = free.filter { it.kind == s.kind }.maxByOrNull { it.box.iou(s.box) }?.takeIf { it.box.iou(s.box) >= SAME_IOU }
            if (old == null) {
                tracks += Track(FIRST_ID + made++, s.box, s.kind, place.x, place.z, place.sure, s.light, now)
            } else {
                free -= old
                old.box = s.box
                old.x += (place.x - old.x) * EASE
                old.z += (place.z - old.z) * EASE
                old.sure = place.sure
                // A lamp read in one frame and not the next (glare) stays as it was.
                old.light = s.light ?: old.light
                old.seenAt = now
                old.hits++
            }
        }
        tracks.removeAll { now - it.seenAt > KEEP_MS }
        // Only what was seen a few times, and a traffic light only once a lamp was seen lit: the detector's one-frame
        // inventions and the posts it takes for lights are not drawn.
        return tracks.filter { it.hits >= CONFIRM_HITS && (it.kind != ThingKind.TRAFFIC_LIGHT || it.light != null) }.map {
            val isLead = lead != null && it.box == lead.box
            Thing(it.kind, it.x, if (isLead) lead!!.distanceM else it.z, it.sure || isLead, it.light, isLead, id = it.id)
        }
    }

    fun reset() = tracks.clear()

    private companion object {
        const val SAME_IOU = 0.3f
        /** How far a place moves towards each new sighting. */
        const val EASE = 0.4f
        const val KEEP_MS = 500L
        const val CONFIRM_HITS = 3
        /** Its ids start here, clear of the vehicle tracker's. */
        const val FIRST_ID = 100_000
    }
}

/**
 * How far a vehicle is turned off the road's direction, from how wide its outline is: seen from behind it is as wide
 * as its tail, side-on as wide as it is long, and between the two as wide as both show.
 */
object Turned {
    /**
     * Radians, 0 to a quarter turn. [wideM]: the outline's width, metres (its width over its height in the frame,
     * times the kind's height: no distance needed); [x], [z]: where it stands.
     */
    fun of(kind: ThingKind, wideM: Float, x: Float, z: Float): Float {
        val w = kind.widthM
        val l = RoadPainter.lengthM(kind)
        // Beside the car's way, one that drives straight shows its flank too: no turn in that.
        val flank = (abs(x) - w / 2).coerceAtLeast(0f) * l / (z + l)
        // A lorry's height says little (a pickup is one to the detector): only plainly wider counts.
        if (wideM < flank + w * if (l > 8f) 1.8f else MIN_WIDER) return 0f
        val by = (asin((wideM / hypot(w, l)).coerceAtMost(1f)) - atan2(w, l)).coerceAtLeast(0f)
        // Half turned it is as wide as side-on: as wide as it is long, it is taken side-on, the commoner of the two.
        val t = ((wideM - 0.9f * l) / (0.1f * l)).coerceIn(0f, 1f)
        return by + (QUARTER - by) * t
    }

    /** How wide the outline of a vehicle turned by [turn] is, in its own widths: its distance by its width is off by as much. */
    fun wider(kind: ThingKind, turn: Float): Float = abs(cos(turn)) + RoadPainter.lengthM(kind) / kind.widthM * abs(sin(turn))

    const val QUARTER = (Math.PI / 2).toFloat()
    /** Narrower than this many of its widths, the outline is its tail's: boxes shake, and cars are not all as low. */
    private const val MIN_WIDER = 1.35f
}

/**
 * Which of the followed vehicles come towards the car: one whose distance
 * falls faster than the car alone would close on something standing still.
 * Once seen coming, a vehicle stays so.
 */
class Oncoming {
    private class Seen(var z: Float, var at: Long) {
        var rate = 0f
        var steps = 0
        val last = FloatArray(5)
        var towards = false
        /** When it was last judged to come, and how tall its outline was at each of the last steps, and when. */
        var toldAt = 0L
        val talls = FloatArray(5)
        val ats = LongArray(5)
        /** How fast it nears by how its outline has grown taller over those steps; null while not known. */
        var byHeight: Float? = null
        var shape = 0f
        var side = Float.NaN
        var sideAt = 0L
        var drift = 0f
        var right: Boolean? = null
        var turn = 0f
    }

    private val seen = HashMap<Int, Seen>()

    /**
     * Vehicle [id] is [z] metres ahead and [x] aside (left negative) at [now] (ms), the car driving at [ownMps].
     * Left of the car's lane, where the other way's traffic drives, it is taken to come towards the car sooner and on
     * less: there the box is small and soon gone. [tall]: how high its outline is in the frame, 0 when not known.
     * [cut]: its box is cut by the side of what the detector looks at; it is then as it was last told (one that came
     * turned its tail to the car as it passed: its cut box no longer grew).
     * [grown]: how its picture has grown ([Growth]); null: by its box.
     */
    // shortcut: the other way's traffic is taken to be on the left, wrong where one drives on the left; upgrade with the country's side when a tester there asks.
    fun update(id: Int, z: Float, x: Float, ownMps: Float, now: Long, tall: Float = 0f, cut: Boolean = false, grown: Growth.Grown? = null): Boolean {
        seen.values.removeAll { now - it.at > FORGET_MS }
        val s = seen[id] ?: return false.also { seen[id] = Seen(z, now) }
        val dt = (now - s.at) / 1000f
        if (dt < MIN_DT_S) return s.towards
        // By how its picture has grown where that was read ([Growth]): its box shakes more than a far car grows.
        val fitted = grown?.let { z * (1f - it.scale) / it.dtS }
        val rate = fitted ?: ((z - s.z) / dt)
        s.z = z
        s.at = now
        if (cut) return s.towards
        // Far off its box is a few pixels wide and its distance jumps by tens of metres: nothing is told from that, and
        // one told to come is so only a moment longer (a parked car at that distance would stay coming for good).
        if (z > JUDGE_WITHIN_M) {
            if (now - s.toldAt > FAR_HOLD_MS) s.towards = false
            return s.towards
        }
        // The middle one of the last steps: one wild step, as when it first comes into sight, does not hang on.
        val i = s.steps % s.last.size
        // How fast it nears by how much taller its outline has grown since the oldest step kept (null: not known).
        val k = if (s.steps >= s.last.size) i else 0
        val byHeight = fitted ?: if (s.steps > 0 && tall > 0f && s.talls[k] > 0f && now > s.ats[k]) z * (1f - tall / s.talls[k]) / ((now - s.ats[k]) / 1000f) else null
        s.byHeight = byHeight
        s.last[i] = rate
        s.talls[i] = tall
        s.ats[i] = now
        s.steps++
        s.rate = s.last.copyOf(minOf(s.steps, s.last.size)).sorted().let { it[it.size / 2] }
        val left = x < -RoadPicture.LANE_M / 2
        // Its distance is read off a box a few pixels high, so it shakes with the distance squared: further off, more is asked.
        // (Read off its picture it does not shake so: a share of the car's own speed is asked, whatever the distance.)
        val margin = if (fitted != null) maxOf(FIT_MARGIN_MPS, ownMps * FIT_MARGIN_SHARE) else (if (left) LEFT_MARGIN_MPS else MARGIN_MPS) + z * z * SHAKE
        // Taken back when it turns out to near no faster than a standing thing: a parked car's first shaky steps are not for good.
        if (s.steps >= (if (left) LEFT_STEPS else MIN_STEPS)) {
            // Not on the memory of a first wild step alone: this step has to near faster than a standing thing too.
            // Nor on its width alone: two parked cars' boxes run into one twice as wide for a moment, and no taller; a car
            // turning shows more of its side. One that comes has grown taller too.
            val taller = byHeight == null || byHeight < -(ownMps + margin / 2)
            // Nor right of the car's lane: the other way's traffic is on its left. (A box sliding along a row of cars parked
            // on the right neared like one that comes, and was drawn coming down the car's own lane.)
            if (s.rate < -(ownMps + margin) && rate < -(ownMps + margin / 2) && taller && x < RoadPicture.LANE_M / 2) s.towards = true
            // (By its height too: a box that slid along a row of parked cars neared fast by its width for a second on.)
            else if (s.rate > -(ownMps + margin / 2) || (byHeight != null && byHeight > -(ownMps + margin / 4))) s.towards = false
        }
        if (s.towards) s.toldAt = now
        return s.towards
    }

    /**
     * How far vehicle [id] is turned off the road's direction ([Thing.turn]), eased over the frames it is followed.
     * How much: by how wide its outline is ([Turned.of]). Which way: the way it moves across the road; standing, its
     * nose away from the car's way (one parked aslant, one turning off).
     * [side]: the facing network is sure it shows its side (true) or one of its ends (false); null: it has no word.
     * [noseRight]: which end shows its tail lamps, where that is plain: it beats the way it moves.
     */
    fun turn(id: Int, kind: ThingKind, wideM: Float, x: Float, z: Float, now: Long, side: Boolean? = null, noseRight: Boolean? = null): Float {
        val s = seen.getOrPut(id) { Seen(z, now) }
        val dt = (now - s.sideAt) / 1000f
        if (s.side.isNaN() || dt >= MIN_DT_S) {
            if (!s.side.isNaN()) s.drift += ((x - s.side) / dt - s.drift) * EASE
            s.side = x
            s.sideAt = now
        }
        // The facing network's word where it has one ([side]): side-on, or end-on. Its outline's width said side-on of
        // one vehicle in six that the network saw so, and straight on of one in three.
        val by = if (side == true) Turned.QUARTER else if (side == false) 0f else Turned.of(kind, wideM, x, z)
        // The way once taken is kept until it plainly moves the other: a turned car does not spin on a shaking box.
        if (noseRight != null) s.right = noseRight else if (abs(s.drift) > DRIFT_MPS) s.right = s.drift > 0 else if (s.right == null && by > 0f) s.right = x >= 0
        s.turn += ((if (s.right == false) -by else by) - s.turn) * TURN_EASE
        return s.turn
    }

    /**
     * Whether vehicle [id] stands (parked, or stopped in a queue): followed long enough, the car driving fast enough to
     * tell, and it nears as fast as a standing thing would.
     */
    fun stands(id: Int, ownMps: Float): Boolean {
        val s = seen[id] ?: return false
        return !s.towards && ownMps >= TELLING_MPS && s.steps >= MIN_STEPS && !drives(id, ownMps)
    }

    /**
     * Whether vehicle [id] drives rather than stands (parked, or stopped in a queue): it comes towards the car, or it
     * nears the car slower than a standing thing would. Not told while the car itself is slow: then all look alike.
     */
    fun drives(id: Int, ownMps: Float): Boolean {
        val s = seen[id] ?: return false
        // Well slower than a standing thing, and by its height too: a parked car on a bend turns its side away as the car
        // nears, so its outline widens at half the pace (two on a pavement made a town street a lane wider), and no less tall.
        val slower = -ownMps + maxOf(DRIVES_MPS, ownMps * DRIVES_SHARE)
        return s.towards || (ownMps >= TELLING_MPS && s.steps >= MIN_STEPS && s.rate > slower && (s.byHeight ?: 0f) > slower)
    }

    /**
     * Whether car [id]'s outline, [ratio] its height over its width, has been a van's rather than a saloon's, over
     * the frames it was followed (one frame's box shakes). After [update], which starts following it.
     */
    fun tall(id: Int, ratio: Float, cut: Boolean = false): Boolean {
        val s = seen[id] ?: return false
        // [cut] by the frame's side its outline is narrower than it is: a car passing by does not become a van.
        if (!cut) s.shape = if (s.shape == 0f) ratio else s.shape + (ratio - s.shape) * 0.2f
        return s.shape > TALL
    }

    /** What is known of vehicle [id], for a replay's trace: its pace, the same by its height, the steps it was judged on, whether it comes. */
    fun told(id: Int): String = seen[id]?.let { "${it.rate},${it.byHeight},${it.steps},${it.towards}" } ?: ",,,"

    /** Vehicle [id]'s outline as [tall] has followed it, its height over its width; 0 while not known. */
    fun shape(id: Int): Float = seen[id]?.shape ?: 0f

    fun reset() = seen.clear()

    private companion object {
        const val LEFT_STEPS = 2
        /** Moving across the road faster than this, a vehicle's nose is that way. */
        const val DRIFT_MPS = 1.5f
        const val TURN_EASE = 0.25f
        /** Slower than this, the car cannot tell a parked vehicle from one that drives; and one drives that moves this fast. */
        const val TELLING_MPS = 4f
        const val DRIVES_MPS = 3f
        const val DRIVES_SHARE = 0.5f
        const val LEFT_MARGIN_MPS = 4f
        const val FIT_MARGIN_MPS = 3f
        const val FIT_MARGIN_SHARE = 0.4f
        const val JUDGE_WITHIN_M = 55f
        const val FAR_HOLD_MS = 1_000L
        const val SHAKE = 1 / 250f
        /** A saloon's tail is 0.8 as tall as wide, a van's as tall as wide. */
        const val TALL = 0.95f
        const val FORGET_MS = 2_000L
        /** A rate is taken over no less than this: from one frame to the next a shaking box makes a standing car race. */
        const val MIN_DT_S = 0.2f
        const val EASE = 0.3f
        /** A box's width shakes, and the distance with it: not decided on fewer steps than this. */
        const val MIN_STEPS = 3
        /** Faster than the car's own speed by this much: something that moves towards it, not something parked. */
        const val MARGIN_MPS = 6f
    }
}

/**
 * How many lanes the road has beside the car's own, learned from where traffic drives: for roads with no lines on
 * them, and none in the map. A lane is one a vehicle was seen to drive in for [NEED_S] seconds in all; it stays long
 * after the traffic has gone, and fades only slowly while none uses it.
 */
class LaneLearner {
    private val seconds = Array(2) { FloatArray(MAX) }
    private var at = 0L

    /** [driving]: the vehicles seen to drive in the frame at [now] (ms), parked ones left out. */
    fun update(driving: List<Thing>, now: Long) {
        val dt = (now - at).coerceIn(0L, 300L) / 1000f
        at = now
        val seen = RoadPicture(driving)
        for (s in 0..1) {
            val n = seen.lanesNow(if (s == 0) -1 else 1)
            // Once seen long enough it is a lane for good: counted full, so it lasts its whole fade.
            for (k in 0 until MAX) seconds[s][k] = if (k < n) (seconds[s][k] + dt).let { if (it >= NEED_S) KEEP_S else it } else maxOf(seconds[s][k] - dt * FADE, 0f)
        }
    }

    /** The lanes on [side] (-1 left, 1 right) of the car's own. */
    fun lanes(side: Int): Int = (MAX downTo 1).firstOrNull { seconds[if (side < 0) 0 else 1][it - 1] >= NEED_S } ?: 0

    /** A stretch of road driven before had [left] and [right] lanes: they are there from the start. */
    fun known(left: Int, right: Int) {
        for (k in 0 until MAX) {
            if (k < left) seconds[0][k] = KEEP_S
            if (k < right) seconds[1][k] = KEEP_S
        }
    }

    /** Another road: nothing learned on the last one holds. */
    fun reset() = seconds.forEach { it.fill(0f) }

    /** The road ends on [side] of the car's lane (its edge line is there): no lane learned there holds. */
    fun none(side: Int) = seconds[if (side < 0) 0 else 1].fill(0f)

    private companion object {
        const val MAX = 3
        const val NEED_S = 1.5f
        /** A lane counts for this much, and unused it fades at a thirtieth of the pace: it lasts over two minutes without traffic. */
        const val KEEP_S = 6f
        const val FADE = 1 / 30f
    }
}

/**
 * The lanes drawn beside the car's own, held steady: one more is drawn at once, one fewer only after it has been
 * fewer for [KEPT_MS]. A lane went and came back as the map was lost for a moment or a line was misread.
 */
class LaneCounts {
    private val shown = IntArray(2)
    private val fewerSince = LongArray(2)

    /** The lanes to draw on [side] (-1 left, 1 right) when [wanted] are read at [now] (ms). */
    fun held(side: Int, wanted: Int, now: Long): Int {
        val i = if (side < 0) 0 else 1
        if (wanted >= shown[i]) { shown[i] = wanted; fewerSince[i] = 0L }
        else if (fewerSince[i] == 0L) fewerSince[i] = now
        else if (now - fewerSince[i] >= KEPT_MS) { shown[i] = wanted; fewerSince[i] = 0L }
        return shown[i]
    }

    fun reset() { shown.fill(0); fewerSince.fill(0L) }

    companion object {
        const val KEPT_MS = 5_000L
    }
}

/**
 * All the drawn road shows. [offset]: the car in its lane (LaneState's);
 * [travelledM]: how far the car has come, for the lane's dashes to pass under
 * it; [leadLabel]: the words over the vehicle ahead, the screen's to give;
 * [around]: the map about the car, when the phone has it. Sent to the car as
 * it is (RoadSketch), so only what a drawing needs.
 */
@Serializable
data class RoadPicture(
    val things: List<Thing> = emptyList(),
    val offset: Float? = null,
    val leftSeen: Boolean = false,
    val rightSeen: Boolean = false,
    val warning: RoadWarning? = null,
    val travelledM: Float = 0f,
    val leadLabel: String? = null,
    val around: Surroundings? = null,
    /** Lanes beside the car's own that vehicles were seen in a moment ago: the road keeps them, and does not narrow and widen as vehicles pass. */
    val lanesLeft: Int = 0,
    val lanesRight: Int = 0,
    /** [lanesLeft] and [lanesRight] are learned from where traffic drives ([LaneLearner]): the road has those, whatever stands beside it now. */
    val lanesLearned: Boolean = false,
    /** The car's lane's line on that side was read as a solid one, not dashes: drawn so. */
    val leftSolid: Boolean = false,
    val rightSolid: Boolean = false
) {
    /** The lanes drawn left and right of the car's own: as many as a vehicle was seen in, and no more. */
    fun lanesBeside(side: Int): Int {
        if (lanesLearned) return if (side < 0) lanesLeft else lanesRight
        val left = maxOf(lanesLeft, lanesNow(-1))
        val right = maxOf(lanesRight, lanesNow(1))
        // No more than the map's road has room for (its class's width: a street two lanes, a main road three), the left first.
        val room = around?.halfWidth?.takeIf { it > 0f }?.let { (2 * it / LANE_M).roundToInt() - 1 } ?: return if (side < 0) left else right
        return if (side < 0) minOf(left, room) else minOf(right, room - minOf(left, room))
    }

    /**
     * A green light stands ahead and the way to it is clear: no more than one vehicle before the car in its lane
     * (two or more are a queue that has yet to move, and the driver waits for them, not for the light).
     */
    val greenAhead: Boolean
        get() = things.any { it.kind == ThingKind.TRAFFIC_LIGHT && it.light == LightColour.GREEN && it.z <= GREEN_WITHIN_M } &&
            things.count { it.kind.vehicle && !it.oncoming && abs(it.x) < LANE_M * 0.65f && it.z <= QUEUE_WITHIN_M } < 2

    /** As [lanesBeside], by this picture's vehicles alone. */
    fun lanesNow(side: Int): Int =
        // Near, where its place aside is sure, and well into the lane: one astride the line or parked by it makes none.
        things.filter { it.kind.vehicle && it.z < LANES_WITHIN_M && it.x * side > LANE_M * 0.75f }.maxOfOrNull { ((abs(it.x) + LANE_M / 4) / LANE_M).toInt() }?.coerceAtMost(3) ?: 0

    companion object {
        const val LANE_M = 3.5f
        const val LANES_WITHIN_M = 50f
        const val GREEN_WITHIN_M = 70f
        const val QUEUE_WITHIN_M = 45f
    }
}
