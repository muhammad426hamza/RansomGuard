package com.ransomguard.server;

import com.ransomguard.database.DatabaseManager;
import com.ransomguard.database.EndpointRepository;
import com.ransomguard.database.EventRepository;
import com.ransomguard.database.PersistentEventHandler;
import com.ransomguard.event.EventProcessor;
import com.ransomguard.event.EventValidator;

import java.util.logging.Level;
import java.util.logging.Logger;

public class MasterServer {
    private static final Logger LOGGER = Logger.getLogger(MasterServer.class.getName());

    public static void main(String[] args) {
        System.out.println("=================================");
        System.out.println("       RANSOMGUARD SERVER");
        System.out.println("=================================");
        System.out.println("Master Server is starting...");
        System.out.println("Java Version: " + System.getProperty("java.version"));

        try {
            DatabaseManager databaseManager = new DatabaseManager();
            EndpointRepository endpointRepository = new EndpointRepository(databaseManager);
            EventRepository eventRepository = new EventRepository(databaseManager, endpointRepository);
            EventProcessor eventProcessor = new EventProcessor(
                    new EventValidator(), new PersistentEventHandler(eventRepository));
            TcpServer tcpServer = new TcpServer(eventProcessor);
            Runtime.getRuntime().addShutdownHook(new Thread(tcpServer::stop, "ransomguard-shutdown"));

            System.out.println("SQLite database: " + databaseManager.databasePath());
            tcpServer.start();
        } catch (Exception exception) {
            LOGGER.log(Level.SEVERE, "RansomGuard Master Server could not start or stopped unexpectedly", exception);
        }
    }
}
