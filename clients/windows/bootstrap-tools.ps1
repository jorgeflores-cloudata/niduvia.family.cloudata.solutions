$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
$tools = Join-Path $repo '.tools'
New-Item -ItemType Directory -Force -Path $tools | Out-Null
$dotnet = Join-Path $tools 'dotnet\dotnet.exe'
if (-not (Test-Path -LiteralPath $dotnet)) {
    $script = Join-Path $tools 'dotnet-install.ps1'
    Invoke-WebRequest -Uri 'https://dot.net/v1/dotnet-install.ps1' -OutFile $script
    & $script -Version '10.0.404' -InstallDir (Join-Path $tools 'dotnet') -NoPath
    if ($LASTEXITCODE -ne 0) { throw 'Could not install local .NET SDK.' }
}
$nsisDir = Join-Path $tools 'nsis'
if (-not (Get-ChildItem -LiteralPath $nsisDir -Recurse -Filter makensis.exe -ErrorAction SilentlyContinue)) {
    $archive = Join-Path $tools 'nsis.zip'
    # SHA256 published in the NSIS release dataset. A mirror is accepted only with the same hash.
    $expected = 'ba63dffc4410ee89193e1cb5a41989991bd77c61068da17e3156d136b7b0b3d8'
    $urls = @('https://downloads.sourceforge.net/project/nsis/NSIS%203/3.13/nsis-3.13.zip','https://github.com/egoist/mygo/releases/download/nsis-3.13/nsis-3.13.zip')
    $valid = $false
    foreach ($url in $urls) {
        try {
            Invoke-WebRequest -Uri $url -OutFile $archive
            if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant() -eq $expected) { $valid=$true; break }
        } catch { Write-Warning 'Build tool download failed; trying the next verified source.' }
    }
    if (-not $valid) { throw 'NSIS archive did not match the pinned upstream SHA256.' }
    Expand-Archive -LiteralPath $archive -DestinationPath $nsisDir -Force
}
Write-Output 'Local build tools are ready. No NIDUVIA service has been installed.'
