package com.ransomguard.endpoint;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.*;

public final class SocketClient {
    private final AgentConfig config;
    private final ObjectMapper json = new ObjectMapper();
    public SocketClient(AgentConfig config) { this.config = config; }
    // Same serialized batch is reused on every retry, including after a lost ACK.
    public void send(EventBatchSerializer.Batch batch) throws InterruptedException, IOException {
        long delay = 500;
        while (!Thread.currentThread().isInterrupted()) {
            try { exchange(batch); return; }
            catch (RejectedBatch ex) { throw ex; }
            catch (IOException ex) {
                System.err.println("Batch " + batch.batchId() + " retry in " + delay + "ms: " + ex.getMessage());
                Thread.sleep(delay); delay = Math.min(delay * 2, 30000);
            }
        }
        throw new InterruptedException();
    }
    private void exchange(EventBatchSerializer.Batch batch) throws IOException {
        InetAddress address = InetAddress.getByName(config.host());
        if (!config.tls() && !address.isLoopbackAddress()) throw new IOException("Plain TCP must remain loopback");
        try (Socket raw = new Socket()) {
            raw.connect(new InetSocketAddress(address, config.port()), 5000);
            raw.setSoTimeout(35000);
            if (config.tls()) {
                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                try (SSLSocket socket = (SSLSocket) factory.createSocket(raw,config.host(),config.port(),true)) {
                    SSLParameters parameters = socket.getSSLParameters();
                    parameters.setEndpointIdentificationAlgorithm("HTTPS");
                    parameters.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
                    socket.setSSLParameters(parameters); socket.startHandshake(); transmit(socket,batch);
                }
            } else transmit(raw,batch);
        }
    }
    private void transmit(Socket socket, EventBatchSerializer.Batch batch) throws IOException {
        socket.getOutputStream().write((batch.line()+"\n").getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
        var bytes = new ByteArrayOutputStream();
        var in = new BufferedInputStream(socket.getInputStream());
        int ch;
        while ((ch = in.read()) != -1 && ch != '\n') {
            if (bytes.size() >= 65536) throw new IOException("ACK too large"); bytes.write(ch);
        }
        if (ch == -1) throw new IOException("Connection closed before ACK");
        var ack = json.readTree(bytes.toByteArray());
        if (ack == null) throw new IOException("Empty ACK");
        if ("ERROR".equals(ack.path("status").asText())) {
            String code = ack.path("code").asText();
            if (!"PERSISTENCE_FAILED".equals(code)) throw new RejectedBatch("Server rejected batch: " + code);
            throw new IOException("Server persistence failure");
        }
        if (!"ACK".equals(ack.path("status").asText()) || ack.path("schemaVersion").asInt() != 1
                || !batch.agentId().equals(ack.path("agentId").asText()) || !batch.batchId().equals(ack.path("batchId").asText())
                || ack.path("acceptedEvents").asInt(-1) != batch.count()) throw new IOException("Mismatched ACK");
        System.out.println("ACK " + batch.batchId() + " events=" + batch.count());
    }
    private static class RejectedBatch extends IOException { RejectedBatch(String message) { super(message); } }
}
