#ifndef RANSOMGUARD_CUDA_KERNELS_CUH
#define RANSOMGUARD_CUDA_KERNELS_CUH

#include "rg_cuda_api.h"

#include <cstdint>

namespace rg {

__global__ void entropy_histogram_kernel(
    const uint8_t *data,
    uint64_t total_bytes,
    const uint64_t *sample_offsets,
    const uint64_t *sample_sizes,
    const float *baseline_entropies,
    RgFileFeatures *out_features,
    uint32_t sample_count);

} // namespace rg

#endif
