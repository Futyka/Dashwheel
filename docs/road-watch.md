# Road watch

Experimental, and marked so in both apps. The phone, in a holder behind the windscreen, watches the road with its camera; the head unit warns the driver. The road recorder (below, also experimental) keeps clips of the road on the phone.

## Who does what

| Part | Where | What it does |
|---|---|---|
| `LaneFinder`, `LaneTracker` | `link/.../roadwatch/` | The car's lane in each frame: bright stripes on the road, voted into straight lines (Hough), followed from frame to frame. Learns where the car usually drives in its lane, so a phone off the middle of the windscreen still reads 0. |
| `SeenRoad`, `SeenLanes`, `LaneCount` | `link/.../roadwatch/` | The lane model's two masks (lane lines, drivable road) laid over the lane picture; the car's lane lines followed on them; how many lanes there are and which the car is in. Replay only for now. Below. |
| `VehicleTracker` | `link/.../roadwatch/` | Each vehicle followed from frame to frame: seen twice before it counts, carried over the frames a look misses it, its box smoothed; the detector's doubtful boxes count only where a vehicle already is. Below. |
| `LeadTracker` | `link/.../roadwatch/` | The vehicle ahead in the lane, from the detector's boxes. Distance from its apparent width (rough); time to reach it from how fast it grows (does not depend on the guessed width). |
| `RoadRules` | `link/.../roadwatch/` | When to warn: collision, lane, following too close, traffic moving off. |
| `RoadScene` | `link/.../link/` | Phone to head unit, about ten times a second while Road watch runs. |
| `RoadWatch`, `RoadDetector`, `RoadWatchActivity` | `companion/` | The camera (CameraX), the vehicle detector (LiteRT), the screen over the camera's picture. |
| `RoadWatch`, `RoadAlertOverlay` | `app/` | Applies `RoadRules` with the car's own speed and indicators, shows `AlertKind.ROAD`, plays the tones. |

The shared part is plain Kotlin, tested on the JVM with drawn roads (`link/src/test/.../roadwatch/`), and replayed over recorded drives with `tools/roadwatch-replay` (its README): every change to the lane or vehicle logic is judged there, on real clips, by numbers.

## Placing the phone

The first time Road watch opens, a guide helps the driver place the phone. It comes back from the Place button, and by itself when the phone has turned more than 6° in its holder for 3 s, once the car is stopped. It never comes up while driving. It checks four things live (`Mount` in link):

- **Level:** gravity's lean across the screen, within 3°.
- **Aim:** the horizon gravity predicts, for the camera's view, sits between 33 and 50 % of the picture's height. This works parked, with no lane in sight.
- **Dashboard:** the dark band along the bottom, compared with the road just under the horizon, covers at most 22 % of the height.
- **Pillar:** the dark columns running in from either side, above the road, cover at most 8 % of the width.

The last two say "too dark" at night rather than guess. Each check shows what to do. The horizon gravity predicts is drawn over the band it belongs in, leaning as the phone leans. Once all are good for 3 s, the guide keeps:
- the predicted horizon, as the horizon learner's start;
- where the dashboard starts, as the road band's bottom (`bonnetY`, which had been a fixed 0.92 and was too low for the user's car);
- gravity's direction, to notice the phone moved.

## The vehicle detector

EfficientDet-Lite2 (COCO, Apache 2.0) from TensorFlow's model storage, 7.6 MB, with the detection post-processing built in: input 448 x 448 RGB uint8; outputs boxes `[1,25,4]` (ymin, xmin, ymax, xmax), classes `[1,25]` (0-based COCO: 2 car, 3 motorcycle, 5 bus, 7 truck, 1 bicycle), scores `[1,25]`, count `[1]`. Fetched once on the driver's request and checked against its SHA-256 (`RoadModel`); a phone that had Lite0 fetches it by itself. When Road watch starts it times the model for 40 frames on the graphics chip (LiteRT's GPU delegate, where the phone takes it) and 40 on four processor threads, and keeps the faster. On the S25 in a warm car the graphics chip took 106 ms a frame, against 48 ms cool.

The main camera is zoomed 1.3 times: less dashboard and sky, and the road ahead in more of the sensor's detail. On the recorded drives (cropped to match), the car ahead was found at 50 to 80 m 80 % of the time against 60 %, half as many boxes were invented, the false collision warnings went from 15 to 13, and signs stayed as readable. Both lane lines came out better on some drives and worse on others.

It looks at the road in turns. On one frame it takes a square as wide as the 4:3 picture is tall, so the picture isn't squashed. On the next frame it takes the middle half of that square around the horizon, at twice the detail, for far vehicles. Boxes cut off by that look's edge are dropped: those are near vehicles, which the square sees whole. Each frame's vehicles go to `VehicleTracker` (below), which carries a vehicle over the frames the other look misses it. Taking the horizon look two frames in three while nothing was within 40 m was tried on 2026-10-27 (`detect.py --looks both` writes both looks' boxes, tagged, and the replay takes the look the phone would): the car ahead was seen 57.1 % → 57.5 % of the time, with three more false collision alarms on the village drives, so it stays at every other frame.

### How it was chosen (2026-10-26)

Measured against a big model run on the PC (YOLOPv2, trained on BDD100K dashcam drives; `tools/roadwatch-replay/eval/`), on the Jakarta drive and three of the user's village drives. The score is the share of the reference's vehicles found, for the nearest one straight ahead:

| Detector | 15-30 m | 30-50 m | 50-80 m | Boxes invented / 100 frames |
|---|---|---|---|---|
| Lite0, the square only (before) | 78 % | 22 % | 0 % | 3.9 |
| Lite0 + the horizon look | 96 % | 84 % | 21 % | 6.6 |
| **Lite2 + the horizon look** | **99 %** | **93 %** | **60 %** | **8.2** |
| YOLOX-tiny + the horizon look | 98 % | 94 % | 86 % | 16.9 |

