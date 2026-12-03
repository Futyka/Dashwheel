# carwatch: problem reports from the car, straight to Claude

The **Report a problem** quick switch on the head unit saves a report in
`Download/Dashwheel` on the unit: screenshots of the unit, of the second screen
and of the Pi's own drawing, the driver's words (recorded, and written out by
Gemini when its key is set), the Pi's report and the unit's logs.

## On a PC (first choice)

`watch.ps1` checks the unit over adb every minute. For each new report it copies
it to `%USERPROFILE%\dashwheel-car-reports\<name>` (outside the repository: it
holds positions and logs), marks it taken on the unit, and starts Claude Code
(`run-fix.ps1`, prompt in `fix-prompt.md`) in a worktree on `car-fix/<time>`.
Claude diagnoses, fixes, pushes (CI publishes the branch as a signed test build)
and opens a pull request; it writes `DIAGNOSIS.md` next to the report in any case.
It may only use the tools listed in `run-fix.ps1`; nothing asks.

```powershell
pwsh tools/carwatch/watch.ps1 -Unit <unit address>:<adb port>
```

Needs: adb reaching the unit, `claude` logged in, `gh` logged in.

## Without the driver: the detectors

Every 5 minutes `watch.ps1` also runs `detect.py`, read-only on the unit: the
app's kept crashes, native crashes, "not responding" events, its error lines in
logcat, the failures in its own `debug.log`, and its memory (climbing for good
once settled, and a `dumpsys meminfo` summary every half hour in `meminfo.log`).
Each problem becomes a signature in `detect\ledger.json`, counted rather than
found again. One that reaches its threshold (once for a crash, more for an
error) is written to `detect\detections.log` as one Claude would be given.

**Dry run:** nothing goes to Claude yet. The log shows how much would, to tune
the thresholds before the detectors start fixes by themselves.
`python -I tools/carwatch/detect.py --self-test` checks the parsing.

## On GitHub (when no PC took it within 10 minutes)

The unit opens an issue labelled `car-report` with the driver's words and the
app's version only, never the logs. `.github/workflows/car-report.yml` hands it
to Claude, for issues the repository's owner opened only.

Needs: a fine-grained GitHub token with Issues: write on this repository, in the
unit's AI settings; the `ANTHROPIC_API_KEY` secret and the Claude GitHub app on
the repository; the `car-report` label.
