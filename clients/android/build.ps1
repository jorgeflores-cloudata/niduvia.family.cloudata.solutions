param([ValidateSet('Debug','Release')][string]$Variant = 'Debug')
$ErrorActionPreference = 'Stop'
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$versionMatch = [regex]::Match((Get-Content -LiteralPath (Join-Path $PSScriptRoot 'app\build.gradle.kts') -Raw), 'versionName\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+)"')
if (-not $versionMatch.Success) { throw 'No se pudo leer versionName del proyecto Android.' }
$appVersion = $versionMatch.Groups[1].Value
$toolsRoot = Join-Path $projectRoot '.tools'
if (-not $env:JAVA_HOME) {
    $jdk = Get-ChildItem -LiteralPath (Join-Path $toolsRoot 'android-jdk') -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
}
if (-not $env:JAVA_HOME -or -not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) { throw 'Instala JDK 17 y define JAVA_HOME.' }
if (-not $env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT = Join-Path $toolsRoot 'android-sdk' }
if (-not (Test-Path -LiteralPath (Join-Path $env:ANDROID_SDK_ROOT 'platforms\android-35\android.jar'))) { throw 'Instala Android SDK Platform 35 y Build Tools 35.0.0; define ANDROID_SDK_ROOT.' }
$env:GRADLE_USER_HOME = Join-Path $toolsRoot 'android-gradle-cache'
$env:DEBUG = ''
Push-Location $PSScriptRoot
try {
    & '.\gradlew.bat' --console=plain --no-daemon "test${Variant}UnitTest" "lint${Variant}" "assemble${Variant}"
    if ($LASTEXITCODE -ne 0) { throw 'Falló la compilación o la validación de Android.' }
    $artifacts = Join-Path $projectRoot 'artifacts'
    New-Item -ItemType Directory -Force -Path $artifacts | Out-Null
    if ($Variant -eq 'Debug') {
        $source = Join-Path $PSScriptRoot 'app\build\outputs\apk\debug\app-debug.apk'
        $target = Join-Path $artifacts "Niduvia-$appVersion-android-pilot.apk"
    } else {
        $source = Join-Path $PSScriptRoot 'app\build\outputs\apk\release\app-release-unsigned.apk'
        $target = Join-Path $artifacts "Niduvia-$appVersion-android-unsigned.apk"
    }
    Copy-Item -LiteralPath $source -Destination $target -Force
    $hash = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant()
    Set-Content -LiteralPath "$target.sha256" -Encoding ascii -Value "$hash  $([IO.Path]::GetFileName($target))"
    Write-Output "APK: $target"
    Write-Output "SHA256: $hash"
} finally { Pop-Location }
