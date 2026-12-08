# RansomGuard Teammate Setup and Verification

This guide checks a fresh teammate checkout without relying on paths from another machine. Cross-machine verification is still pending; these commands are the reproducible procedure, not a claim that another computer has passed.

## Java backend and endpoint agent

Install or select Java 21 and Maven 3.x using your normal team-approved process. From a PowerShell terminal at the repository root, check the tools and run both Maven suites:

~~~powershell
java -version
mvn -version
.\scripts\validate-environment.ps1
mvn -f java-application\pom.xml verify
mvn -f endpoint-agent\pom.xml verify
node --check java-application\src\main\resources\static\dashboard\app.js
~~~

The Java services and endpoint-agent tests use isolated databases or temporary test directories. The server defaults to loopback HTTP 8080, TCP 5050, and SQLite at `data/ransomguard.db` relative to its working directory. Do not use Maven `clean` if you need to preserve local files under either module's ignored `target` directory.

## Native CPU-only path (optional)

The native CPU path requires CMake 3.24 or newer and a C++17 compiler. CMake fetches the pinned nlohmann/json source on first configure unless you provide an existing include directory with `-JsonIncludeDirectory`.

~~~powershell
.\scripts\build-project.ps1 -NativeBuild CPU -BuildDirectoryName teammate-cpu
~~~

For repository-managed OpenMPI CPU tests in Ubuntu/WSL, run:

~~~powershell
.\scripts\validate-environment.ps1 -RequireOpenMpi
.\scripts\build-project.ps1 -NativeBuild MPI -BuildDirectoryName teammate-openmpi
~~~

WSL remains CPU-only. The project does not require CUDA inside WSL.

## Windows CUDA and Microsoft MPI path (optional)

This path requires a Visual Studio C++ x64 toolchain, CMake, Windows CUDA Toolkit, a visible compatible NVIDIA GPU/driver, Microsoft MPI, Python 3, Java 21, and Maven. Validation reports missing prerequisites; the scripts do not install software or change persistent system PATH.

~~~powershell
.\scripts\validate-environment.ps1 -RequireWindowsCuda -RequireWindowsMpi
.\scripts\build-project.ps1 -NativeBuild WindowsHybrid -BuildDirectoryName teammate-windows-hybrid
~~~

The build must finish with the CUDA-required worker reporting `backend=CUDA`, native CTest and parity tests passing, and the hybrid suite reporting a CUDA rank. If the computer lacks CUDA hardware or Toolkit, use `-NativeBuild CPU` and clearly present it as the CPU fallback.

## Safe integrated demonstration

Follow [FINAL_DEMONSTRATION.md](FINAL_DEMONSTRATION.md) for the isolated database, loopback ports, endpoint configuration, real worker, harmless text-file activity, API privacy checks, dashboard verification, and shutdown order. It covers both Windows MPI/CUDA and CPU-only fallback execution.

## Record results for the team

Before calling teammate validation complete, save tool versions, selected build mode, exact command output, test totals, CUDA backend evidence if applicable, and dashboard/API outcome. Keep raw benchmark data and separate CPU, MPI, and CUDA results. Do not copy generated native binaries between machines. Report missing dependencies or failures with their command and error text, and leave risk-threshold changes for Person 2 to review.
