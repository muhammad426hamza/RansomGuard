
package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;

public final class DetectionEngineFactory {
    private static final TypeReference<List<String>> COMMAND_TOKENS = new TypeReference<>() { };

    private DetectionEngineFactory() {
    }

    public static DetectionEngine fromSystemConfiguration(ObjectMapper objectMapper) {

        String modeValue = setting(
                "ransomguard.analysis.mode",
                "RANSOMGUARD_ANALYSIS_MODE",
                "MOCK"
        );

        String mode = modeValue.trim().toUpperCase(Locale.ROOT);

        Duration timeout = durationSetting(
                "ransomguard.analysis.timeout",
                "RANSOMGUARD_ANALYSIS_TIMEOUT",
                "PT30S"
        );

        int maxProcesses = integerSetting(
                "ransomguard.analysis.max-processes",
                "RANSOMGUARD_ANALYSIS_MAX_PROCESSES",
                2
        );

        return switch (mode) {

            case "MOCK" ->
                    new MockDetectionEngine(objectMapper);

            case "PROCESS" -> {
                String commandJson = setting(
                        "ransomguard.analysis.command-json",
                        "RANSOMGUARD_ANALYSIS_COMMAND_JSON",
                        ""
                );
                List<String> command = commandJson.isBlank()
                        ? List.of(requiredSetting("ransomguard.analysis.executable",
                                "RANSOMGUARD_ANALYSIS_EXECUTABLE"))
                        : parseCommandTokens(commandJson, false);

                yield new ExternalProcessDetectionEngine(
                        command,
                        timeout,
                        maxProcesses,
                        objectMapper
                );
            }

            case "OPENMPI" -> {
                String launcher = requiredSetting(
                        "ransomguard.openmpi.launcher",
                        "RANSOMGUARD_OPENMPI_LAUNCHER"
                );

                String executable = requiredSetting(
                        "ransomguard.openmpi.executable",
                        "RANSOMGUARD_OPENMPI_EXECUTABLE"
                );

                int ranks = integerSetting(
                        "ransomguard.openmpi.ranks",
                        "RANSOMGUARD_OPENMPI_RANKS",
                        2
                );

                String launcherArgumentsJson = setting(
                        "ransomguard.openmpi.launcher-args-json",
                        "RANSOMGUARD_OPENMPI_LAUNCHER_ARGS_JSON",
                        "[]"
                );
                List<String> launcherArguments = parseCommandTokens(launcherArgumentsJson, true);

                yield new OpenMpiProcessAdapter(
                        launcher, launcherArguments, ranks, executable, timeout, objectMapper
                );
            }

            case "OPENMPI_SIMULATED" -> {
                String launcher = requiredSetting(
                        "ransomguard.openmpi.simulated.launcher",
                        "RANSOMGUARD_OPENMPI_SIMULATED_LAUNCHER"
                );

                String executable = requiredSetting(
                        "ransomguard.openmpi.simulated.executable",
                        "RANSOMGUARD_OPENMPI_SIMULATED_EXECUTABLE"
                );

                int ranks = integerSetting(
                        "ransomguard.openmpi.ranks",
                        "RANSOMGUARD_OPENMPI_RANKS",
                        4
                );

                String launcherArgumentsJson = setting(
                        "ransomguard.openmpi.simulated.launcher-args-json",
                        "RANSOMGUARD_OPENMPI_SIMULATED_LAUNCHER_ARGS_JSON",
                        "[]"
                );
                List<String> launcherArguments = parseCommandTokens(launcherArgumentsJson, true);
                List<String> command = new ArrayList<>();
                command.add(launcher);
                command.addAll(launcherArguments);
                command.add("-np");
                command.add(Integer.toString(ranks));
                command.add(executable);

                yield new SimulatedMpiProcessDetectionEngine(
                        command,
                        timeout,
                        maxProcesses,
                        objectMapper
                );
            }

            case "MSMPI", "MSMPI_CUDA" -> {
                String launcher = requiredSetting(
                        "ransomguard.msmpi.launcher",
                        "RANSOMGUARD_MSMPI_LAUNCHER"
                );
                String executable = requiredSetting(
                        "ransomguard.msmpi.executable",
                        "RANSOMGUARD_MSMPI_EXECUTABLE"
                );
                int ranks = integerSetting(
                        "ransomguard.msmpi.ranks",
                        "RANSOMGUARD_MSMPI_RANKS",
                        2
                );
                int defaultGpuRanks = mode.equals("MSMPI_CUDA") ? 1 : 0;
                int gpuRanks = integerSetting(
                        "ransomguard.msmpi.gpu-ranks",
                        "RANSOMGUARD_MSMPI_GPU_RANKS",
                        defaultGpuRanks
                );
                String launcherArgumentsJson = setting(
                        "ransomguard.msmpi.launcher-args-json",
                        "RANSOMGUARD_MSMPI_LAUNCHER_ARGS_JSON",
                        "[]"
                );
                List<String> launcherArguments = parseCommandTokens(launcherArgumentsJson, true);

                yield new MicrosoftMpiProcessAdapter(
                        launcher, launcherArguments, ranks, gpuRanks, executable, timeout, objectMapper
                );
            }

            default -> throw new IllegalArgumentException(
                    "analysis mode must be MOCK, PROCESS, OPENMPI, OPENMPI_SIMULATED, MSMPI, or MSMPI_CUDA"
            );
        };
    }

    static List<String> parseCommandTokens(String json, boolean allowEmpty) {
        try {
            List<String> tokens = new ObjectMapper().readValue(json, COMMAND_TOKENS);
            if (tokens == null || (!allowEmpty && tokens.isEmpty()) || tokens.size() > 32) {
                throw new IllegalArgumentException("process command must contain 1..32 argument tokens");
            }
            for (String token : tokens) {
                if (token == null || token.isBlank() || token.length() > 4096
                        || token.chars().anyMatch(Character::isISOControl)) {
                    throw new IllegalArgumentException("process command tokens must be printable and non-empty");
                }
            }
            return List.copyOf(tokens);
        } catch (java.io.IOException exception) {
            throw new IllegalArgumentException("process command arguments must be a JSON string array", exception);
        }
    }

    private static String setting(
            String property,
            String environment,
            String fallback) {

        String propertyValue = System.getProperty(property);

        if (propertyValue != null && !propertyValue.isBlank()) {
            return propertyValue;
        }

        String environmentValue = System.getenv(environment);

        return environmentValue == null || environmentValue.isBlank()
                ? fallback
                : environmentValue;
    }

    private static String requiredSetting(
            String property,
            String environment) {

        String value = setting(property, environment, "");

        if (value.isBlank()) {
            throw new IllegalArgumentException(
                    property + " or " + environment + " must be configured"
            );
        }

        return value;
    }

    private static int integerSetting(
            String property,
            String environment,
            int fallback) {

        try {
            return Integer.parseInt(
                    setting(property, environment, Integer.toString(fallback))
            );
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(
                    property + " must be an integer", exception
            );
        }
    }

    private static Duration durationSetting(
            String property,
            String environment,
            String fallback) {

        try {
            return Duration.parse(
                    setting(property, environment, fallback)
            );
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException(
                    property + " must use ISO-8601 duration syntax, such as PT30S",
                    exception
            );
        }
    }
}
