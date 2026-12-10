package com.keplura.server.bridge;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * TU-07e2 terminal service ("Startdienst"): the only component that drives podman for Open Terminal. The Keplura
 * server reaches it over a private Unix socket with its own terminal key; one request per connection. The service maps
 * the opaque environment ID to a slot, org and person and builds every runtime argument itself (T3, T6).
 *
 * <p>Revision locks (T10, T17): every message carries a unique ID and its issue time; messages older than five minutes,
 * more than 30 s in the future, issued before this process started, or seen before are refused. A deleted environment
 * or attachment gets a durable tombstone before any teardown; starts, uploads and commands for it are refused without a
 * runtime call. Start, upload and teardown of one environment are serialized by a lock per environment.
 *
 * <p>Limits (T8): a slot per volume from a finite pool, per person and per org; running containers per person, org and
 * in total; concurrent exec per environment, org and in total, refused at once when exceeded.
 */
final class TerminalService implements AutoCloseable {
    static final int DATA = 7;
    static final int MAX_REQUEST = 1_600_000;
    static final int MAX_UPLOAD = 10 * 1024 * 1024;
    static final int MAX_EXPORT = 10 * 1024 * 1024;
    static final int MAX_ATTACHMENTS = 256;
    static final long MAX_AGE_MILLIS = 5 * 60_000L;
    static final long MAX_SKEW_MILLIS = 30_000L;
    static final int MAX_NONCES = 50_000;
    static final int MAX_PROCESSES = 16;
    static final int MAX_RUNNING_PROCESSES = 8;

    /** Error codes the server maps to fixed texts. Program codes pass through only from this list. */
    static final Set<String> PROGRAM_ERRORS = Set.of("invalid-path", "outside-home", "not-found", "not-regular", "binary",
            "read-only", "not-writable", "no-space", "too-large", "too-many-processes", "unknown-process", "invalid-request");

    static final class Running {
        final String env;
        final String name;
        final int slot;
        final long org;
        final long person;
        volatile long lastUsed;
        final Semaphore exec = new Semaphore(TerminalConfig.EXEC_PER_ENV);
        final AtomicInteger inflight = new AtomicInteger();
        final LinkedHashMap<String, Boolean> processes = new LinkedHashMap<>();
        int overruns;

        Running(String env, String name, int slot, long org, long person, long now) {
            this.env = env;
            this.name = name;
            this.slot = slot;
            this.org = org;
            this.person = person;
            this.lastUsed = now;
        }
    }

    static final class Refused extends Exception {
        final String code;

