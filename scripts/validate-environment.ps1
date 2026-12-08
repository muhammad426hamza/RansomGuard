[CmdletBinding()]
param(
    [switch]$RequireOpenMpi,
    [Alias('RequireCuda')]
    [switch]$RequireWindowsCuda,
    [switch]$RequireWindowsMpi,
    [string]$WslDistribution = 'Ubuntu-24.04',
    [string]$MavenExecutable = '',
    [string]$CudaRoot = '',
    [string]$CMakeExecutable = '',
    [string]$MpiLauncher = ''
)

$ErrorActionPreference = 'Stop'

function Resolve-Executable([string]$Name, [string]$Requested, [string]$Description) {
    if (-not [string]::IsNullOrWhiteSpace($Requested)) {
        if (-not (Test-Path -LiteralPath $Requested -PathType Leaf)) {
            throw "$Description was not found: $Requested"
        }
        return (Resolve-Path -LiteralPath $Requested).Path
    }
    $command = Get-Command $Name -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    return $null
}

function Get-VsWherePath {
    $installerRoot = Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer'
    $path = Join-Path $installerRoot 'vswhere.exe'
    if (Test-Path -LiteralPath $path -PathType Leaf) { return $path }
    return $null
}

function Get-VisualStudioInstallation([bool]$RequireCppTools) {
    $vswhere = Get-VsWherePath
    if (-not $vswhere) { return $null }
    $arguments = @('-latest', '-products', '*')
    if ($RequireCppTools) {
        $arguments += @('-requires', 'Microsoft.VisualStudio.Component.VC.Tools.x86.x64')
    }
    $arguments += @('-format', 'json')
    $json = & $vswhere @arguments | Out-String
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($json)) { return $null }
    $installations = ConvertFrom-Json -InputObject $json
    $installation = @($installations) | Select-Object -First 1
    if ($null -eq $installation -or [string]::IsNullOrWhiteSpace($installation.installationPath)) {
        return $null
    }
    return $installation
}

function Resolve-CudaRoot([string]$Requested) {
    if (-not [string]::IsNullOrWhiteSpace($Requested)) {
        $candidate = $Requested
        if (-not (Test-Path -LiteralPath (Join-Path $candidate 'bin\nvcc.exe') -PathType Leaf)) {
            throw "CUDA Toolkit compiler was not found under '$candidate'. Expected bin\nvcc.exe."
        }
        return (Resolve-Path -LiteralPath $candidate).Path
    }
    if (-not [string]::IsNullOrWhiteSpace($env:CUDA_PATH) -and
        (Test-Path -LiteralPath (Join-Path $env:CUDA_PATH 'bin\nvcc.exe') -PathType Leaf)) {
        return (Resolve-Path -LiteralPath $env:CUDA_PATH).Path
    }
    $toolkitRoot = Join-Path $env:ProgramFiles 'NVIDIA GPU Computing Toolkit\CUDA'
    $candidate = Get-ChildItem -LiteralPath $toolkitRoot -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending |
        Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'bin\nvcc.exe') } |
        Select-Object -First 1
    if ($candidate) { return $candidate.FullName }
    throw 'CUDA Toolkit nvcc.exe was not found. Set CUDA_PATH for this terminal or pass -CudaRoot.'
}

function Resolve-MpiLauncher([string]$Requested) {
    $resolved = Resolve-Executable 'mpiexec.exe' $Requested 'Microsoft MPI launcher'
    if ($resolved) { return $resolved }
    $standardPath = Join-Path $env:ProgramFiles 'Microsoft MPI\Bin\mpiexec.exe'
    if (Test-Path -LiteralPath $standardPath -PathType Leaf) { return $standardPath }
    return $null
}

