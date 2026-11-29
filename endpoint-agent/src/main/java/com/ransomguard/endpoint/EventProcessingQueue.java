package com.ransomguard.endpoint;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

public final class EventProcessingQueue {
    private final BlockingQueue<FileEvent> queue;
    public EventProcessingQueue(int capacity) { queue = new ArrayBlockingQueue<>(capacity); }
    // Block instead of silently discarding observations. WatchService may then overflow;
    // the monitor reconciles its snapshot when it receives OVERFLOW.
    public void put(FileEvent event) throws InterruptedException { queue.put(event); }
    public FileEvent poll(long millis) throws InterruptedException {
        return queue.poll(millis, TimeUnit.MILLISECONDS);
    }
    public boolean isEmpty() { return queue.isEmpty(); }
}
