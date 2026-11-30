# Native API example

This standalone program shows how a caller can use the RansomGuard C-compatible
API to analyze a batch and score an illustrative activity window. Its three
64 KiB samples are generated in memory: a constant buffer, a repeating byte
pattern, and deterministic pseudo-random bytes. It does not open, alter, or
delete files.

The activity counts in the example are teaching inputs. The resulting score
is illustrative and must not be presented as a real detection result or a
benchmark. Entropy is one signal and is not, by itself, a ransomware verdict.

## Build on Windows

Use CMake 3.24 or newer and a supported C++ compiler. From the repository root,
the following PowerShell commands build the CPU version in the temporary
directory:

\`\`\`powershell
$buildDir = Join-Path $env:TEMP "ransomguard-native-example"
cmake -S native/cuda/examples -B $buildDir -DRG_ENABLE_CUDA=OFF
cmake --build $buildDir --config Release
& (Get-ChildItem -Path $buildDir -Filter rg_api_example.exe -Recurse |
    Select-Object -First 1).FullName
\`\`\`

To enable CUDA, use \`-DRG_ENABLE_CUDA=ON\` and configure with a compatible
NVIDIA CUDA Toolkit and host compiler. The library uses CUDA when a device is
available; otherwise the automatic API selects its CPU implementation.

## Build on Linux

From the repository root:

\`\`\`sh
cmake -S native/cuda/examples -B /tmp/ransomguard-native-example \\
  -DCMAKE_BUILD_TYPE=Release -DRG_ENABLE_CUDA=OFF
cmake --build /tmp/ransomguard-native-example
/tmp/ransomguard-native-example/rg_api_example
\`\`\`

To enable CUDA, configure with \`-DRG_ENABLE_CUDA=ON\`, a compatible CUDA Toolkit,
and a supported host compiler. Check the output line for the backend selected
by the automatic API call.
