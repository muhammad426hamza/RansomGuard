
package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.List;

public final class DetectionEngineFactory {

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
                String executable = requiredSetting(
                        "ransomguard.analysis.executable",
                        "RANSOMGUARD_ANALYSIS_EXECUTABLE"
                );

                yield new ExternalProcessDetectionEngine(
                        List.of(executable),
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

                yield new OpenMpiProcessAdapter(
                        launcher, ranks, executable, timeout, objectMapper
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

                yield new SimulatedMpiProcessDetectionEngine(
                        List.of(
                                launcher,
                                "-np",
                                Integer.toString(ranks),
                                executable
                        ),
                        timeout,
                        maxProcesses,
                        objectMapper
                );
            }

            default -> throw new IllegalArgumentException(
                    "analysis mode must be MOCK, PROCESS, OPENMPI, or OPENMPI_SIMULATED"
            );
        };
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
