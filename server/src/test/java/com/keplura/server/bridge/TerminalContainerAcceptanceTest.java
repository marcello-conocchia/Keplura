package com.keplura.server.bridge;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TU-07e2 container acceptance in REAL rootless podman (T1–T4, T7–T9, T11, T16 positive runs). Runs only on the
 * prepared terminal host as the service account:
 *
 * <pre>
 * KEPLURA_TEST_TERMINAL_IMAGE_ID=&lt;64-hex image id&gt; KEPLURA_TEST_TERMINAL_SLOTS_DIR=/var/lib/keplura-terminal/slots \
 *   mvn -Dtest=TerminalContainerAcceptanceTest test
 * </pre>
 *
 * The slots must be empty and unassigned (no running terminal service on them). Every environment is deleted again.
 */
@EnabledIfEnvironmentVariable(named = "KEPLURA_TEST_TERMINAL_IMAGE_ID", matches = "[0-9a-f]{64}")
@EnabledIfEnvironmentVariable(named = "KEPLURA_TEST_TERMINAL_SLOTS_DIR", matches = "/.+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TerminalContainerAcceptanceTest {
    private static final String KEY = "terminal-acceptance-key-0123456789-0123456789";
    private static final String A = "a1".repeat(16), B = "b2".repeat(16), C = "c3".repeat(16);
    private static final AtomicLong NOW = new AtomicLong(System.currentTimeMillis());
    private static final AtomicInteger IDS = new AtomicInteger((int) (System.nanoTime() & 0xffff));
    private static Path work;
    private static Path profile;
    private static TerminalService service;

    private static int slots() { return Integer.parseInt(System.getenv().getOrDefault("KEPLURA_TEST_TERMINAL_SLOTS", "16")); }

    static TerminalConfig config(String imageId, int idleMinutes) {
        return TerminalConfig.parse(BridgeWire.JSON.readTree("{\"instance\":\"acceptance\",\"imageId\":\"" + imageId
                + "\",\"slotsDir\":\"" + System.getenv("KEPLURA_TEST_TERMINAL_SLOTS_DIR") + "\",\"slots\":" + slots()
                + ",\"maxActive\":8,\"maxActivePerOrg\":2,\"maxActivePerPerson\":1,\"maxVolumesPerOrg\":4,\"maxVolumesPerPerson\":2"
                + ",\"idleMinutes\":" + idleMinutes + "}"));
    }

    static TerminalService start() throws IOException {
        var s = new TerminalService(config(System.getenv("KEPLURA_TEST_TERMINAL_IMAGE_ID"), 1), KEY.getBytes(StandardCharsets.US_ASCII),
                TerminalRuntime.system(profile), work.resolve("state/state.json"), NOW::get);
        s.prepare();
        return s;
    }

    @BeforeAll static void boot() throws IOException {
        work = Files.createTempDirectory("terminal-acceptance-");
        Files.createDirectory(work.resolve("state"), java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")));
        profile = TerminalRuntime.writeProfile(Path.of(System.getenv().getOrDefault("KEPLURA_TEST_TERMINAL_SECCOMP_BASELINE",
                "/usr/share/containers/seccomp.json")), work);
        service = start();
    }

    @AfterAll static void cleanup() throws Exception {
        if (service == null) return;
        for (String env : List.of(A, B, C)) call(message("delete").put("env", env));
        service.close();
    }

    static ObjectNode message(String op) {
        return BridgeWire.JSON.createObjectNode().put("key", KEY).put("op", op)
                .put("messageId", String.format("%032x", IDS.incrementAndGet())).put("issuedAt", NOW.get());
    }

    static ObjectNode env(String op, String env, long org, long person) {
        return message(op).put("env", env).put("generation", 1).put("org", org).put("person", person);
    }

    record Answer(JsonNode json, byte[] data) {
        String error() { return json.path("error").asString(""); }
        String output() { return json.path("output").asString(""); }
    }

    static Answer call(ObjectNode request) throws IOException { return call(request, null); }

    static Answer call(ObjectNode request, byte[] data) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        BridgeWire.write(out, BridgeWire.REQUEST, BridgeWire.JSON.writeValueAsBytes(request));
        if (data != null) BridgeWire.write(out, TerminalService.DATA, data);
        var reply = new ByteArrayOutputStream();
        service.serve(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), new DataOutputStream(reply));
        var in = new DataInputStream(new ByteArrayInputStream(reply.toByteArray()));
        var frame = BridgeWire.read(in, 64 * 1024 * 1024);
        byte[] extra = in.available() > 0 ? BridgeWire.read(in, 64 * 1024 * 1024).bytes() : null;
        return new Answer(BridgeWire.JSON.readTree(frame.bytes()), extra);
    }

    static Answer sh(String env, long org, long person, String command, int wait) throws IOException {
        var answer = call(env("run", env, org, person).put("command", command).put("wait", wait));
        assertThat(answer.error()).as(command).isEmpty();
        return answer;
    }

    static String podman(String... args) throws IOException {
        var command = new ArrayList<>(List.of(PodmanRuntime.EXECUTABLE));
        command.addAll(List.of(args));
        return TerminalRuntime.execute(command, new byte[0], 1 << 20, Duration.ofSeconds(30)).text();
    }

    @Test @Order(1) void t1t2t7HardeningMountsIdentityAndSecretsInsideTheContainer(@org.junit.jupiter.api.io.TempDir Path host) throws Exception {
        Files.writeString(host.resolve("host-marke.txt"), "HOST-MARKE");
        assertThat(call(env("ensure", A, 1, 1)).error()).isEmpty();
        String name = TerminalRuntime.name("acceptance", A);
        var mounts = BridgeWire.JSON.readTree(podman("inspect", "--format", "{{json .Mounts}}", name));
        assertThat(mounts).hasSize(2);
        assertThat(podman("inspect", "--format", "{{.HostConfig.ReadonlyRootfs}} {{.HostConfig.NetworkMode}} {{.Config.User}}", name).strip())
                .isEqualTo("true none 1000:1000");
        String out = sh(A, 1, 1, String.join("; ",
                "echo UID=$(id -u)",
                "grep -E '^(NoNewPrivs|CapEff):' /proc/self/status",
                "touch /home/user/h && echo HOME_RW",
                "touch /tmp/t && echo TMP_RW",
                "touch /usr/x 2>/dev/null || echo ROOT_RO",
                "cat " + host.resolve("host-marke.txt") + " 2>/dev/null || echo HOST_FILE_HIDDEN",
                "test -S /run/podman/podman.sock || test -S /run/user/$(id -u)/podman/podman.sock || echo NO_RUNTIME_SOCKET",
                "echo PROCS=$(ls -d /proc/[0-9]* | wc -l)",
                "echo SETUID=$(find / -xdev -type f -perm /6000 2>/dev/null | wc -l)",
                "echo KEPLURA_ENV=$(env | grep -c -E '^(KEPLURA|SPRING|POSTGRES|OPENAI)_')"), 20).output();
        assertThat(out).contains("UID=1000", "NoNewPrivs:\t1", "CapEff:\t0000000000000000", "HOME_RW", "TMP_RW", "ROOT_RO",
                "HOST_FILE_HIDDEN", "NO_RUNTIME_SOCKET", "SETUID=0", "KEPLURA_ENV=0");
        int procs = Integer.parseInt(out.replaceAll("(?s).*PROCS=(\\d+).*", "$1"));
        assertThat(procs).isLessThan(15); // private PID namespace: init, shell, a few helpers
    }

    @Test @Order(2) void t2t4NoNetworkSocketAndNoDns() throws Exception {
        call(env("ensure", A, 1, 1));
        String out = sh(A, 1, 1, String.join("; ",
                "python3 -c 'import socket; socket.socket(socket.AF_INET, socket.SOCK_STREAM)' 2>&1 | tail -1",
                "python3 -c 'import socket; socket.getaddrinfo(\"example.com\", 443)' 2>&1 | tail -1",
                "python3 -c 'import socket; socket.socket(socket.AF_UNIX); print(\"UNIX_OK\")'",
                "curl -sS --max-time 5 https://example.com 2>&1 | tail -1"), 30).output();
        assertThat(out).contains("PermissionError", "UNIX_OK").doesNotContain("Example Domain");
        assertThat(out).containsPattern("gaierror|PermissionError|Temporary failure");
    }

    @Test @Order(3) void t3TwoEnvironmentsDoNotSeeEachOther() throws Exception {
        call(env("ensure", A, 1, 1));
        assertThat(call(env("ensure", B, 2, 2)).error()).isEmpty();
        sh(A, 1, 1, "echo GEHEIM-A > /home/user/marke-a; sleep 120", 0);
        String out = sh(B, 2, 2, "find / -xdev -name marke-a 2>/dev/null | wc -l; pgrep -c -f 'sleep 120' || true", 10).output();
        assertThat(out.strip().split("\\s+")).containsExactly("0", "0");
        assertThat(call(env("run", A, 2, 2).put("command", "id")).error()).isEqualTo("refused");
    }

    @Test @Order(4) void t8MemoryProcessesBlocksAndInodesAreBounded() throws Exception {
        call(env("ensure", A, 1, 1));
        String memory = sh(A, 1, 1, "python3 -c 'x=bytearray(3*1024**3); print(\"ALLOCATED\")'; echo EXIT=$?", 60).output();
        assertThat(memory).doesNotContain("ALLOCATED");
        String pids = sh(A, 1, 1, "for i in $(seq 1 120); do sleep 20 & done 2>&1 | grep -c -i 'resource temporarily unavailable\\|fork'; true", 30).output();
        assertThat(pids.strip()).isNotEqualTo("0");
        sh(A, 1, 1, "pkill sleep; true", 10);
        String blocks = sh(A, 1, 1, "dd if=/dev/zero of=/home/user/big bs=1M count=2600 2>&1 | tail -1; rm -f /home/user/big", 60).output();
        assertThat(blocks).containsPattern("(?i)quota|no space");
        String inodes = sh(A, 1, 1, "python3 -c '\nimport os\nos.makedirs(\"/home/user/n\", exist_ok=True)\ni=0\ntry:\n  while i < 400000:\n    open(f\"/home/user/n/{i}\", \"w\").close(); i+=1\nexcept OSError as e:\n  print(\"STOP\", e.errno)\nprint(\"FILES\", i)'; rm -rf /home/user/n", 60).output();
        assertThat(inodes).contains("STOP");
    }

    @Test @Order(5) void t11FileToolsStayBelowHome() throws Exception {
        call(env("ensure", A, 1, 1));
        sh(A, 1, 1, "ln -sf /etc/passwd /home/user/p; mkfifo /home/user/f; head -c 11000000 /dev/zero > /home/user/gross", 20);
        assertThat(call(env("write", A, 1, 1).put("path", "d/e.txt").put("content", "Hallo 😀")).error()).isEmpty();
        assertThat(call(env("read", A, 1, 1).put("path", "/home/user/d/e.txt")).json().path("text").asString()).isEqualTo("Hallo 😀");
        assertThat(call(env("read", A, 1, 1).put("path", "p")).error()).isEqualTo("invalid-path");
        assertThat(call(env("read", A, 1, 1).put("path", "../../etc/passwd")).error()).isEqualTo("invalid-path");
        assertThat(call(env("read", A, 1, 1).put("path", "/etc/passwd")).error()).isEqualTo("outside-home");
        assertThat(call(env("read", A, 1, 1).put("path", "f")).error()).isEqualTo("not-regular");
        assertThat(call(env("export", A, 1, 1).put("path", "gross")).error()).isEqualTo("too-large");
        assertThat(call(env("write", A, 1, 1).put("path", "uploads/x").put("content", "x")).error()).isEqualTo("read-only");
        var export = call(env("export", A, 1, 1).put("path", "d/e.txt"));
        assertThat(new String(export.data(), StandardCharsets.UTF_8)).isEqualTo("Hallo 😀");
    }

    @Test @Order(6) void uploadsAreReadOnlyAndDeletedAttachmentsDisappear() throws Exception {
        call(env("ensure", A, 1, 1).set("attachments", BridgeWire.JSON.createArrayNode().add(41)));
        byte[] binary = new byte[] { 0, 1, 2, (byte) 0xff, 10 };
        assertThat(call(env("upload", A, 1, 1).put("attachmentId", 41).put("name", "daten.bin").put("size", binary.length), binary).error()).isEmpty();
        String out = sh(A, 1, 1, "sha256sum /home/user/uploads/41-daten.bin | cut -c1-16; touch /home/user/uploads/neu 2>/dev/null || echo UPLOADS_RO", 10).output();
        assertThat(out).contains("UPLOADS_RO");
        assertThat(call(message("deleteAttachment").put("env", A).put("attachmentId", 41)).error()).isEmpty();
        assertThat(TerminalRuntime.execute(List.of(PodmanRuntime.EXECUTABLE, "container", "exists", TerminalRuntime.name("acceptance", A)),
                new byte[0], 64, Duration.ofSeconds(10)).exit()).isEqualTo(1); // stopped: open descriptors are gone
        call(env("ensure", A, 1, 1).set("attachments", BridgeWire.JSON.createArrayNode().add(41)));
        assertThat(sh(A, 1, 1, "ls /home/user/uploads | wc -l", 10).output().strip()).isEqualTo("0");
    }

    @Test @Order(7) void t9BackgroundProcessesEndWithIdleStopAndServiceRestart() throws Exception {
        call(env("ensure", A, 1, 1));
        sh(A, 1, 1, "sleep 600", 0);
        NOW.addAndGet(2 * 60_000);
        service.idleAndRetention();
        String name = TerminalRuntime.name("acceptance", A);
        assertThat(TerminalRuntime.execute(List.of(PodmanRuntime.EXECUTABLE, "container", "exists", name), new byte[0], 64,
                Duration.ofSeconds(10)).exit()).isEqualTo(1);
        call(env("ensure", A, 1, 1));
        sh(A, 1, 1, "sleep 600", 0);
        service.close();
        service = start(); // restart reaps every container of the instance; the slot stays
        assertThat(TerminalRuntime.execute(List.of(PodmanRuntime.EXECUTABLE, "container", "exists", name), new byte[0], 64,
                Duration.ofSeconds(10)).exit()).isEqualTo(1);
        NOW.addAndGet(1000);
        assertThat(call(env("run", A, 1, 1).put("command", "true")).error()).isEqualTo("not-running");
        call(env("ensure", A, 1, 1));
        assertThat(sh(A, 1, 1, "test -f /home/user/h && echo FILES_KEPT", 10).output()).contains("FILES_KEPT");
    }

    @Test @Order(8) void t10DeletionEmptiesTheSlotAndALateStartCannotRecreateIt() throws Exception {
        NOW.addAndGet(1000);
        call(env("ensure", C, 3, 3));
        sh(C, 3, 3, "echo x > /home/user/marke; sleep 600", 0);
        var late = env("ensure", C, 3, 3);
        assertThat(call(message("delete").put("env", C)).error()).isEmpty();
        assertThat(call(late).error()).isEqualTo("deleted");
        var state = TerminalState.load(work.resolve("state/state.json"));
        assertThat(state.slotOf(C)).isNull();
        assertThat(state.environments.get(C).confirmed()).isPositive();
    }

    @Test @Order(9) void t16OnlyTheDeclaredImageIdStarts() {
        var other = new TerminalService(config("0".repeat(64), 1), KEY.getBytes(StandardCharsets.US_ASCII),
                TerminalRuntime.system(profile), work.resolve("other.json"), NOW::get);
        assertThatThrownBy(other::prepare).isInstanceOf(IOException.class);
    }
}
