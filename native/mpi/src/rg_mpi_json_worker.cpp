#include "rg_cuda_api.h"

#include <mpi.h>
#include <nlohmann/json.hpp>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <iostream>
#include <limits>
#include <numeric>
#include <stdexcept>
#include <string>
#include <vector>

namespace {

using json = nlohmann::json;

constexpr int kMaxInputBytes = 1024 * 1024;
constexpr std::size_t kMaxEvents = 500;
constexpr std::size_t kMaxFeatureRows = 128;
constexpr std::size_t kMaxSampleBytes = 16 * 1024;
constexpr std::size_t kMaxTotalSampleBytes = 8 * 1024 * 1024;
constexpr float kHighEntropyBitsPerByte = 6.5f;
constexpr float kHighEntropyDeltaBitsPerByte = 0.5f;

enum EventKind : std::int32_t {
    EVENT_OTHER = 0,
    EVENT_CREATED = 1,
    EVENT_MODIFIED = 2,
    EVENT_DELETED = 3,
    EVENT_RENAMED = 4
};

// This process uses one executable and one homogeneous MPI job, so Scatterv
// transfers this fixed-layout descriptor as bytes between identical ranks.
struct EventDescriptor {
    std::int32_t event_index;
    std::int32_t event_kind;
    std::int32_t sample_present;
    std::int32_t sample_size;
    float baseline_entropy;
    std::int32_t canary_modified;
};

static_assert(sizeof(EventDescriptor) == 24, "unexpected MPI event descriptor layout");

[[noreturn]] void mpi_abort(int rank, const char *operation, int code) {
    char message[MPI_MAX_ERROR_STRING]{};
    int length = 0;
    MPI_Error_string(code, message, &length);
    std::cerr << "MPI rank " << rank << " failed during " << operation << ": "
              << std::string(message, static_cast<std::size_t>(length)) << '\n';
    MPI_Abort(MPI_COMM_WORLD, code == MPI_SUCCESS ? 1 : code);
    std::terminate();
}

void check_mpi(int code, int rank, const char *operation) {
    if (code != MPI_SUCCESS) mpi_abort(rank, operation, code);
}

[[noreturn]] void fail(const std::string &message) {
    throw std::runtime_error(message);
}

int base64_value(char value) {
    if (value >= 'A' && value <= 'Z') return value - 'A';
    if (value >= 'a' && value <= 'z') return value - 'a' + 26;
    if (value >= '0' && value <= '9') return value - '0' + 52;
    if (value == '+') return 62;
    if (value == '/') return 63;
    return -1;
}

std::vector<std::uint8_t> decode_base64(const std::string &encoded) {
    if (encoded.size() > ((kMaxSampleBytes + 2) / 3) * 4 || encoded.size() % 4 != 0) {
        fail("sampleBase64 has an invalid or oversized length");
    }

    std::vector<std::uint8_t> decoded;
    decoded.reserve(encoded.size() / 4 * 3);
    for (std::size_t offset = 0; offset < encoded.size(); offset += 4) {
        const bool final_quartet = offset + 4 == encoded.size();
        const int a = base64_value(encoded[offset]);
        const int b = base64_value(encoded[offset + 1]);
        const bool pad_c = encoded[offset + 2] == '=';
        const bool pad_d = encoded[offset + 3] == '=';
        const int c = pad_c ? 0 : base64_value(encoded[offset + 2]);
        const int d = pad_d ? 0 : base64_value(encoded[offset + 3]);
        if (a < 0 || b < 0 || c < 0 || d < 0 || (!final_quartet && (pad_c || pad_d)) ||
            (pad_c && !pad_d) || (pad_c && (b & 0x0f) != 0) ||
            (!pad_c && pad_d && (c & 0x03) != 0)) {
            fail("sampleBase64 is not valid canonical Base64");
        }
        const std::uint32_t value = (static_cast<std::uint32_t>(a) << 18) |
                                    (static_cast<std::uint32_t>(b) << 12) |
                                    (static_cast<std::uint32_t>(c) << 6) |
                                    static_cast<std::uint32_t>(d);
        decoded.push_back(static_cast<std::uint8_t>((value >> 16) & 0xff));
        if (!pad_c) decoded.push_back(static_cast<std::uint8_t>((value >> 8) & 0xff));
        if (!pad_d) decoded.push_back(static_cast<std::uint8_t>(value & 0xff));
    }
    if (decoded.size() > kMaxSampleBytes) fail("decoded sample exceeds the 16 KiB limit");
    return decoded;
}

std::string read_bounded_line() {
    std::string input;
    input.reserve(4096);
    char value = 0;
    while (std::cin.get(value)) {
        if (value == '\n') break;
        if (value == '\r') continue;
        if (input.size() == static_cast<std::size_t>(kMaxInputBytes)) {
            fail("request exceeds the 1 MiB input limit");
        }
        input.push_back(value);
    }
    if (input.empty()) fail("request is empty");
    return input;
}

EventKind event_kind(const std::string &type) {
    if (type == "FILE_CREATED") return EVENT_CREATED;
    if (type == "FILE_MODIFIED") return EVENT_MODIFIED;
    if (type == "FILE_DELETED") return EVENT_DELETED;
    if (type == "FILE_RENAMED") return EVENT_RENAMED;
    if (type == "ENDPOINT_CONNECTED" || type == "ENDPOINT_DISCONNECTED" ||
        type == "SUSPICIOUS_ACTIVITY") return EVENT_OTHER;
    fail("eventType is not supported by the native worker");
}

void prepare_request(const std::string &input,
                     std::vector<EventDescriptor> &descriptors,
                     std::vector<std::uint8_t> &sample_bytes) {
    const json request = json::parse(input);
    if (!request.is_object() || request.value("schemaVersion", 0) != 1 ||
        request.value("messageType", std::string()) != "ANALYSIS_REQUEST" ||
        !request.contains("events") || !request.at("events").is_array()) {
        fail("request must be a version 1 ANALYSIS_REQUEST with an events array");
    }

    const json &events = request.at("events");
    if (events.size() > kMaxEvents) fail("request has more than 500 events");
    descriptors.reserve(events.size());
    std::size_t total_sample_bytes = 0;

    for (std::size_t index = 0; index < events.size(); ++index) {
        const json &event = events.at(index);
        if (!event.is_object() || !event.contains("eventType") || !event.at("eventType").is_string()) {
            fail("each event must have a string eventType");
        }
        const EventKind kind = event_kind(event.at("eventType").get<std::string>());
        if (!event.contains("payloadJson") || !event.at("payloadJson").is_string()) {
            fail("event payloadJson must be a serialized JSON object");
        }
        const json payload = json::parse(event.at("payloadJson").get<std::string>());
        if (!payload.is_object()) fail("event payloadJson must decode to a JSON object");

        EventDescriptor descriptor{};
        descriptor.event_index = static_cast<std::int32_t>(index);
        descriptor.event_kind = static_cast<std::int32_t>(kind);
        descriptor.baseline_entropy = RG_NO_BASELINE_ENTROPY;
        if (kind == EVENT_MODIFIED && payload.value("isCanary", false)) {
            descriptor.canary_modified = 1;
        }
        if (payload.contains("baselineEntropy")) {
            if (!payload.at("baselineEntropy").is_number()) fail("baselineEntropy must be numeric");
            const double baseline = payload.at("baselineEntropy").get<double>();
            if (!std::isfinite(baseline) || baseline < 0.0 || baseline > 8.0) {
                fail("baselineEntropy must be between 0 and 8");
            }
            descriptor.baseline_entropy = static_cast<float>(baseline);
        }
        if (payload.contains("sampleBase64")) {
            if (!payload.at("sampleBase64").is_string()) fail("sampleBase64 must be a string");
            std::vector<std::uint8_t> decoded = decode_base64(payload.at("sampleBase64").get<std::string>());
            if (decoded.size() > kMaxTotalSampleBytes - total_sample_bytes) {
                fail("decoded samples exceed the 8 MiB request limit");
            }
            total_sample_bytes += decoded.size();
            descriptor.sample_present = 1;
            descriptor.sample_size = static_cast<std::int32_t>(decoded.size());
            sample_bytes.insert(sample_bytes.end(), decoded.begin(), decoded.end());
        }
        descriptors.push_back(descriptor);
    }
}

std::string severity_name(std::uint32_t severity) {
    switch (severity) {
        case RG_SEVERITY_LOW: return "LOW";
        case RG_SEVERITY_MEDIUM: return "MEDIUM";
        case RG_SEVERITY_HIGH: return "HIGH";
        case RG_SEVERITY_CRITICAL: return "CRITICAL";
        default: return "UNKNOWN";
    }
}

json make_output(const std::vector<json> &feature_rows,
                 const std::vector<std::uint64_t> &global_counts,
                 const std::vector<double> &rank_elapsed,
                 const std::vector<double> &rank_native_elapsed,
                 const std::vector<double> &rank_kernel_elapsed,
                 const std::vector<int> &rank_backend,
                 const std::vector<std::uint64_t> &rank_loads,
                 int rank_count,
                 int requested_gpu_ranks,
                 std::size_t total_sample_bytes) {
    RgActivityMetrics metrics{};
    if (global_counts[0] > UINT32_MAX || global_counts[1] > UINT32_MAX ||
        global_counts[2] > UINT32_MAX || global_counts[3] > UINT32_MAX ||
        global_counts[4] > UINT32_MAX) {
        fail("aggregated event counts exceed native API limits");
    }
    metrics.create_count = static_cast<std::uint32_t>(global_counts[0]);
    metrics.modify_count = static_cast<std::uint32_t>(global_counts[1]);
    metrics.delete_count = static_cast<std::uint32_t>(global_counts[2]);
    metrics.inferred_rename_count = static_cast<std::uint32_t>(global_counts[3]);
    metrics.high_entropy_change_count = static_cast<std::uint32_t>(global_counts[4]);
    metrics.is_canary_modified = global_counts[5] == 0 ? 0U : 1U;

    double entropy_sum = 0.0;
    double delta_sum = 0.0;
    std::size_t delta_count = 0;
    float max_entropy = 0.0f;
    for (const json &row : feature_rows) {
        const float entropy = static_cast<float>(row.at("entropyBitsPerByte").get<double>());
        entropy_sum += entropy;
        max_entropy = std::max(max_entropy, entropy);
        if (row.at("baselinePresent").get<bool>()) {
            delta_sum += static_cast<float>(row.at("entropyDeltaBitsPerByte").get<double>());
            ++delta_count;
        }
    }
    if (!feature_rows.empty()) {
        metrics.mean_entropy = static_cast<float>(entropy_sum / feature_rows.size());
        metrics.max_entropy = max_entropy;
    }
    metrics.mean_entropy_delta = delta_count == 0
            ? 0.0f
            : static_cast<float>(delta_sum / delta_count);

    RgRiskConfig risk_config{};
    RgStatus status = rg_default_risk_config(&risk_config);
    if (status != RG_STATUS_OK) fail(std::string("native risk config: ") + rg_status_string(status));
    RgRiskResult risk{};
    status = rg_score_activity_window(&metrics, &risk_config, &risk);
    if (status != RG_STATUS_OK) fail(std::string("native risk scoring: ") + rg_status_string(status));

    json features = json::array();
    const std::size_t returned_feature_count = std::min(feature_rows.size(), kMaxFeatureRows);
    for (std::size_t index = 0; index < returned_feature_count; ++index) {
        features.push_back(feature_rows[index]);
    }
    json reasons = json::array();
    constexpr std::array<std::uint64_t, 6> reason_flags = {
        RG_REASON_MODIFICATION_BURST, RG_REASON_CREATE_DELETE_BURST,
        RG_REASON_RENAME_BURST, RG_REASON_ENTROPY_RISE,
        RG_REASON_HIGH_ENTROPY_CHANGE, RG_REASON_CANARY_MODIFIED
    };
    for (std::uint64_t flag : reason_flags) {
        if ((risk.reason_flags & flag) != 0) {
            const char *name = rg_reason_name(flag);
            if (name != nullptr) reasons.push_back(name);
        }
    }

    json rank_work = json::array();
    double compute_millis = 0.0;
    double local_processing_millis = 0.0;
    double cuda_kernel_millis = 0.0;
    int active_gpu_ranks = 0;
    for (int index = 0; index < rank_count; ++index) {
        const double elapsed = rank_elapsed.at(static_cast<std::size_t>(index));
        local_processing_millis = std::max(local_processing_millis, elapsed);
        compute_millis = std::max(compute_millis, rank_native_elapsed.at(static_cast<std::size_t>(index)));
        cuda_kernel_millis = std::max(cuda_kernel_millis,
                                      rank_kernel_elapsed.at(static_cast<std::size_t>(index)));
        const int backend = rank_backend.at(static_cast<std::size_t>(index));
        if (backend == RG_BACKEND_CUDA) ++active_gpu_ranks;
        const std::size_t offset = static_cast<std::size_t>(index) * 3;
        rank_work.push_back({
            {"rank", index},
            {"backend", backend == RG_BACKEND_CUDA ? "CUDA"
                    : backend == RG_BACKEND_CPU_SERIAL ? "CPU_SERIAL" : "IDLE"},
            {"eventCount", rank_loads.at(offset)},
            {"sampleCount", rank_loads.at(offset + 1)},
            {"sampleBytes", rank_loads.at(offset + 2)}
        });
    }

    return {
        {"assessment", "EXPERIMENTAL_BEHAVIORAL_RISK_SIGNAL_NOT_VERDICT"},
        {"aggregationScope", "current event batch"},
        {"filePathsRead", false},
        {"sampledBytesOnly", true},
        {"maxSampleBytes", kMaxSampleBytes},
        {"activity", {
            {"created", metrics.create_count},
            {"modified", metrics.modify_count},
            {"deleted", metrics.delete_count},
            {"renamed", metrics.inferred_rename_count},
            {"canaryModified", metrics.is_canary_modified != 0},
            {"sampleCount", feature_rows.size()},
            {"sampleBytes", total_sample_bytes},
            {"meanEntropyBitsPerByte", metrics.mean_entropy},
            {"maxEntropyBitsPerByte", metrics.max_entropy},
            {"meanEntropyDeltaBitsPerByte", metrics.mean_entropy_delta},
            {"highEntropyChangeCount", metrics.high_entropy_change_count}
        }},
        {"execution", {
            {"backend", active_gpu_ranks > 0 ? "MPI_CUDA" : "MPI_CPU"},
            {"workerCount", rank_count},
            {"processingUnits", rank_count},
            {"elapsedMillis", compute_millis},
            {"kernelMillis", cuda_kernel_millis},
            {"mpiLocalProcessingMillis", local_processing_millis},
            {"mpiRanks", rank_count},
            {"requestedGpuRanks", requested_gpu_ranks},
            {"activeGpuRanks", active_gpu_ranks},
            {"rankWork", std::move(rank_work)}
        }},
        {"featureCount", feature_rows.size()},
        {"featureRowsTruncated", feature_rows.size() > kMaxFeatureRows},
        {"features", std::move(features)},
        {"risk", {
            {"score", risk.score},
            {"severity", severity_name(risk.severity)},
            {"reasons", std::move(reasons)},
            {"reasonFlags", risk.reason_flags},
            {"modelCalibration", "starter classroom thresholds; not validated for production"}
        }}
    };
}

int run_worker(int rank, int rank_count, int requested_gpu_ranks) {
    std::string input;
    int input_ok = 1;
    if (rank == 0) {
        try {
            input = read_bounded_line();
        } catch (const std::exception &error) {
            std::cerr << "MPI analysis request failed: " << error.what() << '\n';
            input_ok = 0;
        }
    }
    check_mpi(MPI_Bcast(&input_ok, 1, MPI_INT, 0, MPI_COMM_WORLD), rank, "request status broadcast");
    if (!input_ok) {
        MPI_Finalize();
        return 2;
    }

    int input_length = rank == 0 ? static_cast<int>(input.size()) : 0;
    check_mpi(MPI_Bcast(&input_length, 1, MPI_INT, 0, MPI_COMM_WORLD), rank, "request length broadcast");
    if (rank != 0) input.resize(static_cast<std::size_t>(input_length));
    check_mpi(MPI_Bcast(input.data(), input_length, MPI_CHAR, 0, MPI_COMM_WORLD), rank, "request broadcast");

    std::vector<EventDescriptor> root_descriptors;
    std::vector<std::uint8_t> root_sample_bytes;
    int request_valid = 1;
    if (rank == 0) {
        try {
            prepare_request(input, root_descriptors, root_sample_bytes);
        } catch (const std::exception &error) {
            std::cerr << "MPI analysis request failed: " << error.what() << '\n';
            request_valid = 0;
        }
    }
    check_mpi(MPI_Bcast(&request_valid, 1, MPI_INT, 0, MPI_COMM_WORLD), rank, "validation status broadcast");
    if (!request_valid) {
        MPI_Finalize();
        return 2;
    }

    int event_count = rank == 0 ? static_cast<int>(root_descriptors.size()) : 0;
    check_mpi(MPI_Bcast(&event_count, 1, MPI_INT, 0, MPI_COMM_WORLD), rank, "event count broadcast");

    std::vector<int> events_per_rank(static_cast<std::size_t>(rank_count), 0);
    std::vector<int> descriptor_displacements(static_cast<std::size_t>(rank_count), 0);
    std::vector<int> sample_byte_counts(static_cast<std::size_t>(rank_count), 0);
    std::vector<int> sample_byte_displacements(static_cast<std::size_t>(rank_count), 0);
    if (rank == 0) {
        int event_displacement = 0;
        int sample_displacement = 0;
        for (int process = 0; process < rank_count; ++process) {
            const int count = event_count / rank_count + (process < event_count % rank_count ? 1 : 0);
            events_per_rank[static_cast<std::size_t>(process)] = count;
            descriptor_displacements[static_cast<std::size_t>(process)] =
                    event_displacement * static_cast<int>(sizeof(EventDescriptor));
            int rank_sample_bytes = 0;
            for (int index = event_displacement; index < event_displacement + count; ++index) {
                rank_sample_bytes += root_descriptors[static_cast<std::size_t>(index)].sample_size;
            }
            sample_byte_counts[static_cast<std::size_t>(process)] = rank_sample_bytes;
            sample_byte_displacements[static_cast<std::size_t>(process)] = sample_displacement;
            event_displacement += count;
            sample_displacement += rank_sample_bytes;
        }
    }
    int local_event_count = 0;
    check_mpi(MPI_Scatter(events_per_rank.data(), 1, MPI_INT,
                          &local_event_count, 1, MPI_INT, 0, MPI_COMM_WORLD), rank, "event partition");
    int local_sample_byte_count = 0;
    check_mpi(MPI_Scatter(sample_byte_counts.data(), 1, MPI_INT,
                          &local_sample_byte_count, 1, MPI_INT, 0, MPI_COMM_WORLD),
              rank, "sample byte partition");

    std::vector<EventDescriptor> local_descriptors;
    std::vector<std::uint8_t> local_sample_bytes;
    int allocation_ok = 1;
    try {
        local_descriptors.resize(static_cast<std::size_t>(local_event_count));
        local_sample_bytes.resize(static_cast<std::size_t>(local_sample_byte_count));
    } catch (const std::exception &) {
        allocation_ok = 0;
    }
    int all_allocations_ok = 0;
    check_mpi(MPI_Allreduce(&allocation_ok, &all_allocations_ok, 1, MPI_INT, MPI_MIN, MPI_COMM_WORLD),
              rank, "scatter allocation check");
    if (!all_allocations_ok) {
        if (rank == 0) std::cerr << "MPI worker could not allocate its bounded partition\n";
        MPI_Finalize();
        return 3;
    }

    std::vector<int> event_byte_counts(static_cast<std::size_t>(rank_count), 0);
    std::vector<int> event_byte_displacements(static_cast<std::size_t>(rank_count), 0);
    if (rank == 0) {
        for (int process = 0; process < rank_count; ++process) {
            event_byte_counts[static_cast<std::size_t>(process)] =
                    events_per_rank[static_cast<std::size_t>(process)] * static_cast<int>(sizeof(EventDescriptor));
            event_byte_displacements[static_cast<std::size_t>(process)] =
                    descriptor_displacements[static_cast<std::size_t>(process)];
        }
    }
    check_mpi(MPI_Scatterv(root_descriptors.data(), event_byte_counts.data(), event_byte_displacements.data(),
                           MPI_BYTE, local_descriptors.data(),
                           local_event_count * static_cast<int>(sizeof(EventDescriptor)), MPI_BYTE,
                           0, MPI_COMM_WORLD), rank, "event descriptor scatter");
    check_mpi(MPI_Scatterv(root_sample_bytes.data(), sample_byte_counts.data(), sample_byte_displacements.data(),
                           MPI_BYTE, local_sample_bytes.data(),
                           local_sample_byte_count, MPI_BYTE,
                           0, MPI_COMM_WORLD), rank, "sample byte scatter");

    std::vector<json> local_feature_rows;
    std::array<std::uint64_t, 7> local_counts{};
    std::uint64_t local_sample_count = 0;
    const double compute_start = MPI_Wtime();
    double local_native_elapsed = 0.0;
    double local_kernel_elapsed = 0.0;
    int local_backend = 0;
    int analysis_ok = 1;
    std::string serialized_features;
    try {
        std::vector<RgFileSample> local_samples;
        std::vector<std::int32_t> sample_event_indices;
        std::size_t byte_offset = 0;
        local_counts[6] = static_cast<std::uint64_t>(local_event_count);
        for (const EventDescriptor &descriptor : local_descriptors) {
            switch (descriptor.event_kind) {
                case EVENT_CREATED: ++local_counts[0]; break;
                case EVENT_MODIFIED: ++local_counts[1]; break;
                case EVENT_DELETED: ++local_counts[2]; break;
                case EVENT_RENAMED: ++local_counts[3]; break;
                default: break;
            }
            if (descriptor.canary_modified != 0) local_counts[5] = 1;
            if (descriptor.sample_present != 0) {
                const std::uint8_t *data = descriptor.sample_size == 0
                        ? nullptr
                        : local_sample_bytes.data() + byte_offset;
                local_samples.push_back(RgFileSample{
                    data,
                    static_cast<std::uint64_t>(descriptor.sample_size),
                    descriptor.baseline_entropy
                });
                sample_event_indices.push_back(descriptor.event_index);
                ++local_sample_count;
                byte_offset += static_cast<std::size_t>(descriptor.sample_size);
            }
        }
        if (byte_offset != local_sample_bytes.size()) fail("partition sample byte count is inconsistent");

        std::vector<RgFileFeatures> local_features(local_samples.size());
        RgExecutionInfo execution{};
        execution.struct_size = static_cast<std::uint32_t>(sizeof(execution));
        const bool use_cuda = rank < requested_gpu_ranks;
        if (use_cuda && rg_cuda_is_available() == 0) {
            fail("CUDA was requested for this rank but no CUDA device is available");
        }
        if (!local_samples.empty()) {
            RgStatus status = RG_STATUS_OK;
            if (use_cuda) {
                RgComputeOptions options{};
                status = rg_default_compute_options(&options);
                if (status == RG_STATUS_OK) {
                    options.flags |= RG_COMPUTE_REQUIRE_CUDA;
                    status = rg_compute_entropy_batch(
                            local_samples.data(), static_cast<std::uint32_t>(local_samples.size()),
                            local_features.data(), &options, &execution);
                }
            } else {
                status = rg_compute_entropy_batch_cpu(
                        local_samples.data(), static_cast<std::uint32_t>(local_samples.size()),
                        local_features.data(), 1, &execution);
            }
            if (status != RG_STATUS_OK) fail(std::string("native entropy analysis: ") + rg_status_string(status));
            local_native_elapsed = execution.elapsed_ms;
            local_kernel_elapsed = execution.kernel_ms;
            local_backend = static_cast<int>(execution.backend);
            if (use_cuda && execution.backend != RG_BACKEND_CUDA) {
                fail("CUDA rank did not report actual CUDA execution");
            }
        }

        for (std::size_t index = 0; index < local_features.size(); ++index) {
            const RgFileFeatures &feature = local_features[index];
            const bool baseline_present = (feature.flags & RG_FEATURE_BASELINE_PRESENT) != 0;
            if (baseline_present && feature.entropy >= kHighEntropyBitsPerByte &&
                feature.entropy_delta >= kHighEntropyDeltaBitsPerByte) {
                ++local_counts[4];
            }
            local_feature_rows.push_back({
                {"eventIndex", sample_event_indices[index]},
                {"sampleBytes", feature.file_size},
                {"entropyBitsPerByte", feature.entropy},
                {"baselinePresent", baseline_present},
                {"entropyDeltaBitsPerByte", feature.entropy_delta},
                {"emptySample", (feature.flags & RG_FEATURE_EMPTY_SAMPLE) != 0}
            });
        }
        serialized_features = json(local_feature_rows).dump();
    } catch (const std::exception &error) {
        std::cerr << "MPI rank " << rank << " native analysis failed: " << error.what() << '\n';
        analysis_ok = 0;
    }
    const double local_elapsed = (MPI_Wtime() - compute_start) * 1000.0;
    int all_analysis_ok = 0;
    check_mpi(MPI_Allreduce(&analysis_ok, &all_analysis_ok, 1, MPI_INT, MPI_MIN, MPI_COMM_WORLD),
              rank, "native analysis status");
    if (!all_analysis_ok) {
        if (rank == 0) std::cerr << "MPI analysis failed on one or more ranks\n";
        MPI_Finalize();
        return 4;
    }
    local_counts[6] = local_sample_count;

    std::array<std::uint64_t, 7> global_counts{};
    check_mpi(MPI_Reduce(local_counts.data(), global_counts.data(),
                         static_cast<int>(local_counts.size()), MPI_UINT64_T, MPI_SUM,
                         0, MPI_COMM_WORLD), rank, "activity feature reduction");
    int local_feature_bytes = static_cast<int>(serialized_features.size());
    std::vector<int> feature_byte_counts(rank == 0 ? static_cast<std::size_t>(rank_count) : 0);
    check_mpi(MPI_Gather(&local_feature_bytes, 1, MPI_INT,
                         feature_byte_counts.data(), 1, MPI_INT, 0, MPI_COMM_WORLD), rank, "feature size gather");

    std::vector<int> feature_displacements;
    std::vector<char> gathered_feature_bytes;
    int gather_ready = 1;
    if (rank == 0) {
        try {
            feature_displacements.resize(static_cast<std::size_t>(rank_count));
            int total = 0;
            for (int process = 0; process < rank_count; ++process) {
                const int count = feature_byte_counts[static_cast<std::size_t>(process)];
                if (count < 0 || count > kMaxInputBytes || total > kMaxInputBytes - count) {
                    fail("gathered feature output exceeds the 1 MiB limit");
                }
                feature_displacements[static_cast<std::size_t>(process)] = total;
                total += count;
            }
            gathered_feature_bytes.resize(static_cast<std::size_t>(total));
        } catch (const std::exception &error) {
            std::cerr << "MPI feature gathering failed: " << error.what() << '\n';
            gather_ready = 0;
        }
    }
    check_mpi(MPI_Bcast(&gather_ready, 1, MPI_INT, 0, MPI_COMM_WORLD), rank, "gather readiness");
    if (!gather_ready) {
        MPI_Finalize();
        return 5;
    }
    check_mpi(MPI_Gatherv(serialized_features.data(), local_feature_bytes, MPI_CHAR,
                          gathered_feature_bytes.data(), feature_byte_counts.data(),
                          feature_displacements.data(), MPI_CHAR, 0, MPI_COMM_WORLD),
              rank, "feature row gather");

    std::array<std::uint64_t, 3> local_loads = {
        static_cast<std::uint64_t>(local_descriptors.size()),
        local_sample_count,
        static_cast<std::uint64_t>(local_sample_bytes.size())
    };
    std::vector<std::uint64_t> all_rank_loads(rank == 0 ? static_cast<std::size_t>(rank_count) * 3 : 0);
    check_mpi(MPI_Gather(local_loads.data(), 3, MPI_UINT64_T,
                         all_rank_loads.data(), 3, MPI_UINT64_T, 0, MPI_COMM_WORLD), rank, "rank work gather");
    std::vector<double> all_rank_elapsed(rank == 0 ? static_cast<std::size_t>(rank_count) : 0);
    check_mpi(MPI_Gather(&local_elapsed, 1, MPI_DOUBLE,
                         all_rank_elapsed.data(), 1, MPI_DOUBLE, 0, MPI_COMM_WORLD), rank, "rank timing gather");
    std::vector<double> all_rank_native_elapsed(rank == 0 ? static_cast<std::size_t>(rank_count) : 0);
    check_mpi(MPI_Gather(&local_native_elapsed, 1, MPI_DOUBLE,
                         all_rank_native_elapsed.data(), 1, MPI_DOUBLE, 0, MPI_COMM_WORLD),
              rank, "native API timing gather");
    std::vector<double> all_rank_kernel_elapsed(rank == 0 ? static_cast<std::size_t>(rank_count) : 0);
    check_mpi(MPI_Gather(&local_kernel_elapsed, 1, MPI_DOUBLE,
                         all_rank_kernel_elapsed.data(), 1, MPI_DOUBLE, 0, MPI_COMM_WORLD),
              rank, "CUDA kernel timing gather");
    std::vector<int> all_rank_backend(rank == 0 ? static_cast<std::size_t>(rank_count) : 0);
    check_mpi(MPI_Gather(&local_backend, 1, MPI_INT,
                         all_rank_backend.data(), 1, MPI_INT, 0, MPI_COMM_WORLD),
              rank, "rank backend gather");

    int exit_code = 0;
    if (rank == 0) {
        try {
            std::vector<json> feature_rows;
            for (int process = 0; process < rank_count; ++process) {
                const int count = feature_byte_counts[static_cast<std::size_t>(process)];
                const int displacement = feature_displacements[static_cast<std::size_t>(process)];
                const std::string rank_json(gathered_feature_bytes.data() + displacement,
                                            static_cast<std::size_t>(count));
                const json rows = json::parse(rank_json);
                if (!rows.is_array()) fail("MPI rank returned malformed feature rows");
                for (const json &row : rows) feature_rows.push_back(row);
            }
            std::sort(feature_rows.begin(), feature_rows.end(), [](const json &left, const json &right) {
                return left.at("eventIndex").get<int>() < right.at("eventIndex").get<int>();
            });
            if (feature_rows.size() != global_counts[6]) fail("MPI ranks returned an inconsistent sample count");
            const json output = make_output(feature_rows,
                                            std::vector<std::uint64_t>(global_counts.begin(), global_counts.end()),
                                            all_rank_elapsed, all_rank_native_elapsed, all_rank_kernel_elapsed,
                                            all_rank_backend, all_rank_loads, rank_count, requested_gpu_ranks,
                                            root_sample_bytes.size());
            const json response = {
                {"schemaVersion", 1},
                {"analysisMode", "NATIVE"},
                {"engine", "ransomguard-mpi-c-api-v1"},
                {"detectionPerformed", true},
                {"synthetic", false},
                {"output", output}
            };
            std::cout << response.dump() << '\n';
        } catch (const std::exception &error) {
            std::cerr << "MPI analysis result failed: " << error.what() << '\n';
            exit_code = 5;
        }
    }
    check_mpi(MPI_Bcast(&exit_code, 1, MPI_INT, 0, MPI_COMM_WORLD), rank, "result status broadcast");
    MPI_Finalize();
    return exit_code;
}

} // namespace

