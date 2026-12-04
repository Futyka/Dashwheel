# Watches the head unit for problem reports (the "Report a problem" quick switch)
# and hands each new one to Claude Code, which diagnoses it, fixes it on a
# branch car-fix/<time> and opens a pull request; CI publishes the branch as a
# signed test build. Runs on a PC that reaches the unit with adb (over Tailscale).
#
#   pwsh tools/carwatch/watch.ps1 -Unit 100.x.y.z:9876
#
# Reports are copied to -Reports, outside the repository: they hold the
# driver's positions and the unit's logs, and the repository is public.
param(
    [string]$Unit = $env:DASHWHEEL_UNIT,
    [string]$Reports = (Join-Path $env:USERPROFILE "dashwheel-car-reports"),
    [int]$EverySeconds = 60,
    # Check once and exit (for a test, or a scheduler that starts it every minute).
    [switch]$Once
)
$ErrorActionPreference = "Stop"
if (-not $Unit) { throw "Name the unit: -Unit <address>:<port>, or set DASHWHEEL_UNIT." }

$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
$repo = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$onUnit = "/sdcard/Download/Dashwheel"
New-Item -ItemType Directory -Force $Reports | Out-Null
$logFile = Join-Path $Reports "watch.log"

function Write-Note([string]$line) {
    $stamped = "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') $line"
    Add-Content -Path $logFile -Value $stamped
    Write-Host $stamped
}

# The reports on the unit no one has taken yet: a .txt is written last, so its
# presence means the whole report is there; a .taken next to it means it was copied.
function Get-NewReports {
    $null = & $adb connect $Unit 2>&1
    $names = & $adb -s $Unit shell "ls $onUnit 2>/dev/null" 2>$null
    if ($LASTEXITCODE -ne 0 -or -not $names) { return @() }
    $names = $names | ForEach-Object { $_.Trim() }
    $names | Where-Object { $_ -match '^(Problem-[0-9-]+)\.txt$' } |
        ForEach-Object { $Matches[1] } |
        # .issued: no PC took it in time, the unit gave it to GitHub, where car-report.yml works on it.
        Where-Object { "$_.taken" -notin $names -and "$_.issued" -notin $names -and -not (Test-Path (Join-Path $Reports $_)) }
}

function Copy-Report([string]$base) {
    $dir = Join-Path $Reports $base
    New-Item -ItemType Directory -Force $dir | Out-Null
    $files = & $adb -s $Unit shell "ls $onUnit" | ForEach-Object { $_.Trim() } | Where-Object { $_.StartsWith($base) }
    foreach ($f in $files) { $null = & $adb -s $Unit pull "$onUnit/$f" (Join-Path $dir $f) 2>&1 }
    if (-not (Test-Path (Join-Path $dir "$base.txt"))) { Remove-Item -Recurse -Force $dir; throw "could not copy $base" }
    # Taken: the unit's own fallback (an issue on GitHub) is for reports nobody took.
    $null = & $adb -s $Unit shell "touch $onUnit/$base.taken"
    $dir
}

function Start-Fix([string]$base, [string]$dir) {
    $branch = "car-fix/" + $base.Substring("Problem-".Length)
    $tree = Join-Path $Reports "worktrees\$base"
    git -C $repo fetch origin main --quiet
    git -C $repo worktree add -b $branch $tree origin/main --quiet
    Write-Note "$base -> Claude on $branch (log: $(Join-Path $dir 'claude.log'))"
    # Its own process: the watch goes on while Claude works, and a second report gets its own worktree.
    $runner = Join-Path $PSScriptRoot "run-fix.ps1"
    Start-Process -FilePath (Get-Process -Id $PID).Path -WindowStyle Hidden -ArgumentList @(
        "-NoProfile", "-File", "`"$runner`"", "-Tree", "`"$tree`"", "-Dir", "`"$dir`"", "-Base", $base, "-Branch", $branch
    )
}

Write-Note "watching $Unit every $EverySeconds s, reports in $Reports"
$pass = 0
while ($true) {
    # The detectors (detect.py), every 5 minutes: problems found without the driver pressing anything.
    # Dry run for now: they only write what Claude would be given to detect\detections.log.
    if ($pass++ % [Math]::Max(1, [int](300 / $EverySeconds)) -eq 0) {
        try {
            python -I (Join-Path $PSScriptRoot "detect.py") --unit $Unit --state (Join-Path $Reports "detect") |
                ForEach-Object { Write-Note "detector: $_" }
        } catch {
            Write-Note "detector error: $($_.Exception.Message)"
        }
    }
    try {
        foreach ($base in Get-NewReports) {
            Write-Note "new report $base"
            Start-Fix $base (Copy-Report $base)
        }
    } catch {
        Write-Note "error: $($_.Exception.Message)"
    }
    if ($Once) { break }
    Start-Sleep -Seconds $EverySeconds
}
