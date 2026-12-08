#include "rg_cuda_api.h"

#include <nlohmann/json.hpp>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <iostream>
#include <stdexcept>
#include <string>
#include <vector>

namespace {

using json = nlohmann::json;

constexpr std::size_t kMaxInputBytes = 1024 * 1024;
constexpr std::size_t kMaxEvents = 500;
constexpr std::size_t kMaxFeatureRows = 128;
constexpr std::size_t kMaxSampleBytes = 16 * 1024;
constexpr std::size_t kMaxTotalSampleBytes = 8 * 1024 * 1024;
constexpr float kHighEntropyBitsPerByte = 6.5f;
constexpr float kHighEntropyDeltaBitsPerByte = 0.5f;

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

    if (decoded.size() > kMaxSampleBytes) {
        fail("decoded sample exceeds the 16 KiB endpoint sample limit");
    }
    return decoded;
}

std::string read_bounded_line() {
    std::string input;
    input.reserve(4096);
    char value = 0;
    while (std::cin.get(value)) {
        if (value == '\n') break;
        if (input.size() == kMaxInputBytes) fail("request exceeds the 1 MiB input limit");
        if (value != '\r') input.push_back(value);
    }
    if (input.empty()) fail("request is empty");
    return input;
}

std::string backend_name(std::uint32_t backend) {
    switch (backend) {
        case RG_BACKEND_CPU_SERIAL: return "CPU_SERIAL";
        case RG_BACKEND_CPU_PARALLEL: return "CPU_PARALLEL";
        case RG_BACKEND_CUDA: return "CUDA";
        case RG_BACKEND_UNAVAILABLE: return "UNAVAILABLE";
        default: return "NOT_RUN";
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

void increment(std::uint32_t &count) {
    if (count == UINT32_MAX) fail("event count exceeds native API limits");
    ++count;
}

json process_request(const json &request, bool force_cpu, bool require_cuda,
                     std::uint32_t cpu_worker_count) {
    if (!request.is_object() || request.value("schemaVersion", 0) != 1 ||
        request.value("messageType", std::string()) != "ANALYSIS_REQUEST" ||
        !request.contains("events") || !request.at("events").is_array()) {
        fail("request must be a version 1 ANALYSIS_REQUEST with an events array");
    }

    const json &events = request.at("events");
    if (events.size() > kMaxEvents) fail("request has more than 500 events");

    RgActivityMetrics metrics{};
    std::vector<std::vector<std::uint8_t>> sample_storage;
    std::vector<RgFileSample> samples;
    std::vector<std::size_t> sample_event_indices;
    sample_storage.reserve(events.size());
    samples.reserve(events.size());
    sample_event_indices.reserve(events.size());
    std::size_t total_sample_bytes = 0;

    for (std::size_t index = 0; index < events.size(); ++index) {
        const json &event = events.at(index);
        if (!event.is_object() || !event.contains("eventType") || !event.at("eventType").is_string()) {
            fail("each event must have a string eventType");
        }
        const std::string event_type = event.at("eventType").get<std::string>();
        if (event_type == "FILE_CREATED") increment(metrics.create_count);
        else if (event_type == "FILE_MODIFIED") increment(metrics.modify_count);
        else if (event_type == "FILE_DELETED") increment(metrics.delete_count);
        else if (event_type == "FILE_RENAMED") increment(metrics.inferred_rename_count);
        else if (event_type != "ENDPOINT_CONNECTED" && event_type != "ENDPOINT_DISCONNECTED" &&
                 event_type != "SUSPICIOUS_ACTIVITY") {
            fail("eventType is not supported by the native worker");
        }

        if (!event.contains("payloadJson") || !event.at("payloadJson").is_string()) {
            fail("event payloadJson must be a serialized JSON object");
        }
        json payload = json::parse(event.at("payloadJson").get<std::string>());
        if (!payload.is_object()) fail("event payloadJson must decode to a JSON object");

        if (event_type == "FILE_MODIFIED" && payload.value("isCanary", false)) {
            metrics.is_canary_modified = 1;
        }

        if (!payload.contains("sampleBase64")) continue;
        if (!payload.at("sampleBase64").is_string()) fail("sampleBase64 must be a string");
        std::vector<std::uint8_t> bytes = decode_base64(payload.at("sampleBase64").get<std::string>());
        if (bytes.size() > kMaxTotalSampleBytes - total_sample_bytes) {
            fail("decoded samples exceed the 8 MiB request limit");
        }
        total_sample_bytes += bytes.size();

        float baseline = RG_NO_BASELINE_ENTROPY;
        if (payload.contains("baselineEntropy")) {
            if (!payload.at("baselineEntropy").is_number()) fail("baselineEntropy must be numeric");
            const double baseline_value = payload.at("baselineEntropy").get<double>();
            if (!std::isfinite(baseline_value) || baseline_value < 0.0 || baseline_value > 8.0) {
                fail("baselineEntropy must be between 0 and 8");
            }
            baseline = static_cast<float>(baseline_value);
        }

        sample_storage.push_back(std::move(bytes));
        const auto &storage = sample_storage.back();
        samples.push_back(RgFileSample{
            storage.empty() ? nullptr : storage.data(),
            static_cast<std::uint64_t>(storage.size()),
            baseline
        });
        sample_event_indices.push_back(index);
    }

    std::vector<RgFileFeatures> features(samples.size());
    RgExecutionInfo execution{};
    execution.struct_size = static_cast<std::uint32_t>(sizeof(execution));
    if (!samples.empty()) {
        RgComputeOptions options{};
        RgStatus status = rg_default_compute_options(&options);
        if (status != RG_STATUS_OK) fail(std::string("native options: ") + rg_status_string(status));
        if (force_cpu) {
            status = rg_compute_entropy_batch_cpu(samples.data(), static_cast<std::uint32_t>(samples.size()),
                                                  features.data(), cpu_worker_count, &execution);
        } else {
            if (require_cuda) options.flags |= RG_COMPUTE_REQUIRE_CUDA;
            status = rg_compute_entropy_batch(samples.data(), static_cast<std::uint32_t>(samples.size()),
                                              features.data(), &options, &execution);
        }
        if (status != RG_STATUS_OK) fail(std::string("native entropy analysis: ") + rg_status_string(status));

        double entropy_sum = 0.0;
        double delta_sum = 0.0;
        std::size_t delta_samples = 0;
        float max_entropy = 0.0f;
        for (const RgFileFeatures &feature : features) {
            entropy_sum += feature.entropy;
            if (feature.flags & RG_FEATURE_BASELINE_PRESENT) {
                delta_sum += feature.entropy_delta;
                ++delta_samples;
                if (feature.entropy >= kHighEntropyBitsPerByte &&
                    feature.entropy_delta >= kHighEntropyDeltaBitsPerByte) {
                    increment(metrics.high_entropy_change_count);
                }
            }
            if (feature.entropy > max_entropy) max_entropy = feature.entropy;
        }
        metrics.mean_entropy = static_cast<float>(entropy_sum / features.size());
        metrics.max_entropy = max_entropy;
        metrics.mean_entropy_delta = delta_samples == 0
                ? 0.0f
                : static_cast<float>(delta_sum / delta_samples);
    }

    RgRiskConfig risk_config{};
    RgStatus status = rg_default_risk_config(&risk_config);
    if (status != RG_STATUS_OK) fail(std::string("native risk config: ") + rg_status_string(status));
    RgRiskResult risk{};
    status = rg_score_activity_window(&metrics, &risk_config, &risk);
    if (status != RG_STATUS_OK) fail(std::string("native risk scoring: ") + rg_status_string(status));

    json feature_rows = json::array();
    const std::size_t returned_feature_count = std::min(features.size(), kMaxFeatureRows);
    for (std::size_t sample_index = 0; sample_index < returned_feature_count; ++sample_index) {
        const RgFileFeatures &feature = features[sample_index];
        feature_rows.push_back({
            {"eventIndex", sample_event_indices[sample_index]},
            {"sampleBytes", feature.file_size},
            {"entropyBitsPerByte", feature.entropy},
            {"baselinePresent", (feature.flags & RG_FEATURE_BASELINE_PRESENT) != 0},
            {"entropyDeltaBitsPerByte", feature.entropy_delta},
            {"emptySample", (feature.flags & RG_FEATURE_EMPTY_SAMPLE) != 0}
        });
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

    json output = {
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
            {"sampleCount", samples.size()},
            {"sampleBytes", total_sample_bytes},
            {"meanEntropyBitsPerByte", metrics.mean_entropy},
            {"maxEntropyBitsPerByte", metrics.max_entropy},
            {"meanEntropyDeltaBitsPerByte", metrics.mean_entropy_delta},
            {"highEntropyChangeCount", metrics.high_entropy_change_count}
        }},
        {"execution", {
            {"backend", backend_name(execution.backend)},
            {"workerCount", execution.worker_count},
            {"processingUnits", execution.processing_units},
            {"elapsedMillis", execution.elapsed_ms},
            {"kernelMillis", execution.kernel_ms}
        }},
        {"features", std::move(feature_rows)},
        {"featureCount", features.size()},
        {"featureRowsTruncated", features.size() > kMaxFeatureRows},
        {"risk", {
            {"score", risk.score},
            {"severity", severity_name(risk.severity)},
            {"reasons", std::move(reasons)},
            {"reasonFlags", risk.reason_flags},
            {"modelCalibration", "starter classroom thresholds; not validated for production"}
        }}
    };

    return {
        {"schemaVersion", 1},
        {"analysisMode", "NATIVE"},
        {"engine", "ransomguard-c-api-v1"},
        {"detectionPerformed", true},
        {"synthetic", false},
        {"output", std::move(output)}
    };
}

} // namespace

