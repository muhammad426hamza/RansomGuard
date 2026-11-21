# CUDA Integration Handover

## Status

No CUDA code, native library, JNI bridge, or GPU result is part of the current build. The CUDA Toolkit and `nvcc` availability have not been verified in this execution environment. The driver alone is not sufficient evidence that the development toolkit is installed.

## Proposed integration sequence

1. Coordinate the exact C API, input layout, output layout, ownership rules, supported feature set, and error codes with Person 2.
2. Keep Java event parsing and persistence independent of CUDA. Pass only validated, bounded feature batches to the native boundary.
3. Start with CPU reference calculations for entropy/features and verify CUDA output against them on synthetic benign inputs.
4. Add batch entropy, feature extraction, and multi-indicator behavioral risk scoring. Do not treat entropy alone as a ransomware verdict.
5. Measure CPU and GPU time with the same data, batch sizes, warm-up policy, and device. Include transfer and startup overhead where relevant.

## Native boundary requirements

Before integration, specify a versioned C ABI such as an agreed `analyze_batch` entry point, fixed-width numeric types, explicit buffer lengths, result count, status code, and ownership. Do not implement a guessed signature. Prefer a native service if CUDA/OpenMPI runtime isolation proves simpler than JNI on Windows.

No native feature should be marked operational until it has compiled and run against the target toolkit and GPU. Record actual compiler, CUDA toolkit, driver, GPU model, test data, and measurements in the development status.
