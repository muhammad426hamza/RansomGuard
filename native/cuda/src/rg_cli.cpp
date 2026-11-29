#include "rg_cuda_api.h"

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <iomanip>
#include <iostream>
#include <limits>
#include <string>
#include <vector>

namespace {

bool parse_u64(const char *text, uint64_t *value) {
    if (text == nullptr || value == nullptr || *text == '\0' || *text == '-') {
        return false;
    }
    errno = 0;
    char *end = nullptr;
    const unsigned long long parsed = std::strtoull(text, &end, 10);
    if (errno != 0 || end == text || *end != '\0') {
        return false;
    }
    *value = static_cast<uint64_t>(parsed);
    return true;
}

const char *backend_name(uint32_t backend) {
    switch (backend) {
        case RG_BACKEND_CPU_SERIAL: return "serial CPU";
        case RG_BACKEND_CPU_PARALLEL: return "multithreaded CPU";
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

bool equivalent(const RgFileFeatures &left, const RgFileFeatures &right) {
    if (left.file_size != right.file_size || left.flags != right.flags) {
        return false;
    }
    for (uint32_t i = 0; i < 256; ++i) {
        if (left.byte_frequency[i] != right.byte_frequency[i]) {
            return false;
        }
    }
    return std::fabs(left.entropy - right.entropy) <= 0.0001f &&
        std::fabs(left.entropy_delta - right.entropy_delta) <= 0.0001f;
}

void print_run(const char *label, const RgExecutionInfo &info) {
    std::cout << std::left << std::setw(20) << label
              << std::right << std::fixed << std::setprecision(3)
              << info.elapsed_ms << " ms";
    if (info.backend == RG_BACKEND_CUDA) {
        std::cout << " (kernel " << info.kernel_ms << " ms)";
    } else if (info.worker_count != 0) {
        std::cout << " (" << info.worker_count << " worker(s))";
    }
    std::cout << '\n';
}

uint8_t synthetic_byte(uint64_t sample_index, uint64_t position) {
    switch (sample_index % 3) {
        case 0:
            return 0;
        case 1:
            return static_cast<uint8_t>(position & 0xffU);
        default: {
            uint32_t state = static_cast<uint32_t>(sample_index * UINT64_C(747796405) + 2891336453U);
            state ^= static_cast<uint32_t>(position + 1);
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            return static_cast<uint8_t>(state & 0xffU);
        }
    }
}

} // namespace

int main(int argc, char **argv) {
    if (argc > 4) {
        std::cerr << "Usage: rg_cli [sample_count] [bytes_per_sample] [cpu_workers]\n";
        return 2;
    }

    uint64_t sample_count_arg = 128;
    uint64_t sample_bytes = 32768;
    uint64_t worker_count_arg = 0;
    if ((argc > 1 && !parse_u64(argv[1], &sample_count_arg)) ||
        (argc > 2 && !parse_u64(argv[2], &sample_bytes)) ||
        (argc > 3 && !parse_u64(argv[3], &worker_count_arg))) {
        std::cerr << "Arguments must be non-negative integers.\n";
        return 2;
    }

    if (sample_count_arg == 0 || sample_count_arg > 100000 ||
        sample_bytes > UINT32_MAX || worker_count_arg > 100000 ||
        sample_count_arg > (UINT64_C(256) * 1024 * 1024) /
            std::max<uint64_t>(sample_bytes, 1)) {
        std::cerr << "Input exceeds the CLI safety limits (100,000 samples, "
                     "4 GiB per sample, 256 MiB total synthetic data).\n";
        return 2;
    }

    const uint32_t sample_count = static_cast<uint32_t>(sample_count_arg);
    const uint32_t worker_count = static_cast<uint32_t>(worker_count_arg);

    std::vector<std::vector<uint8_t>> storage;
    std::vector<RgFileSample> samples;
    std::vector<RgFileFeatures> serial_features;
    std::vector<RgFileFeatures> parallel_features;
    std::vector<RgFileFeatures> automatic_features;
    try {
        storage.resize(sample_count);
        samples.resize(sample_count);
        serial_features.resize(sample_count);
        parallel_features.resize(sample_count);
        automatic_features.resize(sample_count);
        for (uint32_t sample = 0; sample < sample_count; ++sample) {
            storage[sample].resize(static_cast<size_t>(sample_bytes));
            for (uint64_t byte = 0; byte < sample_bytes; ++byte) {
                storage[sample][static_cast<size_t>(byte)] = synthetic_byte(sample, byte);
            }
            samples[sample].data = storage[sample].empty() ? nullptr : storage[sample].data();
            samples[sample].byte_size = sample_bytes;
            samples[sample].baseline_entropy = (sample % 3 == 0) ? 0.0f : 5.5f;
        }
    } catch (...) {
        std::cerr << "Could not allocate the synthetic demo batch.\n";
        return 2;
    }

    RgExecutionInfo serial_info{};
    RgExecutionInfo parallel_info{};
    RgExecutionInfo automatic_info{};
    RgStatus status = rg_compute_entropy_batch_cpu(
        samples.data(), sample_count, serial_features.data(), 1, &serial_info);
    if (status != RG_STATUS_OK) {
        std::cerr << "Serial CPU analysis failed: " << rg_status_string(status) << '\n';
        return 1;
    }

    status = rg_compute_entropy_batch_cpu(
        samples.data(), sample_count, parallel_features.data(), worker_count, &parallel_info);
    if (status != RG_STATUS_OK) {
        std::cerr << "Parallel CPU analysis failed: " << rg_status_string(status) << '\n';
        return 1;
    }

    RgComputeOptions options{};
    status = rg_default_compute_options(&options);
    if (status != RG_STATUS_OK) {
        std::cerr << "Could not initialize compute options.\n";
        return 1;
    }
    options.cpu_worker_count = worker_count;
    status = rg_compute_entropy_batch(
        samples.data(), sample_count, automatic_features.data(), &options, &automatic_info);
    if (status != RG_STATUS_OK) {
        std::cerr << "Automatic analysis failed: " << rg_status_string(status) << '\n';
        return 1;
    }

    for (uint32_t i = 0; i < sample_count; ++i) {
        if (!equivalent(serial_features[i], parallel_features[i]) ||
            !equivalent(serial_features[i], automatic_features[i])) {
            std::cerr << "CPU/GPU feature mismatch at sample " << i << ".\n";
            return 1;
        }
    }

    double mean_entropy = 0.0;
    double mean_entropy_delta = 0.0;
    float max_entropy = 0.0f;
    uint32_t high_entropy_changes = 0;
    for (const RgFileFeatures &feature : automatic_features) {
        mean_entropy += feature.entropy;
        mean_entropy_delta += feature.entropy_delta;
        max_entropy = std::max(max_entropy, feature.entropy);
        if (feature.entropy >= 6.5f && feature.entropy_delta >= 0.5f) {
            ++high_entropy_changes;
        }
    }
    mean_entropy /= sample_count;
    mean_entropy_delta /= sample_count;

    std::cout << "RansomGuard native engine: synthetic in-memory demo only\n"
              << "Samples: " << sample_count << ", bytes per sample: " << sample_bytes
              << ", total input: " << (sample_count_arg * sample_bytes) << " bytes\n\n";
    print_run("Serial CPU", serial_info);
    print_run("Multithreaded CPU", parallel_info);
    print_run(backend_name(automatic_info.backend), automatic_info);

    if (serial_info.elapsed_ms > 0.0 && parallel_info.elapsed_ms > 0.0) {
        const double speedup = serial_info.elapsed_ms / parallel_info.elapsed_ms;
        const double efficiency =
            parallel_info.worker_count == 0 ? 0.0 : speedup / parallel_info.worker_count;
        std::cout << "CPU speedup: " << std::fixed << std::setprecision(3) << speedup
                  << "x; CPU efficiency: " << efficiency
                  << " (speedup / " << parallel_info.worker_count << " workers)\n";
    }

    if (automatic_info.backend == RG_BACKEND_CUDA) {
        if (serial_info.elapsed_ms > 0.0 && automatic_info.elapsed_ms > 0.0) {
            const double speedup = serial_info.elapsed_ms / automatic_info.elapsed_ms;
            std::cout << "CUDA pipeline speedup: " << std::fixed << std::setprecision(3)
                      << speedup << "x";
            if (automatic_info.processing_units != 0) {
                std::cout << "; efficiency: "
                          << speedup / static_cast<double>(automatic_info.processing_units)
                          << " (using reported GPU hardware threads)";
            }
            std::cout << '\n';
        }
    } else {
        std::cout << "CUDA pipeline speedup: not measured (automatic backend used CPU)\n";
    }

    RgActivityMetrics metrics{};
    metrics.create_count = sample_count / 10;
    metrics.modify_count = sample_count / 3;
    metrics.delete_count = sample_count / 20;
    metrics.inferred_rename_count = sample_count / 25;
    metrics.high_entropy_change_count = high_entropy_changes;
    metrics.mean_entropy = static_cast<float>(mean_entropy);
    metrics.max_entropy = max_entropy;
    metrics.mean_entropy_delta = static_cast<float>(mean_entropy_delta);

    RgRiskResult risk{};
    status = rg_score_activity_window(&metrics, nullptr, &risk);
    if (status != RG_STATUS_OK) {
        std::cerr << "Synthetic risk-score demonstration failed: "
                  << rg_status_string(status) << '\n';
        return 1;
    }

    std::cout << "\nFeature summary (synthetic): mean entropy " << std::fixed
              << std::setprecision(3) << metrics.mean_entropy
              << ", maximum entropy " << metrics.max_entropy
              << ", mean entropy delta " << metrics.mean_entropy_delta << '\n';
    std::cout << "Illustrative risk score: " << risk.score
              << " / 100 (" << severity_name(risk.severity) << ")\n"
              << "Contributing reasons: ";
    bool first_reason = true;
    const uint64_t reasons[] = {
        RG_REASON_MODIFICATION_BURST,
        RG_REASON_CREATE_DELETE_BURST,
        RG_REASON_RENAME_BURST,
        RG_REASON_ENTROPY_RISE,
        RG_REASON_HIGH_ENTROPY_CHANGE,
        RG_REASON_CANARY_MODIFIED
    };
    for (uint64_t reason : reasons) {
        if ((risk.reason_flags & reason) != 0) {
            if (!first_reason) {
                std::cout << ", ";
            }
            std::cout << rg_reason_name(reason);
            first_reason = false;
        }
    }
    if (first_reason) {
        std::cout << "none";
    }
    std::cout << "\n\nNo files were read or changed. Timings from this run are local "
                 "measurements, not project benchmark claims.\n";
    return 0;
}
