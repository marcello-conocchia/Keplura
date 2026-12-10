package com.keplura.server.bridge;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class WorkerService implements AutoCloseable {
    private static final byte[] EMPTY = new byte[0];

    private final WorkerConfig config;
    private final byte[] key;
    private final PodmanRuntime runtime;
    private final Path relayRoot;
    private final EgressRelay relay;
    private final Map<String, String> slots = new HashMap<>();
    private final Semaphore channels;
    private final Semaphore exchanges = new Semaphore(3);
    private final Set<SocketChannel> connections = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.ScheduledExecutorService deadlines = Executors.newScheduledThreadPool(2);
    private volatile boolean ready;

    WorkerService(WorkerConfig config, byte[] key, PodmanRuntime runtime) {
        this(config, key, runtime, null, null);
    }

    WorkerService(WorkerConfig config, byte[] key, PodmanRuntime runtime, Path relayRoot, EgressRelay relay) {
        this.config = config;
        this.key = key.clone();
        this.runtime = runtime;
        this.relayRoot = relayRoot;
        this.relay = relay;
        this.channels = new Semaphore(config.maxWorkers() + 8);
    }

    private boolean networked() {
        return config.servers().values().stream().anyMatch(WorkerConfig.Worker::networked);
    }

    void prepare() throws IOException {
        if (networked()) {
            if (relayRoot == null || relay == null || config.relay() == null) throw new IOException("relay unavailable");
            prepareRelayRoot(relayRoot);
        }
        runtime.verify(config);
        runtime.reap(config.instance());
        if (networked()) clearRelayRoot(relayRoot);
        ready = true;
    }

    /** The relay root holds one socket directory per session and must be private to this service account. */
    static void prepareRelayRoot(Path root) throws IOException {
        var attributes = Files.readAttributes(root, java.nio.file.attribute.PosixFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        int uid = (int) Files.getAttribute(root, "unix:uid", java.nio.file.LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || attributes.isSymbolicLink() || uid != (int) Files.getAttribute(Path.of("/proc/self"), "unix:uid")
                || !attributes.permissions().equals(PosixFilePermissions.fromString("rwx------"))) {
            throw new IOException("invalid relay directory");
        }
    }

    static void clearRelayRoot(Path root) throws IOException {
        try (var entries = Files.list(root)) {
            for (var entry : (Iterable<Path>) entries::iterator) deleteTree(entry);
        }
    }

    private static void deleteTree(Path path) throws IOException {
        if (Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            try (var entries = Files.list(path)) {
                for (var entry : (Iterable<Path>) entries::iterator) deleteTree(entry);
            }
        }
        Files.deleteIfExists(path);
    }

    synchronized boolean reserve(String name, String session) {
        if (!ready || !config.servers().containsKey(name) || slots.containsKey(session) || slots.size() >= config.maxWorkers()
                || slots.values().stream().filter(name::equals).count() >= config.maxPerServer()) return false;
        slots.put(session, name);
        return true;
    }

    synchronized void release(String session) { slots.remove(session); }

    record Start(String server, String session) { }

    Start authenticate(byte[] bytes) throws IOException {
        var node = BridgeWire.JSON.readTree(bytes);
        WorkerConfig.fields(node, Set.of("server", "session", "key"));
        String name = node.path("server").asString("");
        String session = node.path("session").asString("");
        if (!node.path("key").isString() || !node.path("server").isString() || !node.path("session").isString()
                || !BridgeWire.matches(key, node.path("key").asString("")) || !BridgeWire.name(name) || !BridgeWire.session(session)
                || !config.servers().containsKey(name)) throw new IOException("start refused");
        return new Start(name, session);
    }

    void accept(SocketChannel socket) throws IOException {
        if (!channels.tryAcquire()) {
            socket.close();
            return;
        }
        connections.add(socket);
        Thread.ofVirtual().start(() -> {
            try (socket) {
                runSession(socket);
            } catch (IOException | RuntimeException ignored) {
                // No payload, exception or credential details reach logs.
            } finally {
                connections.remove(socket);
                channels.release();
            }
        });
    }

    private void runSession(SocketChannel socket) throws IOException {
        Start start = null;
        boolean reserved = false;
        RelaySession egress = null;
        AtomicReference<Process> worker = new AtomicReference<>();
        var lifetime = deadlines.schedule(() -> abort(socket, worker), WorkerConfig.TIMEOUT_SECONDS, TimeUnit.SECONDS);
        try (var in = new DataInputStream(Channels.newInputStream(socket)); var out = new DataOutputStream(Channels.newOutputStream(socket))) {
            var helloDeadline = deadlines.schedule(() -> abort(socket, worker), 4, TimeUnit.SECONDS);
            try {
                var frame = BridgeWire.read(in, 2048);
                if (frame.type() != BridgeWire.START) return;
                start = authenticate(frame.bytes());
            } finally {
                helloDeadline.cancel(false);
            }
            reserved = reserve(start.server(), start.session());
            if (!reserved) {
                BridgeWire.write(out, BridgeWire.BUSY, EMPTY);
                return;
            }
            var declared = config.servers().get(start.server());
            Process process;
            if (declared.networked()) {
                egress = openRelay(start, declared);
                process = runtime.startNetworked(config.instance(), start.session(), declared, config.relay(), egress.directory());
            } else {
                process = runtime.start(config.instance(), start.session(), declared);
            }
            worker.set(process);
            var stdout = new BufferedInputStream(process.getInputStream());
            BridgeWire.write(out, BridgeWire.OK, EMPTY);
            for (;;) {
                var frame = BridgeWire.read(in, BridgeWire.MAX_REQUEST);
                if (frame.type() != BridgeWire.REQUEST && frame.type() != BridgeWire.NOTIFY) return;
                if (!exchanges.tryAcquire()) {
                    BridgeWire.write(out, BridgeWire.BUSY, EMPTY);
                    return;
                }
                var deadline = deadlines.schedule(() -> abort(socket, worker), 12, TimeUnit.SECONDS);
                try {
                    byte[] message = BridgeWire.JSON.writeValueAsBytes(BridgeWire.JSON.readTree(frame.bytes()));
                    var stdin = process.getOutputStream();
                    stdin.write(message);
                    stdin.write('\n');
                    stdin.flush();
                    byte[] answer = frame.type() == BridgeWire.REQUEST ? response(stdout) : EMPTY;
                    BridgeWire.write(out, BridgeWire.OK, answer);
                } finally {
                    deadline.cancel(false);
                    exchanges.release();
                }
            }
        } finally {
            lifetime.cancel(false);
            abort(socket, worker);
            if (egress != null) egress.close();
            if (reserved) {
                try {
                    if (config.servers().get(start.server()).networked()) runtime.stopNetworked(config.instance(), start.session());
                    else runtime.stop(config.instance(), start.session());
                } catch (IOException e) {
                    ready = false;
                    System.err.println("stdio worker cleanup failed; new starts suspended");
                } finally {
                    release(start.session());
                }
            }
        }
    }

    /** One listening relay socket per session. Its location alone decides which server's targets apply. */
    record RelaySession(Path directory, ServerSocketChannel server, EgressRelay.Session session) implements AutoCloseable {
        @Override public void close() {
            session.close();
            EgressRelay.quietly(server);
            try {
                deleteTree(directory);
            } catch (IOException ignored) {
                // Removed with the next start of the service at the latest.
            }
        }
    }

    private RelaySession openRelay(Start start, WorkerConfig.Worker declared) throws IOException {
        return openRelay(relayRoot, start.session(), start.server(), declared.egress(), relay);
    }

    /**
     * Opens {@code root/<session>/relay.sock}; every connection on it is checked against {@code egress} under the
     * log label {@code label}. Shared by MCP workers (TU-06f) and terminal environments (TU-07e2 T5).
     */
    static RelaySession openRelay(Path root, String sessionId, String label, java.util.Set<String> egress, EgressRelay relay)
            throws IOException {
        Path directory = root.resolve(sessionId);
        Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx--x--x")));
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx--x--x"));
        var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        var session = new EgressRelay.Session(label, egress);
        var opened = new RelaySession(directory, server, session);
        try {
            Path socket = directory.resolve("relay.sock");
            server.bind(UnixDomainSocketAddress.of(socket));
            // The forwarder runs under a different, unprivileged id; nothing else can reach this directory.
            Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-rw-rw-"));
        } catch (IOException | RuntimeException e) {
            opened.close();
            throw e;
        }
        Thread.ofVirtual().start(() -> {
            while (server.isOpen()) {
                try {
                    SocketChannel client = server.accept();
                    Thread.ofVirtual().start(() -> relay.handle(Channels.newInputStream(client), Channels.newOutputStream(client), client, session));
                } catch (IOException e) {
                    return;
                }
            }
        });
        return opened;
    }

    private static void abort(SocketChannel socket, AtomicReference<Process> process) {
        try { socket.close(); } catch (IOException ignored) { }
        Process child = process.get();
        if (child != null) child.destroyForcibly();
    }

    static byte[] response(InputStream input) throws IOException {
        // Allow a bounded number of JSON-RPC notifications before the response.
        int budget = BridgeWire.MAX_REPLY;
        for (int line = 0; line < 8 && budget > 0; line++) {
            var out = new ByteArrayOutputStream();
            for (int b; (b = input.read()) != '\n'; ) {
                if (b == -1 || --budget < 0) throw new IOException("invalid worker response");
                out.write(b);
            }
            byte[] bytes = out.toByteArray();
            var json = BridgeWire.JSON.readTree(bytes);
            if (json == null || !json.isObject() || !"2.0".equals(json.path("jsonrpc").asString(""))) {
                throw new IOException("invalid worker response");
            }
            if (json.has("id") && (json.has("result") ^ json.has("error")) && !json.has("method")) return bytes;
            if (json.has("id") || !json.path("method").isString()) break;
        }
        throw new IOException("invalid worker response");
    }

    @Override public void close() {
        ready = false;
        for (var connection : connections) {
            try { connection.close(); } catch (IOException ignored) { }
        }
        deadlines.shutdown();
    }

    static void run(Map<String, String> env) throws IOException {
        if (!BridgeWire.nonRoot()) throw new IOException("non-root Linux required");
        Path socket = Path.of(env.getOrDefault("KEPLURA_STDIO_SOCKET", "/run/keplura-stdio/worker.sock"));
        Path keyFile = Path.of(env.getOrDefault("KEPLURA_STDIO_RUNNER_KEY_FILE", "/etc/keplura-stdio/runner.key"));
        Path configFile = Path.of(env.getOrDefault("KEPLURA_STDIO_WORKERS_FILE", "/etc/keplura-stdio/workers.json"));
        Path lockFile = socket.resolveSibling("worker.lock");
        Path baseline = Path.of(env.getOrDefault("KEPLURA_STDIO_SECCOMP_BASELINE", "/usr/share/containers/seccomp.json"));
        try (var lock = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var singleton = lock.tryLock()) {
            if (singleton == null) throw new IOException("worker service already running");
            Path relayRoot = Path.of(env.getOrDefault("KEPLURA_STDIO_RELAY_DIR", "/run/keplura-stdio-relay"));
            Path profile = PodmanRuntime.writeWorkerProfile(baseline, socket.getParent(), false);
            Path inetProfile = PodmanRuntime.writeWorkerProfile(baseline, socket.getParent(), true);
            try (var relay = new EgressRelay()) {
                serve(socket, WorkerConfig.read(configFile), BridgeWire.secret(keyFile), new PodmanRuntime(profile, inetProfile),
                        relayRoot, relay);
            } finally {
                Files.deleteIfExists(profile);
                Files.deleteIfExists(inetProfile);
            }
        }
    }

    private static void serve(Path socket, WorkerConfig config, byte[] key, PodmanRuntime runtime, Path relayRoot,
                              EgressRelay relay) throws IOException {
        try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
             var service = new WorkerService(config, key, runtime, relayRoot, relay)) {
            service.prepare(); // No listener or starts until effective limits and orphan cleanup are verified.
            if (Files.exists(socket, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                int mode = (int) Files.getAttribute(socket, "unix:mode", java.nio.file.LinkOption.NOFOLLOW_LINKS);
                if ((mode & 0170000) != 0140000) throw new IOException("invalid socket path");
                Files.delete(socket);
            }
            server.bind(UnixDomainSocketAddress.of(socket));
            Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-rw----"));
            while (true) service.accept(server.accept());
        }
    }
}
