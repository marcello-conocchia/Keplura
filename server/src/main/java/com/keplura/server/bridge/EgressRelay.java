package com.keplura.server.bridge;

import com.keplura.server.admin.SsrfGuard;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Checks and tunnels one HTTP CONNECT from a worker's forwarder. The session (and with it the allowed targets) comes
 * from the socket the connection arrived on, never from anything the worker sends.
 */
final class EgressRelay implements AutoCloseable {
    static final int MAX_TUNNELS = 8;
    static final long MAX_BYTES = 32L * 1024 * 1024;
    static final int CONNECT_MILLIS = 5_000;
    static final int RESOLVE_MILLIS = 5_000;
    static final int HELLO_MILLIS = 5_000;
    static final int REQUEST_MILLIS = 5_000;
    static final int IDLE_MILLIS = 15_000;
    static final int MAX_LINE = 1_024;
    static final int MAX_HEADERS = 4_096;

    private static final Pattern REQUEST = Pattern.compile("CONNECT ([A-Za-z0-9.-]{1,254}):([1-9][0-9]{0,4}) HTTP/1\\.[01]");
    private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Set<String> INTERNAL_SUFFIXES = Set.of("localhost", "local", "internal", "arpa");
    private static final byte[] ESTABLISHED = "HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

    interface Resolver { List<InetAddress> resolve(String host) throws IOException; }

    interface Connector { Socket connect(InetSocketAddress target, int timeoutMillis) throws IOException; }

    interface Log { void write(String line); }

    /** One worker session. Closing it closes every tunnel of that session. */
    static final class Session implements Closeable {
        final String server;
        final Set<String> allowed;
        final AtomicInteger tunnels = new AtomicInteger();
        final AtomicLong bytes = new AtomicLong();
        private final Set<Closeable> open = ConcurrentHashMap.newKeySet();
        private volatile boolean closed;

        Session(String server, Set<String> allowed) {
            this.server = server;
            this.allowed = Set.copyOf(allowed);
        }

        boolean track(Closeable resource) {
            open.add(resource);
            if (closed) {
                quietly(resource);
                return false;
            }
            return true;
        }

        void untrack(Closeable resource) { open.remove(resource); }

        @Override public void close() {
            closed = true;
            for (var resource : open) quietly(resource);
        }
    }

    private final Resolver resolver;
    private final Connector connector;
    private final Log log;
    private final ScheduledExecutorService timers = Executors.newScheduledThreadPool(1, Thread.ofVirtual().factory());

    EgressRelay() {
        this(EgressRelay::resolveSystem, EgressRelay::connectDirect, line -> System.err.println(line));
    }

    EgressRelay(Resolver resolver, Connector connector, Log log) {
        this.resolver = resolver;
        this.connector = connector;
        this.log = log;
    }

    /** Lowercase LDH host name with at least two labels and a non-numeric last label, so never an address form. */
    static boolean hostname(String host) {
        if (host == null || host.isEmpty() || host.length() > 253) return false;
        String[] labels = host.split("\\.", -1);
        if (labels.length < 2) return false;
        for (String label : labels) if (!LABEL.matcher(label).matches()) return false;
        String last = labels[labels.length - 1];
        if (last.chars().allMatch(Character::isDigit) || INTERNAL_SUFFIXES.contains(last)) return false;
        return !host.equals("localhost");
    }

