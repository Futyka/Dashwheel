package com.openauto.dash.roadwatch

import kotlin.math.abs

/**
 * The 3D road's picture from what one frame showed: each vehicle put on the
 * road, told whether it comes, leads or stands, what stands beside them, and
 * the lanes traffic was seen to drive. The phone (RoadWatch) and the replay
 * on a PC both make it here, so a clip replayed shows what the phone would draw.
 */
class RoadComposer {
    val oncoming = Oncoming()
    val things = ThingTracker()
    val laneLearner = LaneLearner()

    /** The map last drawn and when, and how the camera's lane has been leaning. */
    private var mapHeld: Surroundings? = null
    private var mapHeldAt = 0L
    private var lean = 0f
    /** The car's place in its lane over the last moments, and when its two lines were last a lane's. */
    private val offsets = ArrayDeque<Pair<Long, Float>>()
    private var laneAt = Long.MIN_VALUE / 2
    /** Each followed vehicle's colour as the camera has seen it so far: red, green, blue. */
    private val colours = HashMap<Int, FloatArray>()
    /** How solid the lane's left and right lines have read lately ([LaneSighting.leftSupport]), and when last. */
    private var solidL = UNSURE
    private var solidR = UNSURE
    private var solidAt = Long.MIN_VALUE / 2

    /**
     * Vehicle [id]'s own colour, 0xRRGGBB, read off the frame ([rgb]: its colour at a place 0..1 across and down it) in
     * the band of [box] under its windows, and held over the frames it is followed; 0 while none was read. The middle
     * one of each of red, green and blue over the band: its lamps, its plate and a gleam on it are the fewer. Not read
     * off a box too small to have a band, or one [cut] by the detector's side (half of it is road).
     */
    private fun colourOf(id: Int, box: Box, cut: Boolean, rgb: ((Float, Float) -> Int)?): Int {
        if (rgb != null && !cut && box.width >= COLOUR_FROM) {
            val parts = Array(3) { IntArray(15) }
            for (j in 0 until 3) for (i in 0 until 5) {
                val c = rgb(box.left + box.width * (0.26f + 0.12f * i), box.top + box.height * (0.5f + 0.1f * j))
                parts[0][j * 5 + i] = c shr 16 and 255
                parts[1][j * 5 + i] = c shr 8 and 255
                parts[2][j * 5 + i] = c and 255
            }
            val seen = FloatArray(3) { parts[it].sorted()[7].toFloat() }
            val held = colours[id]
            if (held == null) colours[id] = seen else for (k in 0..2) held[k] += (seen[k] - held[k]) * COLOUR_EASE
        }
        val held = colours[id] ?: return 0
        // Never 0: that is "not known".
        return ((held[0].toInt() shl 16) or (held[1].toInt() shl 8) or held[2].toInt()).coerceAtLeast(1)
    }

    fun reset() {
        things.reset()
        oncoming.reset()
        laneLearner.reset()
        mapHeld = null
        lean = 0f
        offsets.clear()
        laneAt = Long.MIN_VALUE / 2
        colours.clear()
        solidAt = Long.MIN_VALUE / 2
    }

    /**
     * The car's place in its lane as it is drawn: the lane finder's [offset] while it holds still, the car driving.
     * Lines that jump from a kerb to a gleam throw it a lane's half either way, and the car was drawn off its road.
     */
    private fun steadyOffset(offset: Float?, speedMps: Float, now: Long): Float? {
        while (offsets.isNotEmpty() && now - offsets.first().first > OFFSET_OVER_MS) offsets.removeFirst()
        if (offset == null) {
            offsets.clear()
            return null
        }
        offsets.addLast(now to offset)
        if (speedMps < OFFSET_FROM_MPS || now - offsets.first().first < OFFSET_OVER_MS / 2) return null
        val sorted = offsets.map { it.second }.sorted()
        if (sorted.last() - sorted.first() > OFFSET_SPREAD) return null
        return sorted[sorted.size / 2].coerceIn(-OFFSET_MAX, OFFSET_MAX)
    }

    /**
     * The road never snaps straight: the map as just read ([fresh]); when it drops out for a moment, the last one moved on
     * by what the car drove since; with no map at all (a test at a desk, no GPS), the bend the lane's lines show.
     * [half]: the tangent of half the camera's view across.
     */
    fun steadied(fresh: Surroundings?, seen: LaneState, band: RoadBand, aspect: Float, carX: Float, half: Float, speedKmh: Float?, now: Long): Surroundings? {
        // The lines' lean is followed all along, slowly: one frame's lines shake.
        val lane = GroundPlace.trusted(band, seen, aspect)
        val l = lane.left
        val r = lane.right
        val seen = if (l != null && r != null) Surroundings.meet(l, r)?.let { (it - carX) * 2 * half } else null
        lean += ((seen ?: 0f) - lean) * if (seen != null) LEAN_EASE else LEAN_EASE / 4
        if (fresh != null) {
            mapHeld = fresh
            mapHeldAt = now
            return fresh
        }
        mapHeld?.takeIf { now - mapHeldAt < MAP_HOLD_MS }?.let { return it.movedOn((speedKmh ?: 0f) / 3.6f * (now - mapHeldAt) / 1000f) }
        return if (abs(lean) > LEAN_MIN) Surroundings.bending(lean) else null
    }

