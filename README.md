# RansomGuard

GPU-Accelerated Distributed Ransomware Early Detection and Behavioral Analysis System

RansomGuard is a defensive academic prototype. Its Java 21 backend accepts the legacy endpoint hello and versioned event batches over a local TCP connection, validates and persists accepted events in SQLite, and creates durable analysis tasks for file-activity batches. Registered workers claim tasks and report validated results over a versioned REST API.

The default worker is explicitly a simulation. `PROCESS` invokes the bounded C++ JSON worker through the native C ABI; `OPENMPI` distributes endpoint-supplied samples across repository-managed OpenMPI CPU ranks; `MSMPI` runs the corresponding CPU worker through Microsoft MPI on Windows; and `MSMPI_CUDA` assigns a configured number of ranks (one by default) to required CUDA execution. `OPENMPI_SIMULATED` remains a separate synthetic comparison and never claims detection. The Windows CUDA 13.5 build and CUDA/MPI parity paths have been compiled and exercised on the RTX A2000. Native results are experimental risk signals, not malware verdicts, and results do not automatically create alerts.

## Backend quick start

See docs/SETUP_GUIDE.md for prerequisites and PowerShell commands, and docs/TEAMMATE_SETUP.md for a clean-checkout verification procedure. From java-application, build and verify:

    mvn clean verify

Run the executable JAR:

    java -jar target/ransomguard-server-1.0.0.jar

The HTTP API binds to loopback port 8080, and the existing TCP listener stays on loopback port 5050. By default, SQLite is created at java-application/data/ransomguard.db.

## API

The versioned REST API provides:

- GET /api/v1/health
- GET /api/v1/endpoints, /events, and /alerts
- GET /api/v1/statistics
- GET /api/v1/analysis-results for a paginated list of persisted worker results without task input/sample bytes
- Worker registration and heartbeat routes under /api/v1/workers
- Task listing, claims, results, and attempt history under /api/v1/tasks and /api/v1/workers/{workerId}/tasks

List routes use bounded limit and offset pagination. See docs/API_SPECIFICATION.md.

The sample endpoint client sends the original legacy hello by default. Pass --batch to send a harmless synthetic versioned batch. See the setup guide for a local simulated worker and benchmark commands.

## Technical documentation

- Architecture: docs/ARCHITECTURE.md
- Event schema and TCP protocol: docs/EVENT_SCHEMA.md
- Database schema: docs/DATABASE_SCHEMA.md
- API specification: docs/API_SPECIFICATION.md
- Worker registry and heartbeats: docs/worker-registry.md
- Distributed task management: docs/distributed-task-management.md
- Distributed processing design: docs/DISTRIBUTED_DESIGN.md
- OpenMPI integration boundary: docs/openmpi-integration.md
- Repository-managed MPI worker and build/tests: native/mpi/README.md
- Native C ABI and MPI handoff: docs/NATIVE_ENGINE_HANDOFF.md
- CUDA integration handover: docs/CUDA_INTEGRATION.md
- Benchmark results and limits: docs/performance-benchmarks.md
- Native CPU/MPI measurements: docs/native-analysis-benchmarks.md
- Safe end-to-end demonstration: docs/FINAL_DEMONSTRATION.md
- Viva and design explanation: docs/VIVA_GUIDE.md
- Testing guide: docs/testing-guide.md
- Setup guide: docs/SETUP_GUIDE.md
- Teammate clean-checkout and toolchain verification: docs/TEAMMATE_SETUP.md
- Development status: docs/DEVELOPMENT_STATUS.md
- Integration evidence and remaining blockers: docs/INTEGRATION_PROGRESS.md
