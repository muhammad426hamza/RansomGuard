# Native engine handoff for Person 3

## Scope and ABI version

The native module is in native/cuda. The stable C-compatible header is native/cuda/include/rg_cuda_api.h. Its API version macros are 1.0. The C ABI exposes the CPU reference, automatic CPU/CUDA batch processing, behavioral risk scoring, default configurations, status strings, reason names, and a CUDA availability query.

The API accepts pointers to caller-owned buffers. The caller allocates RgFileSample inputs, RgFileFeatures outputs, and optional RgExecutionInfo. The library does not free or retain caller memory. For sample_count greater than zero, input and output pointers must be non-null, every non-empty sample must have a valid readable data range, and output storage must contain sample_count elements. The input and output ranges must not overlap. The caller may release or reuse buffers as soon as a function returns.

A native result is a feature analysis result, not a malware verdict. Entropy alone is not treated as ransomware.

## Batch data contract

RgFileSample contains:

- data: pointer to a binary byte buffer.
- byte_size: number of bytes readable from data.
- baseline_entropy: prior entropy in bits per byte, from 0 through 8, or RG_NO_BASELINE_ENTROPY.

An empty sample may have data == NULL. Its histogram is all zeroes, entropy is 0, and RG_FEATURE_EMPTY_SAMPLE is set. Invalid pointer/length combinations are rejected before processing. Sample sizes are variable. CUDA uses a 32-bit per-bin shared counter, so a single CUDA sample may be at most UINT32_MAX bytes; automatic mode falls back to CPU when a batch cannot be handled on the GPU.

RgFileFeatures returns file_size, 256 uint64_t byte-frequency counters, entropy, entropy_delta, and flags. Shannon entropy is:

    H = - sum over byte values b of p(b) * log2(p(b))

Here p(b) is the frequency of b divided by sample byte_size. Entropy is measured in bits per byte. For a present baseline, entropy_delta = entropy - baseline_entropy. A positive value means the sample became more uniform; it is only one signal for scoring.

The API does not allocate a buffer for results. RgFileFeatures is a large record because its histogram stores 256 counters. When Person 3 only needs aggregate metrics, compute the aggregate on the integration side and avoid copying feature records across the MPI network unless detailed histograms are needed.

## C ABI functions

The exact signatures are declared in rg_cuda_api.h:

    RgStatus rg_compute_entropy_batch(
        const RgFileSample *samples,
        uint32_t sample_count,
        RgFileFeatures *out_features,
        const RgComputeOptions *options,
        RgExecutionInfo *out_execution_info);

    RgStatus rg_compute_entropy_batch_cpu(
        const RgFileSample *samples,
        uint32_t sample_count,
        RgFileFeatures *out_features,
        uint32_t worker_count,
        RgExecutionInfo *out_execution_info);

    RgStatus rg_score_activity_window(
        const RgActivityMetrics *metrics,
        const RgRiskConfig *config,
        RgRiskResult *out_result);

Initialize options and risk thresholds using rg_default_compute_options and rg_default_risk_config. Passing a null options pointer to the automatic batch function selects defaults. Passing a null risk config selects the default scoring thresholds. The CPU worker_count value 1 means serial; zero means detected hardware concurrency.

Automatic batch processing uses CUDA when a runtime and device are available. Otherwise it runs the CPU reference. Set RG_COMPUTE_REQUIRE_CUDA if the caller must fail instead of using CPU. Set RG_COMPUTE_FORCE_CPU to skip CUDA. These flags cannot be combined. The default GPU input cap is 256 MiB; set max_batch_bytes to UINT64_MAX to remove this application-level cap. CUDA launch chunks default to 4096 samples, and the block size defaults to 256 threads per sample.

## Backend implementation

The CPU implementation builds the byte histogram and entropy independently for each sample. It uses a serial loop for one worker and a shared atomic work index to distribute samples across C++ worker threads for multiple workers. Each output element is written by one worker.

The CUDA implementation first packs the caller's separate sample buffers into one contiguous host buffer and creates arrays of offsets, sizes, and baselines. It uploads the packed bytes and metadata once per API call. Each CUDA block handles one sample: its threads stride over that sample's bytes and atomically increment a 256-bin histogram in shared memory. After synchronization, threads compute per-bin entropy terms and reduce them within the block. The kernel writes the histogram and feature values. The host copies the feature array back after the kernels finish and releases its temporary device buffers.

The kernel checks that offset and length stay within the packed buffer. The host validates inputs before allocation and checks CUDA allocation, copy, event, launch, and synchronization results. The automatic API falls back to CPU for configured GPU resource limits, allocation exhaustion, or unsupported sample sizes. Other CUDA execution errors are returned to the caller rather than hidden.