    /**
     * [found]: the frame's vehicles as tracked; [placed]: those on the road ([DrawnRoad.place]); [beside]: what the detector
     * saw that is no vehicle. [speedMps]: the car's own; [ownMps]: the same, or what a desk test takes it for. [map]: the
     * car's road as the map has it now, for its bend; [around]: the map as it is drawn. [across]: how much of the frame's
     * width the detector looks at ([DrawnRoad.cut]). [rgb]: the frame's colour (0xRRGGBB) at a place 0..1 across and
     * down it, for the vehicles' own colours; null: drawn in the drawing's. [leftSupport], [rightSupport]: how solid the
     * lane finder saw each of the lane's lines on this frame ([LaneSighting]), 0 when it did not say.
     */
    fun compose(
        found: List<Detection>, placed: List<PlacedVehicle>, beside: List<Seen>,
        band: RoadBand, seenLane: LaneState, carX: Float, hfov: Float, aspect: Float, across: Float,
        speedMps: Float, ownMps: Float, map: Surroundings?, around: Surroundings?, offRoad: Boolean,
        warning: RoadWarning?, travelledM: Float, now: Long, leftSupport: Float = 0f, rightSupport: Float = 0f,
        rgb: ((Float, Float) -> Int)? = null
    ): RoadPicture {
        val boxes = found.associateBy { it.id }
        colours.keys.retainAll(boxes.keys)
        // The lane's lines only where they are a lane's; one line alone, while two were a moment ago.
        val lane = GroundPlace.trusted(band, seenLane, aspect)
        if (lane.lines == 2) laneAt = now
        val offset = steadyOffset(lane.offset.takeIf { lane.lines == 2 || (seenLane.lines == 1 && now - laneAt < LANE_HOLD_MS) }, speedMps, now)
        // Someone in or on a vehicle (a rider, a driver through the glass) is drawn with it, not standing on the road.
        val seen = beside.filter { s ->
            s.plausible(aspect) && (s.kind != ThingKind.PERSON || found.none { v -> s.box.centerX in v.box.left..v.box.right && (s.box.top + s.box.bottom) / 2 in v.box.top..v.box.bottom })
        }
        val drawn = RoadPicture(
            placed.map { p ->
                // Aside by the lane's own lines where they are seen: the bearing times the distance puts a car a lane off
                // as soon as the camera is turned a little. The vehicle the warnings follow is in the lane by definition.
                val lined = boxes[p.id]?.let { GroundPlace.aside(it.box, band, lane) }
                // Straight on where the map's road has bent well away, it stands beside the road (in a drive, on a verge):
                // not the vehicle ahead, and drawn where it stands rather than on the bend.
                val bend = if (p.lead && lined == null) map?.bendAt(p.aheadM) ?: 0f else 0f
                val leads = p.lead && abs(bend) <= OFF_BEND_M
                // By its bearing it is that far from straight on, and the drawing wants it from the road's middle where it
                // stands: less what the road as drawn has bent by there, or on a bend every vehicle stood the bend aside.
                val bearing = p.sideM - (around?.bendAt(p.aheadM) ?: 0f)
                // (Near and well aside it is drawn where it stands: a car parked at the kerb that the warnings took up was
                // drawn in the car's way, under its bonnet as it was passed.)
                val side = lined ?: if (leads && !(p.aheadM < LEAD_ASIDE_WITHIN_M && abs(bearing) > LEAD_ASIDE_M)) 0f else bearing
                // The vehicle ahead is taken to come only when it closes much faster than a stopped one would.
                // Turned across the road (crossing, turning off, parked aslant), by how wide its outline is.
                val kind = ThingKind.of(p.kind)
                val turn = boxes[p.id]?.let { oncoming.turn(p.id, kind, it.box.width / (it.box.height * aspect) * kind.heightM, side, p.aheadM, now) } ?: 0f
                // Its distance was read off its width as a tail's: turned, it shows more, and is that much further.
                val wider = if (leads) 1f else Turned.wider(kind, turn)
                val ahead = p.aheadM * wider
                // Aside by its bearing, it is that much further aside too: a bus side-on across a car park is not in the car's lane.
                val aside = if (lined == null) side * wider else side
                // Off the road, in a car park, nothing is traffic: none comes, none is the vehicle ahead.
                val towards = oncoming.update(p.id, ahead, aside, if (leads) speedMps * 1.5f else ownMps, now, boxes[p.id]?.box?.height ?: 0f, boxes[p.id]?.let { DrawnRoad.cut(it.box, across) } == true) && !offRoad
                val van = p.kind == VehicleKind.CAR && boxes[p.id]?.let { oncoming.tall(p.id, it.box.height / it.box.width * aspect, DrawnRoad.cut(it.box, across)) } == true
                // One that comes drives the other lane, wherever its small far box seemed to stand; it is not the vehicle ahead.
                // (Not one seen side-on: it crosses the road where it is.)
                val other = towards && abs(turn) < 0.5f
                Thing(if (van) ThingKind.VAN else kind, if (other) minOf(aside, -RoadPicture.LANE_M) else aside, ahead, lead = leads && !towards && !offRoad, oncoming = towards, turn = turn, id = p.id,
                    colour = boxes[p.id]?.let { colourOf(p.id, it.box, DrawnRoad.cut(it.box, across), rgb) } ?: 0)
            } + things.update(
                // A person whose height and feet give different distances is not one to draw on the road.
                seen.map { it to GroundPlace.of(it.box, it.kind, band, lane, carX, hfov, aspect).let { at -> if (lane.lines == 2) at else at.copy(x = at.x - (around?.bendAt(at.z) ?: 0f)) } }
                    .filter { (s, at) -> s.kind != ThingKind.PERSON || at.sure },
                null, now
            ),
            // A line is drawn as seen only while the lane holds still: on a road with none the finder has a kerb here and a
            // wet track there, and bold dashes were drawn where nothing is painted.
            offset, offset != null && lane.left != null, offset != null && lane.right != null, warning, travelledM,
            around = around
        )
        // A dashed line on the car's left and a solid one on its right: the road goes on beyond the dashes, another lane
        // there, with no vehicle in it yet (the right lane of a dual carriageway was drawn as a road one lane wide).
        // Not so on the right: the edge of a French road is dashed too.
        if (leftSupport > 0f && rightSupport > 0f && lane.lines == 2 && speedMps >= OFFSET_FROM_MPS) {
            if (now - solidAt > SOLID_HOLD_MS) { solidL = UNSURE; solidR = UNSURE; solidAt = now - 100 }
            val k = ((now - solidAt) / SOLID_EASE_MS).coerceIn(0f, 0.1f)
            solidL += (leftSupport - solidL) * k
            solidR += (rightSupport - solidR) * k
            solidAt = now
        }
        val beyond = !offRoad && now - solidAt <= SOLID_HOLD_MS && solidL < DASHED && solidR > SOLID
        // The road's lanes, with or without lines on it: where vehicles were seen to drive.
        laneLearner.update(
            (if (offRoad) emptyList() else drawn.things.filter { it.kind.vehicle && (it.oncoming || oncoming.drives(it.id, ownMps)) }) +
                // Taught as a vehicle driving there would.
                if (beyond) listOf(Thing(ThingKind.CAR, -RoadPicture.LANE_M, 10f)) else emptyList(),
            now
        )
        return drawn.copy(lanesLeft = laneLearner.lanes(-1), lanesRight = laneLearner.lanes(1), lanesLearned = true)
    }