        Refused(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    private final TerminalConfig config;
    private final byte[] key;
    private final TerminalRuntime runtime;
    /** T5: relay root (0700) and relay; only set when the declaration names package sources. */
    private final Path relayRoot;
    private final EgressRelay relay;
    private final Map<String, WorkerService.RelaySession> relays = new ConcurrentHashMap<>();
    private final Path stateFile;
    private final LongSupplier clock;
    private final long startedAt;
    private TerminalState state;
    private final Map<String, Running> running = new ConcurrentHashMap<>();
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final Object startLock = new Object();
    private final Semaphore execTotal = new Semaphore(TerminalConfig.EXEC_TOTAL);
    private final Map<Long, Semaphore> execOrg = new ConcurrentHashMap<>();
    private final LinkedHashMap<String, Long> nonces = new LinkedHashMap<>();
    private final Semaphore connections = new Semaphore(64);
    private final ScheduledExecutorService timers = Executors.newScheduledThreadPool(2);
    private volatile boolean ready;
    private volatile boolean poolBlocked;
    private long ticks;

    TerminalService(TerminalConfig config, byte[] key, TerminalRuntime runtime, Path stateFile, LongSupplier clock) {
        this(config, key, runtime, stateFile, clock, null, null);
    }

    TerminalService(TerminalConfig config, byte[] key, TerminalRuntime runtime, Path stateFile, LongSupplier clock,
                    Path relayRoot, EgressRelay relay) {
        this.config = config;
        this.key = key.clone();
        this.runtime = runtime;
        this.relayRoot = relayRoot;
        this.relay = relay;
        this.stateFile = stateFile;
        this.clock = clock;
        this.startedAt = clock.getAsLong();
    }

    // ---- startup ----

    /** No listener or start before host, image, slots, quotas and state are proven and orphans are gone. */
    void prepare() throws IOException {
        if (config.networked()) {
            if (relayRoot == null || relay == null) throw new IOException("relay unavailable");
            WorkerService.prepareRelayRoot(relayRoot);
        }
        runtime.verifyHost(config);
        for (int i = 0; i < config.slots(); i++) runtime.verifySlot(config, config.slot(i));
        boolean known = TerminalState.exists(stateFile);
        state = TerminalState.load(stateFile);
        for (var index : state.slots.keySet()) if (index < 0 || index >= config.slots()) throw new IOException("state does not match slots");
        for (int i = 0; i < config.slots(); i++) {
            // Fail closed: a non-empty slot without an owner in the state is reported, never wiped automatically.
            if (!state.slots.containsKey(i) && !runtime.empty(config.slot(i))) {
                throw new IOException(known ? "unassigned slot not empty" : "terminal state missing");
            }
        }
        runtime.reap(config.instance());
        if (config.networked()) WorkerService.clearRelayRoot(relayRoot); // no forwarder of an earlier run is left
        for (var entry : List.copyOf(state.environments.entrySet())) {
            if (entry.getValue().confirmed() == 0) teardown(entry.getKey());
        }
        state.prune(clock.getAsLong());
        state.save();
        poolBlocked = !runtime.covered(config);
        ready = true;
    }

    void startTimers() {
        timers.scheduleWithFixedDelay(this::tick, 5, 5, TimeUnit.SECONDS);
    }

    // ---- connection handling ----

    void accept(SocketChannel socket) throws IOException {
        if (!connections.tryAcquire()) {
            socket.close();
            return;
        }
        Thread.ofVirtual().start(() -> {
            try (socket) {
                var deadline = timers.schedule(() -> quietly(socket), 120, TimeUnit.SECONDS);
                try {
                    serve(new DataInputStream(Channels.newInputStream(socket)), new DataOutputStream(Channels.newOutputStream(socket)));
                } finally {
                    deadline.cancel(false);
                }
            } catch (IOException | RuntimeException ignored) {
                // No payload, exception or credential detail reaches logs.
            } finally {
                connections.release();
            }
        });
    }

    void serve(DataInputStream in, DataOutputStream out) throws IOException {
        var frame = BridgeWire.read(in, MAX_REQUEST);
        if (frame.type() != BridgeWire.REQUEST) return;
        int reserved = 0;
        try {
            JsonNode request = BridgeWire.JSON.readTree(frame.bytes());
            // Review finding 4: uploads and exports hold up to two copies of a 10 MiB file; a fixed byte budget keeps
            // the service's small heap from running out. Over budget, the call fails at once with "busy".
            reserved = reservation(request.path("op").asString(""));
            if (reserved > 0 && !transferBudget.tryAcquire(reserved)) {
                reserved = 0;
                throw new Refused("busy");
            }
            var reply = handle(request, in);
            BridgeWire.write(out, BridgeWire.OK, BridgeWire.JSON.writeValueAsBytes(reply.json()));
            if (reply.data() != null) BridgeWire.write(out, DATA, reply.data());
        } catch (Refused refused) {
            BridgeWire.write(out, BridgeWire.FAILED, BridgeWire.JSON.writeValueAsBytes(
                    BridgeWire.JSON.createObjectNode().put("error", refused.code)));
        } catch (IllegalArgumentException | tools.jackson.core.JacksonException e) {
            BridgeWire.write(out, BridgeWire.FAILED, BridgeWire.JSON.writeValueAsBytes(
                    BridgeWire.JSON.createObjectNode().put("error", "invalid-request")));
        } catch (IOException e) {
            // Runtime or filesystem failure: a fixed answer, never details. A pending deletion stays pending.
            BridgeWire.write(out, BridgeWire.FAILED, BridgeWire.JSON.writeValueAsBytes(
                    BridgeWire.JSON.createObjectNode().put("error", "unavailable")));
        } finally {
            if (reserved > 0) transferBudget.release(reserved);
        }
    }

    /** Bytes the service may hold for uploads and exports at the same time. */
    static final int TRANSFER_BUDGET_BYTES = 64 * 1024 * 1024;
    final Semaphore transferBudget = new Semaphore(TRANSFER_BUDGET_BYTES);

    private static int reservation(String op) {
        return switch (op) {
            case "upload" -> MAX_UPLOAD;
            case "export" -> 2 * (MAX_EXPORT + 8192); // runtime output buffer plus the extracted copy
            default -> 0;
        };
    }

    record Reply(ObjectNode json, byte[] data) {
        static Reply of(ObjectNode json) { return new Reply(json, null); }
    }

    private static final Set<String> COMMON = Set.of("key", "op", "messageId", "issuedAt");
    private static final Set<String> ENV = Set.of("env", "generation", "org", "person");

    private static Set<String> fieldsOf(String op) {
        var fields = new HashSet<>(COMMON);
        switch (op) {
            case "ensure" -> { fields.addAll(ENV); fields.add("attachments"); }
            case "run" -> { fields.addAll(ENV); fields.addAll(Set.of("command", "wait")); }
            case "status" -> { fields.addAll(ENV); fields.addAll(Set.of("processId", "wait")); }
            case "list", "export" -> { fields.addAll(ENV); fields.add("path"); }
            case "read" -> { fields.addAll(ENV); fields.addAll(Set.of("path", "offset", "limit")); }
            case "write" -> { fields.addAll(ENV); fields.addAll(Set.of("path", "content")); }
            case "upload" -> { fields.addAll(ENV); fields.addAll(Set.of("attachmentId", "name", "size")); }
            case "deleteAttachment" -> fields.addAll(Set.of("env", "attachmentId"));
            case "delete" -> fields.add("env");
            case "stopOrg" -> fields.add("org");
            case "reconcile" -> fields.add("active");
            case "health" -> { }
            default -> throw new IllegalArgumentException("unknown operation");
        }
        return fields;
    }

    Reply handle(JsonNode request, DataInputStream in) throws IOException, Refused {
        if (request == null || !request.isObject() || !request.path("op").isString()) throw new Refused("invalid-request");
        String op = request.path("op").asString();
        Set<String> fields;
        try {
            fields = fieldsOf(op);
            WorkerConfig.fields(request, fields);
        } catch (IllegalArgumentException e) {
            throw new Refused("invalid-request");
        }
        // Authenticate before anything else is looked at or remembered.
        if (!request.path("key").isString() || !BridgeWire.matches(key, request.path("key").asString())) throw new Refused("refused");
        if (!ready) throw new Refused("unavailable");
        fresh(request);
        for (String field : fields) if (!request.has(field) && !Set.of("wait", "offset", "limit", "attachments").contains(field)) {
            throw new Refused("invalid-request");
        }
        return switch (op) {
            case "ensure" -> ensure(afterStop(envRequest(request), request), request);
            case "run", "status", "list", "read", "write", "export" -> command(op, afterStop(envRequest(request), request), request);
            case "upload" -> upload(afterStop(envRequest(request), request), request, in);
            case "deleteAttachment" -> deleteAttachment(env(request), positive(request, "attachmentId"));
            case "delete" -> delete(env(request));
            case "stopOrg" -> stopOrg(positive(request, "org"), request.path("issuedAt").asLong());
            case "reconcile" -> reconcile(request.path("active"));
            case "health" -> health();
            default -> throw new Refused("invalid-request");
        };
    }

    /** T17 (g): unique message IDs, bounded age and skew, nothing issued before this process started. */
    private void fresh(JsonNode request) throws Refused {
        String id = request.path("messageId").asString("");
        var issued = request.path("issuedAt");
        if (!BridgeWire.session(id) || !issued.isIntegralNumber() || !issued.canConvertToLong()) throw new Refused("invalid-request");
        long now = clock.getAsLong();
        long at = issued.asLong();
        if (at < now - MAX_AGE_MILLIS || at > now + MAX_SKEW_MILLIS || at < startedAt) throw new Refused("stale");
        synchronized (nonces) {
            nonces.values().removeIf(expiry -> expiry < now);
            if (nonces.containsKey(id)) throw new Refused("stale");
            if (nonces.size() >= MAX_NONCES) throw new Refused("busy"); // fail closed, never evict inside the window
            nonces.put(id, at + MAX_AGE_MILLIS + MAX_SKEW_MILLIS);
        }
    }

    record EnvRequest(String env, long generation, long org, long person) { }

    /**
     * Review finding 2 (T15): when the server switched the terminal off, its stopOrg message carries the time. Any
     * environment message of that org issued earlier is late and refused, so it cannot restart a container.
     * Entries older than the message window are pruned (such messages are refused by age anyway).
     */
    private final Map<Long, Long> orgStops = new java.util.concurrent.ConcurrentHashMap<>();

    private EnvRequest afterStop(EnvRequest r, JsonNode request) throws Refused {
        if (stoppedSince(r.org(), request)) throw new Refused("stale");
        return r;
    }

    private boolean stoppedSince(long org, JsonNode request) {
        Long stoppedAt = orgStops.get(org);
        // The stop's own issue time counts as stopped: a message stamped in the same millisecond is refused too.
        return stoppedAt != null && request.path("issuedAt").asLong() <= stoppedAt;
    }

    private static String env(JsonNode request) throws Refused {
        String env = request.path("env").asString("");
        if (!request.path("env").isString() || !BridgeWire.session(env)) throw new Refused("invalid-request");
        return env;
    }

    private static long positive(JsonNode request, String field) throws Refused {
        var value = request.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 1) throw new Refused("invalid-request");
        return value.asLong();
    }

