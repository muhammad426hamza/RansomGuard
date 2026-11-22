package com.ransomguard.server;

import com.ransomguard.MasterServerApplication;
import org.springframework.boot.SpringApplication;

/** Preserved application entry point for existing run configurations. */
public class MasterServer {
    public static void main(String[] args) {
        System.out.println("=================================");
        System.out.println("       RANSOMGUARD SERVER");
        System.out.println("=================================");
        System.out.println("Master Server is starting...");
        System.out.println("Java Version: " + System.getProperty("java.version"));
        SpringApplication.run(MasterServerApplication.class, args);
    }
}
