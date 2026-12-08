#include "rg_cuda_api.h"

#include <array>
#include <cmath>
#include <cstdint>
#include <iostream>
#include <limits>
#include <string>
#include <vector>

namespace {

int failures = 0;

void check(bool condition, const std::string &message) {
    if (!condition) {
        std::cerr << "FAIL: " << message << '\n';
        ++failures;
    }
}

bool features_match(const RgFileFeatures &left, const RgFileFeatures &right) {
    if (left.file_size != right.file_size || left.flags != right.flags) return false;
    if (std::fabs(left.entropy - right.entropy) > 1.0e-5f ||
        std::fabs(left.entropy_delta - right.entropy_delta) > 1.0e-5f) return false;
    for (std::size_t index = 0; index < 256; ++index) {
        if (left.byte_frequency[index] != right.byte_frequency[index]) return false;
    }
    return true;
}

void test_cpu_reference_and_validation() {
    const std::array<std::uint8_t, 1> constant = {0x42};
    std::array<std::uint8_t, 256> all_values{};
    for (std::size_t index = 0; index < all_values.size(); ++index) {
        all_values[index] = static_cast<std::uint8_t>(index);
    }
    std::vector<std::uint8_t> patterned(8193);
    for (std::size_t index = 0; index < patterned.size(); ++index) {
        patterned[index] = static_cast<std::uint8_t>((index * 73U + 19U) & 0xffU);
    }

    const std::array<RgFileSample, 4> samples = {{
        {nullptr, 0, RG_NO_BASELINE_ENTROPY},
        {constant.data(), constant.size(), 0.0f},
        {all_values.data(), all_values.size(), RG_NO_BASELINE_ENTROPY},
        {patterned.data(), patterned.size(), 2.0f}
    }};
    std::array<RgFileFeatures, samples.size()> serial{};
    std::array<RgFileFeatures, samples.size()> parallel{};
    RgExecutionInfo serial_info{};
    RgExecutionInfo parallel_info{};
    check(rg_compute_entropy_batch_cpu(samples.data(), static_cast<std::uint32_t>(samples.size()),
                                       serial.data(), 1, &serial_info) == RG_STATUS_OK,
          "serial CPU API accepts a mixed deterministic batch");
    check(rg_compute_entropy_batch_cpu(samples.data(), static_cast<std::uint32_t>(samples.size()),
                                       parallel.data(), 3, &parallel_info) == RG_STATUS_OK,
          "parallel CPU API accepts a mixed deterministic batch");
    for (std::size_t index = 0; index < samples.size(); ++index) {
        check(features_match(serial[index], parallel[index]),
              "serial and parallel CPU results agree for sample " + std::to_string(index));
    }
    check(serial[0].entropy == 0.0f && (serial[0].flags & RG_FEATURE_EMPTY_SAMPLE) != 0,
          "empty input is reported as a zero-entropy empty sample");
    check(std::fabs(serial[2].entropy - 8.0f) < 1.0e-5f,
          "uniform byte values have eight bits per byte of entropy");
    check((serial[3].flags & RG_FEATURE_BASELINE_PRESENT) != 0,
          "provided baseline is represented in output flags");

    std::array<RgFileFeatures, samples.size()> automatic{};
    RgExecutionInfo automatic_info{};
    check(rg_compute_entropy_batch_cpu(samples.data(), static_cast<std::uint32_t>(samples.size()),
                                       automatic.data(), 0, &automatic_info) == RG_STATUS_OK,
          "automatic CPU worker selection accepts a small batch");
    check(automatic_info.worker_count == 1,
          "small automatic CPU batches avoid thread startup overhead");

    RgFileSample invalid{nullptr, 1, RG_NO_BASELINE_ENTROPY};
    RgFileFeatures invalid_output{};
    check(rg_compute_entropy_batch_cpu(&invalid, 1, &invalid_output, 1, nullptr)
                  == RG_ERROR_INVALID_ARGUMENT,
          "non-empty sample with null storage is rejected");

    RgExecutionInfo empty_info{};
    check(rg_compute_entropy_batch_cpu(nullptr, 0, nullptr, 1, &empty_info) == RG_STATUS_OK,
          "empty batch is accepted without caller buffers");
    check(empty_info.sample_count == 0 && empty_info.input_bytes == 0,
          "empty batch execution metadata is initialized");
}

void test_dispatch_and_optional_device_parity() {
    std::array<std::uint8_t, 4096> sample_bytes{};
    for (std::size_t index = 0; index < sample_bytes.size(); ++index) {
        sample_bytes[index] = static_cast<std::uint8_t>((index * 131U + index / 7U) & 0xffU);
    }
    const std::array<std::uint8_t, 1> low_entropy = {0x41};
    std::array<std::uint8_t, 256> high_entropy{};
    for (std::size_t index = 0; index < high_entropy.size(); ++index) {
        high_entropy[index] = static_cast<std::uint8_t>(index);
    }
    const std::array<RgFileSample, 5> samples = {{
        {nullptr, 0, RG_NO_BASELINE_ENTROPY},
        {low_entropy.data(), low_entropy.size(), 0.0f},
        {high_entropy.data(), high_entropy.size(), RG_NO_BASELINE_ENTROPY},
        {sample_bytes.data(), sample_bytes.size(), 2.25f},
        {sample_bytes.data(), sample_bytes.size(), 2.25f}
    }};
    std::array<RgFileFeatures, samples.size()> cpu_features{};
    RgExecutionInfo cpu_info{};
    check(rg_compute_entropy_batch_cpu(samples.data(), static_cast<std::uint32_t>(samples.size()),
                                       cpu_features.data(), 1, &cpu_info) == RG_STATUS_OK,
          "CPU reference computed for backend comparison");

    RgComputeOptions options{};
    check(rg_default_compute_options(&options) == RG_STATUS_OK, "default compute options are available");
    options.flags = RG_COMPUTE_FORCE_CPU;
    std::array<RgFileFeatures, samples.size()> dispatched_features{};
    RgExecutionInfo dispatched_info{};
    check(rg_compute_entropy_batch(samples.data(), static_cast<std::uint32_t>(samples.size()),
                                  dispatched_features.data(), &options, &dispatched_info)
                  == RG_STATUS_OK,
          "forced CPU dispatch succeeds");
    check(dispatched_info.backend == RG_BACKEND_CPU_SERIAL,
          "forced CPU dispatch reports the CPU backend");
    for (std::size_t index = 0; index < samples.size(); ++index) {
        check(features_match(cpu_features[index], dispatched_features[index]),
              "forced CPU agrees with CPU reference for sample " + std::to_string(index));
    }

    options.flags = RG_COMPUTE_REQUIRE_CUDA;
    std::array<RgFileFeatures, samples.size()> cuda_features{};
    RgExecutionInfo cuda_info{};
    const RgStatus cuda_status = rg_compute_entropy_batch(
            samples.data(), static_cast<std::uint32_t>(samples.size()),
            cuda_features.data(), &options, &cuda_info);
    if (rg_cuda_is_available() != 0) {
        check(cuda_status == RG_STATUS_OK, "required CUDA execution succeeds on an available device");
        check(cuda_info.backend == RG_BACKEND_CUDA, "required CUDA execution reports CUDA");
        for (std::size_t index = 0; index < samples.size(); ++index) {
            check(features_match(cpu_features[index], cuda_features[index]),
                  "CUDA parity across empty, low/high-entropy, unequal, and repeated samples at index "
                          + std::to_string(index));
        }
    } else {
        check(cuda_status == RG_ERROR_CUDA_UNAVAILABLE,
              "required CUDA fails explicitly when the runtime has no visible device");
        std::cout << "CUDA device unavailable; hardware parity check skipped.\n";
    }

    options.flags = RG_COMPUTE_FORCE_CPU | RG_COMPUTE_REQUIRE_CUDA;
    check(rg_compute_entropy_batch(samples.data(), static_cast<std::uint32_t>(samples.size()),
                                   dispatched_features.data(), &options, nullptr)
                  == RG_ERROR_INVALID_OPTIONS,
          "conflicting CPU and CUDA requirements are rejected");
}

} // namespace

int main() {
    test_cpu_reference_and_validation();
    test_dispatch_and_optional_device_parity();
    if (failures != 0) {
        std::cerr << failures << " native API assertion(s) failed.\n";
        return 1;
    }
    std::cout << "Native API tests passed. CUDA device visible: "
              << (rg_cuda_is_available() != 0 ? "yes" : "no") << '\n';
    return 0;
}
