# RansomGuard

GPU-Accelerated Distributed Ransomware Early Detection and Behavioral Analysis System

RansomGuard is a defensive academic prototype. Its Java 21 backend accepts the legacy endpoint hello and versioned event batches over a local TCP connection, validates and persists accepted events in SQLite, and creates durable analysis tasks for file-activity batches. Registered workers claim tasks and report validated results over a versioned REST API.

The included worker is explicitly a simulation. It generates synthetic results and does not perform ransomware detection or create alerts. The native C++ analysis module is in native/cuda, with its C ABI and MPI handoff described in docs/NATIVE_ENGINE_HANDOFF.md. CUDA source is present but has not been compiled or verified in this environment.

## Backend quick start

See docs/SETUP_GUIDE.md for prerequisites and PowerShell commands. From java-application, build and verify:

    mvn clean verify

Run the executable JAR:

    java -jar target/ransomguard-server-1.0.0.jar

The HTTP API binds to loopback port 8080, and the existing TCP listener stays on loopback port 5050. By default, SQLite is created at java-application/data/ransomguard.db.

## API

The versioned REST API provides:

- GET /api/v1/health
- GET /api/v1/endpoints, /events, and /alerts
- GET /api/v1/statistics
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
- Native C ABI and MPI handoff: docs/NATIVE_ENGINE_HANDOFF.md
- CUDA integration handover: docs/CUDA_INTEGRATION.md
- Benchmark results and limits: docs/performance-benchmarks.md
- Testing guide: docs/testing-guide.md
- Setup guide: docs/SETUP_GUIDE.md
- Development status: docs/DEVELOPMENT_STATUS.md