    void handle(InputStream in, OutputStream out, Closeable client, Session session) {
        if (!session.track(client)) return;
        String target = null;
        String result = "denied";
        boolean counted = false;
        Socket upstream = null;
        var tunnel = new AtomicLong();
        try {
            // A silent forwarder connection must not hold a relay thread until the session ends.
            var requestTimer = timers.schedule(() -> quietly(client), REQUEST_MILLIS, TimeUnit.MILLISECONDS);
            String line;
            try {
                line = line(in, MAX_LINE);
                skipHeaders(in);
            } finally {
                requestTimer.cancel(false);
            }
            var request = REQUEST.matcher(line);
            String host = request.matches() ? normalize(request.group(1)) : null;
            int port = request.matches() ? Integer.parseInt(request.group(2)) : 0;
            if (host == null || port > 65_535) {
                reply(out, 400, "Bad Request");
                return;
            }
            if (!session.allowed.contains(host + ":" + port)) {
                reply(out, 403, "Forbidden");
                return; // The rejected name is never logged: a worker could encode data in it.
            }
            target = host + ":" + port;
            if (session.tunnels.incrementAndGet() > MAX_TUNNELS) {
                session.tunnels.decrementAndGet();
                result = "busy";
                reply(out, 503, "Service Unavailable");
                return;
            }
            counted = true;
            List<InetAddress> addresses;
            try {
                addresses = resolve(host);
            } catch (IOException e) {
                result = "dns";
                reply(out, 502, "Bad Gateway");
                return;
            }
            if (addresses.isEmpty() || !addresses.stream().allMatch(EgressRelay::routable)) {
                result = "address";
                reply(out, 403, "Forbidden");
                return;
            }
            out.write(ESTABLISHED);
            out.flush();
            TlsHello.Hello hello;
            var helloTimer = timers.schedule(() -> quietly(client), HELLO_MILLIS, TimeUnit.MILLISECONDS);
            try {
                hello = TlsHello.read(in);
            } catch (IOException e) {
                result = "tls";
                return;
            } finally {
                helloTimer.cancel(false);
            }
            if (!hello.serverName().equals(host)) {
                result = "tls";
                return;
            }
            upstream = connect(addresses, port);
            if (upstream == null || !session.track(upstream)) {
                result = "connect";
                return;
            }
            result = "ok";
            if (!budget(session, tunnel, hello.raw().length)) {
                result = "limit";
                return;
            }
            upstream.getOutputStream().write(hello.raw());
            upstream.getOutputStream().flush();
            result = pump(in, out, client, upstream, session, tunnel);
        } catch (IOException | RuntimeException e) {
            if ("denied".equals(result) && target != null) result = "failed";
        } finally {
            if (counted) session.tunnels.decrementAndGet();
            if (upstream != null) {
                session.untrack(upstream);
                quietly(upstream);
            }
            session.untrack(client);
            quietly(client);
            // Only allowlisted targets are named. No payloads, headers or credentials reach the log.
            log.write("stdio egress server=" + session.server + (target == null ? "" : " target=" + target)
                    + " result=" + result + " bytes=" + tunnel.get() + " session_bytes=" + session.bytes.get());
        }
    }