On the village drives alone, Lite2 with the horizon look found the car ahead 100 / 96 / 52 % of the time at those distances, against 51 / 9 / 0 % before. YOLOX-tiny (Apache 2.0) sees furthest. It also invents twice as many boxes, is about four times heavier, and would need converting and hosting. A threshold of 0.3 instead of 0.4 found more and invented about three times as much. Requiring a box on 3 frames running halved what was invented but lost range, and the collision warning already waits for several frames. The ultra-wide lens (zoom 0.6) was tried too, and it made vehicles too small for these models (draft PR #82).

The replay's `detect.py` crops as the phone does: the square is 0.75 of a sideways 16:9 recording's width and reaches above and below it. Before 2026-10-26 it took a square as tall as the recording, which made vehicles look a third bigger than the phone sees them.

## Following the vehicles

The detector sees each frame on its own: a car it misses for a frame is gone, a box it invents for a frame is a car, and every box shakes a little. `VehicleTracker` (link, the idea of ByteTrack, Zhang et al. 2022) follows each vehicle from frame to frame:

- a vehicle counts once it has been seen on two frames, and has a steady `Detection.id`, which `LeadTracker` keys its history on instead of box overlap (together with its kind: a far car taken for a truck, then for a car, has its distance rescaled from 2.5 to 1.8 m of width, which read as closing at 26 m/s on the motorway on 2026-10-27, so a change of kind starts the history afresh);
- one missed for a moment goes on where it was heading, for half a second;
- the detector's doubtful boxes (score 0.2 to 0.4; `RoadDetector` now keeps everything from 0.2) count only where a vehicle already is, so far cars, which they mostly are, are kept without the things they invent;
- each box is smoothed with its own motion (an alpha-beta filter, 0.5 of each sighting into the box, 0.05 into its motion), so the growth the time to impact is read from is the car's, not the box's shaking. 0.2 into the motion made the closing speed twice as jumpy as before; 0.05 leaves it a third jumpier;
- only the sure boxes (0.4 and up) hide the road from the lane finder: the doubtful ones took lane lines with them.

On the 14 collision clips of 2026-10-24/26 (all false alarms) and 100 s of Jakarta, against main on the same boxes (2026-10-27):

| | Main | Tracker |
|---|---|---|
| False collision alarms | 21 | 14 |
| Car ahead seen (mean of the clips) | 50.6 % | 55.1 % |
| Frames with a time to impact | 2018 | 2648 |
| Closing speed, mean change frame to frame | 0.46 m/s | 0.61 m/s |
| Both lane lines kept | 66.6 % | 65.0 % |

The alarms left are parked and oncoming cars in villages, as before. Jakarta gained one (at 18.9 s, in slow traffic replayed at a fixed 90 km/h, which means nothing there).

### Tried the same day and dropped

- **People as leads** (COCO's person class; a pedestrian in the path in town). They set off 6 of 19 alarms: people walking beside the road, inside the corridor, and inside the "lane" too, since a village street without a centre line gives a lane as wide as the road. Left out.
- **Distance from where the box meets the road** (the camera's height over the horizon's row, class-free). On a stationary car the true distance falls by exactly speed × time: over 1,219 one-second windows the width-based distance fell 0.86 of that, the ground-plane one 0.05. At the phone's view the horizon's row must be right to a fraction of a percent of the height, and the learned horizon isn't. Width stays.

### A detector trained on dashcam drives (2026-10-27)

YOLOX-tiny (Apache 2.0) fine-tuned on the user's 33 phone clips and the Jakarta hour, labelled by YOLOPv2 on the PC's graphics card (`eval/reference.py --device cuda`; 17,479 frames, 101,475 boxes, one class), 30 epochs on the 3080 Ti. Scored as the phone would run it (`eval/detect_x.py`, the horizon look on alternate frames) on three clips kept out of the training, against Lite2 and the stock YOLOX-tiny, the share of the car ahead found:

| Detector, score floor | 15-30 m | 30-50 m | 50-80 m | 80 m + | Boxes invented / 100 frames |
|---|---|---|---|---|---|
| Lite2, 0.4 (the phone's) | 94 % | 86 % | 57 % | 3 % | 4.4 |
| YOLOX-tiny stock, 0.4 | 95 % | 94 % | 85 % | 47 % | 11.1 |
| YOLOX-tiny fine-tuned, 0.4 | 77 % | 84 % | 74 % | 61 % | 24.2 |
| YOLOX-tiny fine-tuned, 0.6 | 74 % | 82 % | 72 % | 56 % | 9.8 |

It sees furthest, and it is worse than the stock model up to 50 m and invents more: trained on whole frames shrunk to 416 pixels, it has not learned the near, big cars the phone's square shows. Not on the phone: it would need near frames in the training (the phone's own crops), the ONNX-to-TFLite conversion, a YOLOX decoder in `RoadDetector`, hosting, and the NPU for its cost (twice Lite2's). The stock YOLOX-tiny remains the better candidate for the range alone.

## A car beside the path, not in it

A car parked at the edge of a street without lines, or coming the other way in its own half, sits inside the guessed lane. As the car closes in, `LeadTracker` measures how far its sides slide across the picture for each bit it grows taller. That gives each side's distance aside in metres, whatever the camera's aim. The height is used, not the width: a car beside the path shows its flank, which widens its box towards the path. The inner side of the box is the far front corner, so the side read is the outer one (the back corner), and the inner side is one car's width in from it. A car wholly more than 1.1 m from the middle of the path (half the car's width and 20 cm) is driven past: it gets no time to impact. That verdict holds as long as the car's box is no nearer the middle of the picture than when it was given, and at least a tenth of the picture's width off it (about a car's half width at ten metres): in the last five to ten metres the flank fills the box, which stops sliding and only grows, and the sides then read inside the path (vans parked at the kerb on the night drive of 2026-10-28, both of the phone's collision warnings). A car that cuts in comes back towards the middle, and its time to impact with it.

On the 13 collision clips of 2026-10-24/26 (all false alarms), this cut the alarms from 23 to 15. Measured by the width, the remaining parked cars had read 1 to 1.5 m aside. On Jakarta, a closing car ahead kept its time to impact 96 % of the time (94 % before). Taking the car's turn out with the gyroscope (draft PR #85) made no difference on these clips.

## Speed-limit signs

Every third frame, and on every frame for 1.5 s once one is seen, `SignFinder` (link, plain image maths) looks over the picture above the bonnet for round red signs. It samples every other pixel and marks the strongly red, well coloured ones. It groups those that touch, and keeps the groups that are round, ring-shaped (red over 20 to 65 % of their square) and light in the middle. That last test is what rules out brick walls, red cars and tail lights. The biggest sign at least 16 pixels across goes to `SignReader`. It copies the sign's face inside the ring, enlarges it to 160 pixels, and reads it with ML Kit's text recognizer on the phone, with no network. Only a speed limit counts (10 to 130 km/h), and `SignConfirm` believes it once it has been read twice within 3 s.

The limit goes to the car in `RoadScene.signKmh` for 2 s after it is read. The car's `SpeedLimit` holds it over OpenStreetMap's limit for the next 2 km, until the next sign, or until the sign that ends it. The phone shows it in a corner of Road watch, and the recorder notes it (`signKmh`).

### The sign that ends a limit

A 90 struck through a few kilometres after the 90 means the limit is over, and until 2026-10-26 Road watch kept the 90: the end sign has no red ring, so the finder never saw it. `SignFinder` now looks for it too, in the same pass (`SignKind.END`): a light disc with a thin dark rim and a dark bar corner to corner, over the number or over nothing ("end of all restrictions" has several bars; the first one found stands for the sign). Nothing on it needs reading. It is found from the bar outwards: the picture is walked down both diagonals (the bar rises to the right on the Continent, falls in Britain), starting on a dark cell with something much lighter a few cells away on both sides across the diagonal (the face), going on over dark cells with a step aside allowed (a bar not quite at 45°, from the phone leaning or the sign seen aslant), and through the number the bar strikes. A walk as tall as it is wide, at least 20 pixels across, is a bar; the disc it crosses is drawn round it and checked: the face either side of the bar is light over 40 % or more, the bar is at most 0.65 times as bright as the face's white (Germany's bar and rim are grey, not black), and a rim at most 0.75 times as bright runs round 55 % or more of the face, looked for on the frame's own pixels, since it is thin. A bar inside a red ring found on the same frame is a digit's stroke (a 7's). A twig against the sky has no rim; a dark wall has no light face.

Seen on two frames within 3 s (`SignConfirm.END`, the same rule as a number read twice), the phone drops the limit it had, shows the struck-through sign for 4 s where the limit was, and tells the car (`RoadScene.signEnd`, true for 2 s). The car's `SpeedLimit` drops the sign's limit and goes back to the map's from there. A car too old to know the field keeps the limit for its 2 km, as before.

Judged on drawn signs only so far (`SignFinderTest`: black and grey ink, against the sky and against a grey wall, rising and falling bars, 37° and 53°, with and without the number; a twig, a big 7 in a red ring); not yet on a drive. `roadreplay --signs dir` writes the end signs it finds beside the red rings (`end` in `signs.csv` and the file names), to look at.

Road watch analyses the picture at 1280 x 960 since 2026-10-26, against 640 x 480 before. At 640, a 30 or a 90 was only readable in the last moments before the car passed it.

Since 2026-10-27 the face goes first to `SignClassifier` (companion): a small network (`tools/roadwatch-replay/signs_model.py`, 1 MB in the companion's assets) that says in under a millisecond what a 32 × 32 picture of the face shows: a limit from 20 to 130, the end of a limit, another sign, or no sign. Sure (0.8 and up), its word stands and the text recognizer is skipped; else the text recognizer reads as before. It was trained on GTSRB (the German sign benchmark, 43 classes), with every limit from 20 to 130 written over real limit signs (the number wiped, a new one drawn: France's 40, 90, 110 and 130 have no German sign) and weight and height limits (3,5t, 2,6m) written the same way into "other" (a 3,5t had read as 110), plus crops of road pictures that are no sign. On GTSRB's test split it reads 99.0 % of the signs and 98.0 % of the limits; on the 120 faces the phone had kept, it read every 90 and 40 the text recognizer had read (43 of 43), six more it had not (they were too small for it), the 3,5t as "other", and no limit on the give-way triangles and lights.

On the user's drives (`roadreplay --signs dir` dumps what the finder finds), it found the 30 and 90 signs, the round signs without a number, the give-way triangles and a village name sign, with no brick walls. The reading itself only runs on the phone. Each face it tried to read is kept with what it read (the last 120, `GET /signs`), and `GET /roadwatch` gives the time each part of a frame takes, plus `minutes`: one reading a minute (fps, model and frame ms, GPU or not, thermal status 0-6) for the last three hours, to see whether the model slows with heat. On the first drive (2026-10-26), a sharp 90 passed at 80 km/h without being read: looking every third frame at 10 fps gave it one or two tries.

## The phone's nod and tilt

`PhoneHeading` (companion) reads the gyroscope and gravity while Road watch runs. Since 2026-10-27 a clip's notes carry, beside `headingDeg`: `pitchDeg`, the camera's nod over the last couple of seconds (the gyroscope turned about the picture's horizontal, fading with 2 s; a bump, a crest), and `tiltDeg`, how far the phone has turned in its holder since the driver placed it. Turned more than 6° for a second, the phone holds its warnings: the picture no longer shows the road as set up, and the guide comes up by itself once the car stands. Shifting the horizon by the nod frame by frame is not done yet: with `pitchDeg` in the notes it can first be judged on recorded drives.

The first drive with it (2026-10-27) showed gravity leaning with the car, not only with the phone: `tiltDeg` read 11° under 4.5 m/s² of braking, 8-10° for eight seconds after each stop, 10° in a bend, while the gyroscope's nod stayed under 1°. The hold would have muted the warnings exactly when braking. Since then it starts only once the gyroscope saw the phone nod or roll (`turnedDeg`, fading like the nod, past 3°), and gravity only keeps it while the phone stays turned.

The same drive fired "the car ahead moved off" twice at 0 km/h from a single frame: queued at 4.4 m behind a car at a red light, one frame read 9.7 m; parking, six frames slid from 7 to 6 m before the cars at 12 m. Since then a distance counts, as the queue or as the move, only once it has been read for 300 ms without a jump of more than 1 m from the frame before. The replay of that drive keeps the one real nudge, the car at the light pulling away 8 s later. The afternoon's drive added a third: parked at the kerb as the drive began, a van 12 m ahead whose box slid away as the phone was placed. A queue is something the car drove into, so the nudge now waits until Road watch has seen the car drive (10 km/h) since it started.

## Night

When the road between the horizon and the bonnet has been darker than 50 of 255 for 5 s, the camera is told to expose half a stop less (CameraX exposure compensation), so oncoming headlights don't open the exposure and wash out the car ahead's lights and the lane's lines; over 80 for 5 s, back to normal. Not yet tried on the road.

## The lane model

The idea is [YOLOPv2](https://github.com/CAIC-AD/YOLOPv2)'s (arXiv 2208.11434, MIT): one network that gives the vehicle boxes, the drivable area and the lane lines of a frame, trained on BDD100K's 100,000 drives. Its released model, taken apart on 2026-10-24: 38.95 M parameters; a YOLOv7 backbone (E-ELAN blocks, SPPCSPC) and FPN/PAN neck feeding three heads; the vehicle head (YOLOv7's `IDetect`, 3 anchors at strides 8/16/32) on the PAN's three outputs, the drivable-area head (upsampling, 2-class softmax) on the FPN at 1/16, the lane head (SE attention, transposed convolutions, one sigmoid channel) on the FPN at 1/8. Input 640 x 384; 72 GFLOPs a frame (18 at 320 x 192), 274 ms on four desktop cores. Too heavy for a phone that is also filming, and the vehicles are already found by EfficientDet-Lite0.

So Road watch takes the same two masks from a network built for them, small enough for a phone: TwinLiteNet (Che et al. 2023, MIT, commit `524141821c37`), trained for YOLOPv2's drivable-area and lane-line tasks on the same BDD100K drives, 0.44 M parameters. At 320 x 176 it costs 1.9 GFLOPs, 14 ms on four desktop cores. It is `tools/roadwatch-replay/road_lanes.tflite` (0.9 MB, its licence beside it), built by `tools/roadwatch-replay/lanes_model.py`, which refuses a conversion that disagrees with PyTorch (onnx2tf once mis-ordered the attention block's tensors). Input `[1,176,320,3]` float RGB 0..1, a 16:9 band of the upright frame as wide as the frame and set on the road; output `[1,2,176,320]`, the chance each pixel is road (plane 0) and lane line (plane 1).

Not on the phone yet: it runs in the replay (`lanes.py`, then `--lanes`), and goes on the phone once it beats the brightness finder there. `SeenRoad.fromModel` lays the two planes over the 160-wide lane picture, each pixel the most likely of the model's under it.

`SeenLanes` finds the car's lane on them. Each side's line is followed rather than voted for: from the line pixel nearest the car low in the picture, row by row up the road, each row taking the line pixels nearest where the line was heading (a few rows' gap allowed for a dash), then a curve (x = a + b s + c s²) through the followed points in the near part of the road: where it meets the bonnet's row is the line's place, and the lane line runs on from there the way the curve heads. A side with no line follows the road's edge the same way (a country lane has no markings). Vehicle boxes hide what is inside them. LaneFinder's straight lines voted up to the horizon did badly on the model's lines, which bend with the road and meet below the horizon over a crest.

`LaneCount` says how many lanes the road has and which the car is in (1 the leftmost). In a few rows near the car: out from the car to the road's edges (vehicles count as road), the lane lines between, and each gap as many lanes as the car's own lane (`LaneTracker.laneWidth`) fits in it, so a worn or hidden line still counts; the answer most rows agree on, held steady over 1.5 s by `LanePlaceTracker`. The replay shows it as "lane 2 of 3" and counts it in its summary. The car's place in its lane is the lane offset, as before.

On YOLOPv2's own sample frame (a New York expressway, concrete, dashed lines), the brightness finder found the right line only (21 % of the rows); the model, both, backed by 62 % and 55 % of the rows.

### On a recorded drive

5,000 frames, 2 min 52 s of elevated ramps and an urban motorway in Jakarta, `--speed 90`. The horizon matters more than anything else: the drive had been replayed with `--horizon 0.5`, but where the lane's two lines meet, over 2,203 frames, is at 0.59 of the height (quartiles 0.57 and 0.61).

| | Brightness, horizon 0.5 | Brightness, 0.59 set by hand | Brightness, learning from 0.5 | Model, learning from 0.5 |
|---|---|---|---|---|
| Both lines kept | 64 % | 91 % | 80 % | 84 % |
| False lane warnings | 4 (3 in the toll plaza, a curb at 17.9 s) | 1 (a curb at 20.8 s) | 4 (3 in the toll plaza, a curb) | 1 (a curb at 17.3 s) |
| The lane change right at 139.5 s, and back | caught | caught | caught | caught, once each |

What it took for the model: each line followed rather than voted for (above); the follow started from the line point nearest the car anywhere in the lower half of the road, not the first row that has one, or a dash's gap at the bonnet handed the side to the next lane's line and one lane change warned three times; and the road's edge taken for a side only within 1.4 lanes, not past a shoulder. Not yet: a junction's curb taken for the lane's left line (17.3 s, as the brightness finder).

The lane count: "1 of 1" on the single-lane ramps (most of the drive, right), "2 of 3" on the motorway at 170 s (right), "1 of 1" in the middle of three lanes at 150 s (wrong: the model's road mask covers the whole width there, so the road's edges are off the picture); unsure 15 % of the time.

## The horizon, learned

`HorizonLearner` (link): a lane's two lines run to a point on the horizon, so while the car drives on steadily (50 km/h and up), where the best line on each side meet (`LaneSighting.meetY`, taken before the lines are checked against the horizon: one set too high makes the real lines cross under it) goes into a histogram that fades over two minutes, and the horizon is its median. A crest puts the point low and a dip high, sometimes for a minute of ramps, which an average follows and a median over two minutes does not. The driver's drag sets where it starts, worth 3 s of driving; once 20 s of driving went in, the hint to drag the line goes, and the learned horizon is kept for the next drive. The phone's dotted line follows it.

On the drive above, from 0.4, 0.5 and 0.7: the brightness finder ends at 0.60, 0.60 and 0.62, but from too high slowly (2 minutes or more: with the horizon too high it finds fewer pairs); the model, from 0.5, is at 0.59 within 40 s. A wrong start costs one drive; the next starts where the last one ended.

`LaneTracker` learns where the car drives in its lane only while the car is within 0.3 of a lane of the middle: learning while it straddles a line drew its place along with the line, which then never passed under the car (the model run's car drifted from 0.50 to 0.31 of the width after one lane change, and took the left line for the right one).

## Warning limits

| Warning | When |
|---|---|
| Collision | Closing at 2 m/s or more, and 2.4 s or less to impact from 30 km/h (1.5 s from 8 km/h), two frames running. Closing faster than the car drives is ignored as a jumpy box. A box reaching below the bonnet or filling three quarters of the height is not a vehicle ahead (a finger over the lens while the phone is moved set one off). |
| Lane | From 60 km/h, a wheel on the line (offset 0.22 of the lane) and still drifting out, no indicator in the last 2 s. Once per side until the car is back in the middle. A line that would make the lane 1.5 times as wide as the one learned (a junction's far edge) is left out unless the lane stays that wide for 3 s. |
| Too close | From 50 km/h, under 0.8 s behind for 3 s. At most every 30 s. |
| Traffic moving | Stopped 3 s or more behind a vehicle within 12 m, which then moves 4 m away. Once per stop. |

## Phone sideways or upright

Either works, and turning the phone in its holder keeps the camera running. Upright, the frame's width spans the camera's narrower side (about 51° against 66°), so a marking, a lane and the corridor ahead all take a bigger share of the width: the shares in `LaneFinder` and `LeadTracker` are set for 66° and scaled by `widthShare` from the camera's real view, which `RoadWatchActivity` reads off the sensor's size and focal length for both sides. The detector looks at a square set on the road (around the horizon and the bonnet) rather than the middle of a tall frame. The car's learned place in its lane is kept separately for each orientation.

## The 3D road

Issue 179, experimental. Beside the camera's picture and the drawn road, Road watch's screen has a third view, the 3D road, in the look of the issue's two pictures: pale by day, blue by night (`RoadView.dark`). The view button goes round the three (camera, drawn, 3D road) and the choice is kept (`RoadViewChoice`); like the drawn road, it is offered only while the car's Experimental features are on. The camera goes on being read under it.

| Part | Where | What it does |
|---|---|---|
| `GroundPlace`, `LightColour`, `ThingTracker` | `link/.../roadwatch/` | What stands beside the vehicles put on the road in metres, a traffic light's lit lamp, and those things held steady between frames. |
| `MapTile`, `RoadMap` | `link/.../roadwatch/` | A vector map tile's roads and buildings, and from them the car's road ahead, the roads that meet it and the buildings beside it, in the car's frame. |
| `RoadPicture`, `RoadPainter` | `link/.../roadwatch/` | All the view shows, and that as polygons, discs and a label for any screen to paint. |
| `RoadTiles`, `DrawnScene` | `companion/` | The tiles fetched and kept; the view. |
| `DrawnRoadTile` | `app/` | The same drawing as a home tile, from the phone's `RoadSketch`. |

**From the camera.** The vehicles stand where the drawn road puts them (`DrawnRoad.place`). The detector's people (COCO 0), traffic lights (9) and stop signs (12) are kept for this view beside them (`RoadDetector.detect`'s `roadside`); the warnings still use the vehicles only. `GroundPlace` puts each on the road: how far from its known size against how big it looks and, for a person, also from how far under the horizon their feet are (camera 1.3 m up), the two together when they agree within a factor of two, the size alone and drawn faint when they don't; how far aside from the lane's middle at its row. `LightColour` reads the lit lamp from the frame's colours in the light's box. `ThingTracker` smooths the places and keeps a thing half a second after its last sighting. A person in the car's lane is drawn red, with a ring.

**From the map.** The road's bends, the roads that meet it and the buildings come from OpenFreeMap's vector tiles (OpenStreetMap, no key, the head unit's own map source), zoom 14. `RoadTiles` asks `tiles.openfreemap.org/planet` where the tiles are (the address changes with each week's map), fetches the tile under the car and those within 350 m, and keeps 40 in the phone's cache; a tile is a few hundred kB, central Paris 1.1 MB. `MapTile` reads the `transportation` layer's drivable lines and the `building` layer's outlines and heights. `RoadMap.around` finds the car's road (the nearest stretch within 30 m heading within 40° of the GPS heading), follows it 260 m ahead onto whichever road carries straightest on, and gives the path, the other roads and the 60 nearest buildings in the car's frame. Between two GPS fixes the car is carried on along its heading at its speed. 3 ms a frame on a desktop core for Paris. Without a network, a fix or a road near enough, the road is straight and bare.

The painter bends the car's road, its lines and the lit way along the path; what the camera sees is moved aside whole by the bend where it stands; the map's roads and buildings are drawn where they stand. Only what is seen is drawn: a lane beside the car's own appears while a vehicle is seen in it, and the car's own lines are faint while the camera doesn't see them.

**On the head unit.** While the car's Experimental features are on and it is linked, the phone sends the picture five times a second (`RoadSketch`, about 10 kB each with buildings), whichever view its own screen shows. The Drawn road tile (`BuiltinKind.DRAWN_ROAD`, offered in the add sheet while Experimental features are on) paints it with the same `RoadPainter`, with the car's own warning in place of the phone's. It stops with the scenes (1.5 s).

**On the screen.** The three views are chosen side by side at the foot of the screen, the one shown filled in. Between two of the camera's frames the view goes on moving, thirty times a second at most: the lane's dashes pass under the car and each followed thing (`Thing.id`) eases to where it was last seen. Two fingers zoom (0.6 to 1.6; `RoadPainter.paint`'s `zoom`). A red light within 90 m and a person in the car's lane within 45 m are also said in words at the top. Vehicles are drawn as vehicles: a car's cabin leans in under its roof, with tyres, a plate and tail lamps that glow at night; a truck has its doors, a bus its windows; a person has legs, a body and a head; the stop sign is eight-sided; walls lighten towards the roof; the lit way fades up the road, and at night the car lights it.

**Tried with no car.** The Road watch card has "Test at a desk" (the camera, pointed at a road video playing on a screen) and "Test on a video" (a video file in the camera's place, at the clock's pace). In both (`RoadWatch.test`) the car is taken to drive at 70 km/h, since the phone's GPS stands still, the phone's tilt holds no warning back, the placing guide is left out, and the drawn views are offered without a car to switch them on. The picture is taken to span the video's angle, not the phone's lens's (`RoadWatch.testHfov`, 115° to start, a slider on the screen): distances come from how wide a vehicle looks, and with the phone's 66° a car 20 m ahead in a wide dashcam video read 50 to 90 m, past `DrawnRoad.FAR_M` and so not drawn at all (the first test, 2026-11-28). The map is left out: it would be the one around the desk. A test opens on the 3D road and does not change the driver's kept choice of view.

**After the first test on a filmed video (2026-11-28).** The drawing did not match the video, for four reasons, each mended:

- The car ahead stood a lane aside or was missing. Vehicles were put aside by their bearing times their distance, which is only right with the camera aimed straight up the road: a phone turned a few degrees moved the car ahead a lane. `GroundPlace.aside` reads it off the lane's two lines at the vehicle's foot instead (the share of the lane's width it is off the middle, a lane being 3.5 m), true whichever way the camera points and whatever its angle; without both lines the old way stands, and the vehicle the warnings follow is in the lane by definition.
- Traffic lights and people that were not there. What stands beside the road came through at the vehicles' lowest score (0.2). It now needs 0.5, the shape of what it is called (`Seen.plausible`), three sightings, and for a traffic light a lamp seen lit once; a person inside a vehicle's box, or whose height and feet give different distances, is not drawn.
- Oncoming cars drawn from behind, as if driving the car's way. `Oncoming` tells a vehicle whose distance falls faster than the car's own speed plus 6 m/s; it is drawn facing the car, with white lamps.
- Wheels standing out beside the cars: gone.

**Not there.** Anything beside or behind the car (one camera, looking forward). The number of lanes and the traffic lights from the map (the tiles don't carry them; both are the camera's). A road cut at a tile's edge ends the path there until the car is on the next tile. Signs other than stop signs as objects (the limit read off a sign is shown as before).

**Tested** on the JVM (`RoadPictureTest`, `RoadMapTest`, `MapTileTest`) and by painting a real Paris tile; not yet on a phone in a car. To try: people, lights and stop signs standing in the right place; a light's colour read wrong at dusk or against the sun; the map lagging in a bend; the phone's heat with the three running; the tile on the head unit over a weak hotspot.

### After the second test (2026-11-30)

- **Vehicles by kind.** A lorry is a cab and a load, a bus has its band of windows, a two-wheeler carries a rider, and a car whose outline stays as tall as it is wide over the frames it is followed is drawn as a van (`ThingKind.VAN`, `Oncoming.tall`): the detector has no class for it.
- **Oncoming sooner.** Left of the car's lane a vehicle is taken to come towards the car after three steps and 2 m/s over the car's own speed, not four and 6 (`Oncoming.update`). At a desk the car's speed is a guess, so half of it is used. Not handled: countries that drive on the left.
- **The road keeps its lanes.** A lane a vehicle was seen in is drawn for 6 s after the vehicle has gone (`RoadPicture.lanesLeft/Right`), and the car's place in its lane is eased on the phone, so the road no longer narrows, widens and shakes with the traffic.
- **A test taken on the road.** While the GPS says the phone moves, a test uses the phone's own lens, the real speed and the map (roads, bends, buildings); only standing still is it a desk test with the video's angle and no map.
- **Buildings dressed as the camera saw them.** A photograph of each wall cannot be laid on the map's buildings: the GPS is metres off. Instead eight walls are drawn from scratch (`Facades.SAMPLES`: stone, render, brick, concrete, glass, each with its windows), and a building gets the one nearest the colour the camera saw where the map puts it, the mean of six looks taken while it is 12 to 70 m ahead with no vehicle in front (`RoadWatch`, `Facades.Chooser`). The choice is kept on the phone (`BuildingLooks`, preferences `road_looks`) and sent to the head unit's tile with the building. By night only the windows tell, some lit. Not at a desk: there is no map there. A tree or a hoarding in front of the building gives it the wrong wall, for good: clearing the app's data starts over.
- **The camera's own photo on a wall, where it is clean.** For each building the wall the camera sees widest is found in its picture (`WallPhoto.best`: the map's wall through the camera's angle, horizon and the car's column), and when it is whole in the picture, at least 6 % of its width, no vehicle before it, by day, the GPS within 10 m and heading known, that piece is laid flat as a 64 x 64 photo (`WallPhoto.sample`) and kept as a JPEG (`BuildingWalls`, `files/road_walls/<id>_<wall>.jpg`). A wider sight of it on the same drive replaces it; a later drive keeps it. The painter gives the screen a `RoadShape.Photo` for that wall, up to 9 m, with the haze over it; the phone stretches the photo onto the wall's four corners (`Matrix.setPolyToPoly`). Every other wall, the night look, and the head unit's tile (the photos are not sent) keep the drawn sample. Known limits: the GPS's metres put part of the neighbour on some walls; trees and parked cars are in the photo; nothing tells a bad photo from a good one afterwards.
- **The driver's own car.** A distance is the camera's, and the camera looks from the windscreen: things now stand 1.8 m nearer the drawn car's nose (`RoadPainter.NOSE`), or every gap showed two metres too long; the number over the vehicle ahead is unchanged. A button on the 3D road shows the car or leaves it out (`RoadViewChoice.car`, kept). When Road watch starts with the car linked, the head unit sends its car pack's picture from behind (`OwnCarBack`, `MyCarLook.backPng`, 320 px wide); the phone keeps it (`OwnCarPicture`) and shows it in place of the drawn car, on later drives and in a test too. It is the pack's flat picture from straight behind, not the 3D model turned to the road's view, and a pack with no back view sends nothing.
- **Recorded for later.** While the recorder is on, a kept clip also holds the 3D road as it was drawn through it: `road.jsonl` beside `clip.mp4`, one line a drawing five times a second (`offsetMs` from the video's start, the camera's `horizonY`, `carX` and `hfov`, and the `RoadSketch` as the car gets it, map and buildings included). Shared with the clip and fetched like it (`ClipServer`), so what the camera saw and what was drawn can be compared afterwards.
- **Lanes the road has.** A vehicle makes a lane beside the car's only when it is within 50 m and well into it (three quarters of a lane aside), and the road never has more lanes than the map's road has room for (`Surroundings.halfWidth`, from the road's class: a street two, a main road three). Parked cars then stand beside the road, not in a lane of their own.
- **A vehicle that comes drives the other lane.** Once seen coming it is drawn a lane to the left at least, wherever its small far box seemed to stand, and it is no longer the vehicle ahead (which is taken to come only when it closes at more than one and a half times the car's speed plus 6 m/s).
- **The car's own bonnet is not a vehicle.** A box whose middle is under the bonnet line, or that is wider than 0.6 of the picture and reaches its foot, is left out of the 3D road: it was drawn as a second car on the driver's own.
- **A better wall photo replaces the one held.** How wide each wall was photographed is kept (prefs `road_walls`); a sight a fifth wider, on any drive, takes its place. Photos from before this are replaced by the first new sight.
- **Dashboard view.** A fourth view (`RoadViewKind.SEAT`, `RoadPainter.paint(seat = true)`): the same 3D road from the camera's place in the car, 1.3 m up, the car itself never drawn, so lanes and vehicles sit as in the video. Shapes are cut where they pass behind the eye. Phone only; the head unit's tile keeps the view from behind.
- **The road never snaps straight.** When the map drops out for a moment (the GPS between two roads at a junction, a tile still coming), the last one is kept up to 4 s, moved on by what the car drove since (`Surroundings.movedOn`). With no map at all (a test at a desk, no GPS) the road bends the way the lane's two lines lean: where they meet, aside of the car's own line, eased over a second or so (`Surroundings.bending`).
- **No invented windows on a photographed building.** By day, a building the camera has a wall photo of gets no drawn windows on its other walls: the photo shows what the wall has. Buildings never photographed keep their sample's windows, and by night the lit windows stay.
- **The map's own colour.** Where a mapper gave a building its colour (OpenStreetMap's `building:colour`, the tiles' `colour`: about six in ten buildings in a tile of central Paris), the building wears the sample wall nearest it from the first time it is drawn, and the camera is not asked. Elsewhere the camera chooses as before. The tiles carry no material or floor count; floors come from the height.
- **Green light.** Standing while a light within 70 m has been green for 3 s, with no more than one vehicle before the car in its lane (two or more are a queue to wait for), the driver is told once (`RoadWarning.GREEN_LIGHT`: a tone on the phone, the words on a linked car), and not again until the car has driven. The phone says what it sees in `RoadScene.greenAhead` (`RoadPicture.greenAhead`); `RoadRules` counts the wait, on the car with its own speed. It goes with the switch for 'traffic is moving', needs the car to have driven up to the light, and, like the lights themselves, works only while Experimental features are on.
- **Lanes learned from traffic.** For roads with no lines and no lane count in the map: a lane beside the car's own is one a vehicle was seen to *drive* in for 1.5 s in all (`LaneLearner`), parked ones left out (`Oncoming.drives`: it nears slower than a standing thing would, or it comes; not told under 4 m/s). A learned lane stays over two minutes without traffic, is reset on turning onto another road, and is kept on the phone by stretch of road (`RoadLanes`: a 100 m square of the map and the way through it), so the next drive starts with it. Learned lanes replace both the single-frame guess and the cap by the map's road class (`RoadPicture.lanesLearned`); an older head unit keeps the old rule.
- **Vehicles turned as they stand.** A vehicle was always drawn straight along the road, tail or nose on. Now `Thing.turn` says how far it is turned: by how wide its outline is against its height (`Turned.of`: a tail's width is straight, its length side-on, the flank an untouched car beside the road shows taken off), the way it moves across the road (`Oncoming.turn`; standing, nose away from the car's way). `RoadPainter` draws the same boxes turned about the vehicle's middle, a wheel at each end of the flank it shows. A turned vehicle's distance, read off its width as a tail's, is put right by as much (`Turned.wider`). Half turned and side-on a car is equally wide: taken side-on.
- **From the clips of 2026-12-01** (a lane at 41 km/h with one car parked on the left kerb; a gravel car park, standing, with a row of parked cars and a coach side-on). The parked car was drawn coming towards the car in a left lane the road has not, and in the car park three parked cars were: `Oncoming.update` took its rate from one frame to the next (30 ms), where a shaking box makes a standing car race, and never took a verdict back. Now a rate is over no less than 0.2 s, nothing is told beyond 60 m (there the recorded distance fell 22 m in 1.2 s for a parked car), the left margin is 4 m/s, and a vehicle that nears no faster than a standing thing is no longer one that comes. A turned vehicle placed by its bearing is as much further aside as it is further off (the coach stood in the car's own lane), and a box cut by the frame's side no longer turns a passing car into a van. Not done: a vehicle leaving the frame still seems to drive away for a moment (its cut box narrows).
- **Off the road.** In a car park or a yard no road is drawn under the car. The map says how far from its road's middle the GPS put the car (`Surroundings.away`); further than the road's half width plus 8 m plus the fix's own accuracy, slower than 20 km/h, for two seconds, the car is off the road (`RoadWatch.mapAround`), and on it again as soon as it is near one. Then the map is drawn around the car where the GPS has it, heading as it heads, with no road its own (`RoadMap.around(off = true)`, `Surroundings.offRoad`): open ground, the roads and buildings where they stand. Nothing there is traffic: no vehicle comes, none is the vehicle ahead, none teaches a lane. An older head unit ignores the flag and draws its straight road. Not checked against a drive: the clip's car park could not be replayed.
- **From the drives of 2026-12-01, afternoon** (five clips: village lanes, a town street, a red light facing a car park). Their recorded vehicle tracks were run through `Oncoming` as it stood that noon: parked cars taken to come fell from about 90 % of their frames to about 5 %, and what was left still taught the road a left lane. Three things more, tuned on those tracks: a distance read off a box shakes with the distance squared, so the margin grows by z²/250 m/s; nothing is told beyond 45 m (was 60); and the rate is the middle one of the last five steps, with the step at hand agreeing, not an eased one that a first wild step hangs on in. After that the parked cars at the red light are never taken to come, a parked car passed is for at most 0.6 s, the truck and the cars that did come still are for most of their two seconds in sight, and a left lane is learned only from those (`fromTheDrivesOf20261201ParkedCarsStandAndATruckComes`). Slower: one that comes at walking pace is told only near. A car in a drive straight on where the road bends left was the vehicle ahead: the detector's vehicle ahead is no longer the drawn one where the map's road has bent more than a lane and a half (5.25 m) from straight on at its distance (`Surroundings.bendAt`; under that car 11 to 25 m, under every true vehicle ahead in the clips less than 2.5 m), and it is drawn where it stands; the warnings still follow the detector's. Not done: standing in a drive a few metres from the road, across it, the car is still drawn on the road and along it (too near for *Off the road*, and standing the GPS gives no heading); a fire hydrant was once a car.

## The road recorder

Off until the driver turns it on (Companion, Car tab, "Record the road"). While Road watch runs, `RoadRecorder` records the road beside it: 1080p at 6 Mbit/s, no sound, in 20-second segments in the app's cache, of which the last two minutes stay (`ClipRing`). A moment worth keeping locks the 30 seconds before and after it as a clip: the segments are joined into one MP4 without decoding (`MediaExtractor` → `MediaMuxer`), with `clip.json` beside it holding the moment, why, and twice a second the time, the GPS position and speed, and what the car said of itself through the new `CarTelemetry` link message (its own speed, rpm, indicators, hazards, lights). The same data is drawn into the picture by a CameraX `OverlayEffect` on the video, so it survives any player and any re-encoding. Clips live in `files/road_clips/<time>-<trigger>/`, never backed up, at most 25, shared from the Clips card.

| Trigger | From |
|---|---|
| `impact` | The phone's linear acceleration over 2.2 g (`ImpactDetector`) |
| `brake` | The GPS speed falling faster than 6 m/s² from above 25 km/h |
| `collision` | Road watch's own collision warning on the phone |
| `hazard` | The head unit, when the CAN box reports the hazard lights going on (`KeepClip`) |
| `button` | "Keep clip" on the Road watch screen |

Two triggers within 10 s are one clip. Recording pauses when Android reports the phone severe-hot (`PowerManager` thermal status) or under 400 MB free, and resumes by itself. On a phone whose camera can't run the preview, Road watch's frames and the video together, the road is watched without being recorded, and the screen says so.

Law: dashcams are allowed in most of Europe, restricted in Austria and Portugal among others; the card says so, and the clips stay on the phone.

## Later: the car's own cameras

Not built; an idea kept here so it isn't lost (also a GitHub issue).

On the QF units Dashwheel already opens the unit's cameras through Camera2 (`ReverseCamera.kt`): camera `1` is the reversing camera, camera `0` the second video input, where a front or kerb camera sits on units that have one. They are analog inputs through the unit's video chip, about 720 x 480, wide fisheye, the rear one usually mirrored; the firmware's camera app holds them, so taking one needs root, as the reverse view does. Two uses, in the order worth building:

1. **The reversing camera as a rear recorder.** Rear-end collisions are the most common claim, and the phone behind the windscreen never sees them. With the reversing camera on constant power (most installs power it from the reverse-light circuit, so this is a wiring question first), the launcher could run the same rolling segments and locked clips as `RoadRecorder`, on the unit's storage, with the car's speed and indicators burned in, locked by the same triggers (the hazards, a hard brake, the phone's impact detector over the link); and a "car behind closing fast" warning, the detector seeing a car from the front as well as from behind.
2. **A front camera on input 0 as Road watch without the phone.** `LaneFinder`, `LeadTracker` and `RoadRules` are shared Kotlin in `link`, so the launcher could run them on the unit's own frames, the vehicle detector on the unit's CPU (a UIS7862 should manage 4 to 6 frames a second). Needs a one-time calibration of the fisheye's view ("the car ahead is about 10 m away"), and gives no impact detection, the unit having no accelerometer.

A third route, the USB "DVR" cameras FYT and QF units support (plain UVC webcams), gives a cleaner picture but needs a UVC library and USB host permission.

First step either way: a probe under Settings that opens camera 0 and 1 outside reversing and reports whether frames arrive, at what size, and whether the rear one stays powered.

## What to try on a real drive

- The horizon line set right (drag it on the phone's screen): the lane is searched below it.
- The phone upright as well as sideways: the lane found, the car ahead boxed, and the buttons reachable.
- Lanes at night, in rain, on worn markings; false lane warnings on a slip road or at roadworks.
- Collision warnings in stop-and-go traffic (false alarms) and approaching a queue at speed (late or missing).
- The phone's temperature after an hour in the sun, with and without the recorder.
- The recorder: a clip kept by hand, then one from a firm brake; the joined MP4 plays in the phone's gallery and on a PC; the burned-in time and speed read right, upright, whichever way the phone was held.
