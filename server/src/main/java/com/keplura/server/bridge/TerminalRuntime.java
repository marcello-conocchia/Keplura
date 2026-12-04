package com.keplura.server.bridge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * TU-07e2: rootless podman control for the per-chat terminal containers. The full container specification is built
 * here from {@link TerminalConfig} and constants (T6); after create, inspect proves image, mounts, network and user
 * before the container starts (T1, T4, T16). Commands run as short {@code podman exec} of fixed programs from the
 * read-only image; the request only ever travels on stdin.
 */
final class TerminalRuntime {
    static final String LABEL_INSTANCE = "com.keplura.terminal.instance";
    static final String LABEL_ENV = "com.keplura.terminal.env";
    static final String USER = "1000:1000";
    static final String HOME = "/home/user";
    static final String UPLOADS = HOME + "/uploads";
    static final String PYTHON = "/usr/bin/python3";
    static final Duration CONTROL_TIMEOUT = Duration.ofSeconds(20);

    record Result(int exit, byte[] stdout) {
        String text() { return new String(stdout, StandardCharsets.UTF_8); }
    }

    interface Control {
        Result podman(List<String> args, byte[] stdin, int maxOut, Duration timeout) throws IOException;
        /** {@code stat -f} of a path: block size, total blocks, free blocks, total inodes, free inodes. */
        long[] statfs(Path path) throws IOException;
    }

    private final Control control;
    private final Path profile;

    TerminalRuntime(Control control, Path profile) {
        this.control = control;
        this.profile = profile;
    }

    static TerminalRuntime system(Path profile) {
        return new TerminalRuntime(new Control() {
            @Override public Result podman(List<String> args, byte[] stdin, int maxOut, Duration timeout) throws IOException {
                var command = new ArrayList<>(List.of(PodmanRuntime.EXECUTABLE, "--remote=false"));
                command.addAll(args);
                return execute(command, stdin, maxOut, timeout);
            }

            @Override public long[] statfs(Path path) throws IOException {
                var r = execute(List.of("/usr/bin/stat", "-f", "-c", "%S %b %a %c %d", "--", path.toString()), new byte[0], 1024, CONTROL_TIMEOUT);
                String[] parts = r.text().strip().split(" ");
                if (r.exit() != 0 || parts.length != 5) throw new IOException("statfs unavailable");
                long[] values = new long[5];
                for (int i = 0; i < 5; i++) values[i] = Long.parseLong(parts[i]);
                return values;
            }
        }, profile);
    }

    /**
     * Derives the terminal profile from the runtime's baseline: io_uring denied, {@code socket} only for AF_UNIX
     * (local tools such as multiprocessing). Every network family stays refused even on loopback (T2, T4).
     */
    static Path writeProfile(Path baseline, Path directory) throws IOException {
        if (Files.size(baseline) > 262_144) throw new IOException("invalid seccomp baseline");
        var source = BridgeWire.JSON.readTree(Files.readAllBytes(baseline));
        if (!(source instanceof tools.jackson.databind.node.ObjectNode policy)
                || !"SCMP_ACT_ERRNO".equals(policy.path("defaultAction").asString(""))
                || !policy.path("syscalls").isArray()) throw new IOException("invalid seccomp baseline");
        var rules = BridgeWire.JSON.createArrayNode();
        var denied = Set.of("socket", "socketcall", "io_uring_setup", "io_uring_enter", "io_uring_register");
        for (var rule : policy.path("syscalls")) {
            if (!(rule instanceof tools.jackson.databind.node.ObjectNode object) || !rule.path("names").isArray()) {
                throw new IOException("invalid seccomp rule");
            }
            var names = BridgeWire.JSON.createArrayNode();
            for (var name : rule.path("names")) {
                if (!name.isString()) throw new IOException("invalid syscall name");
                if (!denied.contains(name.asString())) names.add(name.asString());
            }
            if (!names.isEmpty()) rules.add(object.deepCopy().set("names", names));
        }
        var unix = rules.addObject();
        unix.putArray("names").add("socket");
        unix.put("action", "SCMP_ACT_ALLOW");
        unix.putArray("args").addObject().put("index", 0).put("value", 1).put("op", "SCMP_CMP_EQ"); // AF_UNIX
        policy.set("syscalls", rules);
        Path path = Files.createTempFile(directory, "terminal-seccomp-", ".json",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.write(path, BridgeWire.JSON.writeValueAsBytes(policy));
            return path;
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(path);
            throw e;
        }
    }

    // ---- startup checks ----

    void verifyHost(TerminalConfig config) throws IOException {
        var info = BridgeWire.JSON.readTree(ok(List.of("info", "--format", "json"), 65_536).text());
        var host = info.path("host");
        if (!host.path("security").path("rootless").asBoolean(false) || !"v2".equals(host.path("cgroupVersion").asString(""))) {
            throw new IOException("rootless cgroup v2 required");
        }
        // T16: the declared image ID must be present locally; it is never pulled and never resolved by tag.
        String id = ok(List.of("image", "inspect", "--format", "{{.Id}}", config.imageId()), 1024).text().strip();
        if (!config.imageId().equals(id)) throw new IOException("declared image unavailable");
    }

