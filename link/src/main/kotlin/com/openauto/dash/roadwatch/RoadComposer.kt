package com.openauto.dash.roadwatch

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * The 3D road's picture from what one frame showed: each vehicle put on the
 * road, told whether it comes, leads or stands, what stands beside them, and
 * the lanes traffic was seen to drive. The phone (RoadWatch) and the replay
 * on a PC both make it here, so a clip replayed shows what the phone would draw.
 */
class RoadComposer {
    val oncoming = Oncoming()
    private val growth = Growth()
    val things = ThingTracker()
    val laneLearner = LaneLearner()
    private val steady = SteadyVehicles()
    private val laneHold = LaneHold()

    /** The map last drawn and when, and how the camera's lane has been leaning. */
    private var mapHeld: Surroundings? = null
    private var mapHeldAt = 0L
    private var lean = 0f
    /** The car's place in its lane over the last moments, and when its two lines were last a lane's. */
    private val offsets = ArrayDeque<Pair<Long, Float>>()
    private var laneAt = Long.MIN_VALUE / 2
    /** Each followed vehicle's colour as the camera has seen it so far: red, green, blue. */
    private val colours = HashMap<Int, FloatArray>()
    /** Each followed vehicle's lamps so far: counted up for each frame they were white (its front), down for red (its tail). */
    private val lamps = HashMap<Int, Int>()
    /** The vehicles drawn facing the car for standing in a two-way road's left lane. */
    private val faced = HashSet<Int>()
    /** Each vehicle's place across the road as last drawn: a lane (0 the car's, negative on its left) or [KERB]. */
    private val slots = HashMap<Int, Int>()
    /**
     * Each vehicle's place across the road in lanes, over the moments it was followed: what was read near counts for
     * more (the sum of the weights, and of the places weighed). A far box's place is a lane's half off as often as not.
     */
    private val places = HashMap<Int, FloatArray>()
    private var placedAt = 0L
    /** Since when each vehicle has been the one ahead, and when it last was. */
    private val led = HashMap<Int, LongArray>()
    /** When each vehicle was last told to drive. */
    private val drove = HashMap<Int, Long>()
    /** When each vehicle was last seen to come. */
    private val came = HashMap<Int, Long>()
    /** How likely each vehicle shows its side, by the facing network, eased over the frames. */
    private val sides = HashMap<Int, Float>()
    private val tails = HashMap<Int, Float>()
    /** When the map last showed the other way's carriageway close on the left of a road it says is driven one way. */
    private var splitAt = Long.MIN_VALUE / 2
    /** For a replay on a PC: told how each vehicle of each frame was judged (a line of comma separated values); null on the phone. */
    var trace: ((String) -> Unit)? = null

    /** How much redder [box]'s left quarter is than its right one, over its middle height, where its lamps are (0..255). */
    private fun redLeft(box: Box, rgb: (Float, Float) -> Int): Float {
        var sum = 0f
        for (i in 0 until 8) for (j in 0 until 10) {
            val y = box.top + box.height * (0.25f + 0.05f * j)
            val red = { x: Float -> val c = rgb(x, y); maxOf(0, (c shr 16 and 255) - maxOf(c shr 8 and 255, c and 255) - 30) }
            sum += red(box.left + box.width * (0.015f + 0.03f * i)) - red(box.right - box.width * (0.015f + 0.03f * i))
        }
        return sum / 80
    }

