"""Finds problems on the head unit by itself, without AI: crashes, freezes,
errors that keep coming back, memory that keeps climbing. Each one becomes a
signature in a ledger, so the same problem is counted, not found again; one
that passes its threshold is logged as one Claude would be given (dry run: no
Claude yet). Read-only on the unit, which may be driving.

    python -I tools/carwatch/detect.py --unit <address>:<port> --state <folder>
    python -I tools/carwatch/detect.py --self-test
"""
import argparse
import datetime as dt
import hashlib
import json
import os
import re
import subprocess
import sys

PACKAGE = "com.openauto.dash"
APP_DIR = f"/data/data/{PACKAGE}/files"
ADB = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk", "platform-tools", "adb.exe")

# How many sightings make a signature worth Claude's time, by kind.
THRESHOLD = {"crash": 1, "native-crash": 1, "anr": 1, "memory": 1, "error": 5, "event": 3}
# Events of the app's own log that say something went wrong.
EVENT_WORDS = re.compile(r"crash on|failed|could not|can't|cannot|refused|exception|error|gave up|timed out", re.I)
# ...and those that are the car's or the network's doing, not the app's, until shown otherwise.
EVENT_NOISE = re.compile(r"seen from the phone|Phone link over Wi-Fi down", re.I)
MEMINFO_EVERY_S = 30 * 60


# ---- what is read, turned into signatures (pure: tested by --self-test) ----

def normalise(text):
    """The same problem in the same words, whatever the numbers, ids and addresses of this time."""
    text = re.sub(r"0x[0-9a-fA-F]+", "#", text)
    text = re.sub(r"\b[0-9a-f]{8,}\b", "#", text)
    text = re.sub(r"\d+([.:]\d+)*", "#", text)
    return re.sub(r"\s+", " ", text).strip()


def crash_signature(trace):
    """A crash file or a logcat FATAL EXCEPTION: the exception's type and where in our code it came from."""
    lines = [l.strip() for l in trace.splitlines()]
    head = next((l for l in lines if re.match(r"^([\w$.]+(Exception|Error|Throwable))\b", l)), None)
    if head is None:
        head = next((l for l in lines if "Exception" in l or "Error" in l), "unknown crash")
    kind = re.match(r"^([\w$.]+)", head)
    ours = next((l for l in lines if l.startswith("at com.openauto.")), None)
    where = re.sub(r"\(.*\)$", "", ours[3:]) if ours else "outside our code"
    return f"{kind.group(1) if kind else normalise(head)} at {where}"


def native_crash_signature(block):
    """A tombstone in logcat's crash buffer: the signal and the first frame in a library."""
    sig = re.search(r"signal (\d+) \((\w+)\)", block)
    frame = re.search(r"#00 pc [0-9a-f]+\s+(\S+)(?:\s+\(([^()+\s]+))?", block)
    lib = os.path.basename(frame.group(1)) if frame else "?"
    fn = frame.group(2) if frame and frame.group(2) else ""
    return f"native {sig.group(2) if sig else 'crash'} in {lib} {fn}".strip()


def anr_signature(line):
    m = re.search(r"\[[^\]]*" + re.escape(PACKAGE) + r"[^\]]*,(?:\d+,)?([^\]]*)\]", line)
    return f"app not responding: {normalise(m.group(1)) if m else 'unknown reason'}"


def error_signature(line):
    """A logcat line in threadtime/year format: its tag and its message, numbers taken out."""
    # pid and tid, with the uid before them when the log was asked by uid.
    m = re.match(r"^\S+ \S+(?:\s+\d+){2,3}\s+([EWF]) ([^:]+?)\s*: (.*)$", line)
    if not m:
        return None
    return f"{m.group(2).strip()}: {normalise(m.group(3))[:160]}"


def event_signature(line):
    """A line of the app's debug.log ("MM-DD HH:MM:SS what happened") that says something failed."""
    text = line[15:] if re.match(r"^\d\d-\d\d \d\d:\d\d:\d\d ", line) else line
    if not EVENT_WORDS.search(text) or EVENT_NOISE.search(text):
        return None
    return normalise(text)[:160]


RESOURCE_LINE = re.compile(r"^(\d\d-\d\d \d\d:\d\d:\d\d) resources \(([^)]*)\):.*?app (?:(\d+)h )?(\d+)m \| pss (\d+) MB \(java (\d+), native (\d+)")


