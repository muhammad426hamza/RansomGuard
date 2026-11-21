# RansomGuard

GPU-Accelerated Distributed Ransomware Early Detection and Behavioral Analysis System

RansomGuard is a defensive academic prototype. The current Java backend accepts the legacy endpoint hello and versioned event batches over a local TCP connection, validates the messages, and stores accepted events in SQLite. It does not yet include the REST API, MPI workers, or CUDA detection engine.

## Backend quick start

See [docs/SETUP_GUIDE.md](docs/SETUP_GUIDE.md) for Java and Maven setup. From `java-application`, run:

```powershell
mvn verify
```

The TCP listener binds to loopback on port 5050. By default, the database is created at `java-application/data/ransomguard.db` when the server is started from the `java-application` directory.

The sample endpoint client sends the original legacy hello by default. Pass `--batch` to send a synthetic versioned batch:

```powershell
java -cp "target\classes;$dependencyClasspath" com.ransomguard.client.EndpointClient --batch
```

## Technical documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Event schema and TCP protocol](docs/EVENT_SCHEMA.md)
- [Database schema](docs/DATABASE_SCHEMA.md)
- [API specification and status](docs/API_SPECIFICATION.md)
- [Distributed processing design](docs/DISTRIBUTED_DESIGN.md)
- [CUDA integration plan](docs/CUDA_INTEGRATION.md)
- [Setup guide](docs/SETUP_GUIDE.md)
- [Development status](docs/DEVELOPMENT_STATUS.md)