    /**
     * Which end vehicle [id] shows by its lamps, once they have said so on [LAMP_FRAMES] frames more than not: above 0
     * its front (white lamps, lit, far brighter than the rest of it: by dusk and by night, and a dark car's by day),
     * below 0 its tail (red ones), 0 not known. Read off [box] on the frame ([rgb]) over its middle, where its lamps are.
     * Sooner than its distance can say: one that comes is a few pixels wide and gone in two seconds, and was drawn tail
     * first until it was 24 m off (22 clips, 2026-12-02).
     */
    private fun facing(id: Int, box: Box, cut: Boolean, big: Boolean, rgb: ((Float, Float) -> Int)?, before: List<Box> = emptyList(), face: FloatArray? = null): Int {
        // The facing network's word first, where it is sure: its front, its tail or its side (no word on its end), on
        // nine fronts and tails in ten of clips it was not taught on; the lamps said so on one front in twenty-five.
        val told = face?.let { f -> if (f[0] >= FACE_SURE) 1 else if (f[1] >= FACE_SURE) -1 else null }
        if (told != null) lamps[id] = ((lamps[id] ?: 0) + told).coerceIn(-2 * LAMP_FRAMES, 2 * LAMP_FRAMES) else
        // (Cut by the picture's side too: half a car still shows a lamp.)
        if (rgb != null && box.width >= LAMP_FROM && !hidden(box, before)) {
            val lum = IntArray(45)
            val px = IntArray(45)
            for (j in 0 until 5) for (i in 0 until 9) {
                val c = rgb(box.left + box.width * (0.08f + 0.105f * i), box.top + box.height * (0.3f + 0.125f * j))
                px[j * 9 + i] = c
                lum[j * 9 + i] = ((c shr 16 and 255) + (c shr 8 and 255) + (c and 255)) / 3
            }
            val mid = lum.sorted()[22]
            var white = 0
            var red = 0
            for (k in px.indices) {
                val r = px[k] shr 16 and 255
                val g = px[k] shr 8 and 255
                val b = px[k] and 255
                if (lum[k] > 240 && lum[k] > 2.2f * mid && minOf(g, b) > 0.8f * r) white++
                if (r > 150 && r > 1.5f * g && r > 1.5f * b) red++
            }
            // A tail's plate and its reversing lamp are white too: only white with no red at all is a front. More of it on
            // a lorry ([big]): its tail is hung with white reflectors and its red lamps are small.
            val vote = if (white >= (if (big) 6 else 3) && red == 0) 1 else if (red >= 3 && red > white) -1 else 0
            if (vote != 0) lamps[id] = ((lamps[id] ?: 0) + vote).coerceIn(-2 * LAMP_FRAMES, 2 * LAMP_FRAMES)
        }
        val n = lamps[id] ?: 0
        return if (n >= LAMP_FRAMES) 1 else if (n <= -LAMP_FRAMES) -1 else 0
    }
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
    private fun colourOf(id: Int, box: Box, cut: Boolean, rgb: ((Float, Float) -> Int)?, before: List<Box> = emptyList()): Int {
        if (rgb != null && !cut && box.width >= COLOUR_FROM && !hidden(box, before)) {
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

    /**
     * Whether a vehicle nearer the car ([before]: their boxes) stands in front of part of [box], over the rows its lamps
     * and colour are read in: what is read there is the nearer one's. (A car pulling out beside the car ahead read the
     * car ahead's red lamp as its own tail, and was drawn turned away.)
     */
    private fun hidden(box: Box, before: List<Box>): Boolean = before.any { b ->
        b !== box && b.bottom > box.bottom && b.right > box.left && b.left < box.right && b.bottom > box.top + box.height * 0.3f && b.top < box.bottom
    }

    /** Whether a vehicle nearer the car ([before]) stands in front of a quarter or more of [box]'s width. */
    private fun covered(box: Box, before: List<Box>): Boolean = before.any { b ->
        b !== box && b.bottom > box.bottom && b.top < box.bottom && minOf(b.right, box.right) - maxOf(b.left, box.left) > box.width * 0.25f
    }

    private val laneCounts = LaneCounts()
    /** When a vehicle was last seen to come down the lane next on the car's left ([comesBeside]). */
    private var cameBesideAt = Long.MIN_VALUE / 2

    fun reset() {
        laneCounts.reset()
        cameBesideAt = Long.MIN_VALUE / 2
        things.reset()
        steady.reset()
        laneHold.reset()
        oncoming.reset()
        growth.reset()
        laneLearner.reset()
        mapHeld = null
        lean = 0f
        offsets.clear()
        laneAt = Long.MIN_VALUE / 2
        colours.clear()
        lamps.clear()
        faced.clear()
        slots.clear()
        places.clear()
        led.clear()
        drove.clear()
        splitAt = Long.MIN_VALUE / 2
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
     * [faces]: what the facing network makes of vehicle id's picture on this frame: how likely its front, its tail, its side; null: not looked at.
     * [grey]: the frame's brightness at a pixel of its [greyW] x [greyH], for how each vehicle's picture grows ([Growth]).
     */
    fun compose(
        found: List<Detection>, placed: List<PlacedVehicle>, beside: List<Seen>,
        band: RoadBand, seenLane: LaneState, carX: Float, hfov: Float, aspect: Float, across: Float,
        speedMps: Float, ownMps: Float, map: Surroundings?, around: Surroundings?, offRoad: Boolean,
        warning: RoadWarning?, travelledM: Float, now: Long, leftSupport: Float = 0f, rightSupport: Float = 0f,
        rgb: ((Float, Float) -> Int)? = null, grey: ((Int, Int) -> Int)? = null, greyW: Int = 0, greyH: Int = 0,
        faces: ((Int) -> FloatArray?)? = null
    ): RoadPicture {
        val boxes = found.associateBy { it.id }
        val road = around ?: map
        // A street split round an island or a median is mapped as two roads driven one way, side by side: the other way's
        // a few metres on the left. Driven both ways all the same (parked cars were drawn in a second lane of the car's way).
        if (road?.oneWay == true && road.splitLeft()) splitAt = now
        val oneWay = road?.oneWay == true && now - splitAt > SPLIT_HOLD_MS
        // A road the map has, not driven one way and no motorway: a lane each way, the other way's on the left.
        // So is any road with no more than the one lane beside the car's, on its left, down which a vehicle was seen to
        // come: whatever the map says of its width, or with no map at all.
        val two = road?.let { !oneWay && !it.offRoad && it.halfWidth > 0f && it.halfWidth <= TWO_WAY_HALF_M } == true ||
            (!oneWay && !offRoad && now - cameBesideAt < CAME_BESIDE_MS && laneLearner.lanes(-1) <= 1 && laneLearner.lanes(1) == 0)
        colours.keys.retainAll(boxes.keys)
        lamps.keys.retainAll(boxes.keys)
        faced.retainAll(boxes.keys)
        slots.keys.retainAll(boxes.keys)
        places.keys.retainAll(boxes.keys)
        led.keys.retainAll(boxes.keys)
        drove.keys.retainAll(boxes.keys)
        came.keys.retainAll(boxes.keys)
        sides.keys.retainAll(boxes.keys)
        tails.keys.retainAll(boxes.keys)
        val fade = exp(-(now - placedAt).coerceIn(0L, 1000L) / PLACE_MS)
        placedAt = now
        places.values.forEach { it[0] *= fade; it[1] *= fade }
        // Carried on by the tracker though the detector sees it no more, at the side of the picture or beside the car: it
        // went out of the picture. Not drawn on for a second (a car passed stood beside the car's own after it had gone).
        val gone = placed.filter { p ->
            boxes[p.id]?.let { !it.fresh && (DrawnRoad.cut(it.box, across) || (p.aheadM < SteadyVehicles.PASSED_WITHIN_M && abs(p.sideM) > RoadPicture.LANE_M * 0.6f)) } == true
        }.mapTo(HashSet()) { it.id }
        // Every vehicle's box, for what stands in front of what.
        val nearer = found.filter { it.score >= VehicleTracker.HIGH }.map { it.box }
        val comes = HashSet<Int>()
        trace?.invoke("f,$now,$speedMps,${seenLane.lines},${road != null},${road?.oneWay},${road?.halfWidth},$two,$oneWay,$offRoad")
        // The lane's lines only where they are a lane's; one line alone, while two were a moment ago.
        val lane = GroundPlace.trusted(band, seenLane, aspect)
        if (lane.lines == 2) laneAt = now
        val offset = steadyOffset(lane.offset.takeIf { lane.lines == 2 || (seenLane.lines == 1 && now - laneAt < LANE_HOLD_MS) }, speedMps, now)
        // Someone in or on a vehicle (a rider, a driver through the glass) is drawn with it, not standing on the road.
        val seen = beside.filter { s ->
            s.plausible(aspect) && (s.kind != ThingKind.PERSON || found.none { v -> s.box.centerX in v.box.left..v.box.right && (s.box.top + s.box.bottom) / 2 in v.box.top..v.box.bottom })
        }
        val drawn = RoadPicture(
            steady.update(placed.filter { it.id !in gone }.map { p ->
                // Aside by the lane's own lines where they are seen: the bearing times the distance puts a car a lane off
                // as soon as the camera is turned a little. The vehicle the warnings follow is in the lane by definition.
                val lined = boxes[p.id]?.let { GroundPlace.aside(it.box, band, lane) }
                // Straight on where the map's road has bent well away, it stands beside the road (in a drive, on a verge):
                // not the vehicle ahead, and drawn where it stands rather than on the bend.
                val bend = if (p.lead && lined == null) map?.bendAt(p.aheadM) ?: 0f else 0f
                // By its bearing it is that far from straight on, and the drawing wants it from the road's middle where it
                // stands: less what the road as drawn has bent by there, or on a bend every vehicle stood the bend aside.
                val bearing = p.sideM - (around?.bendAt(p.aheadM) ?: 0f)
                // Nor one that the road as it bends leaves aside: the warnings look straight on, and before a bend took up
                // a car parked on its outside, drawn in the car's way until it was passed.
                val face = faces?.invoke(p.id)
                // By its lamps too, and sooner: white ones are its front, red ones its tail whatever its shaking distance says.
                val lamp = boxes[p.id]?.let { facing(p.id, it.box, DrawnRoad.cut(it.box, across), p.kind == VehicleKind.TRUCK || p.kind == VehicleKind.BUS, rgb, nearer, face) } ?: 0
                // Its front seen, left of the car's lane by its bearing: one that comes, not the vehicle ahead, and aside by
                // its bearing (the lane's lines run on to where it is put it in the car's lane until 15 m off: of those that
                // came, 25 to 40 m off, the lines put 65 in 100 left of the lane and the bearing 84).
                val frontLeft = lamp > 0 && bearing < -RoadPicture.LANE_M / 2
                // Standing at the kerb, it is not the vehicle ahead on the warnings' word: on a bend they take up a parked row
                // the car is heading at (the map's bend comes late there), and it was drawn in the car's lane until passed.
                // Its own place brings it back into a lane, as any parked one's does.
                val kerbed = slots[p.id] == KERB && oncoming.stands(p.id, ownMps)
                val leads = p.lead && !frontLeft && !kerbed && abs(bend) <= OFF_BEND_M && (lined != null || abs(bearing) < LEAD_WITHIN_M + LEAD_WITHIN_SHARE * p.aheadM)
                // (Near and well aside it is drawn where it stands: a car parked at the kerb that the warnings took up was
                // drawn in the car's way, under its bonnet as it was passed.)
                val side = lined?.takeUnless { frontLeft } ?: if (leads && !(p.aheadM < LEAD_ASIDE_WITHIN_M && abs(bearing) > LEAD_ASIDE_M)) 0f else bearing
                // The vehicle ahead is taken to come only when it closes much faster than a stopped one would.
                // Turned across the road (crossing, turning off, parked aslant), by how wide its outline is.
                val kind = ThingKind.of(p.kind)
                // Side-on or end-on by the network's word over the last frames, not this one's alone: the detector sees a
                // vehicle on every other frame, and one frame's doubt had a parked car swing to and fro.
                if (face != null) sides[p.id] = (sides[p.id] ?: face[2]).let { it + (face[2] - it) * SIDE_EASE }
                val sideOn = sides[p.id]?.let { if (it >= SIDE_ON) true else if (it <= END_ON) false else null }
                // Side-on, its tail is the end that shows red (its lamps): the way it moves across the picture does not
                // tell on a roundabout, nor of one that stands. 13 of 14 such vehicles in the recorded drives were told right.
                if (sideOn == true && rgb != null) boxes[p.id]?.takeIf { it.fresh }?.let { tails[p.id] = (tails[p.id] ?: 0f) + redLeft(it.box, rgb) }
                val noseRight = tails[p.id]?.let { if (it >= TAIL_SURE) true else if (it <= -TAIL_SURE) false else null }
                val turn = boxes[p.id]?.let { oncoming.turn(p.id, kind, it.box.width / (it.box.height * aspect) * kind.heightM, side, p.aheadM, now, sideOn, noseRight) } ?: 0f
                // Its distance was read off its width as a tail's: turned, it shows more, and is that much further.
                val wider = if (leads) 1f else Turned.wider(kind, turn)
                val ahead = p.aheadM * wider
                // Aside by its bearing, it is that much further aside too: a bus side-on across a car park is not in the car's lane.
                val aside = if (lined == null) side * wider else side
                // Off the road, in a car park, nothing is traffic: none comes, none is the vehicle ahead.
                // Nor is the pace told of one a nearer vehicle stands well in front of: what shows of it grows as the nearer
                // one moves off it, not as it nears (the further of two cars parked on a pavement "drove", in the car's lane).
                val isCut = boxes[p.id]?.let { DrawnRoad.cut(it.box, across) || covered(it.box, nearer) } == true
                // How its picture has grown: over half a second far off, where a fifth of one shows too little.
                val grown = if (grey == null || isCut || p.aheadM > GROWTH_WITHIN_M) null
                else boxes[p.id]?.takeIf { it.fresh }?.let { growth.update(p.id, it.box, now, if (p.aheadM < GROWTH_NEAR_M) 200L else 500L, greyW, greyH, grey) }
                val nears = oncoming.update(p.id, ahead, aside, if (leads) speedMps * 1.5f else ownMps, now, boxes[p.id]?.box?.height ?: 0f, isCut, grown) && !offRoad
                // Its front alone says which way it faces, not that it drives: one parked facing the car shows its lamps too,
                // and was drawn coming down the other way's lane. It comes when it nears faster than a standing thing would,
                // or while the car is too slow to tell. (A front only on the left, where the other way's traffic is: ahead
                // and on the right a far tail lamp burnt white in the dark read as one.)
                val fronted = lamp > 0 && !leads && !offRoad && aside < -RoadPicture.LANE_M / 3
                // Once it comes it goes on coming for a moment, unless it shows its tail: far off its place aside and its pace
                // shake about what says so, and it hopped between the two lanes.
                val comesNow = lamp >= 0 && (nears || (fronted && !oncoming.stands(p.id, ownMps)))
                if (comesNow) came[p.id] = now
                val coming = comesNow || (lamp >= 0 && !offRoad && came[p.id]?.let { now - it < COMES_KEPT_MS } == true)
                // On a two-way road what stands or drives in the left lane faces the car, coming or parked there (one
                // parks facing the way one drove): drawn so from the first, unless it is seen to drive the car's way (one
                // overtaking) or shows red lamps. Over 25 clips a coming car was drawn tail first until 24 m off.
                // Once so, it stays so until it is seen to be otherwise: it does not turn about as its place aside shakes.
                val may = two && lamp >= 0 && !leads && !offRoad && !oncoming.drives(p.id, ownMps)
                if (!may) faced -= p.id else if (aside < -RoadPicture.LANE_M / 2 && abs(turn) < 0.5f) faced += p.id
                val towards = coming || fronted || p.id in faced
                if (coming) comes += p.id
                val high = boxes[p.id]?.let { oncoming.tall(p.id, it.box.height / it.box.width * aspect, DrawnRoad.cut(it.box, across)) } == true
                // A "lorry" about as high as wide is the detector's word for a pickup or a tall car seen tail on (a lorry's
                // tail is half as high again as wide, and side-on it is far wider than high): drawn as a van, not a 12 m box.
                val van = (p.kind == VehicleKind.CAR && high) || (p.kind == VehicleKind.TRUCK && oncoming.shape(p.id) in LOW_LORRY)
                // One that comes drives the other lane, wherever its small far box seemed to stand; it is not the vehicle ahead.
                // (Not one seen side-on: it crosses the road where it is.)
                val other = coming && abs(turn) < 0.5f
                trace?.invoke("v,$now,${p.id},${p.kind},${p.aheadM},${p.sideM},$lined,$leads,$turn,$ahead,$aside,$nears,$lamp,$fronted,$coming,${p.id in faced},$towards,${oncoming.told(p.id)},${boxes[p.id]?.fresh},${boxes[p.id]?.score},$bearing,${p.lead},${boxes[p.id]?.box?.let { "${it.left},${it.top},${it.right},${it.bottom}" }}")
                Thing(if (van) ThingKind.VAN else kind, if (other) minOf(aside, -RoadPicture.LANE_M) else aside, ahead, lead = leads && !towards && !offRoad, oncoming = towards, turn = turn, id = p.id,
                    colour = boxes[p.id]?.let { colourOf(p.id, it.box, DrawnRoad.cut(it.box, across), rgb, nearer) } ?: 0)
            }, now, gone) + things.update(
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
        // One that came a moment ago and is drawn on though the detector missed it on this frame still comes (far off the
        // detector sees it on every other frame: it stood in the car's lane, tail first, on the frames between).
        for (t in drawn.things) if (t.oncoming && came[t.id]?.let { now - it < COMES_KEPT_MS } == true) comes += t.id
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
        val read = !offRoad && now - solidAt <= SOLID_HOLD_MS
        val beyond = read && solidL < DASHED && solidR > SOLID
        // On a road the map says is driven one way (a carriageway of two), the same on the right: its edge is a solid
        // line or a long-dashed one, and dashes are another lane's.
        val beyondRight = read && oneWay && solidR < DASHED && solidL > SOLID
        // And a solid line is the road's edge: on the right of any road, on the left of one driven one way (on another it
        // is the middle line, the other way's lane beyond it). The car changed lanes, and the lane it left is not on both
        // sides of it.
        // Not while a vehicle drives there: what is seen driving in a lane outweighs a line misread.
        fun empty(side: Int) = drawn.things.none { it.kind.vehicle && it.x * side > RoadPicture.LANE_M * 0.6f && it.z < 60f }
        if (read && solidR > SOLID && empty(1)) laneLearner.none(1)
        if (read && oneWay && solidL > SOLID && empty(-1)) laneLearner.none(-1)
        // The road's lanes, with or without lines on it: where vehicles were seen to drive.
        laneLearner.update(
            (if (offRoad) emptyList() else drawn.things.filter { it.kind.vehicle && (it.id in comes || oncoming.drives(it.id, ownMps)) }) +
                // Taught as a vehicle driving there would.
                (if (beyond) listOf(Thing(ThingKind.CAR, -RoadPicture.LANE_M, 10f)) else emptyList()) +
                if (beyondRight) listOf(Thing(ThingKind.CAR, RoadPicture.LANE_M, 10f)) else emptyList(),
            now
        )
        // No more lanes than the map's road has: a road up to a main road's width, not driven one way, is one lane each
        // way. Vehicles' places aside shake: far ones on a slip road or a car park drew a country road five lanes wide,
        // and the car ahead round a bend a second lane on the right for itself.
        // On a two-way road the other way's lane is there whether or not anything was seen in it yet.
        if (comesBeside(drawn.things, comes)) cameBesideAt = now
        // Held ([LaneCounts]): the map lost for a moment or a line misread took a lane away and brought it back.
        val left = laneCounts.held(-1, laneLearner.lanes(-1).let { if (two) 1 else it }, now)
        val right = laneCounts.held(1, laneLearner.lanes(1).let { if (two) 0 else it }, now)
        return drawn.copy(
            things = laneHold.update(drawn.things.map { inLane(it, left, right, two, oneWay, comes, ownMps, offRoad) }, now) { oncoming.stands(it, ownMps) },
            lanesLeft = left, lanesRight = right, lanesLearned = true, leftSolid = read && solidL > SOLID, rightSolid = read && solidR > SOLID
        )
    }

    /**
     * Vehicle [t] put where vehicles are on this road: in the middle of one of its lanes ([left] and [right] of the car's
     * own, and on a road driven both ways ([two]) the other way's lane on the left), or, standing beyond the outermost,
     * at the kerb. Its place aside as read shakes by a metre and more: parked cars were drawn in the other way's lane and
     * in a lane the road does not have, and driving ones astride the lines (clip 20261204-133829). Not one turned across
     * the road (it crosses it where it is), nor one further aside than the kerb (in a drive, a car park, a side road).
     */
    private fun inLane(t: Thing, left: Int, right: Int, two: Boolean, oneWay: Boolean, comes: Set<Int>, ownMps: Float, offRoad: Boolean): Thing {
        if (!t.kind.vehicle || offRoad || t.id == 0 || abs(t.turn) >= 0.5f) return t
        val lane = RoadPicture.LANE_M
        // Its place in lanes: all that was read of it lately, the nearer the more believed.
        val k = places.getOrPut(t.id) { FloatArray(2) }.let {
            val w = 1f / (t.z * t.z).coerceAtLeast(PLACE_NEAR_M * PLACE_NEAR_M)
            it[0] += w
            it[1] += w * t.x / lane
            it[1] / it[0]
        }
        // The vehicle ahead is in the car's lane: in its middle, not stepping aside as the lines under it shake. Near and
        // well aside (parked at the kerb, taken up by the warnings) it is drawn where it stands.
        // Not on one frame's word: the warnings take up a parked car for a frame on a bend, and let go of the car ahead a
        // frame now and then (each went to the car's lane and back, to the kerb and back).
        val now = placedAt
        val l = led[t.id]
        if (t.lead) { if (l == null) led[t.id] = longArrayOf(now, now) else l[1] = now } else if (l != null && now - l[1] >= LEAD_KEPT_MS) led.remove(t.id)
        val ahead = l != null && if (t.lead) now - l[0] >= LEAD_AFTER_MS else now - l[1] < LEAD_KEPT_MS && slots[t.id] == 0
        if (ahead && abs(t.x) < RoadPicture.LANE_M * LEAD_HOLD && (t.z > LEAD_ASIDE_WITHIN_M || abs(t.x) < LEAD_ASIDE_M)) {
            slots[t.id] = 0
            trace?.invoke("s,${t.id},${t.x},$k,ahead,${t.lead},,0,$left,$right,$two,$oneWay,${t.z}")
            return t.copy(x = 0f)
        }
        if (t.lead && ahead) return t
        // On a carriageway driven one way, one that comes drives the other carriageway, which the map draws.
        if (oneWay && t.oncoming) return t
        val side = if (k < 0) -1 else 1
        // The lanes a driving vehicle may be in: those learned, the other way's on a two-way road, and before any is
        // learned on a road driven one way (or with no map) as many as a carriageway has.
        val most = if (side < 0) maxOf(left, if (two) 1 else MAX_LANES) else maxOf(right, if (two) 0 else MAX_LANES)
        val outer = if (side < 0) left else right
        val kerb = side * (lane * (outer + 0.5f) + KERB_M)
        if (abs(t.x) > lane * (maxOf(most, outer) + 0.5f) + KERB_M + OFF_KERB_M) { slots.remove(t.id); return t }
        // Told to drive, it does for a moment longer: the telling wavers, and it hopped between a lane and the kerb with it.
        if (t.id in comes || oncoming.drives(t.id, ownMps)) drove[t.id] = now
        val driving = drove[t.id]?.let { now - it < DRIVES_KEPT_MS } == true
        val standing = !driving && oncoming.stands(t.id, ownMps)
        val was = slots[t.id]
        // On a road driven both ways, one that drives the car's way is in the car's lane, or overtaking in the other
        // way's: it is not at the kerb nor in a lane on the right, wherever a bend puts its bearing. (Told to drive, a
        // vehicle does: of those that stood, 1 in 100 was told so over 26 clips.)
        if (two && driving && t.id !in comes) {
            val at = if (k < (if (was == -1) -0.6f else -0.75f)) -1 else 0
            slots[t.id] = at
            trace?.invoke("s,${t.id},${t.x},$k,$driving,$standing,${if (was == KERB) "kerb" else was},$at,$left,$right,$two,$oneWay,${t.z}")
            return t.copy(x = at * lane, oncoming = false)
        }
        // Out of the outermost lane's middle towards the kerb (on a side with no lane, out of the car's own), not driving:
        // parked there. Streets are narrower than the lanes drawn: one parked across a town street reads 4.8 m aside.
        // One that drives is beyond the road's lanes only out of them all.
        val out = maxOf(outer + KERB_HOLD, NO_LANE_HOLD)
        val beyond = if (driving) abs(k) > most + 0.5f else abs(k) > out
        // Once at the kerb it leaves it only when it drives or is well back into a lane: it went back and forth.
        val parked = if (was == KERB && !driving) abs(k) > out - 0.25f else beyond
        val at = when {
            // One that comes is in the other way's lane from the moment it is told to: not when its place has followed.
            t.id in comes -> minOf(k.roundToInt(), -1).coerceAtLeast(-maxOf(most, outer, 1))
            parked -> KERB
            // Standing right of the car's lane's middle and never the vehicle ahead: parked at the kerb, not stopped in the
            // lane (a stopped one the warnings hold). Far off on a bend a parked row's bearing puts it in the car's lane.
            standing && l == null && side > 0 && outer == 0 && k > PARKED_FROM -> KERB
            else -> {
                val near = k.roundToInt().coerceIn(-maxOf(most, if (side < 0) outer else 0), maxOf(most, if (side > 0) outer else 0))
                // A lane is left only once well into the next: a place aside shaking about a line does not hop. On a road
                // driven both ways the car's own is left for the other way's at the line itself: what is in the car's
                // lane and does not drive its way is the vehicle ahead, stopped, and that one the warnings hold.
                val hold = if (two && was == 0 && k < 0) 0.5f else LANE_HOLD
                (if (was != null && was != KERB && abs(k - was) < hold) was else near)
            }
        }
        slots[t.id] = at
        trace?.invoke("s,${t.id},${t.x},$k,$driving,$standing,${if (was == KERB) "kerb" else was},${if (at == KERB) "kerb" else at},$left,$right,$two,$oneWay,${t.z}")
        // Only the other way's side faces the car: in the car's lane or on its right one is drawn tail on unless it comes
        // (the car ahead, a moment not taken for it, stood at its lane's left line and was drawn facing the car).
        val faces = t.oncoming && (t.id in comes || (side < 0 && at != 0))
        return t.copy(x = if (at == KERB) kerb else at * lane, oncoming = faces)
    }

    companion object {
        /** [slots]' word for a vehicle parked at the kerb. */
        private const val KERB = Int.MIN_VALUE
        /** A parked car's middle this far beyond the outermost lane's edge; further aside than this again, it is off the road. */
        const val KERB_M = 1.2f
        const val OFF_KERB_M = 2.5f
        /** A vehicle drawn in a lane stays in it until its place aside is this many lanes from that lane's middle. */
        /** The facing network this sure of a vehicle's end, it is taken at its word. */
        const val FACE_SURE = 0.8f
        const val SIDE_EASE = 0.3f
        /** The red one end has shown more than the other, summed over the frames: its tail is told. */
        const val TAIL_SURE = 1f
        /** Eased, the network's chance of a side over this is a vehicle seen side-on; under [END_ON], one seen end-on. */
        const val SIDE_ON = 0.6f
        const val END_ON = 0.2f
        const val GROWTH_WITHIN_M = 70f
        const val GROWTH_NEAR_M = 25f
        const val LANE_HOLD = 0.58f
        /** The vehicle ahead is drawn in the car's lane while its place aside is within this many lanes of its middle. */
        const val LEAD_HOLD = 0.9f
        /** A vehicle is drawn as the one ahead once it has been so this long, and this long after it last was. */
        const val LEAD_AFTER_MS = 150L
        /** Without the lane's lines, the vehicle ahead is within this of the road's middle as the map bends it, and this share of its distance more. */
        /** One that stands, never the vehicle ahead, is parked once this many lanes right of the car's lane's middle. */
        const val PARKED_FROM = 0.15f
        const val LEAD_WITHIN_M = 1.5f
        const val LEAD_WITHIN_SHARE = 0.03f
        const val LEAD_KEPT_MS = 500L
        const val DRIVES_KEPT_MS = 1_000L
        const val COMES_KEPT_MS = 1_000L
        /** A place across the road read this long ago counts a third as much, and one read nearer than this no more than there. */
        const val PLACE_MS = 1_000f
        const val PLACE_NEAR_M = 8f
        /** One that does not drive is at the kerb once this many lanes beyond the outermost lane's middle, or this many off the car's own on a side with none. */
        const val KERB_HOLD = 0.3f
        const val NO_LANE_HOLD = 0.45f
        /** At most this many lanes on a side of a carriageway before any is learned. */
        const val MAX_LANES = 2
        /** The map's island or median holds the road two-way for this long after it was last seen. */
        const val SPLIT_HOLD_MS = 10_000L
        /** A map's road up to this half width (all but a motorway) that is not driven one way is two-way, a lane each way. */
        const val TWO_WAY_HALF_M = 5f
        /** A vehicle seen to come down the next lane on the left makes the road two-way for this long. */
        const val CAME_BESIDE_MS = 60_000L

        /** Whether one of [things] that comes ([comes]: their ids) is near and in the lane next on the car's left. */
        internal fun comesBeside(things: List<Thing>, comes: Set<Int>): Boolean = things.any {
            it.kind.vehicle && it.id in comes && it.z < RoadPicture.LANES_WITHIN_M && it.x > -1.5f * RoadPicture.LANE_M && it.x < -0.5f * RoadPicture.LANE_M
        }
        /** A "lorry" whose outline is this high over its width is a pickup or a tall car. */
        val LOW_LORRY = 0.75f..1.15f
        /** A vehicle's lamps are read off a box at least this wide in the frame, and believed after this many frames. */
        const val LAMP_FROM = 0.02f
        const val LAMP_FRAMES = 3
        /** A line read on under this share of the road's rows is dashed, over that one solid (22 clips, 2026-12-02: 0.2 and 0.4). */
        const val DASHED = 0.27f
        const val SOLID = 0.33f
        private const val UNSURE = 0.3f
        /** How slowly the lines' reading is followed, and how long it holds while they are not both seen. */
        const val SOLID_EASE_MS = 1_200f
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
