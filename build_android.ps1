param(
  [string]$Version = "",
  [switch]$NoBump,
  [switch]$NoPush,
  [switch]$CleanOldBuilds
)

$ErrorActionPreference = 'Stop'
$RootDir = $PSScriptRoot
$AndroidDir = Join-Path $RootDir "android_app"
$ManifestPath = Join-Path $AndroidDir "AndroidManifest.xml"
$VerPath = Join-Path $RootDir "version.json"
$SigningPath = Join-Path $RootDir ".signing.json"
$BuildDir = Join-Path $AndroidDir "build_current"
$OutApk = Join-Path $RootDir "TalqaPhone.apk"
$ReleaseApk = Join-Path (Split-Path -Parent $RootDir) "TalqaPhone_Release\TalqaPhone.apk"
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

function Assert-Tool($path, $label) {
  if (-not $path -or -not (Test-Path $path)) {
    throw "Missing required tool ($label): $path"
  }
}

function Assert-LastExit($step) {
  if ($LASTEXITCODE -ne 0) {
    throw "$step failed with exit code $LASTEXITCODE"
  }
}

# 1. Locate JDK (Android Studio JBR) and Android SDK
$JbrBin = "C:\Program Files\Android\Android Studio\jbr\bin"
$Javac = Join-Path $JbrBin "javac.exe"
$JarExe = Join-Path $JbrBin "jar.exe"
$Keytool = Join-Path $JbrBin "keytool.exe"
Assert-Tool $Javac "javac"
Assert-Tool $JarExe "jar"
Assert-Tool $Keytool "keytool"

$SdkDir = Join-Path $env:LOCALAPPDATA "Android\Sdk"
if (-not (Test-Path $SdkDir)) { throw "Android SDK not found at $SdkDir" }
$BuildToolsDir = Get-ChildItem -Path (Join-Path $SdkDir "build-tools") -Directory | Sort-Object Name | Select-Object -Last 1 -ExpandProperty FullName
$Aapt2 = Join-Path $BuildToolsDir "aapt2.exe"
$D8 = Join-Path $BuildToolsDir "d8.bat"
$ZipAlign = Join-Path $BuildToolsDir "zipalign.exe"
$ApkSigner = Join-Path $BuildToolsDir "apksigner.bat"
$AndroidJar = Join-Path $SdkDir "platforms\android-34\android.jar"
$Adb = Join-Path $SdkDir "platform-tools\adb.exe"

Assert-Tool $Aapt2 "aapt2"
Assert-Tool $D8 "d8"
Assert-Tool $ZipAlign "zipalign"
Assert-Tool $ApkSigner "apksigner"
Assert-Tool $AndroidJar "android-34 android.jar"
Assert-Tool $Adb "adb"

# 2. Ensure permanent Release Keystore (.signing.json is gitignored)
if (-not (Test-Path $SigningPath)) {
  $ksPath = Join-Path $env:USERPROFILE ".android\talqaphone-signing.jks"
  $alias = "talqaphone"
  $rng = New-Object System.Security.Cryptography.RNGCryptoServiceProvider
  $bytes = New-Object byte[] 24
  $rng.GetBytes($bytes)
  $pass = [Convert]::ToBase64String($bytes) -replace '[^a-zA-Z0-9]', 'A'

  if (-not (Test-Path (Split-Path -Parent $ksPath))) {
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $ksPath) | Out-Null
  }
  if (Test-Path $ksPath) {
    throw "Keystore $ksPath already exists without .signing.json; remove or configure .signing.json manually."
  }
  Write-Host "[+] Creating permanent Release keystore at $ksPath..." -ForegroundColor Cyan
  & $Keytool -genkeypair -v -keystore $ksPath -alias $alias -keyalg RSA -keysize 2048 -validity 10000 -storepass $pass -keypass $pass -dname "CN=TalqaPhone, OU=Mobile, O=TalqaPhone, C=EG"
  Assert-LastExit "keytool"

  $signObj = [ordered]@{
    keystore = $ksPath
    alias = $alias
    storePass = $pass
    keyPass = $pass
  }
  [System.IO.File]::WriteAllText($SigningPath, ($signObj | ConvertTo-Json), $utf8NoBom)
  Write-Host "[+] Saved signing config to .signing.json (gitignored)" -ForegroundColor Green
}

$signCfg = Get-Content $SigningPath -Raw | ConvertFrom-Json
Assert-Tool $signCfg.keystore "release keystore"

