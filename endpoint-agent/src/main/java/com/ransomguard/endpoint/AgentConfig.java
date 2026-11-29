package com.ransomguard.endpoint;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.*;
import java.util.Properties;

public record AgentConfig(Path root, String agentId, String host, int port, int threads,
                          int queueCapacity, int batchSize, int sampleLimit, boolean tls) {
    public static AgentConfig load(Path file) throws IOException {
        Properties p = new Properties();
        try (var in = Files.newInputStream(file)) { p.load(in); }
        String directory = p.getProperty("monitor.directory", "");
        if (directory.isBlank()) throw new IllegalArgumentException("Set monitor.directory to a dedicated test folder");
        Path root = Path.of(directory).toRealPath();
        Path home = Path.of(System.getProperty("user.home")).toRealPath();
        if (!Files.isDirectory(root) || root.getParent() == null || home.startsWith(root))
            throw new IllegalArgumentException("Do not monitor the filesystem root or home directory");
        String id = p.getProperty("agent.id", "PC-01");
        if (id.isBlank() || id.length() > 128) throw new IllegalArgumentException("Invalid agent.id");
        String host = p.getProperty("server.host", "127.0.0.1");
        boolean tls = Boolean.parseBoolean(p.getProperty("server.tls", "false"));
        if (!tls) for (InetAddress address : InetAddress.getAllByName(host)) {
            if (!address.isLoopbackAddress()) throw new IllegalArgumentException("Plain TCP is loopback only; LAN requires authenticated TLS");
        }
        return new AgentConfig(root, id, host, number(p,"server.port",5050,1,65535),
                number(p,"processing.threads",4,1,64), number(p,"queue.capacity",1024,1,100000),
                number(p,"batch.size",16,1,16), number(p,"sample.maxBytes",0,0,16384),tls);
    }
    private static int number(Properties p, String key, int fallback, int min, int max) {
        int n = Integer.parseInt(p.getProperty(key, Integer.toString(fallback)));
        if (n < min || n > max) throw new IllegalArgumentException(key + " out of range");
        return n;
    }
}
