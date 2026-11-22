package com.ransomguard.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.event.EventProcessingException;
import com.ransomguard.event.EventProcessor;
import com.ransomguard.event.EventValidationException;
import com.ransomguard.event.ProcessingResult;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Local-only TCP listener with bounded work queues and persistence-aware acknowledgements. */
public final class TcpServer implements AutoCloseable {
    public static final int DEFAULT_PORT = 5050;
    public static final int DEFAULT_WORKER_COUNT = 10;
    public static final int DEFAULT_QUEUE_CAPACITY = 40;
    public static final int DEFAULT_SOCKET_TIMEOUT_MILLIS = 30_000;
    private static final int ACCEPT_BACKLOG = 50;
    private static final int SHUTDOWN_WAIT_SECONDS = 5;
    private static final Logger LOGGER = Logger.getLogger(TcpServer.class.getName());

    private final int requestedPort;
    private final EventProcessor eventProcessor;
    private final int socketTimeoutMillis;
    private final ThreadPoolExecutor clientExecutor;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final BoundedLineReader lineReader = new BoundedLineReader();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final Set<Socket> clientSockets = ConcurrentHashMap.newKeySet();
    private volatile ServerSocket serverSocket;
    private volatile int boundPort = -1;

    public TcpServer(EventProcessor eventProcessor) {
        this(DEFAULT_PORT, eventProcessor, DEFAULT_WORKER_COUNT,
                DEFAULT_QUEUE_CAPACITY, DEFAULT_SOCKET_TIMEOUT_MILLIS);
    }

    public TcpServer(int port, EventProcessor eventProcessor, int workerCount,
                     int queueCapacity, int socketTimeoutMillis) {
        if (port < 0 || port > 65_535) throw new IllegalArgumentException("Port must be 0..65535");
        if (workerCount < 1 || queueCapacity < 1 || socketTimeoutMillis < 1) {
            throw new IllegalArgumentException("Worker, queue, and timeout settings must be positive");
        }
        this.requestedPort = port;
        this.eventProcessor = eventProcessor;
        this.socketTimeoutMillis = socketTimeoutMillis;
        AtomicInteger threadNumber = new AtomicInteger();
        ThreadFactory threadFactory = task -> {
            Thread thread = new Thread(task, "ransomguard-client-" + threadNumber.incrementAndGet());
            thread.setDaemon(false);
            return thread;
        };
        this.clientExecutor = new ThreadPoolExecutor(workerCount, workerCount, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), threadFactory,
                new ThreadPoolExecutor.AbortPolicy());
    }

    /** Binds on loopback and blocks until stop() closes the listening socket. */
    public void start() throws IOException {
        if (!started.compareAndSet(false, true)) {
            throw new IllegalStateException("This TCP server instance has already been started");
        }

        ServerSocket listeningSocket = new ServerSocket();
        boolean bound = false;
        try {
            listeningSocket.setReuseAddress(true);
            listeningSocket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), requestedPort), ACCEPT_BACKLOG);
            bound = true;
            serverSocket = listeningSocket;
            boundPort = listeningSocket.getLocalPort();
            running.set(true);
            LOGGER.info(() -> "TCP server listening on 127.0.0.1:" + boundPort);

            while (running.get()) {
                Socket clientSocket = listeningSocket.accept();
                try {
                    clientSocket.setSoTimeout(socketTimeoutMillis);
                    clientSocket.setTcpNoDelay(true);
                    clientSockets.add(clientSocket);
                    clientExecutor.execute(() -> handleClient(clientSocket));
                } catch (RejectedExecutionException exception) {
                    clientSockets.remove(clientSocket);
                    closeQuietly(clientSocket);
                    LOGGER.warning("Connection limit reached; rejected an endpoint connection");
                } catch (IOException exception) {
                    clientSockets.remove(clientSocket);
                    closeQuietly(clientSocket);
                    LOGGER.log(Level.FINE, "Could not configure endpoint socket", exception);
                }
            }
        } catch (SocketException exception) {
            if (!bound || running.get()) {
                throw exception;
            }
        } finally {
            running.set(false);
            serverSocket = null;
            closeQuietly(listeningSocket);
            stopWorkers();
        }
    }

    public int getBoundPort() {
        if (boundPort < 0) {
            throw new IllegalStateException("TCP server has not bound to a port yet");
        }
        return boundPort;
    }

    public boolean isRunning() {
        return running.get();
    }

    public void stop() {
        running.set(false);
        closeQuietly(serverSocket);
        stopWorkers();
    }

    @Override
    public void close() {
        stop();
    }

    private void handleClient(Socket clientSocket) {
        try (Socket socket = clientSocket;
             var input = socket.getInputStream();
             BufferedWriter writer = new BufferedWriter(
                     new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (true) {
                try {
                    line = lineReader.readLine(input, com.ransomguard.event.EventValidator.MAX_MESSAGE_BYTES);
                } catch (BoundedLineReader.MessageTooLargeException exception) {
                    writeError(writer, "MESSAGE_TOO_LARGE", exception.getMessage());
                    return;
                }
                if (line == null) break;
                try {
                    ProcessingResult result = eventProcessor.process(line);
                    writeJsonLine(writer, Map.of(
                            "status", "ACK",
                            "schemaVersion", 1,
                            "agentId", result.message().agentId(),
                            "batchId", result.message().batchId(),
                            "acceptedEvents", result.acceptedEvents()));
                } catch (EventValidationException exception) {
                    writeError(writer, "VALIDATION_ERROR", exception.getMessage());
                } catch (EventProcessingException exception) {
                    LOGGER.log(Level.SEVERE, "Could not persist endpoint message", exception.getCause());
                    writeError(writer, "PERSISTENCE_FAILED", "Message was not persisted; retry is safe");
                }
            }
        } catch (SocketTimeoutException exception) {
            LOGGER.fine(() -> "Endpoint socket timed out: " + clientSocket.getInetAddress());
        } catch (IOException exception) {
            LOGGER.log(Level.FINE, "Endpoint disconnected or connection failed", exception);
        } finally {
            clientSockets.remove(clientSocket);
        }
    }

    private void writeError(BufferedWriter writer, String code, String message) throws IOException {
        writeJsonLine(writer, Map.of("status", "ERROR", "code", code, "message", message));
    }

    private void writeJsonLine(BufferedWriter writer, Object value) throws IOException {
        writer.write(objectMapper.writeValueAsString(value));
        writer.newLine();
        writer.flush();
    }

    private void stopWorkers() {
        clientExecutor.shutdown();
        try {
            if (!clientExecutor.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                clientSockets.forEach(this::closeQuietly);
                clientExecutor.shutdownNow();
                clientExecutor.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS);
            }
        } catch (InterruptedException exception) {
            clientExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception exception) {
            LOGGER.log(Level.FINE, "Resource close failed", exception);
        }
    }
}
