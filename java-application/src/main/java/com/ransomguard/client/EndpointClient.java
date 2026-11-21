
package com.ransomguard.client;

import java.io.PrintWriter;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class EndpointClient {

    private static final String SERVER_HOST = "127.0.0.1";
    private static final int SERVER_PORT = 5050;

    public static void main(String[] args) {

        String agentId = "PC-01";

        try (
            Socket socket = new Socket(SERVER_HOST, SERVER_PORT);

            PrintWriter writer = new PrintWriter(
                socket.getOutputStream(),
                true,
                StandardCharsets.UTF_8
            )
        ) {

            System.out.println("Connected to RansomGuard Master Server");

            String message =
                "{\"agentId\":\"" + agentId +
                "\",\"event\":\"ENDPOINT_CONNECTED\"}";

            writer.println(message);

            System.out.println("Event sent successfully: " + message);

        } catch (Exception e) {

            System.out.println("Connection failed: " + e.getMessage());
        }
    }
}