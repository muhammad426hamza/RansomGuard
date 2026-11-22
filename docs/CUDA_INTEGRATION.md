# CUDA Integration Handover

## Status

No CUDA kernel, JNI bridge, or native detector has been compiled or run. The Java master has an AnalysisTaskService, a DetectionEngine seam, a labelled synthetic engine, and bounded external-process adapters. These define where a real detector can be connected without changing TCP event formats or durable task storage.

The inspected development environment did not expose nvcc, mpiexec, mpirun, mpicc, or CMake. A driver installation alone does not demonstrate that the CUDA toolkit or a native build toolchain is available.

## Integration plan

1. Coordinate with Person 2 on exact input features, output features, risk score semantics, supported event types, and versioning.
2. Agree either a versioned C ABI or a standalone process JSON protocol. Define buffer lengths, data ownership, error codes, timeout behavior, and result schema before implementing a binding.
3. Keep Java event parsing, task persistence, and result collection independent from CUDA. Send only validated, bounded inputs through DetectionEngine.
4. Implement batch entropy and feature extraction, then multi-indicator behavioral risk scoring. Entropy alone is not proof of ransomware.
5. Compare the native engine with a CPU reference using synthetic, harmless data and identical feature inputs.
6. Measure CPU and GPU separately with warm-up, repeated trials, and data transfer/startup overhead included.

## Existing Java seam

- DetectionEngine processes a bounded AnalysisTaskRecord and returns a structured AnalysisResult.
- MockDetectionEngine emits an explicitly synthetic result with detectionPerformed: false.
- JsonLineProcessAdapter starts a configured executable without invoking a shell, bounds concurrency/input/output and elapsed time, and captures stdout and stderr separately.
- ExternalProcessDetectionEngine validates a one-line versioned native result.
- OpenMpiProcessAdapter is an optional launcher wrapper around the same process boundary; it does not claim to implement CUDA or MPI.

The result collector requires an explicit analysisMode, engine name, synthetic flag, and detectionPerformed flag. Simulated results must be synthetic and cannot claim detection. Results do not automatically become alerts; an agreed risk model must explicitly create an alert through AlertRepository.

## Validation before claiming native integration

Confirm the toolkit and compiler versions on the target Windows machine. Compile and run a harmless test engine on the target GPU, compare output against the CPU reference, then record GPU model, driver, toolkit, feature schema, test input, timings, throughput, and output validation. Do not mark CUDA operational until those steps pass.