# 3. Optional cleanup of old build_v* folders
if ($CleanOldBuilds) {
  Get-ChildItem -Path $AndroidDir -Directory -Filter "build*" | Where-Object { $_.Name -ne "build_current" } | ForEach-Object {
    Remove-Item -Recurse -Force $_.FullName -ErrorAction SilentlyContinue
  }
  Write-Host "[+] Cleaned old build_* directories" -ForegroundColor DarkGray
}

# 4. Version bump in version.json and AndroidManifest.xml
$vObj = Get-Content $VerPath -Raw | ConvertFrom-Json
$curCode = [int]$vObj.versionCode
$newCode = if ($NoBump) { $curCode } else { $curCode + 1 }
$newVer = if ($Version -ne "") { $Version.TrimStart('v', 'V') } else { [string]$vObj.version }

if (-not $NoBump -or $Version -ne "") {
  $vObj.versionCode = $newCode
  $vObj.version = $newVer
  if ($vObj.repo) {
    $vObj.downloadUrl = "https://github.com/$($vObj.repo)/releases/download/v$newVer/TalqaPhone.apk"
    $vObj.pcDownloadUrl = "https://github.com/$($vObj.repo)/releases/download/v$newVer/TalqaPhone_Setup.exe"
  }
  [System.IO.File]::WriteAllText($VerPath, ($vObj | ConvertTo-Json -Compress), $utf8NoBom)

  $manifestRaw = [System.IO.File]::ReadAllText($ManifestPath, [System.Text.Encoding]::UTF8)
  $manifestRaw = [regex]::Replace($manifestRaw, 'android:versionCode="\d+"', ('android:versionCode="' + $newCode + '"'))
  $manifestRaw = [regex]::Replace($manifestRaw, 'android:versionName="[^"]+"', ('android:versionName="' + $newVer + '"'))
  [System.IO.File]::WriteAllText($ManifestPath, $manifestRaw, $utf8NoBom)
  Write-Host "[+] Version: v$newVer (versionCode=$newCode)" -ForegroundColor Green
} else {
  Write-Host "[i] Building current version: v$newVer (versionCode=$newCode)" -ForegroundColor Cyan
}

# 5. Clean & prepare build_current
if (Test-Path $BuildDir) { Remove-Item -Recurse -Force $BuildDir }
$GenDir = Join-Path $BuildDir "gen"
$ObjDir = Join-Path $BuildDir "obj"
$DexDir = Join-Path $BuildDir "dex"
New-Item -ItemType Directory -Force -Path $GenDir, $ObjDir, $DexDir | Out-Null

$CompiledRes = Join-Path $BuildDir "compiled_res.zip"
$UnalignedApk = Join-Path $BuildDir "unaligned.apk"
$AlignedApk = Join-Path $BuildDir "aligned.apk"
$ClassesJar = Join-Path $BuildDir "app_classes.jar"
$SourcesTxt = Join-Path $BuildDir "sources.txt"
$ZxingJar = Join-Path $AndroidDir "libs\zxing-core-3.5.3.jar"

Write-Host "[1/6] aapt2 compile..." -ForegroundColor Cyan
& $Aapt2 compile --dir (Join-Path $AndroidDir "res") -o $CompiledRes
Assert-LastExit "aapt2 compile"

Write-Host "[2/6] aapt2 link..." -ForegroundColor Cyan
& $Aapt2 link -I $AndroidJar --manifest $ManifestPath -A (Join-Path $AndroidDir "assets") --java $GenDir -o $UnalignedApk $CompiledRes
Assert-LastExit "aapt2 link"

Write-Host "[3/6] javac..." -ForegroundColor Cyan
$javaFiles = @()
$javaFiles += Get-ChildItem -Path (Join-Path $AndroidDir "src") -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName
$javaFiles += Get-ChildItem -Path $GenDir -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName
[System.IO.File]::WriteAllLines($SourcesTxt, $javaFiles, $utf8NoBom)

& $Javac --release 8 -encoding UTF-8 -cp "$AndroidJar;$ZxingJar" -d $ObjDir "@$SourcesTxt"
Assert-LastExit "javac"

Write-Host "[4/6] jar & d8..." -ForegroundColor Cyan
& $JarExe cf $ClassesJar -C $ObjDir .
Assert-LastExit "jar"

& $D8 --release --min-api 26 --lib $AndroidJar --output $DexDir $ClassesJar $ZxingJar
Assert-LastExit "d8"