int main(int argc, char **argv) {
    bool force_cpu = false;
    bool require_cuda = false;
    std::uint32_t cpu_worker_count = 0;
    try {
        for (int index = 1; index < argc; ++index) {
            const std::string argument(argv[index]);
            if (argument == "--json-stdin") continue;
            if (argument == "--require-cuda") {
                require_cuda = true;
                continue;
            }
            if (argument == "--cpu-workers" && index + 1 < argc) {
                const std::string count(argv[++index]);
                std::size_t parsed = 0;
                const unsigned long value = std::stoul(count, &parsed);
                if (parsed != count.size() || value == 0 || value > 256) {
                    fail("--cpu-workers must be an integer from 1 to 256");
                }
                force_cpu = true;
                cpu_worker_count = static_cast<std::uint32_t>(value);
                continue;
            }
            fail("usage: rg_json_worker [--json-stdin] [--require-cuda | --cpu-workers 1..256]");
        }
        if (force_cpu && require_cuda) fail("--require-cuda cannot be combined with --cpu-workers");
        const std::string input = read_bounded_line();
        const json request = json::parse(input);
        std::cout << process_request(request, force_cpu, require_cuda, cpu_worker_count).dump() << '\n';
        return 0;
    } catch (const std::exception &exception) {
        std::cerr << "Native analysis request failed: " << exception.what() << '\n';
        return 2;
    }
}
