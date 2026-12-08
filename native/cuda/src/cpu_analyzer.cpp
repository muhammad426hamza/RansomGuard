#include "rg_internal.hpp"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstddef>
#include <limits>
#include <new>
#include <thread>
#include <vector>

#ifndef RG_WITH_CUDA
#define RG_WITH_CUDA 0
#endif

namespace {

using Clock = std::chrono::steady_clock;

uint32_t default_worker_count(uint32_t sample_count, uint64_t input_bytes) noexcept {
    if (sample_count == 0) {
        return 0;
    }
    // Thread startup cost dominates tiny batches; keep them serial. Cap ordinary
    // batches at four workers, using all available cores only for large batches.
    if (input_bytes < UINT64_C(256) * UINT64_C(1024)) {
        return 1;
    }

    const uint32_t detected = std::thread::hardware_concurrency();
    uint32_t available = detected == 0 ? 1U : detected;
    if (input_bytes < UINT64_C(32) * UINT64_C(1024) * UINT64_C(1024)) {
        available = std::min(available, 4U);
    }
    return std::max(1U, std::min(sample_count, available));
}

void analyze_one(const RgFileSample &sample, RgFileFeatures *out) noexcept {
    RgFileFeatures result{};
    result.file_size = sample.byte_size;

    for (uint64_t i = 0; i < sample.byte_size; ++i) {
        ++result.byte_frequency[sample.data[static_cast<size_t>(i)]];
    }

    if (sample.byte_size != 0) {
        double entropy = 0.0;
        const double denominator = static_cast<double>(sample.byte_size);
        for (uint32_t bin = 0; bin < 256; ++bin) {
            const uint64_t count = result.byte_frequency[bin];
            if (count == 0) {
                continue;
            }
            const double probability = static_cast<double>(count) / denominator;
            entropy -= probability * std::log2(probability);
        }
        result.entropy = static_cast<float>(entropy);
    } else {
        result.flags |= RG_FEATURE_EMPTY_SAMPLE;
    }

    if (sample.baseline_entropy >= 0.0f) {
        result.flags |= RG_FEATURE_BASELINE_PRESENT;
        result.entropy_delta = result.entropy - sample.baseline_entropy;
    }

    *out = result;
}

} // namespace

namespace rg {

RgStatus validate_samples(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    uint64_t *out_input_bytes) noexcept {
    if (sample_count != 0 && (samples == nullptr || out_features == nullptr)) {
        return RG_ERROR_INVALID_ARGUMENT;
    }

    uint64_t total = 0;
    for (uint32_t i = 0; i < sample_count; ++i) {
        const RgFileSample &sample = samples[i];
        if (sample.byte_size != 0 && sample.data == nullptr) {
            return RG_ERROR_INVALID_ARGUMENT;
        }
        if (sample.byte_size > static_cast<uint64_t>(std::numeric_limits<size_t>::max())) {
            return RG_ERROR_RESOURCE_LIMIT;
        }
        if (sample.byte_size > std::numeric_limits<uint64_t>::max() - total) {
            return RG_ERROR_RESOURCE_LIMIT;
        }
        if (!std::isfinite(sample.baseline_entropy) ||
            (sample.baseline_entropy != RG_NO_BASELINE_ENTROPY &&
             (sample.baseline_entropy < 0.0f || sample.baseline_entropy > 8.0f))) {
            return RG_ERROR_INVALID_ARGUMENT;
        }
        total += sample.byte_size;
    }

    if (out_input_bytes != nullptr) {
        *out_input_bytes = total;
    }
    return RG_STATUS_OK;
}

void set_execution_info(
    RgExecutionInfo *out_info,
    RgExecutionBackend backend,
    uint32_t worker_count,
    uint64_t processing_units,
    uint32_t sample_count,
    uint64_t input_bytes,
    double elapsed_ms,
    double kernel_ms) noexcept {
    if (out_info == nullptr) {
        return;
    }
    RgExecutionInfo info{};
    info.struct_size = static_cast<uint32_t>(sizeof(RgExecutionInfo));
    info.backend = static_cast<uint32_t>(backend);
    info.worker_count = worker_count;
    info.sample_count = sample_count;
    info.input_bytes = input_bytes;
    info.processing_units = processing_units;
    info.elapsed_ms = elapsed_ms;
    info.kernel_ms = kernel_ms;
    *out_info = info;
}

RgStatus compute_cpu_impl(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    uint32_t worker_count,
    RgExecutionInfo *out_info) noexcept {
    uint64_t input_bytes = 0;
    const RgStatus validation = validate_samples(samples, sample_count, out_features, &input_bytes);
    if (validation != RG_STATUS_OK) {
        return validation;
    }

    const Clock::time_point start = Clock::now();
    if (sample_count == 0) {
        set_execution_info(out_info, RG_BACKEND_CPU_SERIAL, 0, 0, 0, 0, 0.0, 0.0);
        return RG_STATUS_OK;
    }

    uint32_t workers = worker_count == 0
            ? default_worker_count(sample_count, input_bytes)
            : worker_count;
    workers = std::max(1U, std::min(workers, sample_count));

    if (workers == 1) {
        for (uint32_t i = 0; i < sample_count; ++i) {
            analyze_one(samples[i], &out_features[i]);
        }
    } else {
        std::atomic<uint32_t> next_sample{0};
        std::vector<std::thread> threads;
        try {
            threads.reserve(workers);
            for (uint32_t worker = 0; worker < workers; ++worker) {
                threads.emplace_back([&]() {
                    for (;;) {
                        const uint32_t index = next_sample.fetch_add(1, std::memory_order_relaxed);
                        if (index >= sample_count) {
                            break;
                        }
                        analyze_one(samples[index], &out_features[index]);
                    }
                });
            }
        } catch (const std::bad_alloc &) {
            for (std::thread &thread : threads) {
                if (thread.joinable()) {
                    thread.join();
                }
            }
            return RG_ERROR_OUT_OF_MEMORY;
        } catch (...) {
            for (std::thread &thread : threads) {
                if (thread.joinable()) {
                    thread.join();
                }
            }
            return RG_ERROR_INTERNAL;
        }
        for (std::thread &thread : threads) {
            thread.join();
        }
    }

    const double elapsed_ms =
        std::chrono::duration<double, std::milli>(Clock::now() - start).count();
    set_execution_info(
        out_info,
        workers == 1 ? RG_BACKEND_CPU_SERIAL : RG_BACKEND_CPU_PARALLEL,
        workers,
        workers,
        sample_count,
        input_bytes,
        elapsed_ms,
        0.0);
    return RG_STATUS_OK;
}

#if !RG_WITH_CUDA
bool cuda_backend_available() noexcept {
    return false;
}
#endif

} // namespace rg

