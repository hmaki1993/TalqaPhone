$ErrorActionPreference = 'Stop'
$RootDir = $PSScriptRoot
$ParentDir = Split-Path -Parent $RootDir
$ReleaseBin = Join-Path $ParentDir "TalqaPhone_Release\bin"

if (-not (Test-Path (Join-Path $ReleaseBin "node.exe"))) {
  throw "Missing runtime dependency: $ReleaseBin\node.exe"
}

Write-Host "[1/2] Refreshing TalqaPhone_Update.zip & TalqaPhone_Release.zip..." -ForegroundColor Cyan
$global:LASTEXITCODE = 0
& (Join-Path $RootDir "build_update.ps1")
if ($LASTEXITCODE -and $LASTEXITCODE -ne 0) {
  throw "build_update.ps1 failed with exit code $LASTEXITCODE"
}

$Iscc = @(
  "C:\Program Files (x86)\Inno Setup 6\ISCC.exe",
  "C:\Program Files\Inno Setup 6\ISCC.exe",
  (Join-Path $env:LOCALAPPDATA "Programs\Inno Setup 6\ISCC.exe")
) | Where-Object { Test-Path $_ } | Select-Object -First 1

if (-not $Iscc) {
  throw "Inno Setup 6 (ISCC.exe) not found. Install via: winget install --id JRSoftware.InnoSetup -e"
}

$vObj = Get-Content (Join-Path $RootDir "version.json") -Raw | ConvertFrom-Json
$ver = [string]$vObj.version

Write-Host "[2/2] Compiling Windows Setup Installer (v$ver)..." -ForegroundColor Cyan
& $Iscc "/DMyAppVersion=$ver" (Join-Path $RootDir "installer.iss")
if ($LASTEXITCODE -ne 0) {
  throw "ISCC.exe failed with exit code $LASTEXITCODE"
}

$SetupExe = Join-Path $ParentDir "TalqaPhone_Setup.exe"
if (-not (Test-Path $SetupExe)) {
  throw "Expected installer not found at $SetupExe"
}
$mb = [math]::Round((Get-Item $SetupExe).Length / 1MB, 2)
Write-Host "[+] Ready: $SetupExe ($mb MB)" -ForegroundColor Green
