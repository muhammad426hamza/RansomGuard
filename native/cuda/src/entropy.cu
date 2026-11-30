#include "cuda_kernels.cuh"
#include "rg_internal.hpp"

#include <cuda_runtime.h>

#include <algorithm>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <limits>
#include <new>
#include <stdexcept>
#include <vector>

namespace rg {

__global__ void entropy_histogram_kernel(
    const uint8_t *data,
    uint64_t total_bytes,
    const uint64_t *sample_offsets,
    const uint64_t *sample_sizes,
    const float *baseline_entropies,
    RgFileFeatures *out_features,
    uint32_t sample_count) {
    const uint32_t sample_index = blockIdx.x;
    if (sample_index >= sample_count) {
        return;
    }

    const uint32_t thread_index = threadIdx.x;
    const uint64_t offset = sample_offsets[sample_index];
    const uint64_t length = sample_sizes[sample_index];

    __shared__ uint32_t histogram[256];
    __shared__ double entropy_reduction[1024];

    for (uint32_t bin = thread_index; bin < 256; bin += blockDim.x) {
        histogram[bin] = 0;
    }
    __syncthreads();

    const bool valid_range = offset <= total_bytes && length <= total_bytes - offset;
    if (valid_range && length != 0) {
        for (uint64_t position = thread_index; position < length; position += blockDim.x) {
            const uint8_t value = data[offset + position];
            atomicAdd(&histogram[value], 1U);
        }
    }
    __syncthreads();

    double local_entropy = 0.0;
    for (uint32_t bin = thread_index; bin < 256; bin += blockDim.x) {
        const uint32_t count = histogram[bin];
        out_features[sample_index].byte_frequency[bin] = static_cast<uint64_t>(count);
        if (count != 0 && length != 0) {
            const double probability = static_cast<double>(count) / static_cast<double>(length);
            local_entropy -= probability * log2(probability);
        }
    }
    entropy_reduction[thread_index] = local_entropy;
    __syncthreads();

    for (uint32_t stride = blockDim.x / 2; stride != 0; stride >>= 1) {
        if (thread_index < stride) {
            entropy_reduction[thread_index] += entropy_reduction[thread_index + stride];
        }
        __syncthreads();
    }

    if (thread_index == 0) {
        RgFileFeatures &feature = out_features[sample_index];
        const float baseline = baseline_entropies[sample_index];
        feature.file_size = length;
        feature.entropy = static_cast<float>(entropy_reduction[0]);
        feature.entropy_delta = 0.0f;
        feature.flags = 0;
        feature.reserved = 0;

        if (length == 0) {
            feature.flags |= RG_FEATURE_EMPTY_SAMPLE;
        }
        if (baseline >= 0.0f) {
            feature.flags |= RG_FEATURE_BASELINE_PRESENT;
            feature.entropy_delta = feature.entropy - baseline;
        }
        if (!valid_range) {
            feature.flags |= RG_FEATURE_INVALID_SAMPLE;
        }
    }
}

namespace {

using Clock = std::chrono::steady_clock;

class DeviceMemory {
public:
    DeviceMemory() = default;
    DeviceMemory(const DeviceMemory &) = delete;
    DeviceMemory &operator=(const DeviceMemory &) = delete;

    ~DeviceMemory() {
        if (pointer_ != nullptr) {
            cudaFree(pointer_);
        }
    }

    template <typename T>
    cudaError_t allocate(size_t count) {
        if (count == 0) {
            pointer_ = nullptr;
            return cudaSuccess;
        }
        if (count > std::numeric_limits<size_t>::max() / sizeof(T)) {
            return cudaErrorMemoryAllocation;
        }
        return cudaMalloc(&pointer_, count * sizeof(T));
    }

    template <typename T>
    T *as() const {
        return static_cast<T *>(pointer_);
    }

private:
    void *pointer_ = nullptr;
};

class EventPair {
public:
    EventPair() = default;
    EventPair(const EventPair &) = delete;
    EventPair &operator=(const EventPair &) = delete;

    ~EventPair() {
        if (start_ != nullptr) {
            cudaEventDestroy(start_);
        }
        if (stop_ != nullptr) {
            cudaEventDestroy(stop_);
        }
    }

    cudaError_t create() {
        cudaError_t status = cudaEventCreate(&start_);
        if (status != cudaSuccess) {
            return status;
        }
        return cudaEventCreate(&stop_);
    }