    private static EnvRequest envRequest(JsonNode request) throws Refused {
        return new EnvRequest(env(request), positive(request, "generation"), positive(request, "org"), positive(request, "person"));
    }

    ReentrantLock lock(String env) { return locks.computeIfAbsent(env, e -> new ReentrantLock()); }

    private boolean tombstoned(String env) {
        synchronized (this) { return state.environments.containsKey(env); }
    }

    /** The slot must belong to the same org and person; a stale generation is refused. */
    private TerminalState.Slot owned(EnvRequest r) throws Refused {
        synchronized (this) {
            Integer index = state.slotOf(r.env());
            if (index == null) return null;
            var slot = state.slots.get(index);
            if (slot.org() != r.org() || slot.person() != r.person()) throw new Refused("refused");
            if (r.generation() < slot.generation()) throw new Refused("stale");
            return slot;
        }
    }

    // ---- ensure: slot, start, attachment reconciliation ----

    private Reply ensure(EnvRequest r, JsonNode request) throws IOException, Refused {
        Set<Long> attachments = new HashSet<>();
        var list = request.path("attachments");
        if (request.has("attachments") && (!list.isArray() || list.size() > MAX_ATTACHMENTS)) throw new Refused("invalid-request");
        for (var item : list) {
            if (!item.isIntegralNumber() || !item.canConvertToLong() || item.asLong() < 1) throw new Refused("invalid-request");
            attachments.add(item.asLong());
        }
        var lock = lock(r.env());
        lock.lock();
        try {
            if (tombstoned(r.env())) throw new Refused("deleted");
            long now = clock.getAsLong();
            int index;
            synchronized (this) {
                var slot = owned(r);
                if (slot == null) {
                    index = allocate(r);
                } else {
                    index = state.slotOf(r.env());
                    state.slots.put(index, new TerminalState.Slot(r.env(), r.org(), r.person(), Math.max(slot.generation(), r.generation()), now));
                }
                state.save();
            }
            boolean started = false;
            var current = running.get(r.env());
            if (current == null) {
                Path uploads = config.slot(index).resolve("uploads");
                keepOnly(r.env(), uploads, attachments);
                synchronized (startLock) {
                    makeRoom(r);
                    startContainer(r.env(), config.slot(index));
                    running.put(r.env(), new Running(r.env(), TerminalRuntime.name(config.instance(), r.env()), index, r.org(), r.person(), now));
                }
                // stopOrg records its cutoff before it reads `running`: if it ran during this start and missed the
                // container, the cutoff is visible here (review finding: start racing a switch-off).
                if (stoppedSince(r.org(), request)) {
                    stop(r.env());
                    throw new Refused("stale");
                }
                started = true;
            } else {
                current.lastUsed = now;
            }
            var reply = BridgeWire.JSON.createObjectNode().put("started", started);
            var missing = reply.putArray("missing");
            Set<Long> present = present(config.slot(index).resolve("uploads"));
            for (long id : attachments) {
                if (!present.contains(id) && !attachmentTombstoned(r.env(), id)) missing.add(id);
            }
            return Reply.of(reply);
        } finally {
            lock.unlock();
        }
    }

