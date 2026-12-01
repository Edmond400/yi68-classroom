param([ValidateSet('debug', 'release')][string]$Variant = 'debug')
$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')
if (!(Get-Command java -ErrorAction SilentlyContinue)) { throw 'JDK 17 is required.' }
$SdkLocation = $env:ANDROID_SDK_ROOT
if (!$SdkLocation) { $SdkLocation = $env:ANDROID_HOME }
if (!$SdkLocation) { throw 'Set ANDROID_SDK_ROOT or ANDROID_HOME.' }
$BuildTools = Join-Path $SdkLocation 'build-tools\36.0.0'
if (!(Test-Path (Join-Path $SdkLocation 'platforms\android-36\android.jar')) -or
    !(Test-Path (Join-Path $BuildTools 'apksigner.bat'))) { throw 'Install SDK 36 and build-tools 36.0.0.' }
$VersionName = (Select-String -Path 'app/build.gradle.kts' -Pattern '^\s*versionName = "([^"]+)"' |
    Select-Object -First 1).Matches[0].Groups[1].Value
if ($Variant -eq 'release') {
    foreach ($Name in @('YI68_KEYSTORE','YI68_STORE_PASSWORD','YI68_KEY_ALIAS','YI68_KEY_PASSWORD')) {
        if (![Environment]::GetEnvironmentVariable($Name)) { throw "Missing signing variable $Name." }
    }
    $Tasks = @('testDebugUnitTest','lintRelease','assembleRelease')
} else { $Tasks = @('testDebugUnitTest','lintDebug','assembleDebug') }
& .\gradlew.bat --no-daemon @Tasks
if ($LASTEXITCODE -ne 0) { throw 'Build or checks failed.' }
[void](New-Item -ItemType Directory -Force -Path 'dist')
$Apk = Join-Path 'dist' "yi68-v$VersionName-$Variant.apk"
Copy-Item "app/build/outputs/apk/$Variant/app-$Variant.apk" $Apk
& (Join-Path $BuildTools 'apksigner.bat') verify --verbose --print-certs $Apk
if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
& (Join-Path $BuildTools 'aapt.exe') dump badging $Apk
if ($LASTEXITCODE -ne 0) { throw 'APK manifest inspection failed.' }
Get-FileHash -Algorithm SHA256 $Apk
