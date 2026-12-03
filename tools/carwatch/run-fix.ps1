# One report, one Claude Code run in its own worktree (started by watch.ps1).
param(
    [Parameter(Mandatory)][string]$Tree,
    [Parameter(Mandatory)][string]$Dir,
    [Parameter(Mandatory)][string]$Base,
    [Parameter(Mandatory)][string]$Branch
)
$prompt = (Get-Content (Join-Path $PSScriptRoot "fix-prompt.md") -Raw).
    Replace("{{REPORT_DIR}}", $Dir).Replace("{{BASE}}", $Base).Replace("{{BRANCH}}", $Branch)
# Only these, and nothing asks: anything else (a force push, a reset, adb on the car) is refused.
$tools = @(
    "Read", "Edit", "Write", "Glob", "Grep",
    "Bash(git status*)", "Bash(git diff*)", "Bash(git log*)", "Bash(git show*)", "Bash(git add *)", "Bash(git commit *)",
    "Bash(git push -u origin $Branch)", "Bash(gh pr create *)",
    "Bash(./gradlew *)", "Bash(python tools/check_translations.py*)"
)
Set-Location $Tree
& claude -p $prompt --permission-mode dontAsk --add-dir $Dir --allowedTools @tools *> (Join-Path $Dir "claude.log")
Add-Content (Join-Path (Split-Path $Dir) "watch.log") "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') ${Base}: Claude finished (exit $LASTEXITCODE), see $Dir"
