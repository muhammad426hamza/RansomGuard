#include "rg_cuda_api.h"

#include <cmath>

namespace {

float clamp01(double value) noexcept {
    if (value <= 0.0) {
        return 0.0f;
    }
    if (value >= 1.0) {
        return 1.0f;
    }
    return static_cast<float>(value);
}

bool valid_config(const RgRiskConfig &config) noexcept {
    const float values[] = {
        config.modification_count_threshold,
        config.create_delete_count_threshold,
        config.rename_count_threshold,
        config.high_entropy_change_threshold,
        config.positive_entropy_delta_threshold,
        config.modification_weight,
        config.create_delete_weight,
        config.rename_weight,
        config.entropy_rise_weight,
        config.high_entropy_weight,
        config.medium_score_threshold,
        config.high_score_threshold,
        config.critical_score_threshold,
        config.canary_score
    };
    for (float value : values) {
        if (!std::isfinite(value)) {
            return false;
        }
    }

    const double total_weight =
        static_cast<double>(config.modification_weight) +
        static_cast<double>(config.create_delete_weight) +
        static_cast<double>(config.rename_weight) +
        static_cast<double>(config.entropy_rise_weight) +
        static_cast<double>(config.high_entropy_weight);

    return config.modification_count_threshold > 0.0f &&
        config.create_delete_count_threshold > 0.0f &&
        config.rename_count_threshold > 0.0f &&
        config.high_entropy_change_threshold > 0.0f &&
        config.positive_entropy_delta_threshold > 0.0f &&
        config.modification_weight >= 0.0f &&
        config.create_delete_weight >= 0.0f &&
        config.rename_weight >= 0.0f &&
        config.entropy_rise_weight >= 0.0f &&
        config.high_entropy_weight >= 0.0f &&
        total_weight > 0.0 &&
        config.medium_score_threshold > 0.0f &&
        config.medium_score_threshold < config.high_score_threshold &&
        config.high_score_threshold < config.critical_score_threshold &&
        config.critical_score_threshold <= 100.0f &&
        config.canary_score >= config.critical_score_threshold &&
        config.canary_score <= 100.0f;
}

float points_for(double value, double threshold, double weight, double total_weight) noexcept {
    return static_cast<float>(clamp01(value / threshold) * (weight / total_weight) * 100.0);
}

} // namespace

