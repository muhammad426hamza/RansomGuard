package com.ransomguard.server;

import org.springframework.context.SmartLifecycle;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Runs the blocking TCP accept loop on its own thread and manages it with the Spring context. */
public final class TcpServerLifecycle implements SmartLifecycle {
    private static final Logger LOGGER = Logger.getLogger(TcpServerLifecycle.class.getName());
    private static final long STARTUP_TIMEOUT_MILLIS = 5_000;
    private static final long SHUTDOWN_TIMEOUT_MILLIS = 15_000;

    private final TcpServer tcpServer;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile boolean running;
    private volatile IOException startupFailure;
    private volatile Thread tcpThread;

    public TcpServerLifecycle(TcpServer tcpServer) {
        this.tcpServer = tcpServer;
    }

    @Override
    public synchronized void start() {
        if (!started.compareAndSet(false, true)) {
            return;
        }
        startupFailure = null;
        tcpThread = new Thread(() -> {
            try {
                tcpServer.start();
            } catch (IOException exception) {
                startupFailure = exception;
                LOGGER.log(Level.SEVERE, "TCP listener stopped unexpectedly", exception);
            } finally {
                running = false;
            }
        }, "ransomguard-tcp-listener");
        tcpThread.setDaemon(false);
        tcpThread.start();

        long deadline = System.nanoTime() + STARTUP_TIMEOUT_MILLIS * 1_000_000;
        while (tcpThread.isAlive() && !tcpServer.isRunning() && startupFailure == null
                && System.nanoTime() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                tcpServer.stop();
                throw new IllegalStateException("Interrupted while starting the TCP listener", exception);
            }
        }
        if (!tcpServer.isRunning()) {
            tcpServer.stop();
            if (startupFailure != null) {
                throw new IllegalStateException("TCP listener could not start", startupFailure);
            }
            throw new IllegalStateException("TCP listener did not become ready within the startup timeout");
        }
        running = true;
        LOGGER.info(() -> "TCP listener lifecycle started on port " + tcpServer.getBoundPort());
    }

    @Override
    public synchronized void stop() {
        tcpServer.stop();
        Thread thread = tcpThread;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(SHUTDOWN_TIMEOUT_MILLIS);
                if (thread.isAlive()) {
                    LOGGER.warning("TCP listener thread did not stop within the shutdown timeout");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                LOGGER.log(Level.WARNING, "Interrupted while waiting for the TCP listener to stop", exception);
            }
        }
        running = false;
    }

    @Override
    public void stop(Runnable callback) {
        try {
            stop();
        } finally {
            callback.run();
        }
    }

    @Override
    public boolean isRunning() {
        return running && tcpServer.isRunning();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }
}