    companion object {
        /** A line read on under this share of the road's rows is dashed, over that one solid (22 clips, 2026-12-02: 0.2 and 0.4). */
        const val DASHED = 0.27f
        const val SOLID = 0.33f
        private const val UNSURE = 0.3f
        /** How slowly the lines' reading is followed, and how long it holds while they are not both seen. */
        const val SOLID_EASE_MS = 2_000f
        const val SOLID_HOLD_MS = 2_000L
        /** The vehicle ahead this near and its middle this far aside is drawn there, not in the lane's middle. */
        const val LEAD_ASIDE_WITHIN_M = 12f
        const val LEAD_ASIDE_M = 1f
        /** A vehicle's colour is read off a box at least this wide in the frame (a car within some 50 m), and eased this fast. */
        const val COLOUR_FROM = 0.03f
        const val COLOUR_EASE = 0.25f
        /** The car's place in its lane is drawn when it has held within [OFFSET_SPREAD] of a lane for this long, the car driving. */
        const val OFFSET_OVER_MS = 1_500L
        const val OFFSET_SPREAD = 0.2f
        const val OFFSET_FROM_MPS = 4f
        /** No further aside than a wheel well over the line: further is the next lane, and a warning's to show. */
        const val OFFSET_MAX = 0.35f
        /** One line alone still places the car for this long after two were a lane's. */
        const val LANE_HOLD_MS = 5_000L
        /** The map dropped out: the last one is kept this long, moved on with the car. */
        const val MAP_HOLD_MS = 4_000L
        /** How fast the drawn bend follows the lane lines' lean, and the lean under which the road is drawn straight. */
        const val LEAN_EASE = 0.08f
        const val LEAN_MIN = 0.02f
        /** The road bent this far from straight on, a lane and a half: what the camera has straight ahead there is not on it. */
        const val OFF_BEND_M = 5.25f
    }
}
