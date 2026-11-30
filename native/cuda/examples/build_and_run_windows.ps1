<#
.SYNOPSIS
Builds and runs the harmless native examples with CMake and Ninja on Windows.

.DESCRIPTION
The build goes to a directory outside the repository. The native samples are
generated in memory. The script does not read or modify user files.

.PARAMETER CMakeExecutable
CMake command name or path. Defaults to cmake on PATH.

.PARAMETER NinjaExecutable
Ninja command name or path. Defaults to ninja on PATH.

.PARAMETER BuildDirectory
Where generated build files and binaries are placed. Defaults to a temporary
directory.

.PARAMETER EnableCuda
Ask CMake to enable CUDA. If no supported CUDA compiler is installed, the
project's CMake configuration falls back to the CPU library.

.EXAMPLE
.\build_and_run_windows.ps1 -CMakeExecutable C:\Tools\CMake\bin\cmake.exe -NinjaExecutable C:\Tools\Ninja\ninja.exe
#>
[CmdletBinding()]
param(
    [string]$CMakeExecutable = 'cmake',
    [string]$NinjaExecutable = 'ninja',
    [string]$BuildDirectory = (Join-Path ([System.IO.Path]::GetTempPath()) 'ransomguard-native-example'),
    [switch]$EnableCuda
)

$ErrorActionPreference = 'Stop'

$cmakeCommand = Get-Command $CMakeExecutable -ErrorAction SilentlyContinue
if ($null -eq $cmakeCommand) {
    throw "CMake was not found. Install CMake or pass its path with -CMakeExecutable."
}
$ninjaCommand = Get-Command $NinjaExecutable -ErrorAction SilentlyContinue
if ($null -eq $ninjaCommand) {
    throw "Ninja was not found. Install Ninja or pass its path with -NinjaExecutable."
}

$cmakePath = $cmakeCommand.Source
$ninjaPath = $ninjaCommand.Source
$buildPath = [System.IO.Path]::GetFullPath($BuildDirectory)
$cmakeBuildPath = $buildPath.Replace('\', '/')
$cudaValue = if ($EnableCuda) { 'ON' } else { 'OFF' }

$configureArgs = @(
    '-S', $PSScriptRoot,
    '-B', $buildPath,
    '-G', 'Ninja',
    '-DCMAKE_BUILD_TYPE=Release',
    "-DCMAKE_RUNTIME_OUTPUT_DIRECTORY=$cmakeBuildPath",
    "-DCMAKE_MAKE_PROGRAM=$($ninjaPath.Replace('\', '/'))",
    "-DRG_ENABLE_CUDA=$cudaValue"
)

Write-Host "Configuring native examples in $buildPath"
& $cmakePath @configureArgs
if ($LASTEXITCODE -ne 0) {
    throw "CMake configure failed with exit code $LASTEXITCODE."
}

Write-Host 'Building the native library, CLI, and API example'
& $cmakePath --build $buildPath --parallel
if ($LASTEXITCODE -ne 0) {
    throw "CMake build failed with exit code $LASTEXITCODE."
}

$examplePath = Join-Path $buildPath 'rg_api_example.exe'
$cliPath = Join-Path $buildPath 'rg_cli.exe'
if (-not (Test-Path -LiteralPath $examplePath) -or
    -not (Test-Path -LiteralPath $cliPath)) {
    throw "Expected demo executables were not created in $buildPath."
}

Write-Host 'Running the synthetic API example'
& $examplePath
if ($LASTEXITCODE -ne 0) {
    throw "The API example failed with exit code $LASTEXITCODE."
}

Write-Host 'Running the synthetic CLI demo'
& $cliPath 4 1024 2
if ($LASTEXITCODE -ne 0) {
    throw "The CLI demo failed with exit code $LASTEXITCODE."
}