extern "C" {

RgStatus rg_default_compute_options(RgComputeOptions *out_options) {
    if (out_options == nullptr) {
        return RG_ERROR_INVALID_ARGUMENT;
    }
    RgComputeOptions options{};
    options.struct_size = static_cast<uint32_t>(sizeof(RgComputeOptions));
    options.max_batch_bytes = UINT64_C(256) * UINT64_C(1024) * UINT64_C(1024);
    options.max_samples_per_launch = 4096;
    options.cuda_threads_per_sample = 256;
    options.cpu_worker_count = 0;
    *out_options = options;
    return RG_STATUS_OK;
}

RgStatus rg_compute_entropy_batch_cpu(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    uint32_t worker_count,
    RgExecutionInfo *out_execution_info) {
    return rg::compute_cpu_impl(
        samples, sample_count, out_features, worker_count, out_execution_info);
}

RgStatus rg_compute_entropy_batch(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    const RgComputeOptions *options,
    RgExecutionInfo *out_execution_info) {
    uint64_t input_bytes = 0;
    const RgStatus validation =
        rg::validate_samples(samples, sample_count, out_features, &input_bytes);
    if (validation != RG_STATUS_OK) {
        return validation;
    }

    RgComputeOptions effective{};
    if (options == nullptr) {
        rg_default_compute_options(&effective);
    } else {
        if (options->struct_size < sizeof(RgComputeOptions)) {
            return RG_ERROR_INVALID_OPTIONS;
        }
        effective = *options;
    }

    const uint32_t known_flags = RG_COMPUTE_FORCE_CPU | RG_COMPUTE_REQUIRE_CUDA;
    if ((effective.flags & ~known_flags) != 0 ||
        (effective.flags & known_flags) == known_flags ||
        (effective.cuda_threads_per_sample != 0 &&
         (effective.cuda_threads_per_sample < 32 ||
          effective.cuda_threads_per_sample > 1024 ||
          (effective.cuda_threads_per_sample &
           (effective.cuda_threads_per_sample - 1)) != 0))) {
        return RG_ERROR_INVALID_OPTIONS;
    }

    if (sample_count == 0) {
        rg::set_execution_info(
            out_execution_info, RG_BACKEND_CPU_SERIAL, 0, 0, 0, 0, 0.0, 0.0);
        return RG_STATUS_OK;
    }

    if ((effective.flags & RG_COMPUTE_FORCE_CPU) != 0) {
        return rg::compute_cpu_impl(
            samples,
            sample_count,
            out_features,
            effective.cpu_worker_count,
            out_execution_info);
    }

    if (rg::cuda_backend_available()) {
#if RG_WITH_CUDA
        const RgStatus cuda_status = rg::compute_cuda_impl(
            samples, sample_count, out_features, &effective, out_execution_info);
        if (cuda_status == RG_STATUS_OK) {
            return cuda_status;
        }
        if ((effective.flags & RG_COMPUTE_REQUIRE_CUDA) != 0 ||
            (cuda_status != RG_ERROR_RESOURCE_LIMIT &&
             cuda_status != RG_ERROR_OUT_OF_MEMORY &&
             cuda_status != RG_ERROR_UNSUPPORTED)) {
            return cuda_status;
        }
#else
        (void)input_bytes;
#endif
    } else if ((effective.flags & RG_COMPUTE_REQUIRE_CUDA) != 0) {
        rg::set_execution_info(
            out_execution_info,
            RG_BACKEND_UNAVAILABLE,
            0,
            0,
            sample_count,
            input_bytes,
            0.0,
            0.0);
        return RG_ERROR_CUDA_UNAVAILABLE;
    }

    return rg::compute_cpu_impl(
        samples,
        sample_count,
        out_features,
        effective.cpu_worker_count,
        out_execution_info);
}

uint32_t rg_cuda_is_available(void) {
    return rg::cuda_backend_available() ? 1U : 0U;
}

const char *rg_status_string(RgStatus status) {
    switch (status) {
        case RG_STATUS_OK: return "success";
        case RG_ERROR_INVALID_ARGUMENT: return "invalid argument";
        case RG_ERROR_INVALID_OPTIONS: return "invalid compute options";
        case RG_ERROR_OUT_OF_MEMORY: return "host or device memory allocation failed";
        case RG_ERROR_CUDA_UNAVAILABLE: return "CUDA runtime or device unavailable";
        case RG_ERROR_CUDA: return "CUDA operation failed";
        case RG_ERROR_RESOURCE_LIMIT: return "configured or platform resource limit exceeded";
        case RG_ERROR_UNSUPPORTED: return "requested operation is unsupported";
        case RG_ERROR_INTERNAL: return "internal native error";
        default: return "unknown status";
    }
}

} // extern "C"