    private String pump(InputStream clientIn, OutputStream clientOut, Closeable client, Socket upstream, Session session,
                        AtomicLong tunnel) throws IOException {
        var last = new AtomicLong(System.nanoTime());
        var outcome = new java.util.concurrent.atomic.AtomicReference<>("ok");
        Runnable stop = () -> { quietly(client); quietly(upstream); };
        var idle = timers.scheduleAtFixedRate(() -> {
            if (System.nanoTime() - last.get() > TimeUnit.MILLISECONDS.toNanos(IDLE_MILLIS)) {
                outcome.compareAndSet("ok", "idle");
                stop.run();
            }
        }, 1, 1, TimeUnit.SECONDS);
        var reverse = Thread.ofVirtual().start(() -> copy(upstreamIn(upstream), clientOut, session, tunnel, last, outcome, stop));
        try {
            copy(clientIn, upstream.getOutputStream(), session, tunnel, last, outcome, stop);
            reverse.join(TimeUnit.SECONDS.toMillis(WorkerConfig.TIMEOUT_SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            idle.cancel(false);
            stop.run();
        }
        return outcome.get();
    }

    private static InputStream upstreamIn(Socket socket) {
        try {
            return socket.getInputStream();
        } catch (IOException e) {
            return InputStream.nullInputStream();
        }
    }

    private static void copy(InputStream in, OutputStream out, Session session, AtomicLong tunnel, AtomicLong last,
                             java.util.concurrent.atomic.AtomicReference<String> outcome, Runnable stop) {
        byte[] buffer = new byte[16 * 1024];
        try {
            for (int n; (n = in.read(buffer)) >= 0; ) {
                if (!budget(session, tunnel, n)) {
                    outcome.compareAndSet("ok", "limit");
                    break;
                }
                out.write(buffer, 0, n);
                out.flush();
                last.set(System.nanoTime());
            }
        } catch (IOException ignored) {
            // Either side closed; the tunnel ends.
        } finally {
            stop.run();
        }
    }

    private static boolean budget(Session session, AtomicLong tunnel, int count) {
        tunnel.addAndGet(count);
        return session.bytes.addAndGet(count) <= MAX_BYTES;
    }

    /**
     * Only globally routable unicast targets. Builds on the shared public-route policy and additionally refuses
     * special-purpose ranges that policy lets through: IPv6 outside 2000::/3, the IETF protocol block 2001::/23
     * (Teredo, benchmarking, ORCHID), documentation 2001:db8::/32 and 3fff::/20, and the IPv4 special-purpose
     * blocks 192.0.0.0/24, 192.0.2.0/24, 192.88.99.0/24, 198.51.100.0/24 and 203.0.113.0/24.
     */
    static boolean routable(InetAddress address) {
        if (!SsrfGuard.publicRouteAllowed(address)) return false;
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int first = b[0] & 0xff, second = b[1] & 0xff, third = b[2] & 0xff;
            return !(first == 192 && second == 0 && (third == 0 || third == 2))
                    && !(first == 192 && second == 88 && third == 99)
                    && !(first == 198 && second == 51 && third == 100)
                    && !(first == 203 && second == 0 && third == 113);
        }
        int first = b[0] & 0xff, second = b[1] & 0xff, third = b[2] & 0xff, fourth = b[3] & 0xff;
        if ((first & 0xe0) != 0x20) return false; // not 2000::/3 global unicast
        if (first == 0x20 && second == 0x01 && third < 0x02) return false; // 2001::/23
        if (first == 0x20 && second == 0x01 && third == 0x0d && fourth == 0xb8) return false; // 2001:db8::/32
        return !(first == 0x3f && second == 0xff && (third & 0xf0) == 0); // 3fff::/20
    }

    private List<InetAddress> resolve(String host) throws IOException {
        var task = new FutureTask<>(() -> resolver.resolve(host));
        Thread.ofVirtual().start(task);
        try {
            var result = task.get(RESOLVE_MILLIS, TimeUnit.MILLISECONDS);
            return result == null ? List.of() : List.copyOf(result);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("resolve interrupted");
        } catch (ExecutionException | TimeoutException e) {
            task.cancel(true);
            throw new IOException("resolve failed");
        }
    }

    private Socket connect(List<InetAddress> addresses, int port) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CONNECT_MILLIS);
        for (InetAddress address : addresses) {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) return null;
            try {
                // Exactly the checked address; the name is never resolved again.
                return connector.connect(new InetSocketAddress(address, port), (int) remaining);
            } catch (IOException ignored) {
                // Try the next checked address within the same deadline.
            }
        }
        return null;
    }

    static String normalize(String raw) {
        String lower = raw.toLowerCase(java.util.Locale.ROOT);
        String host = lower.endsWith(".") ? lower.substring(0, lower.length() - 1) : lower;
        return hostname(host) ? host : null;
    }

    static String line(InputStream in, int limit) throws IOException {
        var bytes = new ByteArrayOutputStream();
        for (;;) {
            int b = in.read();
            if (b < 0 || bytes.size() >= limit) throw new IOException("invalid request");
            if (b == '\r') {
                if (in.read() != '\n') throw new IOException("invalid request");
                return bytes.toString(StandardCharsets.US_ASCII);
            }
            if (b < 0x20 || b > 0x7e) throw new IOException("invalid request");
            bytes.write(b);
        }
    }

    private static void skipHeaders(InputStream in) throws IOException {
        int budget = MAX_HEADERS;
        for (int count = 0; count < 32; count++) {
            String header = line(in, Math.max(1, budget));
            budget -= header.length() + 2;
            if (header.isEmpty()) return;
            if (budget <= 0) break;
        }
        throw new IOException("invalid request");
    }

    private static void reply(OutputStream out, int status, String reason) throws IOException {
        out.write(("HTTP/1.1 " + status + " " + reason + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static List<InetAddress> resolveSystem(String host) throws IOException {
        return List.of(InetAddress.getAllByName(host));
    }

    private static Socket connectDirect(InetSocketAddress target, int timeoutMillis) throws IOException {
        var socket = new Socket(Proxy.NO_PROXY); // never the worker service's own proxy settings
        try {
            socket.connect(target, timeoutMillis);
            return socket;
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    static void quietly(Closeable resource) {
        try {
            resource.close();
        } catch (IOException | RuntimeException ignored) {
            // Best effort while tearing down a tunnel.
        }
    }

    @Override public void close() {
        timers.shutdownNow();
    }
}
