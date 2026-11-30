#ifndef RANSOMGUARD_RG_INTERNAL_HPP
#define RANSOMGUARD_RG_INTERNAL_HPP

#include "rg_cuda_api.h"

#include <cstdint>

namespace rg {

RgStatus validate_samples(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    uint64_t *out_input_bytes) noexcept;

void set_execution_info(
    RgExecutionInfo *out_info,
    RgExecutionBackend backend,
    uint32_t worker_count,
    uint64_t processing_units,
    uint32_t sample_count,
    uint64_t input_bytes,
    double elapsed_ms,
    double kernel_ms) noexcept;

RgStatus compute_cpu_impl(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    uint32_t worker_count,
    RgExecutionInfo *out_info) noexcept;

bool cuda_backend_available() noexcept;

#if RG_WITH_CUDA
RgStatus compute_cuda_impl(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    const RgComputeOptions *options,
    RgExecutionInfo *out_info) noexcept;
#endif

} // namespace rg

#endif
