param(
  [Parameter(Mandatory=$false)]
  [string]$Version = ""
)

$ErrorActionPreference = 'Stop'
$RootDir = $PSScriptRoot
$ParentDir = Split-Path -Parent $RootDir
$VerPath = Join-Path $RootDir "version.json"
$vObj = Get-Content $VerPath -Raw | ConvertFrom-Json

if ($Version -ne "") {
  $vObj.version = $Version.TrimStart('v','V')
  $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
  [System.IO.File]::WriteAllText($VerPath, ($vObj | ConvertTo-Json), $utf8NoBom)
  Write-Host "[+] Updated version.json -> v$($vObj.version)" -ForegroundColor Green
} else {
  Write-Host "[i] Packaging current version -> v$($vObj.version)" -ForegroundColor Cyan
}

# 1. Build lightweight Auto-Update ZIP (only updated app files -> ~250 KB, installs in 2 seconds!)
$Stage = Join-Path $RootDir "_update_stage"
$ReleaseDir = Join-Path $ParentDir "TalqaPhone_Release"
$UpdZip = Join-Path $ParentDir "TalqaPhone_Update.zip"
$FullZip = Join-Path $ParentDir "TalqaPhone_Release.zip"

if (Test-Path $Stage) { Remove-Item -Recurse -Force $Stage }
New-Item -ItemType Directory -Force -Path $Stage | Out-Null

$UpdateFiles = @(
  "version.json",
  "ui.html",
  "server.js",
  "connection_manager.js",
  "remote_tunnel.js",
  "TalqaPhone.exe",
  "clip_img.exe",
  "pc_remote_agent.exe",
  "wpd_usb.exe",
  "mtp_bridge.exe",
  "wasapi_capture.exe",
  "TalqaPhone.apk",
  "TalqaClip.apk",
  "TalqaPhone.ico",
  "TalqaPhone_v2.ico",
  "logo_talqaphone.png",
  "logo_talqaphone_light.png",
  "Run_TalqaPhone_Admin.bat",
  "launch_scrcpy.vbs",
  "start_bg.vbs",
  "qrcode.min.js",
  "pdf.min.js",
  "pdf.worker.min.js",
  "pdf-lib.min.js"
)
try {
  foreach ($f in $UpdateFiles) {
    $src = Join-Path $RootDir $f
    if (-not (Test-Path $src)) { throw "Missing required build artifact: $src" }
    Copy-Item -Force $src (Join-Path $Stage $f)
  }

  if (Test-Path $UpdZip) { Remove-Item -Force $UpdZip }
  Compress-Archive -Path "$Stage\*" -DestinationPath $UpdZip -CompressionLevel Optimal
} finally {
  if (Test-Path $Stage) { Remove-Item -Recurse -Force $Stage -ErrorAction SilentlyContinue }
}

# 2. Also refresh the full portable release ZIP for brand-new users
if (-not (Test-Path $ReleaseDir)) { New-Item -ItemType Directory -Force -Path $ReleaseDir | Out-Null }
foreach ($f in $UpdateFiles) {
  $src = Join-Path $RootDir $f
  Copy-Item -Force $src (Join-Path $ReleaseDir $f)
}
if (Test-Path $FullZip) { Remove-Item -Force $FullZip }
Compress-Archive -Path "$ReleaseDir\*" -DestinationPath $FullZip -CompressionLevel Optimal

$updKB = [math]::Round((Get-Item $UpdZip).Length / 1KB, 1)
$fullMB = [math]::Round((Get-Item $FullZip).Length / 1MB, 2)
Write-Host ""
Write-Host "=========================================================" -ForegroundColor Cyan
Write-Host "  READY FOR GITHUB RELEASE: v$($vObj.version)" -ForegroundColor Green
Write-Host "  1) Auto-Update ZIP : $UpdZip ($updKB KB)" -ForegroundColor Yellow
Write-Host "  2) Full Install ZIP: $FullZip ($fullMB MB)" -ForegroundColor Yellow
Write-Host "  Upload TalqaPhone_Update.zip to:" -ForegroundColor White
Write-Host "  https://github.com/$($vObj.repo)/releases/new" -ForegroundColor Cyan
Write-Host "=========================================================" -ForegroundColor Cyan