function Resolve-CMake([string]$Requested, $VisualStudio) {
    $resolved = Resolve-Executable 'cmake.exe' $Requested 'CMake executable'
    if ($resolved) { return $resolved }
    if (-not $VisualStudio) { return $null }
    $path = Join-Path $VisualStudio.installationPath `
        'Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin\cmake.exe'
    if (Test-Path -LiteralPath $path -PathType Leaf) { return $path }
    return $null
}

if (-not (Get-Command java -ErrorAction SilentlyContinue)) {
    throw "Java was not found on PATH. Use a terminal configured for Java 21; this script does not install software or change PATH."
}
$javaVersion = (& java -version 2>&1 | Out-String)
if ($javaVersion -notmatch 'version "21\.') {
    throw "Java 21 is required. Detected: $($javaVersion.Trim())"
}
Write-Host 'Java 21: available'

$maven = Resolve-Executable 'mvn' $MavenExecutable 'Maven executable'
if (-not $maven) {
    throw 'Maven was not found on PATH. Add an installed Maven to this terminal PATH or pass -MavenExecutable.'
}
$mavenVersion = (& $maven -version 2>&1 | Out-String)
if ($LASTEXITCODE -ne 0 -or $mavenVersion -notmatch 'Apache Maven 3\.') {
    throw "Maven 3.x could not be verified. Detected: $($mavenVersion.Trim())"
}
Write-Host (($mavenVersion -split "`r?`n")[0])

$nvidiaSmi = Get-Command nvidia-smi -ErrorAction SilentlyContinue
$gpuQuerySucceeded = $false
$gpuLines = @()
if ($nvidiaSmi) {
    $gpuLines = @(& $nvidiaSmi.Source '--query-gpu=name,compute_cap' '--format=csv,noheader')
    if ($LASTEXITCODE -eq 0 -and $gpuLines.Count -gt 0) {
        $gpuQuerySucceeded = $true
        Write-Host 'NVIDIA GPU(s):'
        $gpuLines | ForEach-Object { Write-Host "  $_" }
    } else {
        Write-Host 'NVIDIA driver utility exists, but no GPU details were returned.'
    }
} else {
    Write-Host 'NVIDIA GPU query: unavailable'
}

if ($RequireOpenMpi) {
    $wsl = Get-Command wsl.exe -ErrorAction SilentlyContinue
    if (-not $wsl) { throw 'wsl.exe is required for the OpenMPI CPU path; no installation was attempted.' }
    $checkCommand = 'command -v cmake && command -v g++ && command -v mpirun && command -v python3'
    & $wsl.Source -d $WslDistribution -- bash -lc $checkCommand
    if ($LASTEXITCODE -ne 0) {
        throw "CMake, g++, OpenMPI, or Python 3 is unavailable in WSL distribution '$WslDistribution'. Install these tools inside WSL to use the OpenMPI CPU path."
    }
    Write-Host 'OpenMPI CPU toolchain in WSL: available (the JSON header is fetched by CMake from its pinned upstream release when needed)'
}

if ($RequireWindowsCuda -or $RequireWindowsMpi) {
    $visualStudio = Get-VisualStudioInstallation $true
    if (-not $visualStudio) {
        throw 'A Visual Studio C++ x64 toolchain was not found by vswhere. Windows CUDA/MS-MPI builds require the C++ desktop workload.'
    }
    Write-Host "Visual Studio C++ toolchain: $($visualStudio.displayName)"
    $cmake = Resolve-CMake $CMakeExecutable $visualStudio
    if (-not $cmake) {
        throw 'CMake was not found on PATH or in the detected Visual Studio installation. Install CMake or pass -CMakeExecutable.'
    }
    $cmakeVersion = (& $cmake --version 2>&1 | Out-String)
    if ($LASTEXITCODE -ne 0 -or $cmakeVersion -notmatch 'cmake version (\d+)\.(\d+)') {
        throw "CMake could not be run: $($cmakeVersion.Trim())"
    }
    $major = [int]$Matches[1]
    $minor = [int]$Matches[2]
    if (($major * 100 + $minor) -lt 324) {
        throw "CMake 3.24 or newer is required. Detected: $($Matches[0])"
    }
    Write-Host (($cmakeVersion -split "`r?`n")[0])
}

if ($RequireWindowsCuda) {
    $cuda = Resolve-CudaRoot $CudaRoot
    $nvcc = Join-Path $cuda 'bin\nvcc.exe'
    $nvccVersion = (& $nvcc --version 2>&1 | Out-String)
    if ($LASTEXITCODE -ne 0 -or $nvccVersion -notmatch 'release (\d+\.\d+)') {
        throw "Windows nvcc could not run: $($nvccVersion.Trim())"
    }
    $cudaVersion = $Matches[1]
    if (-not $gpuQuerySucceeded) {
        throw 'A visible NVIDIA GPU was not confirmed. Use CPU-only mode on this machine; driver presence alone does not confirm a usable CUDA device.'
    }
    foreach ($gpuLine in $gpuLines) {
        if ($gpuLine -notmatch ',\s*\d+\.\d+\s*$') {
            throw "NVIDIA GPU compute capability could not be parsed from '$gpuLine'."
        }
    }
    Write-Host "Windows CUDA Toolkit: $cuda"
    Write-Host "nvcc $cudaVersion; GPU model and compute capability are visible. Actual kernel execution is verified after native build."
}

if ($RequireWindowsMpi) {
    $mpi = Resolve-MpiLauncher $MpiLauncher
    if (-not $mpi) {
        throw 'Microsoft MPI mpiexec.exe was not found on PATH or in its standard Program Files location. No installation was attempted.'
    }
    & $mpi -help *> $null
    if ($LASTEXITCODE -ne 0) { throw "Microsoft MPI launcher could not run: $mpi" }
    Write-Host "Microsoft MPI: available ($mpi)"
}
