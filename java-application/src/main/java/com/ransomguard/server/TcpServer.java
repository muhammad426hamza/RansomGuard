
package com.ransomguard.server;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.InetAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class TcpServer {

    private static final int PORT = 5050;

    private final ExecutorService threadPool =
            Executors.newFixedThreadPool(10);

    public void start() {

        try (ServerSocket serverSocket = new ServerSocket(
                PORT, 50, InetAddress.getLoopbackAddress())) {

            System.out.println("TCP Server started on port " + PORT);
            System.out.println("Waiting for endpoint connections...");

            while (true) {

                Socket clientSocket = serverSocket.accept();

                System.out.println("New endpoint connected: "
                        + clientSocket.getInetAddress());

                threadPool.execute(() -> handleClient(clientSocket));
            }

        } catch (IOException e) {

            System.out.println("TCP Server Error: " + e.getMessage());

        } finally {

            threadPool.shutdown();
        }
    }

    private void handleClient(Socket clientSocket) {

        try (
                Socket socket = clientSocket;
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(
                                socket.getInputStream(),
                                java.nio.charset.StandardCharsets.UTF_8))
        ) {

            String message;

            while ((message = reader.readLine()) != null) {

                System.out.println(
                        "Received from endpoint: " + message);
            }

        } catch (IOException e) {

            System.out.println("Endpoint disconnected or connection error.");
        }
    }
}
