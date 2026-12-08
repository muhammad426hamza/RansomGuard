# Native CPU, CUDA, MPI, and Hybrid Measurements

## Environment and method

These measurements were collected on 2026-12-08 on the Windows 11 host with an NVIDIA RTX A2000 Laptop GPU (4 GB, compute capability 8.6), driver 610.60, CUDA Toolkit 13.5.37, Visual Studio 2026/MSVC 19.52, and Microsoft MPI 10.1.12498.18. The CUDA build targets architecture 86.

Both benchmarks use deterministic pseudo-random byte buffers generated in memory. They do not access endpoint files or perform ransomware behavior. Every backend is compared against a CPU reference and fails the run if the features or result differ beyond the defined tolerance.

Raw repeated samples are retained in the artifact files listed below. The launcher metadata in the MPI JSON records the executable name (`mpiexec.exe`) rather than a workstation-specific absolute path; path normalization did not change timing or trial data.

- benchmark-results/windows-native-cuda-2026-12-08.csv: 2 warmups and 5 trials for each native C ABI mode.
- benchmark-results/windows-mpi-cuda-2026-12-08.json: 1 warmup and 3 process trials for each worker/MPI configuration and four bounded workloads.

## Native C ABI timings

The native benchmark reports API elapsed time (including CUDA copies and synchronization) separately from CUDA kernel time. The API median values below are milliseconds. CPU_AUTO is the adaptive default; CPU_PARALLEL uses four worker threads.

| Generated workload | Bytes | CPU serial | CPU parallel 4 | CPU automatic | Required CUDA API | CUDA kernel |
|---|---:|---:|---:|---:|---:|---:|
| 16 × 4 KiB | 64 KiB | 0.072 | 0.409 | 0.073 | 0.378 | 0.025 |
| 64 × 16 KiB | 1 MiB | 0.632 | 0.502 | 0.503 | 0.911 | 0.058 |
| 256 × 2 KiB | 512 KiB | 0.931 | 0.709 | 0.631 | 0.945 | 0.100 |
| 256 × 16 KiB | 4 MiB | 2.658 | 1.042 | 1.080 | 2.854 | 0.171 |
| 256 × 64 KiB | 16 MiB | 7.624 | 2.794 | 2.638 | 7.910 | 0.394 |
| 1024 × 64 KiB | 64 MiB | 37.468 | 11.000 | 5.765 | 31.826 | 1.184 |

For the 64 MiB workload, the CUDA API was about 1.18× faster than the single-thread CPU reference, but about 5.5× slower than CPU_AUTO and 2.9× slower than four CPU threads. CUDA API time includes host/device transfers; kernel time alone is not comparable to CPU end-to-end time. For workloads through 16 MiB, the CUDA API median was slower than CPU serial. These results do not support a general GPU speedup claim for this prototype.

The CPU_AUTO policy was adjusted based on these measurements: it stays serial below 256 KiB, caps automatic workers at four below 32 MiB, and uses reported hardware concurrency at 32 MiB and above. Explicit worker counts remain unchanged. For 64 MiB, the host selected 16 CPU workers and completed far faster than the current CUDA path.

## Windows process and MPI timings

The Python benchmark measures wall time around each JSON worker process. It includes JSON parsing, process creation, MPI startup, distribution/aggregation, and shutdown. The table compares CPU serial, CPU parallel with two workers, two-rank MPI CPU, and two-rank MPI with one required CUDA rank.

| Workload | CPU serial | CPU parallel 2 | MPI CPU, 2 ranks | MPI CUDA, 2 ranks / 1 GPU |
|---|---:|---:|---:|---:|
| 8 × 4 KiB (32 KiB) | 11.44 ms | 11.95 ms | 71.84 ms | 157.55 ms |
| 32 × 8 KiB (256 KiB) | 28.88 ms | 30.61 ms | 84.09 ms | 177.50 ms |
| 256 × 2 KiB (512 KiB) | 52.63 ms | 61.33 ms | 116.87 ms | 208.88 ms |
| 40 × 16 KiB (640 KiB) | 77.56 ms | 70.52 ms | 122.08 ms | 212.72 ms |

The Java worker and direct MPI tests confirm that a CUDA-required rank returns MPI_CUDA, reports its active GPU rank, and matches CPU features, activity, and risk. However, the full process-level hybrid mode is slower than the CPU process baseline for all four measured profiles. MPI and CUDA setup costs exceed the work in these bounded batches. No distributed or hybrid speedup is claimed.

The JSON report contains all measured trial durations, standard deviations, native elapsed time, CUDA kernel time, throughput, speedup, and efficiency. MPI speedup/efficiency uses the one-rank MPI process time as its MPI baseline; it includes launcher overhead.

## Reproduction

Native C ABI benchmark:

~~~powershell
native\cuda\build\windows-cuda-mpi\Release\rg_native_benchmark.exe 5 4 > native\cuda\build\windows-cuda-mpi\native-benchmark.csv
~~~

Windows process/MPI benchmark (Python 3, Microsoft MPI, and the WindowsHybrid build required):

~~~powershell
$build = (Resolve-Path 'native\cuda\build\windows-cuda-mpi\Release').Path
$cuda = $env:CUDA_PATH
if ([string]::IsNullOrWhiteSpace($cuda)) {
    $cuda = (Get-ChildItem (Join-Path $env:ProgramFiles 'NVIDIA GPU Computing Toolkit\CUDA') -Directory |
        Sort-Object Name -Descending | Select-Object -First 1).FullName
}
$mpiLauncher = (Get-Command mpiexec.exe -ErrorAction Stop).Source
$mpiBin = Split-Path -Parent $mpiLauncher
$env:PATH = "$cuda\bin;$build;$mpiBin;$env:PATH"
python native\mpi\tests\benchmark_mpi.py --trials 3 --warmups 1 --profiles tiny small many-small medium --mpi-ranks 1 2 4 --gpu-ranks 1 --mpi-launcher $mpiLauncher --mpi-rank-flag=-n --mpi-worker (Join-Path $build 'rg_mpi_json_worker.exe') --cpu-worker (Join-Path $build 'rg_json_worker.exe') --timeout 120
~~~

Keep benchmark output as JSON. The build script and benchmark do not install software. The WSL OpenMPI build remains CPU-only.

## Interpretation limits

- These are measurements from one Windows laptop and one GPU, not a multi-node cluster.
- The 3-trial process benchmark has limited statistical power; raw samples and standard deviations are included for review.
- Process launch and MPI initialization dominate the small workloads. A future persistent worker or larger batch may change the result.
- The native feature calculation is not a calibrated malware detector. Risk scores are not verdicts, and benchmark data does not generate alerts.
- GPU visibility proves device availability, not useful acceleration. Report end-to-end measurements alongside kernel time.
