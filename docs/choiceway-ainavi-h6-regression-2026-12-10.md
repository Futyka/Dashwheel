# Developer report — Choiceway (Ainavi H6) regression and MCU signal decoding

## Critical regression
Latest debug APK does not offer **Choiceway (Ainavi H6)** in the head-unit platform selector. Restore Choiceway in both debug and release builds. The user reports it was present previously.

## Verified source-code findings
- `unitproto/src/main/kotlin/com/openauto/unitproto/UnitFamily.kt`: CHOICEWAY is absent.
- `unitproto/src/main/kotlin/com/openauto/unitproto/UnitDetector.kt`: no detection rules for Choiceway packages.
- `app/src/main/java/com/openauto/dash/UnitPlatform.kt`: no explicit Choiceway adapter path.
- Earlier Ainavi H6 log: Android 13 / SM6125 GT6-CAR, detected GENERIC; installed `com.szchoiceway.eventcenter`, `com.szchoiceway.canbus2`, `com.szchoiceway.customerui`.

## Evidence from 2026-12-10 Signal Finder capture
Displayed exposed-value counts: **840 flags, 190 settings, 51 messages**. These are not 1081 separate CAN IDs.

Broadcasts captured:
- `com.szchoiceway.eventcenter.EventUtils.MCU_CAR_CAN_INFO`, extra `EventUtils.CAR_CAN_DATA[]`: `00 03 6E`, `00 03 6C`, `00 03 67`, corresponding to decimal 878, 876, 871.
- `com.choiceway.eventcenter.EventUtils.MCU_MSG_CAN_ALL_INFO`, extra `EventUtils.CAR_AIR_DATA[]`: concatenated frames including:
  - `A5 2E 26 02 FC FF DC`
  - `A5 2E 7D 02 01 C0 BF`
  - `A5 2E 41 0D 02 03 6E 00 00 05 82 00 78 02 CA 1E 05 50`
- The `00 03 XX` numeric values are also in the `41 0D` frames. Strong RPM candidate, requires controlled acceleration test.
- Reverse: `sys.backcar.state` `0 -> 1` at 08:23:37.105 and `1 -> 0` at 08:23:38.253. `com.ivicar.avm` becomes foreground.

## Required work
1. Restore CHOICEWAY platform to UnitFamily and Settings, add package-based detection, adapter integration and tests. Preserve saved platform override behavior.
2. Keep Choiceway broadcasts enabled for debug and release. Existing raw capture change: `b6d02b1`.
3. Split concatenated `A5 2E` frames by protocol boundaries and lengths before decoding; **do not** map `CAR_AIR_DATA[]@index` to dashboard gauges because frame lengths change and indices shift.
4. Connect verified decoded signals to Vehicle.bus/dashboard; leave unknown signals as raw candidates in Signal Finder.
5. Build/upload github debug APK without release signing secrets (workflow change `79fef14`). Verify Choiceway selection on Ainavi H6.

User-provided source: `Dashwheel-signals (7).txt` (2585 lines), captured ~08:23; and screenshots of Signal Finder. These chat attachments are not automatically available to repository collaborators; ask for the full file if needed. Do not claim all signals have been decoded.

GitHub Issues are disabled for this repository (HTTP 410), so this report is committed directly into the repository.
