package com.ransomguard.endpoint;

import java.io.IOException;

public interface DirectoryMonitor extends AutoCloseable {
    void run() throws IOException, InterruptedException;
    void close() throws IOException;
}
