$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true' -or (Get-Service -Name Niduvia -ErrorAction SilentlyContinue)) {
    throw 'Run this test only on a fresh GitHub Actions Windows runner.'
}

$artifacts = Join-Path $PSScriptRoot '..\..\artifacts\windows'
$artifact = Get-Content -LiteralPath (Join-Path $artifacts 'artifact.json') -Raw | ConvertFrom-Json
if ($artifact.filename -cne "Faro-Setup-$($artifact.version)-win-x64.exe") {
    throw 'The published installer must use the canonical Faro filename.'
}
$installer = Join-Path $artifacts $artifact.filename
if ((Get-FileHash -LiteralPath $installer -Algorithm SHA256).Hash -ne $artifact.sha256) {
    throw 'The Faro installer checksum does not match artifact.json.'
}
$installDirectory = Join-Path $env:ProgramFiles 'Cloudata\Niduvia'
$agent = Join-Path $installDirectory 'Niduvia.exe'
$uninstaller = Join-Path $installDirectory 'Uninstall.exe'
$stateFile = Join-Path $env:ProgramData 'Niduvia\agent-state.bin'
$commonPrograms = [Environment]::GetFolderPath('CommonPrograms')
$faroShortcut = Join-Path $commonPrograms 'Faro de Cloudata\Configurar Faro.lnk'
$legacyShortcut = Join-Path $commonPrograms 'NIDUVIA\Configurar NIDUVIA.lnk'
$uninstallKey = 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia'
$expectedImagePath = '"' + $agent + '" --service'
$baselineVersion = '1.0.3'
$baselineHash = '8ddb81c4d9cee123525767dbcbfe8e2559e165e33764ff738eb7921d42d0c9cf'
$baseline = Join-Path $env:RUNNER_TEMP 'niduvia-baseline.exe'
$baselineUrl = "https://github.com/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases/download/v$baselineVersion/Niduvia-Setup-$baselineVersion-win-x64.exe"
Invoke-WebRequest -UseBasicParsing -Uri $baselineUrl -OutFile $baseline
if ((Get-FileHash -LiteralPath $baseline -Algorithm SHA256).Hash -ne $baselineHash) {
    throw 'The baseline installer checksum did not match the verified release.'
}

Add-Type -AssemblyName System.Drawing
function Get-DominantIconColor([Drawing.Icon]$Icon) {
    $colors = @{}
    $bitmap = $Icon.ToBitmap()
    try {
        for ($x = 0; $x -lt $bitmap.Width; $x++) {
            for ($y = 0; $y -lt $bitmap.Height; $y++) {
                $pixel = $bitmap.GetPixel($x, $y)
                if ($pixel.A -gt 230) { $colors[$pixel.ToArgb()]++ }
            }
        }
        ($colors.GetEnumerator() | Sort-Object Value -Descending | Select-Object -First 1).Key
    } finally { $bitmap.Dispose() }
}

function Assert-FaroIcon([string]$Binary) {
    $icon = [Drawing.Icon]::ExtractAssociatedIcon($Binary)
    try {
        $brand = [Drawing.Icon]::new((Join-Path $PSScriptRoot 'Niduvia.Agent\niduvia.ico'), $icon.Width, $icon.Height)
        try {
            if ((Get-DominantIconColor $icon) -ne (Get-DominantIconColor $brand)) {
                throw 'The application icon does not match the Faro brand.'
            }
        } finally { $brand.Dispose() }
    } finally { $icon.Dispose() }
}

