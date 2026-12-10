<#
.SYNOPSIS
  Lists the albums that are files in the music folder and hands the list to Roon Shield.

.DESCRIPTION
  Roon's Extension API does not say where an album is stored, so the app cannot tell a local album
  from one added from a streaming service. This script supplies the missing fact from the files
  themselves: every folder under -MusicRoot that directly holds audio files is one album (or one
  disc of one), named by its folders (Artist\Album (Year)[\Disc]) and, where ffprobe is present, by
  the album and album-artist tags of its first track. The list is written as JSON and pushed over
  adb into the app's own files folder on the Shield, where the app reads it (see
  roon/LocalAlbums.kt) and treats exactly those albums as the local library.

  Meant to run unattended once a day: see -Install.

.EXAMPLE
  .\scripts\local-albums.ps1                 # scan, write, push
  .\scripts\local-albums.ps1 -NoPush         # scan and write only
  .\scripts\local-albums.ps1 -Install        # register the daily scheduled task (run elevated)
#>
[CmdletBinding()]
param(
    [string]$MusicRoot = 'F:\Music',
    [string]$ShieldIp = '192.168.50.195',
    [string]$OutFile = 'C:\Services\roon-shield\local-albums.json',
    [string]$Adb = 'C:\Android\platform-tools\adb.exe',
    # The key the Shield already trusts for unattended (SYSTEM) use; ignored if it is not there.
    [string]$AdbKey = 'C:\Services\adb\adbkey',
    [string]$Ffprobe = 'C:\ffmpeg\bin\ffprobe.exe',
    [switch]$NoPush,
    [switch]$Install
)
$ErrorActionPreference = 'Stop'
$TaskName = 'Roon Shield Local Albums'

if ($Install) {
    # The task runs a copy kept with the other always-on runtime, not the one in the repo, so it
    # does not depend on which branch happens to be checked out. Re-run -Install after changing it.
    $installed = Join-Path (Split-Path $OutFile) 'local-albums.ps1'
    if (-not (Test-Path (Split-Path $OutFile))) { New-Item -ItemType Directory -Force (Split-Path $OutFile) | Out-Null }
    Copy-Item $PSCommandPath $installed -Force
    $action = New-ScheduledTaskAction -Execute 'powershell.exe' `
        -Argument "-NoProfile -ExecutionPolicy Bypass -File `"$installed`" -MusicRoot `"$MusicRoot`" -ShieldIp $ShieldIp -OutFile `"$OutFile`""
    $triggers = @(
        (New-ScheduledTaskTrigger -Daily -At '05:20'),
        (New-ScheduledTaskTrigger -AtStartup)
    )
    $settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 30) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
    $principal = New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest
    Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $triggers -Settings $settings -Principal $principal -Force | Out-Null
    Write-Host "Registered scheduled task '$TaskName' (SYSTEM, daily 05:20 and at startup)."
    return
}

$audio = '.flac', '.mp3', '.m4a', '.wav', '.aiff', '.aif', '.ogg', '.opus', '.dsf', '.ape', '.wv'
$discFolder = '^(cd|disc|disk)\s*\d+$'
$root = (Resolve-Path $MusicRoot).Path.TrimEnd('\')
$useTags = Test-Path $Ffprobe

$albums = New-Object System.Collections.Generic.List[object]
$seen = @{}
foreach ($dir in [System.IO.Directory]::EnumerateDirectories($root, '*', 'AllDirectories')) {
    $first = [System.IO.Directory]::EnumerateFiles($dir) | Where-Object { $audio -contains [System.IO.Path]::GetExtension($_).ToLowerInvariant() } | Select-Object -First 1
    if (-not $first) { continue }
    $parts = $dir.Substring($root.Length + 1).Split('\')
    # Artist\Album, or Artist\Album\Disc 1: the disc folder is not the album's name.
    if ($parts.Count -ge 3 -and $parts[-1] -match $discFolder) { $parts = $parts[0..($parts.Count - 2)] }
    $artist = if ($parts.Count -ge 2) { $parts[0] } else { '' }
    $title = $parts[-1]
    $artists = New-Object System.Collections.Generic.List[string]
    $titles = New-Object System.Collections.Generic.List[string]
    if ($artist) { $artists.Add($artist) }
    $titles.Add($title)
    if ($useTags) {
        try {
            $json = & $Ffprobe -v quiet -print_format json -show_entries 'format_tags=album,album_artist,artist' $first 2>$null | Out-String
            $tags = ($json | ConvertFrom-Json).format.tags
            if ($tags) {
                foreach ($p in $tags.PSObject.Properties) {
                    $value = "$($p.Value)".Trim()
                    if (-not $value) { continue }
                    switch ($p.Name.ToLowerInvariant()) {
                        'album' { if (-not $titles.Contains($value)) { $titles.Add($value) } }
                        'album_artist' { if (-not $artists.Contains($value)) { $artists.Add($value) } }
                        'artist' { if (-not $artists.Contains($value)) { $artists.Add($value) } }
                    }
                }
            }
        } catch { }
    }
    $key = ($artists -join '|') + '||' + ($titles -join '|')
    if ($seen.ContainsKey($key)) { continue }   # the second disc of the same album
    $seen[$key] = $true
    $albums.Add([ordered]@{ artists = @($artists); titles = @($titles) })
}

if ($albums.Count -eq 0) { throw "No albums found under $root - not replacing the list." }

$manifest = [ordered]@{
    version   = 1
    generated = (Get-Date).ToUniversalTime().ToString('o')
    root      = $root
    albums    = $albums
}
$outDir = Split-Path $OutFile
if (-not (Test-Path $outDir)) { New-Item -ItemType Directory -Force $outDir | Out-Null }
# UTF-8 without a BOM: the app's JSON reader does not want one.
[System.IO.File]::WriteAllText($OutFile, ($manifest | ConvertTo-Json -Depth 5 -Compress), (New-Object System.Text.UTF8Encoding $false))
Write-Host "$($albums.Count) local albums listed in $OutFile (tags read: $useTags)."

if ($NoPush) { return }

# adb is used the way the Nanoleaf service uses it: its own key when run as SYSTEM, which has none.
if ((Test-Path $AdbKey) -and -not $env:ADB_VENDOR_KEYS) { $env:ADB_VENDOR_KEYS = $AdbKey }
$device = "${ShieldIp}:5555"
& $Adb connect $device | Out-Null
$remoteDir = '/sdcard/Android/data/com.roonshield/files'
& $Adb -s $device shell "mkdir -p $remoteDir" | Out-Null
# Pushed under another name and renamed, so the app never reads half a file.
& $Adb -s $device push $OutFile "$remoteDir/local-albums.json.tmp" | Out-Null
if ($LASTEXITCODE -ne 0) { throw "adb push to $device failed (exit $LASTEXITCODE)." }
& $Adb -s $device shell "mv $remoteDir/local-albums.json.tmp $remoteDir/local-albums.json"
if ($LASTEXITCODE -ne 0) { throw "Could not put the list in place on $device (exit $LASTEXITCODE)." }
Write-Host "Pushed to $device."
