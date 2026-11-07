package com.follarce.app;

import javax.net.SocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;

/** Keeps the embedded database's JDBC connections independent of localhost name resolution. */
public final class LocalPostgresSocketFactory extends SocketFactory {
    private static final InetAddress LOOPBACK = InetAddress.ofLiteral("127.0.0.1");

    @Override
    public Socket createSocket() {
        return new LoopbackSocket();
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        Socket socket = createSocket();
        socket.connect(address(host, port));
        return socket;
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
            throws IOException {
        Socket socket = createSocket();
        socket.bind(new InetSocketAddress(localHost, localPort));
        socket.connect(address(host, port));
        return socket;
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        Socket socket = createSocket();
        socket.connect(new InetSocketAddress(host, port));
        return socket;
    }

    @Override
    public Socket createSocket(InetAddress host, int port, InetAddress localHost, int localPort)
            throws IOException {
        Socket socket = createSocket();
        socket.bind(new InetSocketAddress(localHost, localPort));
        socket.connect(new InetSocketAddress(host, port));
        return socket;
    }

    private static SocketAddress address(String host, int port) {
        return ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host))
                ? new InetSocketAddress(LOOPBACK, port)
                : new InetSocketAddress(host, port);
    }

    private static final class LoopbackSocket extends Socket {
        @Override
        public void connect(SocketAddress endpoint, int timeout) throws IOException {
            if (endpoint instanceof InetSocketAddress address
                    && ("localhost".equalsIgnoreCase(address.getHostString())
                    || "127.0.0.1".equals(address.getHostString()))) {
                endpoint = new InetSocketAddress(LOOPBACK, address.getPort());
            }
            super.connect(endpoint, timeout);
        }
    }
}