function Install-AndCheck([string]$Package, [string]$Version) {
    $result = Start-Process -FilePath $Package -ArgumentList '/S' -WindowStyle Hidden -PassThru -Wait
    if ($result.ExitCode -ne 0) { throw "Installer $Version returned $($result.ExitCode)." }

    $service = Get-Service -Name Niduvia
    try { $service.WaitForStatus('Running', [TimeSpan]::FromSeconds(20)) }
    finally { $service.Dispose() }

    $config = Get-CimInstance -ClassName Win32_Service -Filter "Name='Niduvia'"
    if ($config.PathName -ne $expectedImagePath -or $config.StartMode -ne 'Auto') {
        throw "Unexpected service configuration: $($config.PathName), $($config.StartMode)."
    }
    if ((Get-Item -LiteralPath $agent).VersionInfo.FileVersion -ne "$Version.0") {
        throw "Expected installed version $Version.0."
    }
    if (!(Test-Path -LiteralPath $uninstaller)) { throw 'The uninstaller is missing.' }
    if ($Version -eq $artifact.version) {
        if ($config.DisplayName -notlike 'Faro de Cloudata -*' -or (Get-ItemPropertyValue $uninstallKey DisplayName) -ne 'Faro de Cloudata') {
            throw 'The service or installation does not show the new brand.'
        }
        if (!(Test-Path -LiteralPath $faroShortcut) -or (Test-Path -LiteralPath $legacyShortcut)) {
            throw 'The Start menu did not migrate to Configurar Faro.'
        }
        if ((Get-Item -LiteralPath $agent).VersionInfo.ProductName -ne 'Faro de Cloudata' -or
            (Get-Item -LiteralPath $agent).VersionInfo.FileDescription -ne 'Faro de Cloudata') {
            throw 'The installed application does not show the Faro product name and description.'
        }
        Assert-FaroIcon $agent
        Assert-FaroIcon $uninstaller
        $diagnostics = Join-Path $env:RUNNER_TEMP 'niduvia-diagnostics.json'
        $probe = Start-Process -FilePath $agent -ArgumentList '--diagnostics' -WindowStyle Hidden -PassThru -Wait -RedirectStandardOutput $diagnostics
        if ($probe.ExitCode -ne 0) { throw "The service diagnostics returned $($probe.ExitCode)." }
        $status = Get-Content -LiteralPath $diagnostics -Raw | ConvertFrom-Json
        if ($status.enrolled -ne $false -or $status.last_error) { throw 'The fresh service did not report its expected initial state.' }
    }
    Write-Output "Installer $Version started the service from its quoted Program Files path."
}

function Uninstall-AndCheck {
    if (!(Test-Path -LiteralPath $uninstaller)) { return }
    $result = Start-Process -FilePath $uninstaller -ArgumentList '/S' -WindowStyle Hidden -PassThru -Wait
    if ($result.ExitCode -ne 0) { throw "Uninstaller returned $($result.ExitCode)." }
    $deadline = [DateTime]::UtcNow.AddSeconds(15)
    do {
        $service = Get-Service -Name Niduvia -ErrorAction SilentlyContinue
        if ($service) { $service.Dispose() }
        $agentPresent = Test-Path -LiteralPath $agent
        $uninstallKeyPresent = Test-Path $uninstallKey
        $statePresent = Test-Path -LiteralPath $stateFile
        if (!$service -and !$agentPresent -and !$uninstallKeyPresent -and !$statePresent) { break }
        Start-Sleep -Milliseconds 250
    } while ([DateTime]::UtcNow -lt $deadline)
    if ($service -or $agentPresent -or $uninstallKeyPresent -or $statePresent) {
        throw 'The uninstaller did not remove the service, executable, registry entry or state.'
    }
    Write-Output 'Uninstaller removed the service, executable and registry entry.'
}

function Read-LocalState {
    $bytes = [IO.File]::ReadAllBytes($stateFile)
    $clear = [Security.Cryptography.ProtectedData]::Unprotect($bytes, $null, [Security.Cryptography.DataProtectionScope]::LocalMachine)
    [Text.Encoding]::UTF8.GetString($clear) | ConvertFrom-Json
}

try {
    Assert-FaroIcon $installer
    if ((Get-Item -LiteralPath $installer).VersionInfo.ProductName -ne 'Faro de Cloudata' -or
        (Get-Item -LiteralPath $installer).VersionInfo.FileDescription -ne 'Instalador de Faro de Cloudata') { throw 'The installer has the wrong Faro product name or description.' }
    Install-AndCheck $installer $artifact.version
    Install-AndCheck $installer $artifact.version
    Uninstall-AndCheck
    Install-AndCheck $baseline $baselineVersion
    $service = Get-Service -Name Niduvia
    try {
        $service.Stop()
        $service.WaitForStatus('Stopped', [TimeSpan]::FromSeconds(20))
    } finally { $service.Dispose() }
    Add-Type -AssemblyName System.Security
    $baselineState = Read-LocalState
    if ($baselineState.device_token) { throw 'The runner must remain unenrolled.' }
    $baselineState.child_name = 'Windows upgrade fixture'
    $baselineState.policy.daily_limit_minutes = 47
    $clear = [Text.Encoding]::UTF8.GetBytes(($baselineState | ConvertTo-Json -Depth 25 -Compress))
    $encrypted = [Security.Cryptography.ProtectedData]::Protect($clear, $null, [Security.Cryptography.DataProtectionScope]::LocalMachine)
    [IO.File]::WriteAllBytes($stateFile, $encrypted)
    Install-AndCheck $installer $artifact.version
    $upgradedState = Read-LocalState
    if ($upgradedState.child_name -ne 'Windows upgrade fixture' -or $upgradedState.policy.daily_limit_minutes -ne 47 -or $upgradedState.device_token) {
        throw 'The update did not preserve configuration from the previous version.'
    }
    Write-Output 'The update preserved encrypted local configuration from the previous version.'
} finally {
    Uninstall-AndCheck
}