def memory_climbs(lines):
    """
    Memory that goes on climbing once the app has settled, in the app's own
    resource lines (one every 30 minutes and at each switch). The first half
    hour fills the caches and is not counted: from minute 30 on, a rise of
    150 MB or more within one run of the app is.
    """
    runs, current = [], []
    for line in lines:
        m = RESOURCE_LINE.match(line)
        if not m:
            continue
        if m.group(2) == "start":
            if current:
                runs.append(current)
            current = []
        minutes = int(m.group(3) or 0) * 60 + int(m.group(4))
        current.append((minutes, int(m.group(5)), int(m.group(7)), m.group(1)))
    if current:
        runs.append(current)
    for run in runs:
        settled = [r for r in run if r[0] >= 30]
        if len(settled) >= 2 and settled[-1][1] - settled[0][1] >= 150:
            first, last = settled[0], settled[-1]
            return f"memory climbing: {first[1]} -> {last[1]} MB between minute {first[0]} and {last[0]} of one run (native {first[2]} -> {last[2]}), until {last[3]}"
    return None


def split_fatal(logcat):
    """The FATAL EXCEPTION blocks of a logcat dump, each as one text."""
    blocks, current = [], None
    for line in logcat.splitlines():
        if "FATAL EXCEPTION" in line:
            if current:
                blocks.append("\n".join(current))
            current = []
        elif current is not None:
            if " E AndroidRuntime" not in line and "E AndroidRuntime:" not in line:
                blocks.append("\n".join(current))
                current = None
                continue
            current.append(line.split(": ", 1)[-1])
    if current:
        blocks.append("\n".join(current))
    return blocks


# ---- the ledger ----

def sig_id(kind, signature):
    return hashlib.sha1(f"{kind}|{signature}".encode()).hexdigest()[:12]


def record(ledger, kind, signature, evidence, today):
    """Counts one sighting; returns the entry when it has just reached its threshold."""
    key = sig_id(kind, signature)
    e = ledger.setdefault(key, {"kind": kind, "signature": signature, "count": 0, "days": [], "first": today, "status": "new", "evidence": evidence[:4000]})
    e["count"] += 1
    e["last"] = today
    if today not in e["days"]:
        e["days"].append(today)
    # Errors and events count once a day at most toward their threshold: a burst in one drive is one problem, not five.
    seen = len(e["days"]) if kind in ("error", "event") and e["count"] > THRESHOLD[kind] * 4 else e["count"]
    if e["status"] == "new" and seen >= THRESHOLD[kind]:
        e["status"] = "would-send"
        return key, e
    return None


# ---- the unit (adb, read-only) ----

class Unit:
    def __init__(self, address):
        self.address = address

    def sh(self, cmd, root=False, timeout=60):
        if root:
            cmd = "su -c " + "'" + cmd.replace("'", "'\\''") + "'"
        r = subprocess.run([ADB, "-s", self.address, "shell", cmd], capture_output=True, timeout=timeout)
        return r.stdout.decode("utf-8", "replace").replace("\r\n", "\n")

    def reachable(self):
        subprocess.run([ADB, "connect", self.address], capture_output=True, timeout=30)
        return self.sh("echo ok", timeout=15).strip() == "ok"


