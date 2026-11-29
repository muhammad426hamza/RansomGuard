#ifndef RANSOMGUARD_RG_CUDA_API_H
#define RANSOMGUARD_RG_CUDA_API_H

#include <stdint.h>

#if defined(_WIN32) || defined(__CYGWIN__)
  #if defined(RG_CUDA_BUILD)
    #define RG_API __declspec(dllexport)
  #else
    #define RG_API __declspec(dllimport)
  #endif
#else
  #define RG_API __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

#define RG_API_VERSION_MAJOR 1
#define RG_API_VERSION_MINOR 0
#define RG_NO_BASELINE_ENTROPY (-1.0f)

typedef enum RgStatus {
    RG_STATUS_OK = 0,
    RG_ERROR_INVALID_ARGUMENT = 1,
    RG_ERROR_INVALID_OPTIONS = 2,
    RG_ERROR_OUT_OF_MEMORY = 3,
    RG_ERROR_CUDA_UNAVAILABLE = 4,
    RG_ERROR_CUDA = 5,
    RG_ERROR_RESOURCE_LIMIT = 6,
    RG_ERROR_UNSUPPORTED = 7,
    RG_ERROR_INTERNAL = 8
} RgStatus;

typedef enum RgExecutionBackend {
    RG_BACKEND_CPU_SERIAL = 1,
    RG_BACKEND_CPU_PARALLEL = 2,
    RG_BACKEND_CUDA = 3,
    RG_BACKEND_UNAVAILABLE = 4
} RgExecutionBackend;

typedef enum RgSeverity {
    RG_SEVERITY_LOW = 0,
    RG_SEVERITY_MEDIUM = 1,
    RG_SEVERITY_HIGH = 2,
    RG_SEVERITY_CRITICAL = 3
} RgSeverity;

#define RG_COMPUTE_FORCE_CPU       UINT32_C(0x00000001)
#define RG_COMPUTE_REQUIRE_CUDA    UINT32_C(0x00000002)

#define RG_FEATURE_EMPTY_SAMPLE       UINT32_C(0x00000001)
#define RG_FEATURE_BASELINE_PRESENT  UINT32_C(0x00000002)
#define RG_FEATURE_INVALID_SAMPLE    UINT32_C(0x00000004)

#define RG_REASON_MODIFICATION_BURST  (UINT64_C(1) << 0)
#define RG_REASON_CREATE_DELETE_BURST (UINT64_C(1) << 1)
#define RG_REASON_RENAME_BURST        (UINT64_C(1) << 2)
#define RG_REASON_ENTROPY_RISE        (UINT64_C(1) << 3)
#define RG_REASON_HIGH_ENTROPY_CHANGE (UINT64_C(1) << 4)
#define RG_REASON_CANARY_MODIFIED     (UINT64_C(1) << 5)

typedef struct RgFileSample {
    const uint8_t *data;
    uint64_t byte_size;
    /* Use RG_NO_BASELINE_ENTROPY when no prior entropy measurement exists. */
    float baseline_entropy;
} RgFileSample;

typedef struct RgFileFeatures {
    uint64_t file_size;
    /* Exact byte counts for values 0 through 255. */
    uint64_t byte_frequency[256];
    float entropy;
    float entropy_delta;
    uint32_t flags;
    uint32_t reserved;
} RgFileFeatures;

typedef struct RgComputeOptions {
    uint32_t struct_size;
    uint32_t flags;
    /* Zero selects the documented default limit (256 MiB). UINT64_MAX disables it. */
    uint64_t max_batch_bytes;
    /* Zero selects the default CUDA launch chunk size (4096 samples). */
    uint32_t max_samples_per_launch;
    /* Zero selects 256; valid explicit values are powers of two from 32 to 1024. */
    uint32_t cuda_threads_per_sample;
    /* Zero selects the detected hardware thread count for CPU fallback. */
    uint32_t cpu_worker_count;
    uint32_t reserved;
} RgComputeOptions;

typedef struct RgExecutionInfo {
    uint32_t struct_size;
    uint32_t backend;
    uint32_t worker_count;
    uint32_t reserved;
    uint64_t sample_count;
    uint64_t input_bytes;
    uint64_t processing_units;
    double elapsed_ms;
    /* CUDA kernel time only. Zero for CPU execution. */
    double kernel_ms;
} RgExecutionInfo;

typedef struct RgActivityMetrics {
    uint32_t create_count;
    uint32_t modify_count;
    uint32_t delete_count;
    uint32_t inferred_rename_count;
    uint32_t high_entropy_change_count;
    uint32_t is_canary_modified;
    float mean_entropy;
    float max_entropy;
    float mean_entropy_delta;
} RgActivityMetrics;

typedef struct RgRiskConfig {
    uint32_t struct_size;
    uint32_t reserved;
    /* Saturation thresholds: reaching one threshold earns the full indicator weight. */
    float modification_count_threshold;
    float create_delete_count_threshold;
    float rename_count_threshold;
    float high_entropy_change_threshold;
    float positive_entropy_delta_threshold;
    /* Relative indicator weights; they are normalized to a total of 100 points. */
    float modification_weight;
    float create_delete_weight;
    float rename_weight;
    float entropy_rise_weight;
    float high_entropy_weight;
    /* Score boundaries, ordered: medium < high < critical. */
    float medium_score_threshold;
    float high_score_threshold;
    float critical_score_threshold;
    /* Canary events raise the score to at least this configurable value. */
    float canary_score;
} RgRiskConfig;

typedef struct RgRiskResult {
    float score;
    uint32_t severity;
    uint32_t reserved;
    uint64_t reason_flags;
    /* Per-indicator point contributions. The six values sum to score, except that
       a canary floor can raise score above their sum. */
    float modification_points;
    float create_delete_points;
    float rename_points;
    float entropy_rise_points;
    float high_entropy_points;
    float canary_points;
} RgRiskResult;

/* All input and output memory remains owned by the caller. Each non-empty sample
   must point to at least byte_size readable bytes. Output arrays must hold
   sample_count elements and must not overlap the inputs or each other.
   Empty samples may use data == NULL and produce entropy 0.0. */
RG_API RgStatus rg_compute_entropy_batch(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    const RgComputeOptions *options,
    RgExecutionInfo *out_execution_info);

/* CPU reference. worker_count == 1 is serial; zero selects hardware concurrency.
   The CPU implementation always returns full histograms. */
RG_API RgStatus rg_compute_entropy_batch_cpu(
    const RgFileSample *samples,
    uint32_t sample_count,
    RgFileFeatures *out_features,
    uint32_t worker_count,
    RgExecutionInfo *out_execution_info);

/* Scores already aggregated activity metrics. A NULL config selects defaults. */
RG_API RgStatus rg_score_activity_window(
    const RgActivityMetrics *metrics,
    const RgRiskConfig *config,
    RgRiskResult *out_result);

RG_API RgStatus rg_default_compute_options(RgComputeOptions *out_options);
RG_API RgStatus rg_default_risk_config(RgRiskConfig *out_config);
RG_API const char *rg_status_string(RgStatus status);
/* Pass exactly one RG_REASON_* flag. The returned string is static and library-owned. */
RG_API const char *rg_reason_name(uint64_t single_reason_flag);
/* Returns 1 if a CUDA device is available to this process, otherwise 0. */
RG_API uint32_t rg_cuda_is_available(void);

#ifdef __cplusplus
} /* extern "C" */
#endif

#endif /* RANSOMGUARD_RG_CUDA_API_H */