## Activity metrics and explainable score

The caller aggregates window activity into RgActivityMetrics:

- create_count, modify_count, delete_count, and inferred_rename_count are event counts for one analysis window.
- high_entropy_change_count is the number of changed samples that meet the caller's configured high-entropy rule.
- is_canary_modified is 0 or 1.
- mean_entropy and max_entropy summarize analyzed samples.
- mean_entropy_delta is the mean current-minus-baseline change.

The scorer normalizes five weighted contributions to 0 through 100. It uses modification count, create plus delete count, inferred rename count, positive mean entropy delta, and high-entropy change count. Counts and entropy change saturate at their configured thresholds. A canary event raises the score to at least canary_score, which must be at least the Critical threshold. Result reason_flags identifies every nonzero indicator; the result also returns per-indicator points and any canary floor points.

Default thresholds are starter assumptions only: modifications 100, create plus delete 40, inferred renames 20, high-entropy changes 5, positive mean entropy change 1.5 bits per byte; weights 25, 20, 10, 25, and 20; severity boundaries 25, 50, and 80. Calibrate them with labeled benign and harmless synthetic data. Do not interpret max_entropy by itself as malicious behavior.

## Example integration pattern

Include the public header and allocate all output records in the worker process. One call can analyze a complete local task batch; the MPI program can then distribute summaries or results according to its own protocol.

    RgComputeOptions options{};
    rg_default_compute_options(&options);
    RgExecutionInfo execution{};
    std::vector<RgFileFeatures> features(samples.size());
    RgStatus status = rg_compute_entropy_batch(
        samples.data(),
        static_cast<uint32_t>(samples.size()),
        features.data(),
        &options,
        &execution);
    if (status != RG_STATUS_OK) {
        // Report rg_status_string(status) to the worker error path.
    }

The OpenMPI worker documented above links the same `rg_cuda` library and uses CPU ranks. The Windows MS-MPI variant also accepts `--gpu-ranks N`: those ranks call the required-CUDA C API on their disjoint samples, while other ranks use the CPU reference. Rank 0 aggregates the same feature rows and activity counts and calls `rg_score_activity_window` once. It returns `execution.backend=MPI_CUDA` only when CUDA execution is confirmed, includes per-rank work counts, and emits an experimental risk signal. Neither worker transmits file paths or accesses files. The previous synthetic MPI worker remains separate and returns `SIMULATED`.

The MPI request is bounded to 1 MiB, 500 events, 16 KiB per sample, and 8 MiB cumulative decoded sample bytes. The endpoint agent currently does not send `baselineEntropy` by default, so entropy-change indicators generally remain unavailable.

On Linux, after building the library, a local worker can link with:

    mpicxx worker.cpp -I native/cuda/include -L native/cuda/build -lrg_cuda -Wl,-rpath,'$ORIGIN/../lib'

Update the library path for the final deployment layout. On Windows, link rg_cuda.dll and the import library produced by the selected compiler, and keep the DLL discoverable beside the worker executable or on PATH.

## Performance reporting

The API reports elapsed_ms for the full function and kernel_ms for CUDA kernels only. Record serial CPU, multithreaded CPU, CUDA kernel, and full CUDA pipeline times separately. The Windows native API and MPI_CUDA process results are recorded in `docs/native-analysis-benchmarks.md`; the hybrid process includes launcher startup and was slower than CPU serial for all measured profiles.

    speedup = serial elapsed time / parallel elapsed time
    efficiency = speedup / processing units

For CPU, processing units is the number of worker threads. For CUDA, this implementation reports the runtime's multiprocessor count multiplied by maximum resident hardware threads per multiprocessor. State this definition with results. Use warm-up and repeated trials, include transfers in pipeline timing, and do not invent results.

## Status and next integration step

The CPU/scoring source, CUDA kernel, shared header, CMake configuration, CLI, JSON worker, and Java process boundary are present. Windows CUDA 13.5 and Microsoft MPI builds pass; CUDA API tests verify device availability and CPU/GPU feature parity, and the controlled hybrid test verifies one CUDA rank against CPU results. Java's Windows adapter completed an MS-MPI/CUDA sample request. The live endpoint → TCP/SQLite → Java worker → two-rank/one-GPU-rank flow also completed, persisted an MPI_CUDA result, and returned it through the result-only API. OpenMPI remains a CPU-only WSL build. The synthetic MPI worker remains separately labelled. Risk thresholds remain starter classroom assumptions, and no risk score is a ransomware verdict.
