package com.ransomguard.endpoint;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EndpointAgentShutdownTest {
    @Test
    void letsTheMainThreadFinishItsDrainBeforeReturning() throws Exception {
        CountDownLatch watcherStopped = new CountDownLatch(1);
        CountDownLatch finishDrain = new CountDownLatch(1);
        AtomicBoolean mainWasInterrupted = new AtomicBoolean();
        Thread watcher = waitingThread("test-watcher", watcherStopped, null);
        Thread main = new Thread(() -> {
            try {
                finishDrain.await();
            } catch (InterruptedException unexpectedBeforeDrain) {
                mainWasInterrupted.set(true);
            }
        }, "test-agent-main");
        watcher.start();
        main.start();

        Thread shutdown = new Thread(() -> EndpointAgent.drainMainBeforeExit(watcher, main, 2_000));
        shutdown.start();
        assertTrue(watcherStopped.await(1, TimeUnit.SECONDS));
        finishDrain.countDown();
        shutdown.join(2_000);
        main.join(2_000);

        assertFalse(shutdown.isAlive());
        assertFalse(main.isAlive());
        assertFalse(mainWasInterrupted.get());
    }

    @Test
    void interruptsTheMainThreadOnlyAfterTheDrainDeadline() throws Exception {
        CountDownLatch watcherStopped = new CountDownLatch(1);
        CountDownLatch mainInterrupted = new CountDownLatch(1);
        Thread watcher = waitingThread("test-watcher-timeout", watcherStopped, null);
        Thread main = new Thread(() -> {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException expectedAfterDeadline) {
                mainInterrupted.countDown();
            }
        }, "test-agent-main-timeout");
        watcher.start();
        main.start();

        EndpointAgent.drainMainBeforeExit(watcher, main, 50);
        assertTrue(watcherStopped.await(1, TimeUnit.SECONDS));
        assertTrue(mainInterrupted.await(1, TimeUnit.SECONDS));
        main.join(1_000);
        assertFalse(main.isAlive());
    }

    private static Thread waitingThread(String name, CountDownLatch stopped, AtomicBoolean interrupted) {
        return new Thread(() -> {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException expectedOnShutdown) {
                if (interrupted != null) interrupted.set(true);
                stopped.countDown();
            }
        }, name);
    }
}