Write-Host "[5/6] Pack DEX & zipalign..." -ForegroundColor Cyan
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($UnalignedApk, [System.IO.Compression.ZipArchiveMode]::Update)
try {
  Get-ChildItem -Path $DexDir -Filter "*.dex" | ForEach-Object {
    $entryName = $_.Name
    $existing = $zip.GetEntry($entryName)
    if ($existing) { $existing.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $_.FullName, $entryName, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
  }
} finally {
  $zip.Dispose()
}

& $ZipAlign -f -p 4 $UnalignedApk $AlignedApk
Assert-LastExit "zipalign"

Write-Host "[6/6] apksigner sign & verify..." -ForegroundColor Cyan
& $ApkSigner sign `
  --ks $signCfg.keystore `
  --ks-key-alias $signCfg.alias `
  --ks-pass "pass:$($signCfg.storePass)" `
  --key-pass "pass:$($signCfg.keyPass)" `
  --v1-signing-enabled true `
  --v2-signing-enabled true `
  --v3-signing-enabled true `
  --out $OutApk `
  $AlignedApk
Assert-LastExit "apksigner sign"

& $ApkSigner verify --verbose --print-certs $OutApk
Assert-LastExit "apksigner verify"

if (Test-Path (Split-Path -Parent $ReleaseApk)) {
  Copy-Item -Force $OutApk $ReleaseApk
  Write-Host "[+] Synced signed APK -> $ReleaseApk" -ForegroundColor Green
}

# 6. Auto-push to connected phone via ADB (USB preferred, else Wi-Fi ADB)
if (-not $NoPush) {
  $devLines = & $Adb devices 2>&1 | Where-Object { $_ -match "\tdevice$" -and $_ -notmatch "^127\.0\.0\.1:15555\t" }
  if (-not $devLines) {
    Write-Host "[!] No online ADB device found. Built APK is ready at: $OutApk" -ForegroundColor Yellow
    exit 0
  }

  $serials = @($devLines | ForEach-Object { ($_ -split "\t")[0].Trim() })
  $usbSerial = $serials | Where-Object { $_ -notmatch ":" -and $_ -notmatch "_adb-tls-connect" } | Select-Object -First 1
  $targetSerial = if ($usbSerial) { $usbSerial } else { $serials[0] }

  Write-Host "[+] Installing to $targetSerial via ADB..." -ForegroundColor Cyan
  $prevEAP = $ErrorActionPreference
  $ErrorActionPreference = 'Continue'
  $instOut = (& $Adb -s $targetSerial install -r $OutApk 2>&1 | Out-String)
  $instCode = $LASTEXITCODE
  $ErrorActionPreference = $prevEAP
  Write-Host $instOut.Trim()

  if ($instOut -match "INSTALL_FAILED_UPDATE_INCOMPATIBLE") {
    Write-Host "[!] One-time signature migration: uninstalling old keystore build and installing permanent Release build..." -ForegroundColor Yellow
    $ErrorActionPreference = 'Continue'
    & $Adb -s $targetSerial uninstall com.talqaphone.app | Out-Host
    $instOut2 = (& $Adb -s $targetSerial install $OutApk 2>&1 | Out-String)
    $instCode2 = $LASTEXITCODE
    $ErrorActionPreference = $prevEAP
    Write-Host $instOut2.Trim()
    if ($instCode2 -ne 0 -or $instOut2 -notmatch "Success") {
      throw "ADB install failed after signature migration: $instOut2"
    }
    Write-Host "[+] One-time signature migration complete. All future updates will install in-place." -ForegroundColor Green
  } elseif ($instCode -ne 0 -or $instOut -notmatch "Success") {
    throw "ADB install failed: $instOut"
  }

  & $Adb -s $targetSerial shell appops set com.talqaphone.app MANAGE_EXTERNAL_STORAGE allow 2>$null | Out-Null
  & $Adb -s $targetSerial shell pm grant com.talqaphone.app android.permission.CAMERA 2>$null | Out-Null
  & $Adb -s $targetSerial shell pm grant com.talqaphone.app android.permission.POST_NOTIFICATIONS 2>$null | Out-Null
  & $Adb -s $targetSerial shell am start -n com.talqaphone.app/.MainActivity 2>$null | Out-Null
  Write-Host "[+] TalqaPhone v$newVer ($newCode) installed & launched on $targetSerial!" -ForegroundColor Green
}