extern "C" {

RgStatus rg_default_risk_config(RgRiskConfig *out_config) {
    if (out_config == nullptr) {
        return RG_ERROR_INVALID_ARGUMENT;
    }
    RgRiskConfig config{};
    config.struct_size = static_cast<uint32_t>(sizeof(RgRiskConfig));
    config.modification_count_threshold = 100.0f;
    config.create_delete_count_threshold = 40.0f;
    config.rename_count_threshold = 20.0f;
    config.high_entropy_change_threshold = 5.0f;
    config.positive_entropy_delta_threshold = 1.5f;
    config.modification_weight = 25.0f;
    config.create_delete_weight = 20.0f;
    config.rename_weight = 10.0f;
    config.entropy_rise_weight = 25.0f;
    config.high_entropy_weight = 20.0f;
    config.medium_score_threshold = 25.0f;
    config.high_score_threshold = 50.0f;
    config.critical_score_threshold = 80.0f;
    config.canary_score = 100.0f;
    *out_config = config;
    return RG_STATUS_OK;
}

RgStatus rg_score_activity_window(
    const RgActivityMetrics *metrics,
    const RgRiskConfig *config,
    RgRiskResult *out_result) {
    if (metrics == nullptr || out_result == nullptr) {
        return RG_ERROR_INVALID_ARGUMENT;
    }

    RgRiskConfig effective{};
    if (config == nullptr) {
        rg_default_risk_config(&effective);
    } else {
        if (config->struct_size < sizeof(RgRiskConfig)) {
            return RG_ERROR_INVALID_OPTIONS;
        }
        effective = *config;
    }
    if (!valid_config(effective)) {
        return RG_ERROR_INVALID_OPTIONS;
    }

    if (metrics->is_canary_modified > 1 ||
        !std::isfinite(metrics->mean_entropy) ||
        !std::isfinite(metrics->max_entropy) ||
        !std::isfinite(metrics->mean_entropy_delta) ||
        metrics->mean_entropy < 0.0f || metrics->mean_entropy > 8.0f ||
        metrics->max_entropy < metrics->mean_entropy ||
        metrics->max_entropy > 8.0f ||
        metrics->mean_entropy_delta < -8.0f ||
        metrics->mean_entropy_delta > 8.0f) {
        return RG_ERROR_INVALID_ARGUMENT;
    }

    const double total_weight =
        static_cast<double>(effective.modification_weight) +
        static_cast<double>(effective.create_delete_weight) +
        static_cast<double>(effective.rename_weight) +
        static_cast<double>(effective.entropy_rise_weight) +
        static_cast<double>(effective.high_entropy_weight);

    const double create_delete_count =
        static_cast<double>(metrics->create_count) + static_cast<double>(metrics->delete_count);

    RgRiskResult result{};
    result.modification_points = points_for(
        metrics->modify_count,
        effective.modification_count_threshold,
        effective.modification_weight,
        total_weight);
    result.create_delete_points = points_for(
        create_delete_count,
        effective.create_delete_count_threshold,
        effective.create_delete_weight,
        total_weight);
    result.rename_points = points_for(
        metrics->inferred_rename_count,
        effective.rename_count_threshold,
        effective.rename_weight,
        total_weight);
    result.entropy_rise_points = points_for(
        metrics->mean_entropy_delta > 0.0f ? metrics->mean_entropy_delta : 0.0,
        effective.positive_entropy_delta_threshold,
        effective.entropy_rise_weight,
        total_weight);
    result.high_entropy_points = points_for(
        metrics->high_entropy_change_count,
        effective.high_entropy_change_threshold,
        effective.high_entropy_weight,
        total_weight);

    if (metrics->modify_count > 0 && effective.modification_weight > 0.0f) {
        result.reason_flags |= RG_REASON_MODIFICATION_BURST;
    }
    if (create_delete_count > 0.0 && effective.create_delete_weight > 0.0f) {
        result.reason_flags |= RG_REASON_CREATE_DELETE_BURST;
    }
    if (metrics->inferred_rename_count > 0 && effective.rename_weight > 0.0f) {
        result.reason_flags |= RG_REASON_RENAME_BURST;
    }
    if (metrics->mean_entropy_delta > 0.0f && effective.entropy_rise_weight > 0.0f) {
        result.reason_flags |= RG_REASON_ENTROPY_RISE;
    }
    if (metrics->high_entropy_change_count > 0 && effective.high_entropy_weight > 0.0f) {
        result.reason_flags |= RG_REASON_HIGH_ENTROPY_CHANGE;
    }

    double score =
        static_cast<double>(result.modification_points) +
        static_cast<double>(result.create_delete_points) +
        static_cast<double>(result.rename_points) +
        static_cast<double>(result.entropy_rise_points) +
        static_cast<double>(result.high_entropy_points);

    if (metrics->is_canary_modified != 0) {
        result.reason_flags |= RG_REASON_CANARY_MODIFIED;
        if (score < effective.canary_score) {
            result.canary_points = static_cast<float>(effective.canary_score - score);
            score = effective.canary_score;
        }
    }

    if (score < 0.0) {
        score = 0.0;
    } else if (score > 100.0) {
        score = 100.0;
    }
    result.score = static_cast<float>(score);

    if (result.score >= effective.critical_score_threshold) {
        result.severity = RG_SEVERITY_CRITICAL;
    } else if (result.score >= effective.high_score_threshold) {
        result.severity = RG_SEVERITY_HIGH;
    } else if (result.score >= effective.medium_score_threshold) {
        result.severity = RG_SEVERITY_MEDIUM;
    } else {
        result.severity = RG_SEVERITY_LOW;
    }

    *out_result = result;
    return RG_STATUS_OK;
}

const char *rg_reason_name(uint64_t single_reason_flag) {
    switch (single_reason_flag) {
        case RG_REASON_MODIFICATION_BURST: return "rapid file modifications";
        case RG_REASON_CREATE_DELETE_BURST: return "rapid file creation or deletion";
        case RG_REASON_RENAME_BURST: return "frequent inferred renames";
        case RG_REASON_ENTROPY_RISE: return "positive entropy change";
        case RG_REASON_HIGH_ENTROPY_CHANGE: return "high-entropy file changes";
        case RG_REASON_CANARY_MODIFIED: return "canary file modified";
        default: return nullptr;
    }
}

} // extern "C"