    /** T5: a networked environment gets its own relay socket for as long as its container runs. */
    private void startContainer(String env, Path slot) throws IOException {
        if (!config.networked()) {
            runtime.start(config, env, slot);
            return;
        }
        closeRelay(env); // a socket left by a failed earlier start
        WorkerService.deleteTree(relayRoot.resolve(env)); // a directory whose removal failed earlier (env is 32 hex)
        var session = WorkerService.openRelay(relayRoot, env, "terminal", config.egress(), relay);
        relays.put(env, session);
        try {
            runtime.start(config, env, slot, session.directory());
        } catch (IOException | RuntimeException e) {
            closeRelay(env);
            throw e;
        }
    }

    private void closeRelay(String env) {
        var session = relays.remove(env);
        if (session != null) session.close();
    }

    private int allocate(EnvRequest r) throws Refused, IOException {
        if (poolBlocked) throw new Refused("pool-unavailable");
        long byPerson = state.slots.values().stream().filter(s -> s.person() == r.person() && s.org() == r.org()).count();
        long byOrg = state.slots.values().stream().filter(s -> s.org() == r.org()).count();
        if (byPerson >= config.maxVolumesPerPerson()) throw new Refused("person-volumes");
        if (byOrg >= config.maxVolumesPerOrg()) throw new Refused("org-volumes");
        for (int i = 0; i < config.slots(); i++) {
            if (state.slots.containsKey(i)) continue;
            if (!runtime.empty(config.slot(i))) throw new Refused("unavailable");
            state.slots.put(i, new TerminalState.Slot(r.env(), r.org(), r.person(), r.generation(), clock.getAsLong()));
            return i;
        }
        throw new Refused("pool-full");
    }

    /** Active limits; at the person limit the person's own longest-unused idle container is stopped (never another's). */
    private void makeRoom(EnvRequest r) throws Refused, IOException {
        var own = running.values().stream().filter(x -> x.person == r.person() && x.org == r.org()).toList();
        if (own.size() >= config.maxActivePerPerson()) {
            var idle = own.stream().filter(x -> x.inflight.get() == 0)
                    .sorted(java.util.Comparator.comparingLong(x -> x.lastUsed)).toList();
            boolean freed = false;
            for (var candidate : idle) {
                // Only an environment nobody is starting, uploading to or tearing down; waiting here could deadlock.
                var other = lock(candidate.env);
                if (!other.tryLock()) continue;
                try {
                    if (running.get(candidate.env) != candidate || candidate.inflight.get() != 0) continue;
                    stop(candidate.env);
                    freed = true;
                    break;
                } finally {
                    other.unlock();
                }
            }
            if (!freed) throw new Refused("person-active");
        }
        if (running.values().stream().filter(x -> x.org == r.org()).count() >= config.maxActivePerOrg()) throw new Refused("org-active");
        if (running.size() >= config.maxActive()) throw new Refused("total-active");
    }