int main(int argc, char **argv) {
    const int init_status = MPI_Init(&argc, &argv);
    if (init_status != MPI_SUCCESS) return 1;

    int rank = 0;
    int rank_count = 1;
    MPI_Comm_rank(MPI_COMM_WORLD, &rank);
    MPI_Comm_size(MPI_COMM_WORLD, &rank_count);
    MPI_Comm_set_errhandler(MPI_COMM_WORLD, MPI_ERRORS_RETURN);

    int requested_gpu_ranks = 0;
    bool json_stdin = false;
    bool arguments_valid = true;
    try {
        for (int index = 1; index < argc; ++index) {
            const std::string argument(argv[index]);
            if (argument == "--json-stdin") {
                json_stdin = true;
            } else if (argument == "--gpu-ranks" && index + 1 < argc) {
                const std::string count(argv[++index]);
                std::size_t parsed = 0;
                const unsigned long value = std::stoul(count, &parsed);
                if (parsed != count.size() || value > static_cast<unsigned long>(rank_count)) {
                    arguments_valid = false;
                } else {
                    requested_gpu_ranks = static_cast<int>(value);
                }
            } else {
                arguments_valid = false;
            }
        }
    } catch (...) {
        arguments_valid = false;
    }
    if (!json_stdin || !arguments_valid) {
        if (rank == 0) std::cerr << "usage: rg_mpi_json_worker --json-stdin [--gpu-ranks 0..rank-count]\n";
        MPI_Finalize();
        return 2;
    }

    return run_worker(rank, rank_count, requested_gpu_ranks);
}
