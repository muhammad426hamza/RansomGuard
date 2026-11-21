# Backend Setup Guide

## Requirements

- JDK 21 (the Maven compiler target is Java 21)
- Apache Maven 3.10.1 or compatible
- Windows PowerShell for the examples below

No CUDA Toolkit, OpenMPI, native compiler, or external database server is required for the current Java backend.

## Build and test

From the repository's `java-application` directory:

```powershell
mvn verify
```

The build creates `target/`, which is ignored by Git. Maven downloads declared dependencies and build plugins from Maven Central when they are not already cached.

## Run the master server

From `java-application`, first build a runtime classpath and then start the master:

```powershell
mvn dependency:build-classpath "-Dmdep.outputFile=target/dependency-classpath.txt"
$dependencyClasspath = (Get-Content target/dependency-classpath.txt -Raw).Trim()
java -cp "target/classes;$dependencyClasspath" com.ransomguard.server.MasterServer
```

The process initializes `data/ransomguard.db` and listens only on `127.0.0.1:5050`. Use Ctrl+C to stop it gracefully. To choose a different database path:

```powershell
java "-Dransomguard.db.path=C:\RansomGuardData\ransomguard.db" -cp "target/classes;$dependencyClasspath" com.ransomguard.server.MasterServer
```

## Send sample messages

In a second PowerShell terminal, from the same `java-application` directory:

```powershell
java -cp "target/classes;$dependencyClasspath" com.ransomguard.client.EndpointClient
```

The default sends the backward-compatible legacy hello. To send a version 1 synthetic event batch instead:

```powershell
java -cp "target/classes;$dependencyClasspath" com.ransomguard.client.EndpointClient --batch
```

The batch demo only sends a synthetic event record; it does not create or modify files.

## Database location

The default path is relative to the process working directory. Start the server from `java-application` to use `java-application/data/ransomguard.db`. Tests create isolated databases under JUnit temporary directories and do not modify this default database.

## Configuration limits

The current defaults are defined in `TcpServer` and `EventValidator`: local port 5050, 10 worker threads, 40 queued clients, 30 second socket read timeout, 1 MiB maximum message, and 500 events per batch. There is not yet a deployment configuration file or remote-listener mode.