    private void keepOnly(String env, Path uploads, Set<Long> attachments) throws IOException {
        try (var files = Files.list(uploads)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                Long id = attachmentId(file.getFileName().toString());
                if (id == null || !attachments.contains(id) || attachmentTombstoned(env, id)) Files.deleteIfExists(file);
            }
        }
    }

    private static Set<Long> present(Path uploads) throws IOException {
        Set<Long> ids = new HashSet<>();
        try (var files = Files.list(uploads)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                Long id = attachmentId(file.getFileName().toString());
                if (id != null) ids.add(id);
            }
        }
        return ids;
    }

    static Long attachmentId(String fileName) {
        int dash = fileName.indexOf('-');
        if (dash < 1 || dash > 18) return null;
        try {
            return Long.parseLong(fileName.substring(0, dash));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean attachmentTombstoned(String env, long id) {
        synchronized (this) { return state.attachments.containsKey(TerminalState.attachmentKey(env, id)); }
    }

    // ---- commands and file operations ----

    private Reply command(String op, EnvRequest r, JsonNode request) throws IOException, Refused {
        if (tombstoned(r.env())) throw new Refused("deleted");
        owned(r);
        var env = running.get(r.env());
        if (env == null) throw new Refused("not-running");
        if (env.org != r.org() || env.person != r.person()) throw new Refused("refused");
        var org = execOrg.computeIfAbsent(r.org(), o -> new Semaphore(TerminalConfig.EXEC_PER_ORG));
        if (!env.exec.tryAcquire()) throw new Refused("busy");
        if (!org.tryAcquire()) {
            env.exec.release();
            throw new Refused("busy");
        }
        if (!execTotal.tryAcquire()) {
            org.release();
            env.exec.release();
            throw new Refused("busy");
        }
        env.inflight.incrementAndGet();
        try {
            env.lastUsed = clock.getAsLong();
            return switch (op) {
                case "run" -> runCommand(env, request);
                case "status" -> processStatus(env, request);
                case "export" -> export(env, request);
                default -> file(env, op, request);
            };
        } finally {
            env.inflight.decrementAndGet();
            env.lastUsed = clock.getAsLong();
            execTotal.release();
            org.release();
            env.exec.release();
        }
    }

    private static int waitSeconds(JsonNode request) throws Refused {
        if (!request.has("wait")) return 0;
        var wait = request.path("wait");
        if (!wait.isIntegralNumber() || !wait.canConvertToInt() || wait.asInt() < 0 || wait.asInt() > 60) throw new Refused("invalid-request");
        return wait.asInt();
    }

    private Reply runCommand(Running env, JsonNode request) throws IOException, Refused {
        var command = request.path("command");
        if (!command.isString() || command.asString().isBlank() || command.asString().length() > 8000) throw new Refused("invalid-request");
        int wait = waitSeconds(request);
        synchronized (env.processes) {
            long open = env.processes.values().stream().filter(done -> !done).count();
            if (open >= MAX_RUNNING_PROCESSES) throw new Refused("too-many-processes");
        }
        var payload = BridgeWire.JSON.createObjectNode().put("command", command.asString()).put("wait", wait);
        var answer = program(env, "keplura-term.py", "run", payload, 512 * 1024, Duration.ofSeconds(wait + 15L));
        remember(env, answer);
        return Reply.of(answer);
    }

    private Reply processStatus(Running env, JsonNode request) throws IOException, Refused {
        String id = request.path("processId").asString("");
        if (!id.matches("[0-9a-f]{16}")) throw new Refused("invalid-request");
        synchronized (env.processes) {
            if (!env.processes.containsKey(id)) throw new Refused("unknown-process");
        }
        int wait = waitSeconds(request);
        var payload = BridgeWire.JSON.createObjectNode().put("processId", id).put("wait", wait);
        var answer = program(env, "keplura-term.py", "status", payload, 512 * 1024, Duration.ofSeconds(wait + 15L));
        remember(env, answer);
        return Reply.of(answer);
    }

    /** Process IDs of the current container generation only; at most 16, finished ones give way first. */
    private static void remember(Running env, ObjectNode answer) {
        String id = answer.path("processId").asString("");
        if (!id.matches("[0-9a-f]{16}")) return;
        boolean finished = "finished".equals(answer.path("status").asString(""));
        synchronized (env.processes) {
            env.processes.put(id, finished);
            var it = env.processes.entrySet().iterator();
            while (env.processes.size() > MAX_PROCESSES && it.hasNext()) {
                if (it.next().getValue()) it.remove();
            }
        }
    }

    private Reply file(Running env, String op, JsonNode request) throws IOException, Refused {
        var payload = BridgeWire.JSON.createObjectNode();
        var path = request.path("path");
        if (!path.isString() || path.asString().length() > 4096) throw new Refused("invalid-request");
        payload.put("path", path.asString());
        if ("read".equals(op)) {
            for (String field : List.of("offset", "limit")) {
                if (request.has(field)) {
                    var value = request.path(field);
                    if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 0) throw new Refused("invalid-request");
                    payload.put(field, value.asInt());
                }
            }
        }
        if ("write".equals(op)) {
            var content = request.path("content");
            if (!content.isString() || content.asString().length() > 200_000) throw new Refused("invalid-request");
            payload.put("content", content.asString());
        }
        return Reply.of(program(env, "keplura-file.py", op, payload, 512 * 1024, Duration.ofSeconds(30)));
    }

    private Reply export(Running env, JsonNode request) throws IOException, Refused {
        var path = request.path("path");
        if (!path.isString() || path.asString().length() > 4096) throw new Refused("invalid-request");
        var payload = BridgeWire.JSON.createObjectNode().put("path", path.asString());
        var result = runtime.exec(env.name, "keplura-file.py", "export", BridgeWire.JSON.writeValueAsBytes(payload),
                MAX_EXPORT + 8192, Duration.ofSeconds(60));
        byte[] out = result.stdout();
        if (result.exit() != 0) {
            programError(out);
            throw new Refused("unavailable");
        }
        int newline = -1;
        for (int i = 0; i < Math.min(out.length, 4096); i++) if (out[i] == '\n') { newline = i; break; }
        if (newline < 0) throw new Refused("unavailable");
        var header = BridgeWire.JSON.readTree(new String(out, 0, newline, StandardCharsets.UTF_8));
        byte[] data = java.util.Arrays.copyOfRange(out, newline + 1, out.length);
        if (!header.isObject() || header.path("size").asLong(-1) != data.length || data.length > MAX_EXPORT) throw new Refused("unavailable");
        String name = header.path("name").asString("");
        if (name.isEmpty() || name.length() > 255) throw new Refused("unavailable");
        return new Reply(BridgeWire.JSON.createObjectNode().put("name", name).put("size", data.length), data);
    }

    private ObjectNode program(Running env, String program, String op, ObjectNode payload, int maxOut, Duration timeout)
            throws IOException, Refused {
        var result = runtime.exec(env.name, program, op, BridgeWire.JSON.writeValueAsBytes(payload), maxOut, timeout);
        if (result.exit() != 0) {
            programError(result.stdout());
            throw new Refused("unavailable");
        }
        var answer = BridgeWire.JSON.readTree(result.stdout());
        if (!(answer instanceof ObjectNode object)) throw new Refused("unavailable");
        return object;
    }

    /** The program's answer is untrusted: only listed codes pass, anything else is a generic failure. */
    private static void programError(byte[] stdout) throws Refused {
        try {
            var answer = BridgeWire.JSON.readTree(stdout);
            String code = answer.path("error").asString("");
            if (PROGRAM_ERRORS.contains(code)) throw new Refused(code);
        } catch (tools.jackson.core.JacksonException | IllegalArgumentException ignored) {
            // falls through to the generic failure
        }
    }

    // ---- uploads ----

    private Reply upload(EnvRequest r, JsonNode request, DataInputStream in) throws IOException, Refused {
        long attachment = positive(request, "attachmentId");
        String name = request.path("name").asString("");
        var sizeNode = request.path("size");
        if (!sizeNode.isIntegralNumber() || !sizeNode.canConvertToLong() || sizeNode.asLong() < 0) throw new Refused("invalid-request");
        long size = sizeNode.asLong();
        if (!request.path("name").isString() || !name.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,119}") || size > MAX_UPLOAD) {
            throw new Refused("invalid-request");
        }
        var frame = BridgeWire.read(in, MAX_UPLOAD);
        if (frame.type() != DATA || frame.bytes().length != size) throw new Refused("invalid-request");
        var lock = lock(r.env());
        lock.lock();
        try {
            if (tombstoned(r.env()) || attachmentTombstoned(r.env(), attachment)) throw new Refused("deleted");
            owned(r);
            Integer index;
            synchronized (this) { index = state.slotOf(r.env()); }
            if (index == null) throw new Refused("not-running");
            Path uploads = config.slot(index).resolve("uploads");
            Path temp = Files.createTempFile(uploads, ".upload-", ".part", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-r--r--")));
            try {
                try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
                    channel.write(java.nio.ByteBuffer.wrap(frame.bytes()));
                    channel.force(true);
                }
                Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-r--r--"));
                // Checked again right before the file becomes visible: a deletion in between leaves nothing behind.
                if (tombstoned(r.env()) || attachmentTombstoned(r.env(), attachment)) throw new Refused("deleted");
                removeAttachmentFiles(uploads, attachment);
                Files.move(temp, uploads.resolve(attachment + "-" + name), StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
            return Reply.of(BridgeWire.JSON.createObjectNode().put("stored", true));
        } finally {
            lock.unlock();
        }
    }

    private static void removeAttachmentFiles(Path uploads, long attachment) throws IOException {
        try (var files = Files.list(uploads)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                Long id = attachmentId(file.getFileName().toString());
                if (id != null && id == attachment) Files.deleteIfExists(file);
            }
        }
    }

    // ---- stop, delete, reconcile ----

    /** Stops the container (open descriptors close with it); the slot and its files stay. */
    private void stop(String env) throws IOException {
        var current = running.remove(env);
        if (current == null) return;
        synchronized (this) {
            // The retention period counts from the last use, so that time is kept before the container goes.
            Integer index = state.slotOf(env);
            var slot = index == null ? null : state.slots.get(index);
            if (slot != null && current.lastUsed > slot.lastUsed()) {
                state.slots.put(index, new TerminalState.Slot(slot.env(), slot.org(), slot.person(), slot.generation(), current.lastUsed));
                state.save();
            }
        }
        try {
            runtime.remove(config, env);
        } finally {
            closeRelay(env);
        }
    }

    private Reply deleteAttachment(String env, long attachment) throws IOException {
        var lock = lock(env);
        lock.lock();
        try {
            Integer index;
            synchronized (this) {
                state.attachments.put(TerminalState.attachmentKey(env, attachment), clock.getAsLong());
                state.save();
                index = state.slotOf(env);
            }
            stop(env);
            if (index != null) removeAttachmentFiles(config.slot(index).resolve("uploads"), attachment);
            return Reply.of(BridgeWire.JSON.createObjectNode().put("removed", true));
        } finally {
            lock.unlock();
        }
    }

    private Reply delete(String env) throws IOException {
        var lock = lock(env);
        lock.lock();
        try {
            synchronized (this) {
                state.environments.putIfAbsent(env, new TerminalState.Tombstone(clock.getAsLong(), 0));
                state.save();
            }
            teardown(env);
            return Reply.of(BridgeWire.JSON.createObjectNode().put("deleted", true));
        } finally {
            lock.unlock();
        }
    }

    /** Container gone, slot emptied and proven empty, slot freed, tombstone confirmed: in this order. */
    private void teardown(String env) throws IOException {
        stop(env);
        runtime.remove(config, env);
        closeRelay(env);
        Integer index;
        synchronized (this) { index = state.slotOf(env); }
        if (index != null) {
            runtime.wipe(config.slot(index));
            synchronized (this) {
                state.slots.remove(index);
                state.save();
            }
        }
        synchronized (this) {
            var tomb = state.environments.get(env);
            if (tomb != null) state.environments.put(env, new TerminalState.Tombstone(tomb.created(), clock.getAsLong()));
            state.save();
        }
    }

    private Reply stopOrg(long org, long issuedAt) throws IOException {
        long now = clock.getAsLong();
        List<Running> snapshot;
        // Under startLock (as running.put in ensure): a start either finished before, and is in the snapshot, or sees
        // the cutoff in its re-check afterwards. Only the snapshot is taken under it; env locks come after.
        synchronized (startLock) {
            orgStops.values().removeIf(at -> at < now - MAX_AGE_MILLIS - MAX_SKEW_MILLIS);
            orgStops.merge(org, issuedAt, Math::max);
            snapshot = List.copyOf(running.values());
        }
        int stopped = 0;
        for (var env : snapshot) {
            if (env.org != org) continue;
            var lock = lock(env.env);
            lock.lock();
            try {
                stop(env.env);
                stopped++;
            } finally {
                lock.unlock();
            }
        }
        return Reply.of(BridgeWire.JSON.createObjectNode().put("stopped", stopped));
    }

    /**
     * L-c: removes slots whose environment the server no longer lists as active. Only a complete, authenticated list
     * counts; if more than 2 objects or a quarter of the occupied slots would go, nothing is deleted and the finding is
     * reported instead.
     */
    private Reply reconcile(JsonNode active) throws IOException, Refused {
        if (!active.isArray() || active.size() > 4096) throw new Refused("invalid-request");
        Set<String> listed = new HashSet<>();
        for (var item : active) {
            if (!item.isString() || !BridgeWire.session(item.asString())) throw new Refused("invalid-request");
            listed.add(item.asString());
        }
        long now = clock.getAsLong();
        List<String> unknown = new ArrayList<>();
        int occupied;
        synchronized (this) {
            occupied = state.slots.size();
            for (var slot : state.slots.values()) {
                if (!listed.contains(slot.env()) && now - slot.lastUsed() > MAX_AGE_MILLIS) unknown.add(slot.env());
            }
        }
        var reply = BridgeWire.JSON.createObjectNode();
        if (unknown.size() > 2 || unknown.size() * 4 > occupied) { // design: more than 2 OR more than a quarter
            System.err.println("terminal reconcile withheld: " + unknown.size() + " unknown environments");
            return Reply.of(reply.put("deleted", 0).put("withheld", unknown.size()));
        }
        for (String env : unknown) delete(env);
        return Reply.of(reply.put("deleted", unknown.size()).put("withheld", 0));
    }

    private Reply health() {
        int free;
        synchronized (this) { free = config.slots() - state.slots.size(); }
        return Reply.of(BridgeWire.JSON.createObjectNode().put("ready", ready).put("poolBlocked", poolBlocked)
                .put("freeSlots", free).put("running", running.size()));
    }

    // ---- periodic checks ----

    void tick() {
        try {
            ticks++;
            checkExecSessions();
            if (ticks % 6 == 0) idleAndRetention();
            if (ticks % 60 == 0) poolBlocked = !runtime.covered(config);
        } catch (IOException | RuntimeException | Error e) {
            // Never let one failure (even OutOfMemoryError) cancel the periodic schedule.
            System.err.println("terminal maintenance step failed");
        }
    }

    /** N1/L-h: more running exec sessions than granted, twice in a row, stops the container. */
    void checkExecSessions() throws IOException {
        for (var env : List.copyOf(running.values())) {
            int granted = env.inflight.get();
            int sessions;
            try {
                sessions = runtime.execSessions(env.name);
            } catch (IOException | RuntimeException e) {
                // One container that cannot be inspected (e.g. removed outside the service) must not block the others.
                System.err.println("terminal exec check skipped for one environment");
                continue;
            }
            if (sessions > granted) {
                if (++env.overruns >= 2) {
                    System.err.println("terminal exec sessions exceeded grants; container stopped");
                    var lock = lock(env.env);
                    lock.lock();
                    try { stop(env.env); } finally { lock.unlock(); }
                }
            } else {
                env.overruns = 0;
            }
        }
    }

    void idleAndRetention() throws IOException {
        long now = clock.getAsLong();
        for (var env : List.copyOf(running.values())) {
            if (env.inflight.get() == 0 && now - env.lastUsed > config.idleMinutes() * 60_000L) {
                var lock = lock(env.env);
                lock.lock();
                try { stop(env.env); } finally { lock.unlock(); }
            }
        }
        List<String> due = new ArrayList<>();
        synchronized (this) {
            for (var entry : List.copyOf(state.slots.entrySet())) {
                var slot = entry.getValue();
                var live = running.get(slot.env());
                long last = live == null ? slot.lastUsed() : Math.max(slot.lastUsed(), live.lastUsed);
                if (last != slot.lastUsed()) state.slots.put(entry.getKey(), new TerminalState.Slot(slot.env(), slot.org(), slot.person(), slot.generation(), last));
                if (live == null && now - last > config.retentionDays() * 24L * 60 * 60 * 1000) due.add(slot.env());
            }
            state.prune(now);
            state.save();
        }
        for (String env : due) delete(env);
    }

    private static void quietly(SocketChannel socket) {
        try { socket.close(); } catch (IOException ignored) { }
    }

    @Override public void close() {
        ready = false;
        timers.shutdownNow();
        for (String env : List.copyOf(relays.keySet())) closeRelay(env);
    }

    // ---- process entry ----

    static void run(Map<String, String> env) throws IOException {
        if (!BridgeWire.nonRoot()) throw new IOException("non-root Linux required");
        Path socket = Path.of(env.getOrDefault("KEPLURA_TERMINAL_SOCKET", "/run/keplura-terminal/terminal.sock"));
        Path keyFile = Path.of(env.getOrDefault("KEPLURA_TERMINAL_KEY_FILE", "/etc/keplura-terminal/terminal.key"));
        Path configFile = Path.of(env.getOrDefault("KEPLURA_TERMINAL_CONFIG_FILE", "/etc/keplura-terminal/terminal.json"));
        Path stateDir = Path.of(env.getOrDefault("KEPLURA_TERMINAL_STATE_DIR", "/var/lib/keplura-terminal/state"));
        Path baseline = Path.of(env.getOrDefault("KEPLURA_TERMINAL_SECCOMP_BASELINE", "/usr/share/containers/seccomp.json"));
        Path relayRoot = Path.of(env.getOrDefault("KEPLURA_TERMINAL_RELAY_DIR", "/run/keplura-terminal-relay"));
        WorkerService.prepareRelayRoot(stateDir); // private directory of this account (0700, no symlink)
        try (var lock = FileChannel.open(socket.resolveSibling("terminal.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var singleton = lock.tryLock()) {
            if (singleton == null) throw new IOException("terminal service already running");
            var config = TerminalConfig.read(configFile);
            Path profile = TerminalRuntime.writeProfile(baseline, socket.getParent(), config.networked());
            try (var relay = config.networked() ? new EgressRelay() : null;
                 var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
                 var service = new TerminalService(config, BridgeWire.secret(keyFile), TerminalRuntime.system(profile),
                         stateDir.resolve("state.json"), System::currentTimeMillis, config.networked() ? relayRoot : null, relay)) {
                service.prepare();
                if (Files.exists(socket, LinkOption.NOFOLLOW_LINKS)) {
                    int mode = (int) Files.getAttribute(socket, "unix:mode", LinkOption.NOFOLLOW_LINKS);
                    if ((mode & 0170000) != 0140000) throw new IOException("invalid socket path");
                    Files.delete(socket);
                }
                server.bind(UnixDomainSocketAddress.of(socket));
                Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-rw----"));
                service.startTimers();
                while (true) service.accept(server.accept());
            } finally {
                Files.deleteIfExists(profile);
            }
        }
    }
}
