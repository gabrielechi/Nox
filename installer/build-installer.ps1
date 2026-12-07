# Builds the Windows installer of NOX:
#   1. publishes the client as one self-contained executable, publish\NOX\NOX.exe (win-x64);
#   2. compiles installer\NOX.iss with Inno Setup 6 or later: installer\Output\NOX-Setup-<version>.exe.
# Usage, from any folder:  powershell -ExecutionPolicy Bypass -File installer\build-installer.ps1 [-Iscc <path to ISCC.exe>]
param([string] $Iscc)
$ErrorActionPreference = 'Stop'

$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$project = Join-Path $root 'src\Client.Windows\Client.Windows.csproj'
$out = Join-Path $root 'publish\NOX'

if (Test-Path $out) { Remove-Item $out -Recurse -Force }
dotnet publish $project -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true `
    -p:IncludeNativeLibrariesForSelfExtract=true -p:EnableCompressionInSingleFile=true `
    -p:DebugType=None -p:DebugSymbols=false -o $out
if ($LASTEXITCODE -ne 0) { throw 'dotnet publish failed' }

if (-not $Iscc) {
    $command = Get-Command ISCC.exe -ErrorAction SilentlyContinue
    $candidates = @()
    if ($command) { $candidates += $command.Source }
    foreach ($folder in ${env:ProgramFiles(x86)}, $env:ProgramFiles, (Join-Path $env:LOCALAPPDATA 'Programs')) {
        if ($folder) { $candidates += (Join-Path $folder 'Inno Setup 7\ISCC.exe'), (Join-Path $folder 'Inno Setup 6\ISCC.exe') }
    }
    $Iscc = $candidates | Where-Object { Test-Path $_ } | Select-Object -First 1
    if (-not $Iscc) { throw 'Inno Setup (ISCC.exe) not found: install Inno Setup or pass -Iscc.' }
}

& $Iscc /Q (Join-Path $PSScriptRoot 'NOX.iss')
if ($LASTEXITCODE -ne 0) { throw 'Inno Setup failed' }

$version = (Get-Item (Join-Path $out 'NOX.exe')).VersionInfo.ProductVersion
$setup = Join-Path $PSScriptRoot "Output\NOX-Setup-$version.exe"
if (-not (Test-Path $setup)) { throw "Installer not found: $setup" }
Write-Host "Ready: $setup"
