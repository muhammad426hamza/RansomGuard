package com.ransomguard.analysis;

public record ProcessExecutionResult(int exitCode, String standardOutput, String standardError) {
}