def run_pass(unit, state_dir, now=None):
    now = now or dt.datetime.now()
    today = now.strftime("%Y-%m-%d")
    state_path = os.path.join(state_dir, "state.json")
    ledger_path = os.path.join(state_dir, "ledger.json")
    state = json.load(open(state_path, encoding="utf-8")) if os.path.exists(state_path) else {}
    ledger = json.load(open(ledger_path, encoding="utf-8")) if os.path.exists(ledger_path) else {}
    found = []

    def saw(kind, signature, evidence):
        hit = record(ledger, kind, signature, evidence, today)
        if hit:
            found.append(hit)

    # 1. Crashes the app kept itself.
    names = unit.sh(f"ls {APP_DIR}/crashes 2>/dev/null", root=True).split()
    for name in sorted(n for n in names if n.startswith("crash-") and n not in state.get("crashes", [])):
        trace = unit.sh(f"cat {APP_DIR}/crashes/{name}", root=True)
        saw("crash", crash_signature(trace), trace)
    state["crashes"] = sorted(set(state.get("crashes", [])) | {n for n in names if n.startswith("crash-")})

    since = state.get("logcat_since") or (now - dt.timedelta(minutes=10)).strftime("%Y-%m-%d %H:%M:%S.000")
    since_arg = f"-t '{since}'"
    # 2. Native crashes, in logcat's crash buffer.
    for block in unit.sh(f"logcat -d -b crash -v year {since_arg}").split("*** *** ***"):
        if f">>> {PACKAGE}" in block:
            saw("native-crash", native_crash_signature(block), block)
    # 3. Freezes, in the events buffer.
    for line in unit.sh(f"logcat -d -b events -v year {since_arg} -s am_anr").splitlines():
        if PACKAGE in line:
            saw("anr", anr_signature(line), line)
    # 4. Our errors in the main log: by the app's uid, so a process that died since still counts.
    uid = re.search(r"userId=(\d+)", unit.sh(f"dumpsys package {PACKAGE} | grep userId="))
    main = unit.sh(f"logcat -d -v year {since_arg} --uid={uid.group(1)} '*:W'") if uid else ""
    for block in split_fatal(main):
        saw("crash", crash_signature(block), block)
    for line in main.splitlines():
        if " E " in line and "AndroidRuntime" not in line:
            s = error_signature(line)
            if s:
                saw("error", s, line)
    stamps = re.findall(r"^(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})", main, re.M)
    state["logcat_since"] = stamps[-1] if stamps else now.strftime("%Y-%m-%d %H:%M:%S.000")

    # 5. New lines of the app's own log; 6. its memory, from the same lines.
    size = int((unit.sh(f"stat -c %s {APP_DIR}/debug.log", root=True).strip() or "0"))
    offset = state.get("debuglog_offset", 0)
    if size < offset:  # the log was cut down to its newest half: read it again from its start
        offset = 0
    fresh = unit.sh(f"tail -c +{offset + 1} {APP_DIR}/debug.log", root=True) if size > offset else ""
    state["debuglog_offset"] = size
    for line in fresh.splitlines():
        s = event_signature(line)
        if s:
            saw("event", s, line)
    resources = state.get("resource_lines", []) + [l for l in fresh.splitlines() if RESOURCE_LINE.match(l)]
    state["resource_lines"] = resources[-60:]
    climb = memory_climbs(resources)
    if climb:
        saw("memory", climb.split(":")[0], climb)
    if now.timestamp() - state.get("meminfo_at", 0) >= MEMINFO_EVERY_S:
        summary = unit.sh(f"dumpsys meminfo {PACKAGE} | sed -n '/App Summary/,/TOTAL/p'")
        if summary.strip():
            with open(os.path.join(state_dir, "meminfo.log"), "a", encoding="utf-8") as f:
                f.write(f"--- {now:%Y-%m-%d %H:%M}\n{summary}\n")
        state["meminfo_at"] = now.timestamp()

    with open(os.path.join(state_dir, "detections.log"), "a", encoding="utf-8") as f:
        for key, e in found:
            f.write(f"{now:%Y-%m-%d %H:%M} WOULD SEND [{e['kind']}] {e['signature']} (seen {e['count']}x on {len(e['days'])} day(s), id {key})\n")
    json.dump(state, open(state_path, "w", encoding="utf-8"), indent=1)
    json.dump(ledger, open(ledger_path, "w", encoding="utf-8"), indent=1, ensure_ascii=False)
    return found


# ---- self-test: the parsing, on lines as the unit writes them ----

