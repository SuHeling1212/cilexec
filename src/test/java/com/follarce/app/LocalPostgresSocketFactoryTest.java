package com.follarce.app;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LocalPostgresSocketFactoryTest {
    @Test
    void connectsToIpv4LoopbackWhenLocalhostIsUnresolved() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.ofLiteral("127.0.0.1"));
             Socket client = new LocalPostgresSocketFactory().createSocket()) {
            client.connect(InetSocketAddress.createUnresolved("localhost", server.getLocalPort()));
            try (Socket accepted = server.accept()) {
                assertEquals("127.0.0.1", accepted.getInetAddress().getHostAddress());
            }
        }
    }

    @Test
    void connectsToIpv4LoopbackWhenNumericAddressIsUnresolved() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.ofLiteral("127.0.0.1"));
             Socket client = new LocalPostgresSocketFactory().createSocket()) {
            client.connect(InetSocketAddress.createUnresolved("127.0.0.1", server.getLocalPort()));
            try (Socket accepted = server.accept()) {
                assertEquals("127.0.0.1", accepted.getInetAddress().getHostAddress());
            }
        }
    }
}
