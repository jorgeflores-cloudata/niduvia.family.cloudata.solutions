param([string]$Dotnet, [string]$MakeNsis, [switch]$SkipInstaller)
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..'))
if (-not $Dotnet) {
    $localSdk = Join-Path $repo '.tools\dotnet\dotnet.exe'
    if (Test-Path -LiteralPath $localSdk) { $Dotnet = $localSdk } else { $Dotnet = (Get-Command dotnet -ErrorAction Stop).Source }
}
$env:DOTNET_CLI_TELEMETRY_OPTOUT = '1'
$env:DOTNET_NOLOGO = '1'
$outDir = Join-Path $repo 'artifacts\windows'
$publishDir = Join-Path $outDir 'publish'
$agentProject = Join-Path $PSScriptRoot 'Niduvia.Agent\Niduvia.Agent.csproj'
$project = [xml](Get-Content -LiteralPath $agentProject -Raw)
$version = [string]$project.Project.PropertyGroup.Version
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw 'Invalid Windows client version.' }
New-Item -ItemType Directory -Force -Path $publishDir | Out-Null
$testArguments = @()
if (Get-Command Get-LocalUser -ErrorAction SilentlyContinue) {
    $builtInAdministrator = Get-LocalUser | Where-Object { $_.SID.Value -match '-500$' } | Select-Object -First 1
    if ($builtInAdministrator) { $testArguments = @('--', $builtInAdministrator.SID.Value) }
}
if ($env:GITHUB_ACTIONS -eq 'true' -and !$testArguments) { throw 'Cannot identify the runner account for the administrator enrollment test.' }
& $Dotnet run --project (Join-Path $PSScriptRoot 'Niduvia.Tests\Niduvia.Tests.csproj') -c Release @testArguments
if ($LASTEXITCODE -ne 0) { throw 'Policy tests failed.' }
& $Dotnet publish $agentProject -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:EnableCompressionInSingleFile=true -p:DebugType=None -p:DebugSymbols=false -o $publishDir
if ($LASTEXITCODE -ne 0) { throw 'Windows publish failed.' }
if (-not $SkipInstaller) {
    if (-not $MakeNsis) {
        $localNsis = Get-ChildItem -LiteralPath (Join-Path $repo '.tools\nsis') -Filter makensis.exe -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($localNsis) { $MakeNsis = $localNsis.FullName } else { $MakeNsis = (Get-Command makensis -ErrorAction Stop).Source }
    }
    & $MakeNsis /INPUTCHARSET UTF8 "/DAPP_SOURCE=$publishDir" "/DOUTPUT_DIR=$outDir" "/DPRODUCT_VERSION=$version" (Join-Path $PSScriptRoot 'installer.nsi')
    if ($LASTEXITCODE -ne 0) { throw 'Installer packaging failed.' }
    $filename = "Niduvia-Setup-$version-win-x64.exe"
    $setup = Join-Path $outDir $filename
    $hash = (Get-FileHash -LiteralPath $setup -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  $filename" | Set-Content -LiteralPath (Join-Path $outDir 'SHA256SUMS.txt') -Encoding ascii
    [pscustomobject]@{version=$version;platform='windows';filename=$filename;sha256=$hash;signed=$false} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $outDir 'artifact.json') -Encoding utf8
    Write-Output "Installer: $setup"
}