    /** Proves a slot: plain directories, uploads owned by the service, home owned by the container user, quota in effect. */
    void verifySlot(TerminalConfig config, Path slot) throws IOException {
        for (Path dir : List.of(slot, slot.resolve("home"), slot.resolve("uploads"))) {
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(dir)) throw new IOException("invalid slot");
        }
        int self = (int) Files.getAttribute(Path.of("/proc/self"), "unix:uid");
        if ((int) Files.getAttribute(slot.resolve("uploads"), "unix:uid", LinkOption.NOFOLLOW_LINKS) != self) {
            throw new IOException("invalid slot owner");
        }
        String owner = ok(List.of("unshare", "stat", "-c", "%u:%g", "--", slot.resolve("home").toString()), 64).text().strip();
        if (!USER.equals(owner)) throw new IOException("invalid slot home owner");
        long[] fs = control.statfs(slot.resolve("home"));
        long bytes = fs[0] * fs[1];
        // An effective project quota is reported by statfs on the project directory (XFS, ext4 with prjquota).
        if (bytes <= 0 || bytes > config.slotQuotaBytes() + config.slotQuotaBytes() / 10 || fs[3] <= 0
                || fs[3] > config.slotInodes() + config.slotInodes() / 10) throw new IOException("slot quota not in effect");
    }

    /** Free space of the pool filesystem must cover every slot's remaining quota: Σ (quota − used). */
    boolean covered(TerminalConfig config) throws IOException {
        long needed = 0;
        for (int i = 0; i < config.slots(); i++) {
            long[] fs = control.statfs(config.slot(i).resolve("home"));
            long used = (fs[1] - fs[2]) * fs[0];
            needed += Math.max(0, config.slotQuotaBytes() - used);
        }
        long[] pool = control.statfs(config.slotsDir());
        return pool[0] * pool[2] >= needed;
    }

    boolean empty(Path slot) throws IOException {
        for (String part : List.of("home", "uploads")) {
            var r = ok(List.of("unshare", "find", slot.resolve(part).toString(), "-xdev", "-mindepth", "1", "-print", "-quit"), 4096);
            if (!r.text().isBlank()) return false;
        }
        return true;
    }

    /** L-d: removes the slot's content below fixed paths, never following symlinks or leaving the filesystem. */
    void wipe(Path slot) throws IOException {
        for (String part : List.of("home", "uploads")) {
            ok(List.of("unshare", "find", slot.resolve(part).toString(), "-xdev", "-mindepth", "1", "-delete"), 4096);
        }
        if (!empty(slot)) throw new IOException("slot not empty after wipe");
    }

    // ---- containers ----

    static String name(String instance, String env) { return "kt-" + instance + "-" + env; }

    List<String> running(String instance) throws IOException {
        String out = ok(List.of("ps", "--all", "--filter", "label=" + LABEL_INSTANCE + "=" + instance, "--format", "{{.Names}}"), 65_536).text().strip();
        if (out.isEmpty()) return List.of();
        var names = new ArrayList<String>();
        for (String line : out.split("\\R")) {
            if (!line.matches("kt-[a-z][a-z0-9-]{0,39}-[a-f0-9]{32}")) throw new IOException("invalid runtime result");
            names.add(line);
        }
        return names;
    }

    void reap(String instance) throws IOException {
        for (String name : running(instance)) remove(name);
    }

    void start(TerminalConfig config, String env, Path slot) throws IOException {
        String name = name(config.instance(), env);
        var args = new ArrayList<>(List.of("create", "--name=" + name, "--label=" + LABEL_INSTANCE + "=" + config.instance(),
                "--label=" + LABEL_ENV + "=" + env));
        args.addAll(hardening());
        if (profile != null) args.add("--security-opt=seccomp=" + profile);
        args.add("--volume=" + slot.resolve("home") + ":" + HOME + ":rw,nosuid,nodev");
        args.add("--volume=" + slot.resolve("uploads") + ":" + UPLOADS + ":ro,nosuid,nodev,noexec");
        args.add(config.imageId());
        ok(args, 4096);
        try {
            verifyContainer(config, name, slot);
            ok(List.of("start", name), 4096);
        } catch (IOException | RuntimeException e) {
            remove(name);
            throw e;
        }
    }

    private void verifyContainer(TerminalConfig config, String name, Path slot) throws IOException {
        if (!config.imageId().equals(ok(List.of("inspect", "--format", "{{.Image}}", name), 1024).text().strip())) {
            throw new IOException("unexpected terminal image");
        }
        if (!"none".equals(ok(List.of("inspect", "--format", "{{.HostConfig.NetworkMode}}", name), 1024).text().strip())) {
            throw new IOException("unexpected terminal network");
        }
        if (!USER.equals(ok(List.of("inspect", "--format", "{{.Config.User}}", name), 1024).text().strip())) {
            throw new IOException("unexpected terminal user");
        }
        var mounts = BridgeWire.JSON.readTree(ok(List.of("inspect", "--format", "{{json .Mounts}}", name), 65_536).text());
        Map<String, String> expected = Map.of(HOME, slot.resolve("home").toString(), UPLOADS, slot.resolve("uploads").toString());
        int binds = 0;
        for (var mount : mounts) {
            String type = mount.path("Type").asString("");
            String target = mount.path("Destination").asString("");
            String source = expected.get(target);
            if (!"bind".equals(type) || source == null || !source.equals(mount.path("Source").asString(""))
                    || mount.path("RW").asBoolean(false) != HOME.equals(target)) throw new IOException("unexpected terminal mounts");
            binds++;
        }
        if (binds != 2) throw new IOException("unexpected terminal mounts");
    }

    static List<String> hardening() {
        String memory = TerminalConfig.MEMORY_MIB + "m";
        return List.of("--pull=never", "--network=none", "--no-hosts", "--image-volume=ignore", "--http-proxy=false",
                "--init", "--pid=private", "--ipc=private", "--cgroupns=private", "--user=" + USER, "--cap-drop=ALL",
                "--security-opt=no-new-privileges", "--read-only", "--read-only-tmpfs=false",
                "--tmpfs=/tmp:rw,nodev,nosuid,size=" + TerminalConfig.TMP_MIB + "m,mode=1777",
                "--tmpfs=/run/keplura:rw,nodev,nosuid,noexec,size=" + TerminalConfig.OUTPUT_TMPFS_MIB + "m,mode=1777",
                "--workdir=" + HOME, "--unsetenv-all", "--env=PATH=" + HOME + "/.local/bin:/usr/local/bin:/usr/bin:/bin",
                "--env=HOME=" + HOME, "--env=LANG=C.UTF-8", "--env=TMPDIR=/tmp", "--env=USER=user",
                "--log-driver=none", "--pids-limit=" + TerminalConfig.PIDS, "--memory=" + memory, "--memory-swap=" + memory,
                "--cpu-period=100000", "--cpu-quota=" + (TerminalConfig.CPUS * 100_000), "--stop-timeout=1");
    }

    /** Runs a fixed program of the image. Only the request JSON (stdin) carries model or person input. */
    Result exec(String name, String program, String operation, byte[] stdin, int maxOut, Duration timeout) throws IOException {
        if (!Set.of("keplura-term.py", "keplura-file.py").contains(program)) throw new IOException("unknown program");
        return control.podman(List.of("exec", "--interactive", "--user=" + USER, "--workdir=" + HOME, name,
                PYTHON, "-I", "-S", "/opt/keplura/" + program, operation), stdin, maxOut, timeout);
    }

    /** Exec sessions of the container as the runtime reports them, never as the container reports them. */
    int execSessions(String name) throws IOException {
        var ids = BridgeWire.JSON.readTree(ok(List.of("container", "inspect", "--format", "{{json .ExecIDs}}", name), 65_536).text());
        return ids.isArray() ? ids.size() : 0;
    }

    void remove(String name) throws IOException {
        ok(List.of("rm", "--force", "--time=0", "--ignore", name), 4096);
    }

    boolean exists(String name) throws IOException {
        return control.podman(List.of("container", "exists", name), new byte[0], 64, CONTROL_TIMEOUT).exit() == 0;
    }

    private Result ok(List<String> args, int maxOut) throws IOException {
        var r = control.podman(args, new byte[0], maxOut, CONTROL_TIMEOUT);
        if (r.exit() != 0) throw new IOException("runtime operation failed");
        return r;
    }

    static Result execute(List<String> command, byte[] stdin, int maxOut, Duration timeout) throws IOException {
        var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        Map<String, String> original = Map.copyOf(builder.environment());
        builder.environment().clear();
        for (String key : List.of("HOME", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS")) {
            if (original.containsKey(key)) builder.environment().put(key, original.get(key));
        }
        builder.environment().put("PATH", "/usr/bin:/bin");
        builder.environment().put("LANG", "C.UTF-8");
        Process process = builder.start();
        FutureTask<byte[]> stdout = new FutureTask<>(() -> bounded(process.getInputStream(), maxOut));
        Thread.ofVirtual().start(stdout);
        try {
            try (var in = process.getOutputStream()) {
                in.write(stdin);
            } catch (IOException ignored) {
                // The program may exit before reading everything; its answer decides.
            }
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) throw new IOException("runtime operation timed out");
            byte[] bytes = stdout.get(5, TimeUnit.SECONDS);
            return new Result(process.exitValue(), bytes);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("runtime operation interrupted");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IOException("runtime response unavailable");
        } finally {
            process.destroyForcibly();
            stdout.cancel(true);
        }
    }

    private static byte[] bounded(InputStream input, int max) throws IOException {
        var out = new ByteArrayOutputStream();
        byte[] buffer = new byte[65_536];
        for (int n; (n = input.read(buffer)) != -1; ) {
            if (out.size() + n > max) throw new IOException("runtime response too large");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
