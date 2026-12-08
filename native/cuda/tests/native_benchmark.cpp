#include "rg_cuda_api.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <iomanip>
#include <iostream>
#include <limits>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

namespace {

using Clock = std::chrono::steady_clock;

struct Workload {
    std::uint32_t sample_count;
    std::uint32_t bytes_per_sample;
};

struct RunResult {
    std::vector<RgFileFeatures> features;
    RgExecutionInfo execution{};
    double wall_millis = 0.0;
};

[[noreturn]] void fail(const std::string &message) {
    throw std::runtime_error(message);
}

std::uint32_t parse_positive(const char *value, const char *name, std::uint32_t maximum) {
    std::size_t parsed = 0;
    const unsigned long number = std::stoul(value, &parsed);
    if (parsed != std::string(value).size() || number == 0 || number > maximum) {
        fail(std::string(name) + " must be an integer from 1 to " + std::to_string(maximum));
    }
    return static_cast<std::uint32_t>(number);
}

std::vector<std::vector<std::uint8_t>> make_samples(const Workload &workload) {
    std::vector<std::vector<std::uint8_t>> storage;
    storage.reserve(workload.sample_count);
    for (std::uint32_t sample = 0; sample < workload.sample_count; ++sample) {
        std::vector<std::uint8_t> bytes(workload.bytes_per_sample);
        std::uint32_t state = UINT32_C(0x9e3779b9) ^ (sample + 1U);
        for (std::uint32_t index = 0; index < workload.bytes_per_sample; ++index) {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            bytes[index] = static_cast<std::uint8_t>(state & 0xffU);
        }
        storage.push_back(std::move(bytes));
    }
    return storage;
}

std::vector<RgFileSample> sample_views(const std::vector<std::vector<std::uint8_t>> &storage) {
    std::vector<RgFileSample> samples;
    samples.reserve(storage.size());
    for (const auto &bytes : storage) {
        samples.push_back(RgFileSample{bytes.data(), static_cast<std::uint64_t>(bytes.size()), 3.0f});
    }
    return samples;
}

RunResult run_cpu(const std::vector<RgFileSample> &samples, std::uint32_t workers) {
    RunResult result;
    result.features.resize(samples.size());
    const auto start = Clock::now();
    const RgStatus status = rg_compute_entropy_batch_cpu(
            samples.data(), static_cast<std::uint32_t>(samples.size()),
            result.features.data(), workers, &result.execution);
    result.wall_millis = std::chrono::duration<double, std::milli>(Clock::now() - start).count();
    if (status != RG_STATUS_OK) fail(std::string("CPU API: ") + rg_status_string(status));
    return result;
}

RunResult run_cuda(const std::vector<RgFileSample> &samples) {
    RunResult result;
    result.features.resize(samples.size());
    RgComputeOptions options{};
    RgStatus status = rg_default_compute_options(&options);
    if (status != RG_STATUS_OK) fail(std::string("default options: ") + rg_status_string(status));
    options.flags |= RG_COMPUTE_REQUIRE_CUDA;
    const auto start = Clock::now();
    status = rg_compute_entropy_batch(samples.data(), static_cast<std::uint32_t>(samples.size()),
                                      result.features.data(), &options, &result.execution);
    result.wall_millis = std::chrono::duration<double, std::milli>(Clock::now() - start).count();
    if (status != RG_STATUS_OK) fail(std::string("required CUDA API: ") + rg_status_string(status));
    if (result.execution.backend != RG_BACKEND_CUDA) fail("required CUDA call did not report CUDA execution");
    return result;
}

void verify_parity(const std::vector<RgFileFeatures> &expected,
                   const std::vector<RgFileFeatures> &actual,
                   const std::string &mode) {
    if (expected.size() != actual.size()) fail(mode + " returned a different feature count");
    for (std::size_t index = 0; index < expected.size(); ++index) {
        if (expected[index].file_size != actual[index].file_size ||
            expected[index].flags != actual[index].flags ||
            std::fabs(expected[index].entropy - actual[index].entropy) > 1.0e-5f ||
            std::fabs(expected[index].entropy_delta - actual[index].entropy_delta) > 1.0e-5f) {
            fail(mode + " feature parity failed at sample " + std::to_string(index));
        }
        for (std::size_t bin = 0; bin < 256; ++bin) {
            if (expected[index].byte_frequency[bin] != actual[index].byte_frequency[bin]) {
                fail(mode + " histogram parity failed at sample " + std::to_string(index));
            }
        }
    }
}

const char *backend_name(std::uint32_t backend) {
    switch (backend) {
        case RG_BACKEND_CPU_SERIAL: return "CPU_SERIAL";
        case RG_BACKEND_CPU_PARALLEL: return "CPU_PARALLEL";
        case RG_BACKEND_CUDA: return "CUDA";
        default: return "UNKNOWN";
    }
}

void print_run(const char *workload_name, const Workload &workload,
               const char *mode, const RunResult &run, std::uint32_t trial,
               double serial_baseline_millis) {
    const double total_bytes = static_cast<double>(workload.sample_count) * workload.bytes_per_sample;
    const double mib_per_second = total_bytes / (run.execution.elapsed_ms / 1000.0) / (1024.0 * 1024.0);
    const double speedup = serial_baseline_millis / run.execution.elapsed_ms;
    const double efficiency = run.execution.backend == RG_BACKEND_CPU_SERIAL
            ? 1.0
            : run.execution.backend == RG_BACKEND_CPU_PARALLEL && run.execution.worker_count != 0
                    ? speedup / run.execution.worker_count
                    : std::numeric_limits<double>::quiet_NaN();
    std::cout << workload_name << ',' << workload.sample_count << ',' << workload.bytes_per_sample << ','
              << static_cast<std::uint64_t>(total_bytes) << ',' << mode << ','
              << backend_name(run.execution.backend) << ',' << trial << ','
              << run.execution.worker_count << ','
              << std::fixed << std::setprecision(6) << run.execution.elapsed_ms << ','
              << run.execution.kernel_ms << ',' << run.wall_millis << ','
              << std::setprecision(3) << mib_per_second << ',' << speedup << ',';
    if (std::isfinite(efficiency)) std::cout << efficiency;
    else std::cout << "NA";
    std::cout << '\n';
}

} // namespace