    cudaError_t begin() {
        return cudaEventRecord(start_, nullptr);
    }

    cudaError_t finish(double *elapsed_ms) {
        cudaError_t status = cudaEventRecord(stop_, nullptr);
        if (status != cudaSuccess) {
            return status;
        }
        status = cudaEventSynchronize(stop_);
        if (status != cudaSuccess) {
            return status;
        }
        float elapsed = 0.0f;
        status = cudaEventElapsedTime(&elapsed, start_, stop_);
        if (status == cudaSuccess) {
            *elapsed_ms = static_cast<double>(elapsed);
        }
        return status;
    }

private:
    cudaEvent_t start_ = nullptr;
    cudaEvent_t stop_ = nullptr;
};

RgStatus cuda_failure(cudaError_t error) noexcept {
    return error == cudaErrorMemoryAllocation ? RG_ERROR_OUT_OF_MEMORY : RG_ERROR_CUDA;
}

} // namespace

bool cuda_backend_available() noexcept {
    int device_count = 0;
    const cudaError_t status = cudaGetDeviceCount(&device_count);
    if (status != cudaSuccess) {
        (void)cudaGetLastError();
        return false;
    }
    return device_count > 0;
}

RgStatus compute_cuda_impl(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    const RgComputeOptions *options,
    RgExecutionInfo *out_info) noexcept {
    uint64_t total_bytes = 0;
    const RgStatus validation =
        validate_samples(samples, sample_count, out_features, &total_bytes);
    if (validation != RG_STATUS_OK) {
        return validation;
    }
    if (sample_count == 0) {
        set_execution_info(out_info, RG_BACKEND_CUDA, 0, 0, 0, 0, 0.0, 0.0);
        return RG_STATUS_OK;
    }
    if (options == nullptr) {
        return RG_ERROR_INVALID_OPTIONS;
    }

    const uint64_t byte_limit = options->max_batch_bytes == 0
        ? UINT64_C(256) * UINT64_C(1024) * UINT64_C(1024)
        : options->max_batch_bytes;
    if (total_bytes > byte_limit) {
        return RG_ERROR_RESOURCE_LIMIT;
    }
    for (uint32_t i = 0; i < sample_count; ++i) {
        if (samples[i].byte_size > UINT32_MAX) {
            return RG_ERROR_UNSUPPORTED;
        }
    }

    const uint32_t block_threads =
        options->cuda_threads_per_sample == 0 ? 256U : options->cuda_threads_per_sample;
    const uint32_t requested_chunk =
        options->max_samples_per_launch == 0 ? 4096U : options->max_samples_per_launch;

    const Clock::time_point start = Clock::now();
    try {
        std::vector<uint8_t> packed;
        std::vector<uint64_t> offsets(sample_count);
        std::vector<uint64_t> sizes(sample_count);
        std::vector<float> baselines(sample_count);
        std::vector<RgFileFeatures> computed(sample_count);

        if (total_bytes > static_cast<uint64_t>(packed.max_size())) {
            return RG_ERROR_RESOURCE_LIMIT;
        }
        packed.resize(static_cast<size_t>(total_bytes));

        uint64_t cursor = 0;
        for (uint32_t i = 0; i < sample_count; ++i) {
            offsets[i] = cursor;
            sizes[i] = samples[i].byte_size;
            baselines[i] = samples[i].baseline_entropy;
            if (samples[i].byte_size != 0) {
                std::memcpy(
                    packed.data() + static_cast<size_t>(cursor),
                    samples[i].data,
                    static_cast<size_t>(samples[i].byte_size));
                cursor += samples[i].byte_size;
            }
        }

        int device_index = 0;
        cudaError_t cuda_status = cudaGetDevice(&device_index);
        if (cuda_status != cudaSuccess) {
            return cuda_failure(cuda_status);
        }
        cudaDeviceProp device_properties{};
        cuda_status = cudaGetDeviceProperties(&device_properties, device_index);
        if (cuda_status != cudaSuccess) {
            return cuda_failure(cuda_status);
        }
        if (block_threads > static_cast<uint32_t>(device_properties.maxThreadsPerBlock) ||
            device_properties.maxGridSize[0] <= 0) {
            return RG_ERROR_UNSUPPORTED;
        }

        const uint32_t grid_limit = static_cast<uint32_t>(device_properties.maxGridSize[0]);
        const uint32_t samples_per_launch = std::max(1U, std::min(requested_chunk, grid_limit));

        DeviceMemory device_data;
        DeviceMemory device_offsets;
        DeviceMemory device_sizes;
        DeviceMemory device_baselines;
        DeviceMemory device_features;

        if (total_bytes != 0) {
            cuda_status = device_data.allocate<uint8_t>(packed.size());
            if (cuda_status != cudaSuccess) {
                return cuda_failure(cuda_status);
            }
            cuda_status = cudaMemcpy(
                device_data.as<uint8_t>(),
                packed.data(),
                packed.size(),
                cudaMemcpyHostToDevice);
            if (cuda_status != cudaSuccess) {
                return cuda_failure(cuda_status);
            }
        }

        cuda_status = device_offsets.allocate<uint64_t>(sample_count);
        if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);
        cuda_status = device_sizes.allocate<uint64_t>(sample_count);
        if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);
        cuda_status = device_baselines.allocate<float>(sample_count);
        if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);
        cuda_status = device_features.allocate<RgFileFeatures>(sample_count);
        if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);

        cuda_status = cudaMemcpy(
            device_offsets.as<uint64_t>(),
            offsets.data(),
            offsets.size() * sizeof(uint64_t),
            cudaMemcpyHostToDevice);
        if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);
        cuda_status = cudaMemcpy(
            device_sizes.as<uint64_t>(),
            sizes.data(),
            sizes.size() * sizeof(uint64_t),
            cudaMemcpyHostToDevice);
        if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);
        cuda_status = cudaMemcpy(
            device_baselines.as<float>(),
            baselines.data(),
            baselines.size() * sizeof(float),
            cudaMemcpyHostToDevice);
        if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);

        EventPair events;
        cuda_status = events.create();
        if (cuda_status != cudaSuccess) {
            return cuda_failure(cuda_status);
        }

        double kernel_ms = 0.0;
        for (uint32_t first = 0; first < sample_count;) {
            const uint32_t remaining = sample_count - first;
            const uint32_t chunk_count = std::min(samples_per_launch, remaining);

            cuda_status = events.begin();
            if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);

            entropy_histogram_kernel<<<chunk_count, block_threads>>>(
                device_data.as<uint8_t>(),
                total_bytes,
                device_offsets.as<uint64_t>() + first,
                device_sizes.as<uint64_t>() + first,
                device_baselines.as<float>() + first,
                device_features.as<RgFileFeatures>() + first,
                chunk_count);
            cuda_status = cudaGetLastError();
            if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);

            double chunk_ms = 0.0;
            cuda_status = events.finish(&chunk_ms);
            if (cuda_status != cudaSuccess) return cuda_failure(cuda_status);
            kernel_ms += chunk_ms;
            first += chunk_count;
        }

        cuda_status = cudaMemcpy(
            computed.data(),
            device_features.as<RgFileFeatures>(),
            computed.size() * sizeof(RgFileFeatures),
            cudaMemcpyDeviceToHost);
        if (cuda_status != cudaSuccess) {
            return cuda_failure(cuda_status);
        }
        for (uint32_t i = 0; i < sample_count; ++i) {
            if ((computed[i].flags & RG_FEATURE_INVALID_SAMPLE) != 0) {
                return RG_ERROR_INTERNAL;
            }
        }
        std::copy(computed.begin(), computed.end(), out_features);

        const double elapsed_ms =
            std::chrono::duration<double, std::milli>(Clock::now() - start).count();
        const uint64_t processing_units =
            static_cast<uint64_t>(device_properties.multiProcessorCount) *
            static_cast<uint64_t>(device_properties.maxThreadsPerMultiProcessor);
        set_execution_info(
            out_info,
            RG_BACKEND_CUDA,
            0,
            processing_units,
            sample_count,
            total_bytes,
            elapsed_ms,
            kernel_ms);
        return RG_STATUS_OK;
    } catch (const std::bad_alloc &) {
        return RG_ERROR_OUT_OF_MEMORY;
    } catch (const std::length_error &) {
        return RG_ERROR_RESOURCE_LIMIT;
    } catch (...) {
        return RG_ERROR_INTERNAL;
    }
}

} // namespace rg
