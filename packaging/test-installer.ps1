$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true' -or $env:RUNNER_ENVIRONMENT -ne 'github-hosted') {
    throw 'This installation test requires a disposable GitHub-hosted Windows runner.'
}

$folder = Join-Path $env:LOCALAPPDATA 'Programs\DoorWatch'
$registration = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\DoorWatchAgent'
$shortcut = Join-Path ([Environment]::GetFolderPath('Programs')) 'DoorWatch Agent.lnk'
$setup = (Resolve-Path -LiteralPath 'dist\DoorWatch-Setup-x64.exe').Path
$exe = Join-Path $folder 'DoorWatch.exe'
$uninstall = Join-Path $folder '_internal\Uninstall.exe'
foreach ($path in @($folder, $registration, $shortcut)) {
    if (Test-Path -LiteralPath $path) { throw 'Expected a clean Windows account.' }
}

function Invoke-AgentTestProcess([string]$File, [string]$Option) {
    $process = Start-Process -FilePath $File -ArgumentList $Option -WindowStyle Hidden -PassThru
    if (-not $process.WaitForExit(90000) -or $process.ExitCode -ne 0) {
        throw "Command failed: $File (exit code $($process.ExitCode))"
    }
}

Invoke-AgentTestProcess $setup '/S'
$record = Get-ItemProperty -LiteralPath $registration
if ($record.InstallLocation -ne $folder -or $record.UninstallString -ne ('"' + $uninstall + '"')) {
    throw 'Windows uninstall registration is invalid.'
}
if (-not (Test-Path -LiteralPath $shortcut)) { throw 'Start menu shortcut is missing.' }
Invoke-AgentTestProcess $exe '--self-test'
uv run --no-sync python -c "import sys; from pathlib import Path; from doorwatch.replacement import _install_root; _install_root(Path(sys.argv[1]), False)" $exe
if ($LASTEXITCODE -ne 0) { throw 'Installed files do not match the updater inventory.' }
Invoke-AgentTestProcess $uninstall '/S'
for ($i = 0; $i -lt 60 -and (Test-Path -LiteralPath $folder); $i++) {
    Start-Sleep -Milliseconds 500
}
foreach ($path in @($folder, $registration, $shortcut)) {
    if (Test-Path -LiteralPath $path) { throw "Uninstall left an agent component: $path" }
}
