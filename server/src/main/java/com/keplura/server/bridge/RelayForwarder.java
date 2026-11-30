package com.keplura.server.bridge;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.Semaphore;

/**
 * Runs next to a worker in the same network namespace (loopback only). It passes bytes between the worker's
 * loopback connections and the session's relay socket and makes no decisions of its own.
 */
final class RelayForwarder {
    static final int PORT = 3128;
    static final Path SOCKET = Path.of("/relay/relay.sock");
    private static final int MAX_CONNECTIONS = EgressRelay.MAX_TUNNELS * 2;

    private RelayForwarder() { }

    static void run() throws IOException {
        if (!BridgeWire.nonRoot()) throw new IOException("non-root Linux required");
        var slots = new Semaphore(MAX_CONNECTIONS);
        try (var server = new ServerSocket(PORT, 16, InetAddress.getLoopbackAddress())) {
            System.out.write("ready\n".getBytes(StandardCharsets.US_ASCII));
            System.out.flush();
            while (true) {
                Socket client = server.accept();
                if (!slots.tryAcquire()) {
                    client.close();
                    continue;
                }
                Thread.ofVirtual().start(() -> {
                    try (client; var relay = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                        relay.connect(UnixDomainSocketAddress.of(SOCKET));
                        var toRelay = Thread.ofVirtual().start(() -> copy(inputOf(client), Channels.newOutputStream(relay), client, relay));
                        copy(Channels.newInputStream(relay), outputOf(client), client, relay);
                        toRelay.join();
                    } catch (IOException | RuntimeException ignored) {
                        // The relay decides and logs; the forwarder only drops the connection.
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        slots.release();
                    }
                });
            }
        }
    }

    private static InputStream inputOf(Socket socket) {
        try { return socket.getInputStream(); } catch (IOException e) { return InputStream.nullInputStream(); }
    }

    private static OutputStream outputOf(Socket socket) {
        try { return socket.getOutputStream(); } catch (IOException e) { return OutputStream.nullOutputStream(); }
    }

    private static void copy(InputStream in, OutputStream out, Socket client, SocketChannel relay) {
        byte[] buffer = new byte[16 * 1024];
        try {
            for (int n; (n = in.read(buffer)) >= 0; ) {
                out.write(buffer, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
            // Either side closed.
        } finally {
            EgressRelay.quietly(client);
            EgressRelay.quietly(relay);
        }
    }
}
