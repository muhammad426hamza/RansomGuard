#include "rg_cuda_api.h"

#include <array>
#include <cstdint>
#include <iomanip>
#include <iostream>
#include <vector>

namespace {

const char *backend_name(uint32_t backend) {
    switch (backend) {
        case RG_BACKEND_CPU_SERIAL: return "serial CPU";
        case RG_BACKEND_CPU_PARALLEL: return "parallel CPU";
        case RG_BACKEND_CUDA: return "CUDA GPU";
        case RG_BACKEND_UNAVAILABLE: return "unavailable";
        default: return "unknown";
    }
}

const char *severity_name(uint32_t severity) {
    switch (severity) {
        case RG_SEVERITY_LOW: return "Low";
        case RG_SEVERITY_MEDIUM: return "Medium";
        case RG_SEVERITY_HIGH: return "High";
        case RG_SEVERITY_CRITICAL: return "Critical";
        default: return "Unknown";
    }
}

} // namespace

int main() {
    constexpr std::size_t sample_size = 64U * 1024U;

    // All buffers are generated in memory; this example never reads or changes files.
    std::array<std::vector<uint8_t>, 3> storage;
    storage[0].assign(sample_size, static_cast<uint8_t>('A'));

    storage[1].resize(sample_size);
    for (std::size_t i = 0; i < sample_size; ++i) {
        storage[1][i] = static_cast<uint8_t>(i & 0xffU);
    }

    storage[2].resize(sample_size);
    uint32_t state = UINT32_C(0xA341316C);
    for (uint8_t &byte : storage[2]) {
        // Deterministic xorshift data is a harmless high-entropy-like sample.
        state ^= state << 13;
        state ^= state >> 17;
        state ^= state << 5;
        byte = static_cast<uint8_t>(state & 0xffU);
    }

    constexpr std::array<float, 3> baselines = {0.0f, 6.5f, 7.0f};
    std::array<RgFileSample, 3> samples{};
    std::array<RgFileFeatures, 3> features{};
    for (std::size_t i = 0; i < samples.size(); ++i) {
        samples[i].data = storage[i].data();
        samples[i].byte_size = static_cast<uint64_t>(storage[i].size());
        samples[i].baseline_entropy = baselines[i];
    }

    RgComputeOptions options{};
    RgStatus status = rg_default_compute_options(&options);
    if (status != RG_STATUS_OK) {
        std::cerr << "Could not initialize compute options: "
                  << rg_status_string(status) << '\n';
        return 1;
    }

    RgExecutionInfo execution{};
    status = rg_compute_entropy_batch(
        samples.data(),
        static_cast<uint32_t>(samples.size()),
        features.data(),
        &options,
        &execution);
    if (status != RG_STATUS_OK) {
        std::cerr << "Feature extraction failed: " << rg_status_string(status) << '\n';
        return 1;
    }

    std::cout << "RansomGuard native API example (synthetic in-memory data)\n"
              << "Backend: " << backend_name(execution.backend)
              << "; samples: " << execution.sample_count
              << "; input bytes: " << execution.input_bytes << "\n\n";

    double mean_entropy = 0.0;
    double mean_entropy_delta = 0.0;
    float maximum_entropy = 0.0f;
    uint32_t high_entropy_changes = 0;
    for (std::size_t i = 0; i < features.size(); ++i) {
        const RgFileFeatures &feature = features[i];
        mean_entropy += feature.entropy;
        mean_entropy_delta += feature.entropy_delta;
        maximum_entropy = feature.entropy > maximum_entropy
            ? feature.entropy
            : maximum_entropy;
        if (feature.entropy >= 7.5f && feature.entropy_delta >= 0.5f) {
            ++high_entropy_changes;
        }

        std::cout << "Sample " << i
                  << ": size=" << feature.file_size
                  << " bytes, entropy=" << std::fixed << std::setprecision(3)
                  << feature.entropy << " bits/byte"
                  << ", baseline delta=" << feature.entropy_delta << '\n';
    }

    mean_entropy /= static_cast<double>(features.size());
    mean_entropy_delta /= static_cast<double>(features.size());

    // The event counts below are a made-up teaching scenario, not observed activity.
    RgActivityMetrics activity{};
    activity.modify_count = 12;
    activity.create_count = 2;
    activity.inferred_rename_count = 1;
    activity.high_entropy_change_count = high_entropy_changes;
    activity.mean_entropy = static_cast<float>(mean_entropy);
    activity.max_entropy = maximum_entropy;
    activity.mean_entropy_delta = static_cast<float>(mean_entropy_delta);

    RgRiskResult risk{};
    status = rg_score_activity_window(&activity, nullptr, &risk);
    if (status != RG_STATUS_OK) {
        std::cerr << "Risk scoring failed: " << rg_status_string(status) << '\n';
        return 1;
    }

    std::cout << "\nIllustrative activity score: " << std::fixed
              << std::setprecision(2) << risk.score
              << " / 100 (" << severity_name(risk.severity) << ")\n"
              << "Score reasons:";
    bool found_reason = false;
    constexpr std::array<uint64_t, 6> reason_flags = {
        RG_REASON_MODIFICATION_BURST,
        RG_REASON_CREATE_DELETE_BURST,
        RG_REASON_RENAME_BURST,
        RG_REASON_ENTROPY_RISE,
        RG_REASON_HIGH_ENTROPY_CHANGE,
        RG_REASON_CANARY_MODIFIED
    };
    for (uint64_t reason : reason_flags) {
        if ((risk.reason_flags & reason) != 0) {
            const char *name = rg_reason_name(reason);
            if (name != nullptr) {
                std::cout << (found_reason ? ", " : " ") << name;
                found_reason = true;
            }
        }
    }
    if (!found_reason) {
        std::cout << " none";
    }

    std::cout << "\n\nThis synthetic score is for API demonstration only. "
                 "Entropy alone is not a ransomware verdict.\n";
    return 0;
}
