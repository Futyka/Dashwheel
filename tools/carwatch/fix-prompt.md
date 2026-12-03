The driver pressed "Report a problem" in the car. Everything the head unit saved at that moment is in {{REPORT_DIR}}:

- `{{BASE}}.txt`: first what the driver said (their own words, usually French), then the second screen's (Pi's) own report, then the unit's full report: summary, event log, saved log snapshots, logcat at that moment.
- `{{BASE}}-unit.png`: the head unit's screen. `{{BASE}}-screen2.png`: the second screen as the unit streams it. `{{BASE}}-pi.jpg`: what the Pi drew itself (absent while it shows the video).
- `{{BASE}}-voice.aac`: the recording, when the text could not be written out.

You are in a fresh worktree of the Dashwheel repository on branch `{{BRANCH}}`, cut from origin/main. Work on your own; nobody answers questions.

1. Find what went wrong and why, from the driver's words, the screenshots and the logs. Read the code involved. Look for the root cause, not the symptom.
2. If you found the cause and it is in this repository: fix it with the smallest complete change, following CLAUDE.md and the code around it. Add or adjust a unit test where the logic allows. Run the unit tests of the modules you touched (`./gradlew :app:testGithubDebugUnitTest` and the like) and `python tools/check_translations.py` if you touched strings, and make them pass.
3. Commit, push with `git push -u origin {{BRANCH}}` (CI then publishes a signed test build of this branch as a pre-release), and open a pull request against main with `gh pr create`.
4. If you could not find the cause, or the fix is outside this repository (the car, the firmware, another app): change no code. Write what you found and what to check next in `{{REPORT_DIR}}/DIAGNOSIS.md`, and stop.

In every case, also write a short summary of what you found and did, in French, to `{{REPORT_DIR}}/DIAGNOSIS.md`.

The repository and its pull requests are public. Never put in a commit, a pull request or a code comment anything from the report that identifies the driver: positions, addresses, place names, phone or network names, keys, serial numbers, log excerpts. Describe the problem in general terms ("the second screen stayed black after a restart").
