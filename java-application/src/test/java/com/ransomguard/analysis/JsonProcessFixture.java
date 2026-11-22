package com.ransomguard.analysis;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Small subprocess fixture for testing JSON process bounds and timeout behavior. */
public final class JsonProcessFixture {
    private JsonProcessFixture() {
    }

    public static void main(String[] args) throws Exception {
        String mode = args.length == 0 ? "echo" : args[0];
        switch (mode) {
            case "sleep" -> Thread.sleep(10_000);
            case "fail" -> {
                drainInput();
                System.err.println("synthetic stderr fixture");
                System.exit(7);
            }
            case "flood" -> {
                drainInput();
                System.out.print("x".repeat(2_048));
            }
            case "native-result" -> {
                drainInput();
                System.out.println("{\"schemaVersion\":1,\"analysisMode\":\"NATIVE\",\"engine\":\"fixture\","
                        + "\"detectionPerformed\":false,\"synthetic\":false,\"output\":{\"fixture\":true}}");
            }
            default -> {
                BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                System.out.println(reader.readLine());
            }
        }
    }

    private static void drainInput() throws Exception {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            reader.readLine();
        }
    }
}
