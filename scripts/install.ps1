<#
Installs the BeeSonic server on Windows and starts it when you sign in.

  .\install.ps1 -Music D:\Music [-Port 4533] [-YouTube] [-HomeHost name] [-Binary .\beesonic.exe]
  .\install.ps1 -Uninstall          (the library and the data are kept)

Running it again updates the program and keeps the data. Run it as Administrator to also open the firewall port.
#>
param(
	[string]$Music,
	[int]$Port = 4533,
	[switch]$YouTube,
	[string]$HomeHost = "",
	[string]$Binary = "",
	[string]$Version = "v1.0.0-beta.1",
	[string]$Repo = "calinhoria/beesonic",
	[switch]$Uninstall
)
$ErrorActionPreference = "Stop"

$base = Join-Path $env:LOCALAPPDATA "BeeSonic"
$exe = Join-Path $base "beesonic.exe"
$data = Join-Path $base "data"
$log = Join-Path $base "beesonic.log"
$run = Join-Path $base "run.cmd"
$task = "BeeSonic"

function Stop-BeeSonic {
	Stop-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue
	Get-Process beesonic -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $exe } | Stop-Process -Force
	Start-Sleep -Seconds 1
}

if ($Uninstall) {
	Stop-BeeSonic
	Unregister-ScheduledTask -TaskName $task -Confirm:$false -ErrorAction SilentlyContinue
	Remove-Item $exe, $run -ErrorAction SilentlyContinue
	Write-Host "Removed. Your music and $data are untouched."
	return
}

if (-not $Music) { throw "Say where the music is: -Music D:\Music" }
if (-not (Test-Path $Music -PathType Container)) { throw "$Music is not a folder" }
$Music = (Resolve-Path $Music).Path
if ("$Music$HomeHost" -match '["%&<>^|]') { throw 'The music path and home host cannot contain " % & < > ^ |' }
New-Item -ItemType Directory -Force $base, $data | Out-Null

$tmp = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid())
New-Item -ItemType Directory $tmp | Out-Null
try {
	if (-not $Binary) {
		$arch = if ($env:PROCESSOR_ARCHITECTURE -eq "ARM64") { "arm64" } else { "amd64" }
		$file = "beesonic-server-windows-$arch.zip"
		$url = "https://github.com/$Repo/releases/download/$Version"
		Write-Host "==> Downloading $file ($Version)"
		Invoke-WebRequest "$url/$file" -OutFile "$tmp\$file" -UseBasicParsing
		Invoke-WebRequest "$url/SHA256SUMS" -OutFile "$tmp\SHA256SUMS" -UseBasicParsing
		$line = Get-Content "$tmp\SHA256SUMS" | Where-Object { ($_ -split '\s+')[1] -eq $file }
		if (-not $line -or ($line -split '\s+')[0] -ne (Get-FileHash "$tmp\$file" -Algorithm SHA256).Hash.ToLower()) {
			throw "Checksum of $file does not match"
		}
		Expand-Archive "$tmp\$file" -DestinationPath $tmp
		$Binary = "$tmp\beesonic.exe"
	}
	Stop-BeeSonic
	Copy-Item $Binary $exe -Force
} finally {
	Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
}

$venv = Join-Path $data "venv"
$fresh = -not (Test-Path "$data\beesonic.db")
if ($YouTube) {
	if (-not (Get-Command python -ErrorAction SilentlyContinue)) { throw "-YouTube needs Python (winget install Python.Python.3.13)" }
	if (-not (Get-Command ffmpeg -ErrorAction SilentlyContinue)) { throw "-YouTube needs ffmpeg (winget install Gyan.FFmpeg)" }
	Write-Host "==> Installing yt-dlp, ytmusicapi and mutagen"
	python -m venv $venv
	& "$venv\Scripts\python.exe" -m pip install --quiet --upgrade pip yt-dlp ytmusicapi mutagen
	if ($LASTEXITCODE -ne 0) { throw "pip failed" }
}

$lines = @(
	"@echo off",
	"chcp 65001 >nul",
	"set `"BEESONIC_MUSIC=$Music`"",
	"set `"BEESONIC_DATA=$data`"",
	"set `"BEESONIC_ADDR=:$Port`"",
	"set `"BEESONIC_HOME_HOST=$HomeHost`""
)
if (Test-Path "$venv\Scripts\yt-dlp.exe") { $lines += "set `"PATH=$venv\Scripts;%PATH%`"" }
$lines += "`"$exe`" >> `"$log`" 2>&1"
[IO.File]::WriteAllLines($run, $lines, (New-Object Text.UTF8Encoding $false))

Write-Host "==> Registering the task that starts it at sign-in"
# conhost --headless: no console window stays open.
$action = New-ScheduledTaskAction -Execute "conhost.exe" -Argument "--headless cmd.exe /c `"$run`""
$trigger = New-ScheduledTaskTrigger -AtLogOn -User "$env:USERDOMAIN\$env:USERNAME"
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit 0 -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName $task -Action $action -Trigger $trigger -Settings $settings -Force | Out-Null
Start-ScheduledTask -TaskName $task

try {
	New-NetFirewallRule -DisplayName "BeeSonic" -Direction Inbound -Action Allow -Protocol TCP -LocalPort $Port -Profile Private -ErrorAction Stop | Out-Null
} catch {
	Write-Warning "Firewall not changed (not Administrator). Allow BeeSonic when Windows asks, so phones and TVs can reach it."
}

$up = $false
foreach ($i in 1..60) {
	try { Invoke-WebRequest "http://127.0.0.1:$Port/login" -UseBasicParsing | Out-Null; $up = $true; break } catch { Start-Sleep -Seconds 1 }
}
if (-not $up) { throw "It did not start; see $log" }
Write-Host "==> BeeSonic is running: http://localhost:$Port"
$first = if ($fresh) { Select-String -Path $log -Pattern "created admin user" | Select-Object -Last 1 }
if ($first) { Write-Host ("    First sign-in: " + ($first.Line -replace '^.*?created ', '') ) }
