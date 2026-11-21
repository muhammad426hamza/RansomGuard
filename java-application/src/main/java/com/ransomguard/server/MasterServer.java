
package com.ransomguard.server;

public class MasterServer {

    public static void main(String[] args) {

        System.out.println("=================================");
        System.out.println("       RANSOMGUARD SERVER");
        System.out.println("=================================");

        System.out.println("Master Server is starting...");
        System.out.println("Java Version: " +
                System.getProperty("java.version"));

        TcpServer tcpServer = new TcpServer();

        System.out.println("Server Status: RUNNING");

        tcpServer.start();
    }
}