def self_test():
    trace = """time: 2026-12-03 16:20:00
thread: main

java.lang.IllegalStateException: Already resumed, but proposed with update 3
\tat kotlinx.coroutines.CancellableContinuationImpl.alreadyResumedError(CancellableContinuationImpl.kt:555)
\tat com.openauto.dash.DisplayLink$run$2.invokeSuspend(DisplayLink.kt:452)
"""
    assert crash_signature(trace) == "java.lang.IllegalStateException at com.openauto.dash.DisplayLink$run$2.invokeSuspend", crash_signature(trace)

    tomb = """pid: 27244, tid: 27301, name: display-video  >>> com.openauto.dash <<<
signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x0
backtrace:
      #00 pc 000000000004a6c4  /system/lib64/libstagefright.so (android::MediaCodec::release()+20)"""
    assert native_crash_signature(tomb) == "native SIGSEGV in libstagefright.so android::MediaCodec::release", native_crash_signature(tomb)

    anr = "2026-12-03 16:20:01.000  1000  1200  1200 I am_anr  : [0,27244,com.openauto.dash,952745540,Input dispatching timed out (Waiting 5012ms)]"
    assert anr_signature(anr) == "app not responding: Input dispatching timed out (Waiting #ms)", anr_signature(anr)

    err = "2026-12-03 16:20:02.123 10132 27244 27310 E DisplayLink: display link ended: Socket closed after 1995 s"
    assert error_signature(err) == "DisplayLink: display link ended: Socket closed after # s", error_signature(err)

    assert event_signature("12-03 16:44:51 Phone link over Wi-Fi down after 317 s: SocketException Software caused connection abort") is None
    assert event_signature("12-03 16:20:00 brightness: pinctrl failed: no such file") == "brightness: pinctrl failed: no such file"
    assert event_signature("12-03 16:45:14 Reverse off (car app)") is None

    fatal = """2026-12-03 16:20:00.000 10132 27244 27244 E AndroidRuntime: FATAL EXCEPTION: main
2026-12-03 16:20:00.000 10132 27244 27244 E AndroidRuntime: Process: com.openauto.dash, PID: 27244
2026-12-03 16:20:00.000 10132 27244 27244 E AndroidRuntime: java.lang.NullPointerException: x
2026-12-03 16:20:00.000 10132 27244 27244 E AndroidRuntime: \tat com.openauto.dash.Foo.bar(Foo.kt:1)
2026-12-03 16:20:00.001 10132 27244 27250 I Other: next"""
    blocks = split_fatal(fatal)
    assert len(blocks) == 1 and crash_signature(blocks[0]) == "java.lang.NullPointerException at com.openauto.dash.Foo.bar", blocks

    # Today's real lines: high but flat after the first half hour, so not a climb...
    flat = """12-03 13:05:35 resources (start): up 20h 12m, app 0m | pss 203 MB (java 15, native 121, gfx 0) | threads 124
12-03 13:27:48 resources (ignition off): up 20h 34m, app 22m | pss 511 MB (java 34, native 390, gfx 0) | threads 149
12-03 16:18:55 resources (ignition on): up 23h 26m, app 3h 13m | pss 510 MB (java 35, native 386, gfx 0) | threads 144
12-03 16:39:13 resources (ignition on): up 23h 46m, app 3h 33m | pss 544 MB (java 51, native 397, gfx 0) | threads 151""".splitlines()
    assert memory_climbs(flat) is None, memory_climbs(flat)
    # ...while a run that keeps growing is.
    climbing = flat + ["12-03 18:39:13 resources (timer): up 25h 46m, app 5h 33m | pss 700 MB (java 51, native 550, gfx 0) | threads 151"]
    assert memory_climbs(climbing).startswith("memory climbing: 510 -> 700 MB"), memory_climbs(climbing)
    # A restart starts a new run: growth across two runs is not a climb.
    assert memory_climbs(flat[:1] + flat[2:3] + ["12-03 17:00:00 resources (start): up 1h, app 0m | pss 150 MB (java 10, native 80, gfx 0)"]) is None

    ledger = {}
    assert record(ledger, "crash", "X at Y", "t", "2026-12-03") is not None
    assert record(ledger, "crash", "X at Y", "t", "2026-12-03") is None  # once is enough: counted, not sent again
    for _ in range(4):
        assert record(ledger, "error", "E: m", "l", "2026-12-03") is None
    assert record(ledger, "error", "E: m", "l", "2026-12-03") is not None
    print("self-test ok")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--unit")
    p.add_argument("--state")
    p.add_argument("--self-test", action="store_true")
    a = p.parse_args()
    if a.self_test:
        return self_test()
    os.makedirs(a.state, exist_ok=True)
    unit = Unit(a.unit)
    if not unit.reachable():
        return
    for key, e in run_pass(unit, a.state):
        print(f"WOULD SEND [{e['kind']}] {e['signature']} ({key})")


if __name__ == "__main__":
    sys.exit(main())
