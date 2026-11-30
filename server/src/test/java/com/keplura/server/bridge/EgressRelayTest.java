package com.keplura.server.bridge;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** R1–R3, R5, R7, R11, R14 and R15 of TU-06f against the relay alone, with a fake resolver and a local upstream. */
class EgressRelayTest {
    private static final String HOST = "api.example.test";
    private static final InetAddress PUBLIC = address("93.184.216.34");

    private final AtomicInteger resolutions = new AtomicInteger();
    private final List<InetSocketAddress> dialed = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedQueue<String> log = new ConcurrentLinkedQueue<>();
    private final List<AutoCloseable> cleanup = new ArrayList<>();
    private volatile List<InetAddress> answer = List.of(PUBLIC);
    private volatile long resolveDelayMillis;
    private volatile boolean connectHangs;
    private final List<Integer> connectTimeouts = new CopyOnWriteArrayList<>();
    private ServerSocket upstream;

    private static InetAddress address(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private EgressRelay relay() throws IOException {
        upstream = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        cleanup.add(upstream);
        Thread.ofVirtual().start(() -> {
            while (!upstream.isClosed()) {
                try {
                    Socket s = upstream.accept();
                    Thread.ofVirtual().start(() -> { // echo server standing in for the public target
                        try (s) { s.getInputStream().transferTo(s.getOutputStream()); } catch (IOException ignored) { }
                    });
                } catch (IOException e) {
                    return;
                }
            }
        });
        var relay = new EgressRelay(host -> {
            resolutions.incrementAndGet();
            if (resolveDelayMillis > 0) {
                try { Thread.sleep(resolveDelayMillis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            return answer;
        }, (target, timeout) -> {
            dialed.add(target);
            connectTimeouts.add(timeout);
            if (connectHangs) { // an unresponsive target: the connector waits exactly the timeout it was given
                try { Thread.sleep(timeout); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                throw new java.net.SocketTimeoutException("connect timed out");
            }
            var socket = new Socket();
            socket.connect(upstream.getLocalSocketAddress(), timeout);
            return socket;
        }, log::add);
        cleanup.add(relay);
        return relay;
    }

    /** A loopback connection whose server side the relay handles like a forwarder connection. */
    private Socket open(EgressRelay relay, EgressRelay.Session session) throws IOException {
        var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        cleanup.add(listener);
        var client = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
        cleanup.add(client);
        Socket accepted = listener.accept();
        Thread.ofVirtual().start(() -> {
            try {
                relay.handle(accepted.getInputStream(), accepted.getOutputStream(), accepted, session);
            } catch (IOException ignored) { }
        });
        client.setSoTimeout(20_000);
        return client;
    }

    private static EgressRelay.Session session(String... targets) {
        return new EgressRelay.Session("files", Set.of(targets));
    }

    @AfterEach void close() throws Exception {
        for (var resource : cleanup) resource.close();
    }

    static byte[] clientHello(String serverName) throws Exception {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, null, null);
        SSLEngine engine = serverName == null ? context.createSSLEngine() : context.createSSLEngine(serverName, 443);
        engine.setUseClientMode(true);
        var out = ByteBuffer.allocate(engine.getSession().getPacketBufferSize());
        engine.beginHandshake();
        engine.wrap(ByteBuffer.allocate(0), out);
        out.flip();
        byte[] bytes = new byte[out.remaining()];
        out.get(bytes);
        return bytes;
    }

    private static String response(InputStream in) throws IOException {
        var bytes = new ByteArrayOutputStream();
        for (int b; (b = in.read()) >= 0; ) {
            bytes.write(b);
            if (bytes.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) break;
        }
        return bytes.toString(StandardCharsets.US_ASCII);
    }

    private static void send(Socket socket, String text) throws IOException {
        socket.getOutputStream().write(text.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
    }

    private static boolean closedByPeer(Socket socket) {
        try {
            return socket.getInputStream().read() < 0;
        } catch (IOException e) {
            return true;
        }
    }

    @Test void tunnelsAnAllowedTargetToTheCheckedAddressOnly() throws Exception {
        var relay = relay();
        var client = open(relay, session(HOST + ":443"));
        send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\nHost: " + HOST + ":443\r\n\r\n");
        assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
        byte[] hello = clientHello(HOST);
        client.getOutputStream().write(hello);
        client.getOutputStream().write("payload".getBytes(StandardCharsets.US_ASCII));
        byte[] echoed = client.getInputStream().readNBytes(hello.length + 7);
        assertThat(echoed).isEqualTo(concat(hello, "payload".getBytes(StandardCharsets.US_ASCII)));
        assertThat(dialed).containsExactly(new InetSocketAddress(PUBLIC, 443));
        assertThat(resolutions).hasValue(1);
    }

    @Test void refusesTargetsOutsideTheAllowlistWithoutResolvingOrDialing() throws Exception { // R1
        var relay = relay();
        for (String target : List.of("other.example.test:443", HOST + ":8443", "example.test:443", "x." + HOST + ":443")) {
            var client = open(relay, session(HOST + ":443"));
            send(client, "CONNECT " + target + " HTTP/1.1\r\n\r\n");
            assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 403 ");
        }
        assertThat(resolutions).hasValue(0);
        assertThat(dialed).isEmpty();
    }

    @Test void refusesNamesThatResolveToAnyNonPublicAddress() throws Exception { // R2
        var relay = relay();
        for (var addresses : List.of(List.of(PUBLIC, address("10.0.0.1")), List.of(address("127.0.0.1")),
                List.of(address("::ffff:10.0.0.1")), List.of(address("64:ff9b::a00:1")), List.of(address("169.254.169.254")),
                List.of(address("fd00::1")), List.of(address("100.64.0.1")), List.of(address("2001:db8::1")),
                List.of(PUBLIC, address("2001:db8:85a3::8a2e:370:7334")), List.of(address("3fff::1")),
                List.of(address("2001::1")), List.of(address("2001:2::1")), List.of(address("2001:10::1")),
                List.of(address("100::1")), List.of(address("5f00::1")), List.of(address("ff02::1")),
                List.of(address("2002:0a00:0001::1")), List.of(address("192.0.2.1")), List.of(address("198.51.100.7")),
                List.of(address("203.0.113.9")), List.of(address("192.0.0.8")), List.of(address("192.88.99.1")),
                List.<InetAddress>of())) {
            answer = addresses;
            var client = open(relay, session(HOST + ":443"));
            send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
            assertThat(response(client.getInputStream())).as(addresses.toString()).startsWith("HTTP/1.1 403 ");
        }
        assertThat(dialed).isEmpty();
    }

    @Test void routablePolicyKeepsOrdinaryPublicAddresses() { // R2
        for (String literal : List.of("93.184.216.34", "140.82.112.6", "2606:4700:4700::1111", "2a00:1450:4001:80b::200e",
                "2620:fe::fe", "2002:5db8:d822::1")) {
            assertThat(EgressRelay.routable(address(literal))).as(literal).isTrue();
        }
    }

    @Test void neverResolvesTheNameASecondTime() throws Exception { // R2: rebinding between check and dial
        var relay = relay();
        var client = open(relay, session(HOST + ":443"));
        send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
        assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
        answer = List.of(address("10.0.0.1")); // a second lookup would now return an internal address
        byte[] hello = clientHello(HOST);
        client.getOutputStream().write(hello);
        assertThat(client.getInputStream().readNBytes(hello.length)).isEqualTo(hello);
        assertThat(resolutions).hasValue(1);
        assertThat(dialed).containsExactly(new InetSocketAddress(PUBLIC, 443));
    }

    @Test void refusesAddressFormsAndMalformedRequests() throws Exception { // R3
        var relay = relay();
        var allowed = session(HOST + ":443", "93.184.216.34:443", "[::1]:443", "localhost:443");
        for (String request : List.of("CONNECT 93.184.216.34:443 HTTP/1.1", "CONNECT [::1]:443 HTTP/1.1",
                "CONNECT 0x5db8d822:443 HTTP/1.1", "CONNECT 1572395042:443 HTTP/1.1", "CONNECT localhost:443 HTTP/1.1",
                "CONNECT user@" + HOST + ":443 HTTP/1.1", "CONNECT api%2eexample.test:443 HTTP/1.1",
                "CONNECT " + HOST + ":0443 HTTP/1.1", "CONNECT " + HOST + ":+443 HTTP/1.1", "CONNECT " + HOST + ":99999 HTTP/1.1",
                "CONNECT " + HOST + " HTTP/1.1", "GET https://" + HOST + "/ HTTP/1.1", "CONNECT bücher.example.test:443 HTTP/1.1",
                "CONNECT " + HOST + ":443 HTTP/2", "CONNECT " + HOST + "..:443 HTTP/1.1", "CONNECT -api.example.test:443 HTTP/1.1")) {
            var client = open(relay, allowed);
            client.getOutputStream().write((request + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            assertThat(response(client.getInputStream())).as(request).matches("(?s)HTTP/1\\.1 40[03] .*|");
        }
        assertThat(resolutions).hasValue(0);
        assertThat(dialed).isEmpty();
    }

    @Test void normalisesCaseAndOneTrailingDot() throws Exception { // R3
        var relay = relay();
        var client = open(relay, session(HOST + ":443"));
        send(client, "CONNECT API.Example.TEST.:443 HTTP/1.1\r\n\r\n");
        assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
    }

    @Test void requiresAMatchingServerNameBeforeAnyByteReachesTheTarget() throws Exception { // R5
        var relay = relay();
        byte[] plain = "GET / HTTP/1.1\r\nHost: api.example.test\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        byte[] other = clientHello("other.example.test");
        byte[] none = clientHello(null);
        byte[] huge = Arrays.copyOf(new byte[] { 22, 3, 1, 0x40, 0x01 }, 5 + 0x4001);
        for (byte[] attempt : List.of(plain, other, none, huge)) {
            var client = open(relay, session(HOST + ":443"));
            send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
            assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
            client.getOutputStream().write(attempt);
            assertThat(closedByPeer(client)).isTrue();
        }
        assertThat(dialed).isEmpty();
    }

    @Test void acceptsAClientHelloSplitAcrossRecordsAndRejectsTrailingHandshakeData() throws Exception { // R5
        byte[] hello = clientHello(HOST);
        int length = ((hello[3] & 0xff) << 8) | (hello[4] & 0xff);
        byte[] body = Arrays.copyOfRange(hello, 5, 5 + length);
        int half = body.length / 2;
        byte[] split = concat(record(Arrays.copyOfRange(body, 0, half)), record(Arrays.copyOfRange(body, half, body.length)));
        assertThat(TlsHello.read(new java.io.ByteArrayInputStream(split)).serverName()).isEqualTo(HOST);

        byte[] trailing = record(concat(body, new byte[] { 1, 0, 0, 0 }));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> TlsHello.read(new java.io.ByteArrayInputStream(trailing)))
                .isInstanceOf(IOException.class).hasMessage("tls refused");
    }

    private static byte[] record(byte[] fragment) {
        return concat(new byte[] { 22, 3, 1, (byte) (fragment.length >> 8), (byte) fragment.length }, fragment);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] result = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, result, a.length, b.length);
        return result;
    }

    @Test void limitsTunnelsPerSession() throws Exception { // R11
        var relay = relay();
        var session = session(HOST + ":443");
        List<Socket> open = new ArrayList<>();
        for (int i = 0; i < EgressRelay.MAX_TUNNELS; i++) {
            var client = open(relay, session);
            send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
            assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
            open.add(client);
        }
        var extra = open(relay, session);
        send(extra, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
        assertThat(response(extra.getInputStream())).startsWith("HTTP/1.1 503 ");
        open.getFirst().close();
        long deadline = System.currentTimeMillis() + 5_000;
        while (session.tunnels.get() >= EgressRelay.MAX_TUNNELS && System.currentTimeMillis() < deadline) Thread.sleep(20);
        var control = open(relay, session);
        send(control, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
        assertThat(response(control.getInputStream())).startsWith("HTTP/1.1 200 ");
    }

    @Test void closesTheTunnelWhenTheSessionByteBudgetIsSpent() throws Exception { // R7, R11
        var relay = relay();
        var session = session(HOST + ":443");
        session.bytes.set(EgressRelay.MAX_BYTES - 100);
        var client = open(relay, session);
        send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
        assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
        client.getOutputStream().write(clientHello(HOST));
        assertThat(closedByPeer(client)).isTrue();
        assertThat(log).anyMatch(line -> line.contains("result=limit"));
    }

    @Test void refusesOverlongRequestLinesAndHeaders() throws Exception { // R11
        var relay = relay();
        for (String request : List.of("CONNECT " + "a".repeat(2_000) + ".test:443 HTTP/1.1\r\n\r\n",
                "CONNECT " + HOST + ":443 HTTP/1.1\r\n" + ("X: " + "y".repeat(500) + "\r\n").repeat(10) + "\r\n",
                "CONNECT " + HOST + ":443 HTTP/1.1\r\n" + "X: y\r\n".repeat(40) + "\r\n")) {
            var client = open(relay, session(HOST + ":443"));
            send(client, request);
            assertThat(closedByPeer(client)).isTrue();
        }
        assertThat(resolutions).hasValue(0);
    }

    @Test void closesConnectionsThatNeverSendARequest() throws Exception { // R11
        var relay = relay();
        var client = open(relay, session(HOST + ":443"));
        send(client, "CONNECT " + HOST);
        long started = System.nanoTime();
        assertThat(closedByPeer(client)).isTrue();
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started)).isLessThan(java.time.Duration.ofSeconds(10));
        assertThat(resolutions).hasValue(0);
    }

    @Test void aHangingResolutionEndsAfterItsDeadline() throws Exception { // R11
        var relay = relay();
        resolveDelayMillis = 30_000;
        var client = open(relay, session(HOST + ":443"));
        long started = System.nanoTime();
        send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
        assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 502 ");
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
                .isBetween(java.time.Duration.ofMillis(EgressRelay.RESOLVE_MILLIS - 500), java.time.Duration.ofMillis(EgressRelay.RESOLVE_MILLIS + 3_000));
        assertThat(dialed).isEmpty();
    }

    @Test void anIncompleteClientHelloEndsAfterItsDeadline() throws Exception { // R11
        var relay = relay();
        var client = open(relay, session(HOST + ":443"));
        send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
        assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
        byte[] hello = clientHello(HOST);
        client.getOutputStream().write(Arrays.copyOf(hello, hello.length / 2));
        long started = System.nanoTime();
        assertThat(closedByPeer(client)).isTrue();
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
                .isBetween(java.time.Duration.ofMillis(EgressRelay.HELLO_MILLIS - 500), java.time.Duration.ofMillis(EgressRelay.HELLO_MILLIS + 3_000));
        assertThat(dialed).isEmpty();
    }

    @Test void allAddressesShareOneConnectDeadline() throws Exception { // R11
        var relay = relay();
        answer = List.of(PUBLIC, address("140.82.112.6"), address("2606:4700:4700::1111"));
        connectHangs = true;
        var client = open(relay, session(HOST + ":443"));
        send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
        assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
        client.getOutputStream().write(clientHello(HOST));
        long started = System.nanoTime();
        assertThat(closedByPeer(client)).isTrue();
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started))
                .isBetween(java.time.Duration.ofMillis(EgressRelay.CONNECT_MILLIS - 500), java.time.Duration.ofMillis(EgressRelay.CONNECT_MILLIS + 3_000));
        assertThat(connectTimeouts).allMatch(timeout -> timeout <= EgressRelay.CONNECT_MILLIS);
        long deadline = System.currentTimeMillis() + 3_000;
        while (log.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20);
        assertThat(log).anyMatch(line -> line.contains("result=connect"));
    }

    @Test void logsBytesPerTunnelAndPerSession() throws Exception { // R7
        var relay = relay();
        var session = session(HOST + ":443");
        for (int i = 0; i < 2; i++) {
            var client = open(relay, session);
            send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
            assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
            byte[] hello = clientHello(HOST);
            client.getOutputStream().write(hello);
            client.getInputStream().readNBytes(hello.length);
            client.close();
        }
        long deadline = System.currentTimeMillis() + 5_000;
        while (log.size() < 2 && System.currentTimeMillis() < deadline) Thread.sleep(20);
        var lines = List.copyOf(log);
        assertThat(lines).hasSize(2);
        long first = Long.parseLong(lines.get(0).replaceAll(".* bytes=(\\d+) .*", "$1"));
        long second = Long.parseLong(lines.get(1).replaceAll(".* bytes=(\\d+) .*", "$1"));
        assertThat(first).isPositive();
        assertThat(second).isPositive();
        assertThat(lines.get(1)).endsWith(" session_bytes=" + (first + second));
    }

    @Test void closingTheSessionEndsOpenTunnels() throws Exception { // R11
        var relay = relay();
        var session = session(HOST + ":443");
        var client = open(relay, session);
        send(client, "CONNECT " + HOST + ":443 HTTP/1.1\r\n\r\n");
        assertThat(response(client.getInputStream())).startsWith("HTTP/1.1 200 ");
        byte[] hello = clientHello(HOST);
        client.getOutputStream().write(hello);
        client.getInputStream().readNBytes(hello.length);
        session.close();
        assertThat(closedByPeer(client)).isTrue();
    }

    @Test void logsNeitherPayloadsHeadersNorRejectedNames() throws Exception { // R15
        var relay = relay();
        String secret = "synthetic-secret-7f3a9c";
        var denied = open(relay, session(HOST + ":443"));
        send(denied, "CONNECT " + secret + ".example.test:443 HTTP/1.1\r\nProxy-Authorization: Basic " + secret + "\r\n\r\n");
        assertThat(response(denied.getInputStream())).startsWith("HTTP/1.1 403 ");
        var allowed = open(relay, session(HOST + ":443"));
        send(allowed, "CONNECT " + HOST + ":443 HTTP/1.1\r\nProxy-Authorization: Basic " + secret + "\r\n\r\n");
        assertThat(response(allowed.getInputStream())).startsWith("HTTP/1.1 200 ");
        byte[] hello = clientHello(HOST);
        allowed.getOutputStream().write(hello);
        allowed.getOutputStream().write(secret.getBytes(StandardCharsets.US_ASCII));
        allowed.getInputStream().readNBytes(hello.length + secret.length());
        allowed.close();
        long deadline = System.currentTimeMillis() + 5_000;
        while (log.size() < 2 && System.currentTimeMillis() < deadline) Thread.sleep(20);
        assertThat(log).hasSize(2).noneMatch(line -> line.contains(secret));
        assertThat(log).anyMatch(line -> line.equals("stdio egress server=files result=denied bytes=0 session_bytes=0"));
        assertThat(log).anyMatch(line -> line.startsWith("stdio egress server=files target=" + HOST + ":443 result=ok"));
    }

    @Test void theDefaultConnectorIgnoresProxySettings() throws Exception { // R14
        try (var target = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            String previous = System.getProperty("socksProxyHost");
            System.setProperty("socksProxyHost", "proxy.invalid");
            System.setProperty("socksProxyPort", "1");
            try {
                var connector = new EgressRelay();
                cleanup.add(connector);
                var method = EgressRelay.class.getDeclaredMethod("connectDirect", InetSocketAddress.class, int.class);
                method.setAccessible(true);
                try (var socket = (Socket) method.invoke(null, target.getLocalSocketAddress(), 2_000)) {
                    assertThat(socket.isConnected()).isTrue();
                }
            } finally {
                if (previous == null) System.clearProperty("socksProxyHost"); else System.setProperty("socksProxyHost", previous);
                System.clearProperty("socksProxyPort");
            }
        }
    }

    @Test void hostnamePolicyRejectsAddressAndInternalForms() {
        assertThat(EgressRelay.hostname("api.github.com")).isTrue();
        for (String host : List.of("localhost", "github", "1.2.3.4", "0x7f.1", "a.localhost", "printer.local",
                "db.internal", "4.3.2.1.in-addr.arpa", "-a.example.test", "a-.example.test", "a..example.test",
                "API.example.test", "a_b.example.test", "x".repeat(64) + ".example.test", "")) {
            assertThat(EgressRelay.hostname(host)).as(host).isFalse();
        }
    }
}
