[CmdletBinding()]
param(
    [ValidateSet('None', 'CPU', 'MPI', 'WindowsCUDA', 'WindowsHybrid')]
    [string]$NativeBuild = 'None',
    [string]$MavenExecutable = '',
    [string]$CMakeExecutable = '',
    [string]$CudaRoot = '',
    [string]$CudaArchitecture = '',
    [string]$MpiLauncher = '',
    [string]$JsonIncludeDirectory = '',
    [string]$CMakeGenerator = '',
    [string]$BuildDirectoryName = '',
    [string]$WslDistribution = 'Ubuntu-24.04',
    [switch]$Clean,
    [ValidateRange(1, 32)]
    [int]$Parallel = 4
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path

function Invoke-Checked([string]$Executable, [string[]]$Arguments, [string]$Description) {
    Write-Host "== $Description =="
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Description failed with exit code $LASTEXITCODE."
    }
}

function Resolve-Maven([string]$Requested) {
    if (-not [string]::IsNullOrWhiteSpace($Requested)) {
        if (-not (Test-Path -LiteralPath $Requested -PathType Leaf)) {
            throw "Maven executable was not found: $Requested"
        }
        return (Resolve-Path -LiteralPath $Requested).Path
    }
    $command = Get-Command mvn -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    throw 'Maven was not found on PATH. Add an installed Maven to this terminal PATH or pass -MavenExecutable.'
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

function Resolve-CMake([string]$Requested, $VisualStudio) {
    if (-not [string]::IsNullOrWhiteSpace($Requested)) {
        if (-not (Test-Path -LiteralPath $Requested -PathType Leaf)) {
            throw "CMake executable was not found: $Requested"
        }
        return (Resolve-Path -LiteralPath $Requested).Path
    }
    $command = Get-Command cmake -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    if ($VisualStudio) {
        $path = Join-Path $VisualStudio.installationPath `
            'Common7\IDE\CommonExtensions\Microsoft\CMake\CMake\bin\cmake.exe'
        if (Test-Path -LiteralPath $path -PathType Leaf) { return $path }
    }
    throw 'CMake was not found on PATH or in the detected Visual Studio installation. Install CMake or pass -CMakeExecutable.'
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

function Resolve-CudaArchitectures([string]$Requested) {
    if (-not [string]::IsNullOrWhiteSpace($Requested)) {
        if ($Requested -notmatch '^\d{2,3}(;\d{2,3})*$') {
            throw 'CudaArchitecture must be one or more CMake architecture numbers such as 86 or 86;89.'
        }
        return $Requested
    }
    $nvidiaSmi = Get-Command nvidia-smi -ErrorAction SilentlyContinue
    if (-not $nvidiaSmi) {
        throw 'nvidia-smi was not found. A compatible visible NVIDIA GPU is required for WindowsCUDA/WindowsHybrid; use CPU or MPI mode on CPU-only systems.'
    }
    $capabilities = @(& $nvidiaSmi.Source '--query-gpu=compute_cap' '--format=csv,noheader')
    if ($LASTEXITCODE -ne 0 -or $capabilities.Count -eq 0) {
        throw 'Could not query NVIDIA GPU compute capability. Verify the Windows NVIDIA driver and GPU visibility.'
    }
    $architectures = @($capabilities | ForEach-Object {
        $value = $_.Trim()
        if ($value -notmatch '^\d+\.\d+$') { throw "Unexpected NVIDIA compute capability '$value'." }
        $value.Replace('.', '')
    } | Sort-Object -Unique)
    return ($architectures -join ';')
}

function Resolve-MpiLauncher([string]$Requested) {
    if (-not [string]::IsNullOrWhiteSpace($Requested)) {
        if (-not (Test-Path -LiteralPath $Requested -PathType Leaf)) {
            throw "Microsoft MPI launcher was not found: $Requested"
        }
        return (Resolve-Path -LiteralPath $Requested).Path
    }
    $command = Get-Command mpiexec.exe -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    $standardPath = Join-Path $env:ProgramFiles 'Microsoft MPI\Bin\mpiexec.exe'
    if (Test-Path -LiteralPath $standardPath -PathType Leaf) { return $standardPath }
    throw 'Microsoft MPI mpiexec.exe was not found on PATH or in its standard Program Files location. Use CPU or OpenMPI mode, or pass -MpiLauncher.'
}

$maven = Resolve-Maven $MavenExecutable
$mavenGoals = if ($Clean) { @('clean', 'verify') } else { @('verify') }
Invoke-Checked $maven (@('-f', (Join-Path $repoRoot 'java-application/pom.xml')) + $mavenGoals) 'Java backend verification'
Invoke-Checked $maven (@('-f', (Join-Path $repoRoot 'endpoint-agent/pom.xml')) + $mavenGoals) 'Endpoint agent verification'

if ($NativeBuild -eq 'None') {
    Write-Host 'Java modules verified. No native build was requested.'
    exit 0
}

if ($NativeBuild -eq 'MPI') {
    $wsl = Get-Command wsl.exe -ErrorAction SilentlyContinue
    if (-not $wsl) { throw 'wsl.exe is required for the existing OpenMPI CPU test path.' }
    $linuxRoot = (& $wsl.Source -d $WslDistribution -- wslpath -a $repoRoot | Out-String).Trim()
    if ($LASTEXITCODE -ne 0 -or [string]::IsNullOrWhiteSpace($linuxRoot)) {
        throw "Could not resolve the repository path in WSL distribution '$WslDistribution'."
    }
    if ([string]::IsNullOrWhiteSpace($BuildDirectoryName)) {
        $command = "cd '$linuxRoot' && bash native/mpi/tests/run_mpi_tests.sh"
    } else {
        if ($BuildDirectoryName -notmatch '^[a-zA-Z0-9._-]+$') {
            throw 'BuildDirectoryName must be a simple directory name containing letters, digits, dots, underscores, or hyphens.'
        }
        $linuxBuild = "$linuxRoot/native/cuda/build/$BuildDirectoryName"
        $command = "cd '$linuxRoot' && RG_BUILD_DIR='$linuxBuild' bash native/mpi/tests/run_mpi_tests.sh"
    }
    Invoke-Checked $wsl.Source @('-d', $WslDistribution, '--', 'bash', '-lc', $command) 'OpenMPI CPU regression suite in WSL'
    exit 0
}

$cudaEnabled = $NativeBuild -in @('WindowsCUDA', 'WindowsHybrid')
$mpiEnabled = $NativeBuild -eq 'WindowsHybrid'
$visualStudio = Get-VisualStudioInstallation $true
if (($cudaEnabled -or $mpiEnabled) -and -not $visualStudio) {
    throw 'A Visual Studio C++ x64 toolchain was not found by vswhere. Install the C++ desktop workload before building Windows CUDA/MS-MPI targets.'
}
if (-not $visualStudio -and -not (Get-Command cl.exe, g++.exe, clang++.exe -ErrorAction SilentlyContinue)) {
    throw 'A C++ compiler was not found through Visual Studio or PATH. Install a native C++ toolchain before requesting a native build.'
}
$cmake = Resolve-CMake $CMakeExecutable $visualStudio

if ([string]::IsNullOrWhiteSpace($CMakeGenerator) -and $visualStudio) {
    $majorVersion = [int]($visualStudio.installationVersion.Split('.')[0])
    $year = switch ($majorVersion) {
        18 { '2026' }
        17 { '2022' }
        16 { '2019' }
        15 { '2017' }
        default { throw "Visual Studio $majorVersion was detected but its CMake generator is not mapped. Pass -CMakeGenerator explicitly." }
    }
    $CMakeGenerator = "Visual Studio $majorVersion $year"
}

$buildName = switch ($NativeBuild) {
    'CPU' { 'windows-cpu' }
    'WindowsCUDA' { 'windows-cuda' }
    'WindowsHybrid' { 'windows-cuda-mpi' }
}
if (-not [string]::IsNullOrWhiteSpace($BuildDirectoryName)) {
    if ($BuildDirectoryName -notmatch '^[a-zA-Z0-9._-]+$') {
        throw 'BuildDirectoryName must be a simple directory name containing letters, digits, dots, underscores, or hyphens.'
    }
    $buildName = $BuildDirectoryName
}
$buildDirectory = Join-Path $repoRoot "native/cuda/build/$buildName"
$configureArguments = @(
    '-S', (Join-Path $repoRoot 'native/cuda'),
    '-B', $buildDirectory,
    '-DBUILD_TESTING=ON',
    '-DRG_BUILD_BENCHMARKS=ON',
    '-DRG_BUILD_JSON_WORKER=ON',
    "-DRG_ENABLE_CUDA=$($cudaEnabled.ToString().ToUpperInvariant())",
    "-DRG_ENABLE_MPI=$($mpiEnabled.ToString().ToUpperInvariant())"
)
if (-not [string]::IsNullOrWhiteSpace($CMakeGenerator)) {
    $configureArguments += @('-G', $CMakeGenerator)
    if ($CMakeGenerator -like 'Visual Studio *') { $configureArguments += @('-A', 'x64') }
}
if (-not [string]::IsNullOrWhiteSpace($JsonIncludeDirectory)) {
    $include = Join-Path $JsonIncludeDirectory 'nlohmann\json.hpp'
    if (-not (Test-Path -LiteralPath $include -PathType Leaf)) {
        throw "nlohmann/json.hpp was not found under '$JsonIncludeDirectory'. Omit the override to use the pinned CMake-managed dependency."
    }
    $configureArguments += "-DRG_NLOHMANN_JSON_INCLUDE_DIR=$((Resolve-Path -LiteralPath $JsonIncludeDirectory).Path)"
}

$environmentNames = @(
    'PATH', 'CUDA_PATH', 'CUDA_PATH_V13_5',
    'RG_MPI_LAUNCHER', 'RG_MPI_RANK_FLAG', 'RG_MPI_GPU_TEST', 'RG_MPI_WORKER',
    'RG_MPI_SYNTHETIC_WORKER', 'RG_CPU_WORKER',
    'RANSOMGUARD_MSMPI_TEST_LAUNCHER', 'RANSOMGUARD_MSMPI_TEST_EXECUTABLE',
    'RANSOMGUARD_MSMPI_TEST_GPU', 'RANSOMGUARD_MSMPI_TEST_RANKS',
    'RANSOMGUARD_MSMPI_TEST_GPU_RANKS'
)
$originalEnvironment = @{}
foreach ($name in $environmentNames) {
    $originalEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
}

try {
    if ($cudaEnabled) {
        $CudaRoot = Resolve-CudaRoot $CudaRoot
        $cudaArchitectures = Resolve-CudaArchitectures $CudaArchitecture
        $nvcc = Join-Path $CudaRoot 'bin\nvcc.exe'
        $env:CUDA_PATH = $CudaRoot
        if ((Split-Path -Leaf $CudaRoot) -eq 'v13.5') { $env:CUDA_PATH_V13_5 = $CudaRoot }
        $env:PATH = "$(Join-Path $CudaRoot 'bin');$env:PATH"
        $configureArguments += "-DCMAKE_CUDA_COMPILER=$nvcc"
        $configureArguments += "-DCMAKE_CUDA_ARCHITECTURES=$cudaArchitectures"
        Write-Host "CUDA Toolkit: $CudaRoot"
        Write-Host "Detected GPU architecture(s): $cudaArchitectures"
    }

    if ($mpiEnabled) {
        $mpi = Resolve-MpiLauncher $MpiLauncher
        $env:PATH = "$(Split-Path -Parent $mpi);$env:PATH"
        Write-Host "Microsoft MPI launcher: $mpi"
    }

    Invoke-Checked $cmake $configureArguments 'Native CMake configuration'
    Invoke-Checked $cmake @('--build', $buildDirectory, '--config', 'Release', '--parallel', "$Parallel") 'Native build'
    Invoke-Checked $cmake @('--build', $buildDirectory, '--config', 'Release', '--target', 'RUN_TESTS') 'Native CTest suite'

    if ($cudaEnabled) {
        $nativeWorker = Join-Path $buildDirectory 'Release\rg_json_worker.exe'
        if (-not (Test-Path -LiteralPath $nativeWorker -PathType Leaf)) {
            throw "CUDA smoke-test worker was not produced: $nativeWorker"
        }
        $sample = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes('RansomGuard in-memory CUDA smoke test.'))
        $payload = @{ sampleBase64 = $sample; baselineEntropy = 0.0 } | ConvertTo-Json -Compress
        $request = @{
            schemaVersion = 1
            messageType = 'ANALYSIS_REQUEST'
            events = @(@{ eventType = 'FILE_MODIFIED'; payloadJson = $payload })
        } | ConvertTo-Json -Compress -Depth 5
        $responseText = $request | & $nativeWorker '--require-cuda'
        if ($LASTEXITCODE -ne 0) {
            throw 'The CUDA-required native worker smoke test failed. Check GPU visibility and toolkit compatibility.'
        }
        $response = ConvertFrom-Json -InputObject ($responseText -join "`n")
        if ($response.output.execution.backend -ne 'CUDA') {
            throw "CUDA-required worker reported backend '$($response.output.execution.backend)' instead of CUDA."
        }
        Write-Host 'CUDA-required native worker executed and reported the CUDA backend.'
    }

    if ($mpiEnabled) {
        $python = Get-Command python -ErrorAction SilentlyContinue
        if (-not $python) { $python = Get-Command py -ErrorAction SilentlyContinue }
        if (-not $python) { throw 'Python 3 was not found; install is not attempted. Run the Windows MPI regression suite with Python 3.' }
        $release = Join-Path $buildDirectory 'Release'
        $env:RG_MPI_LAUNCHER = $mpi
        $env:RG_MPI_RANK_FLAG = '-n'
        $env:RG_MPI_GPU_TEST = '1'
        $env:RG_MPI_WORKER = Join-Path $release 'rg_mpi_json_worker.exe'
        $env:RG_MPI_SYNTHETIC_WORKER = Join-Path $release 'rg_mpi_synthetic_worker.exe'
        $env:RG_CPU_WORKER = Join-Path $release 'rg_json_worker.exe'
        if ($python.Name -eq 'py.exe') {
            Invoke-Checked $python.Source @('-3', '-m', 'unittest', 'discover', '-s', (Join-Path $repoRoot 'native/mpi/tests'), '-p', 'test_mpi_worker.py') 'Windows MS-MPI/CUDA regression suite'
        } else {
            Invoke-Checked $python.Source @('-m', 'unittest', 'discover', '-s', (Join-Path $repoRoot 'native/mpi/tests'), '-p', 'test_mpi_worker.py') 'Windows MS-MPI/CUDA regression suite'
        }

        $env:RANSOMGUARD_MSMPI_TEST_LAUNCHER = $mpi
        $env:RANSOMGUARD_MSMPI_TEST_EXECUTABLE = $env:RG_MPI_WORKER
        $env:RANSOMGUARD_MSMPI_TEST_GPU = '1'
        $env:RANSOMGUARD_MSMPI_TEST_RANKS = '2'
        $env:RANSOMGUARD_MSMPI_TEST_GPU_RANKS = '1'
        Invoke-Checked $maven @('-f', (Join-Path $repoRoot 'java-application/pom.xml'), '-Dtest=DetectionEngineTest', 'test') 'Java-to-MS-MPI/CUDA integration test'
    }
}
finally {
    foreach ($name in $environmentNames) {
        $value = $originalEnvironment[$name]
        if ($null -eq $value) {
            Remove-Item "Env:$name" -ErrorAction SilentlyContinue
        } else {
            [Environment]::SetEnvironmentVariable($name, $value, 'Process')
        }
    }
}
