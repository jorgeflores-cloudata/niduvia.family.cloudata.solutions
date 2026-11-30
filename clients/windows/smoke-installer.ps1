$ErrorActionPreference = 'Stop'
if ($env:GITHUB_ACTIONS -ne 'true' -or (Get-Service -Name Niduvia -ErrorAction SilentlyContinue)) {
    throw 'Run this test only on a fresh GitHub Actions Windows runner.'
}

$artifacts = Join-Path $PSScriptRoot '..\..\artifacts\windows'
$artifact = Get-Content -LiteralPath (Join-Path $artifacts 'artifact.json') -Raw | ConvertFrom-Json
$installer = Join-Path $artifacts $artifact.filename
$installDirectory = Join-Path $env:ProgramFiles 'Cloudata\Niduvia'
$agent = Join-Path $installDirectory 'Niduvia.exe'
$uninstaller = Join-Path $installDirectory 'Uninstall.exe'
$expectedImagePath = '"' + $agent + '" --service'
$expectedVersion = "$($artifact.version).0"

try {
    foreach ($attempt in 1, 2) {
        $result = Start-Process -FilePath $installer -ArgumentList '/S' -WindowStyle Hidden -PassThru -Wait
        if ($result.ExitCode -ne 0) { throw "Installer attempt $attempt returned $($result.ExitCode)." }

        $service = Get-Service -Name Niduvia
        try { $service.WaitForStatus('Running', [TimeSpan]::FromSeconds(20)) }
        finally { $service.Dispose() }

        $config = Get-CimInstance -ClassName Win32_Service -Filter "Name='Niduvia'"
        if ($config.PathName -ne $expectedImagePath -or $config.StartMode -ne 'Auto') {
            throw "Unexpected service configuration: $($config.PathName), $($config.StartMode)."
        }
        if ((Get-Item -LiteralPath $agent).VersionInfo.FileVersion -ne $expectedVersion) {
            throw "Expected installed version $expectedVersion."
        }
        Write-Output "Installer attempt $attempt started the service from its quoted Program Files path."
    }
}
finally {
    if (Test-Path -LiteralPath $uninstaller) {
        $null = Start-Process -FilePath $uninstaller -ArgumentList '/S' -WindowStyle Hidden -PassThru -Wait
    }
}