int main(int argc, char **argv) {
    try {
        const std::uint32_t trials = argc > 1 ? parse_positive(argv[1], "trials", 50) : 10U;
        const std::uint32_t cpu_workers = argc > 2 ? parse_positive(argv[2], "CPU workers", 256) : 4U;
        if (argc > 3) fail("usage: rg_native_benchmark [trials 1..50] [CPU workers 1..256]");

        constexpr std::uint32_t warmups = 2;
        const std::array<std::pair<const char *, Workload>, 6> workloads = {{
            {"tiny", {16, 4096}},
            {"small", {64, 16384}},
            {"many-small", {256, 2048}},
            {"medium", {256, 16384}},
            {"large", {256, 65536}},
            {"very-large", {1024, 65536}}
        }};
        const bool cuda_available = rg_cuda_is_available() != 0;
        std::cerr << "CUDA device visible: " << (cuda_available ? "yes" : "no")
                  << "; warmups=" << warmups << "; measured trials=" << trials
                  << "; CPU parallel workers=" << cpu_workers << '\n';
        std::cout << "workload,samples,bytes_per_sample,total_bytes,mode,backend,trial,workers,api_ms,kernel_ms,wall_ms,mib_per_second,speedup_vs_cpu_serial,parallel_efficiency\n";

        for (const auto &[name, workload] : workloads) {
            const auto storage = make_samples(workload);
            const auto samples = sample_views(storage);
            const RunResult reference = run_cpu(samples, 1);
            const std::uint32_t two_workers = std::min(2U, workload.sample_count);
            const std::uint32_t parallel_workers = std::min(cpu_workers, workload.sample_count);
            const RunResult two_worker_check = run_cpu(samples, two_workers);
            const RunResult parallel_check = run_cpu(samples, parallel_workers);
            verify_parity(reference.features, two_worker_check.features, "CPU two-worker");
            verify_parity(reference.features, parallel_check.features, "CPU parallel");
            const RunResult automatic_cpu_check = run_cpu(samples, 0);
            verify_parity(reference.features, automatic_cpu_check.features, "automatic CPU");
            RunResult cuda_check;
            if (cuda_available) {
                cuda_check = run_cuda(samples);
                verify_parity(reference.features, cuda_check.features, "CUDA");
            }

            for (std::uint32_t iteration = 0; iteration < warmups + trials; ++iteration) {
                const std::uint32_t label = iteration < warmups ? 0U : iteration - warmups + 1U;
                const RunResult serial = run_cpu(samples, 1);
                const RunResult two_worker = run_cpu(samples, two_workers);
                const RunResult parallel = run_cpu(samples, parallel_workers);
                const RunResult automatic_cpu = run_cpu(samples, 0);
                if (iteration >= warmups) {
                    print_run(name, workload, "CPU_SERIAL", serial, label, serial.execution.elapsed_ms);
                    print_run(name, workload, "CPU_PARALLEL_2", two_worker, label, serial.execution.elapsed_ms);
                    print_run(name, workload, "CPU_PARALLEL", parallel, label, serial.execution.elapsed_ms);
                    print_run(name, workload, "CPU_AUTO", automatic_cpu, label, serial.execution.elapsed_ms);
                }
                if (cuda_available) {
                    const RunResult cuda = run_cuda(samples);
                    if (iteration >= warmups) {
                        print_run(name, workload, "CUDA_REQUIRE", cuda, label, serial.execution.elapsed_ms);
                    }
                }
            }
        }
        return 0;
    } catch (const std::exception &exception) {
        std::cerr << "Native benchmark failed: " << exception.what() << '\n';
        return 2;
    }
}
