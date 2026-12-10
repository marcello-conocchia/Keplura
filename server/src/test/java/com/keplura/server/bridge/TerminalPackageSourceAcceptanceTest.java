package com.keplura.server.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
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
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * TU-07e2 T5 in REAL rootless podman: package sources through the unchanged TU-06f relay. Runs only on the prepared
 * terminal host as the service account, with outbound HTTPS to the package index:
 *
 * <pre>
 * KEPLURA_TEST_TERMINAL_IMAGE_ID=&lt;64-hex image id&gt; KEPLURA_TEST_TERMINAL_SLOTS_DIR=/var/lib/keplura-terminal/slots \
 * KEPLURA_TEST_TERMINAL_RELAY_IMAGE=&lt;server image&gt;@sha256:&lt;digest&gt; KEPLURA_TEST_TERMINAL_RELAY_PROGRAM=/opt/java/openjdk/bin/java \
 *   mvn -Dtest=TerminalPackageSourceAcceptanceTest test
 * </pre>
 *
 * Optional: {@code KEPLURA_TEST_TERMINAL_PIP_PACKAGE} (default {@code tomli-w==1.0.0}, small, pure Python, not in the
 * image). The slots must be empty and unassigned; every environment is deleted again.
 */
@EnabledIfEnvironmentVariable(named = "KEPLURA_TEST_TERMINAL_IMAGE_ID", matches = "[0-9a-f]{64}")
@EnabledIfEnvironmentVariable(named = "KEPLURA_TEST_TERMINAL_SLOTS_DIR", matches = "/.+")
@EnabledIfEnvironmentVariable(named = "KEPLURA_TEST_TERMINAL_RELAY_IMAGE", matches = ".+@sha256:[0-9a-f]{64}")
class TerminalPackageSourceAcceptanceTest {
    private static final String KEY = "terminal-acceptance-key-0123456789-0123456789";
    private static final String A = "d4".repeat(16), B = "e5".repeat(16);
    private static final AtomicInteger IDS = new AtomicInteger((int) (System.nanoTime() & 0xffff));
    private static final String PACKAGE = System.getenv().getOrDefault("KEPLURA_TEST_TERMINAL_PIP_PACKAGE", "tomli-w==1.0.0");
    private static final String EGRESS = ",\"egress\":[{\"host\":\"pypi.org\",\"port\":443},{\"host\":\"files.pythonhosted.org\",\"port\":443}]"
            + ",\"relay\":{\"image\":\"" + System.getenv("KEPLURA_TEST_TERMINAL_RELAY_IMAGE") + "\",\"program\":\""
            + System.getenv().getOrDefault("KEPLURA_TEST_TERMINAL_RELAY_PROGRAM", "/opt/java/openjdk/bin/java") + "\"}";

    private TerminalService service;

    private TerminalService start(Path work, String extra, ConcurrentLinkedQueue<String> log) throws IOException {
        Files.createDirectory(work.resolve("state"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        Path relayRoot = Files.createDirectory(work.resolve("relay"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var config = TerminalConfig.parse(BridgeWire.JSON.readTree("{\"instance\":\"acceptance\",\"imageId\":\""
                + System.getenv("KEPLURA_TEST_TERMINAL_IMAGE_ID") + "\",\"slotsDir\":\"" + System.getenv("KEPLURA_TEST_TERMINAL_SLOTS_DIR")
                + "\",\"slots\":" + System.getenv().getOrDefault("KEPLURA_TEST_TERMINAL_SLOTS", "16") + extra + "}"));
        Path profile = TerminalRuntime.writeProfile(Path.of(System.getenv().getOrDefault("KEPLURA_TEST_TERMINAL_SECCOMP_BASELINE",
                "/usr/share/containers/seccomp.json")), work, config.networked());
        var relay = config.networked() ? new EgressRelay(EgressRelay::resolveSystem, EgressRelay::connectDirect, log::add) : null;
        var s = new TerminalService(config, KEY.getBytes(StandardCharsets.US_ASCII), TerminalRuntime.system(profile),
                work.resolve("state/state.json"), System::currentTimeMillis, config.networked() ? relayRoot : null, relay);
        s.prepare();
        return s;
    }

    private ObjectNode env(String op, String env) {
        return BridgeWire.JSON.createObjectNode().put("key", KEY).put("op", op)
                .put("messageId", String.format("%032x", IDS.incrementAndGet())).put("issuedAt", System.currentTimeMillis())
                .put("env", env).put("generation", 1).put("org", 1).put("person", 1);
    }

    private JsonNode call(ObjectNode request) throws IOException {
        var bytes = new ByteArrayOutputStream();
        BridgeWire.write(new DataOutputStream(bytes), BridgeWire.REQUEST, BridgeWire.JSON.writeValueAsBytes(request));
        var reply = new ByteArrayOutputStream();
        service.serve(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), new DataOutputStream(reply));
        return BridgeWire.JSON.readTree(BridgeWire.read(new DataInputStream(new ByteArrayInputStream(reply.toByteArray())), 1 << 26).bytes());
    }

    private String sh(String env, String command) throws IOException {
        var answer = call(env("run", env).put("command", command).put("wait", 60));
        assertThat(answer.path("error").asString("")).as(command).isEmpty();
        return answer.path("output").asString("");
    }

    private void delete(String env) throws IOException {
        call(BridgeWire.JSON.createObjectNode().put("key", KEY).put("op", "delete")
                .put("messageId", String.format("%032x", IDS.incrementAndGet())).put("issuedAt", System.currentTimeMillis()).put("env", env));
    }

    @Test void t5PipInstallWorksOnlyThroughTheDeclaredPackageSources(@TempDir Path work) throws Exception {
        // Without the declaration the same installation fails: no network at all.
        service = start(Files.createDirectory(work.resolve("off")), "", new ConcurrentLinkedQueue<>());
        try {
            assertThat(call(env("ensure", B)).path("error").asString("")).isEmpty();
            assertThat(sh(B, "pip install --user --no-cache-dir --disable-pip-version-check " + PACKAGE + " >/dev/null 2>&1; echo EXIT=$?"))
                    .doesNotContain("EXIT=0");
        } finally {
            delete(B);
            service.close();
        }

        var log = new ConcurrentLinkedQueue<String>();
        service = start(Files.createDirectory(work.resolve("on")), EGRESS, log);
        try {
            assertThat(call(env("ensure", A)).path("error").asString("")).isEmpty();
            String pod = TerminalRuntime.podName("acceptance", A);
            assertThat(podman("pod", "inspect", "--format", "{{json .SharedNamespaces}}", pod).strip()).isEqualTo("[\"net\"]");
            String install = sh(A, "pip install --user --no-cache-dir --disable-pip-version-check " + PACKAGE
                    + " >/tmp/pip.log 2>&1; echo EXIT=$?; python3 -c 'import " + PACKAGE.replaceAll("[=<>].*", "").replace('-', '_')
                    + "; print(\"IMPORT_OK\")'");
            assertThat(install).contains("EXIT=0", "IMPORT_OK");
            // R-cases of TU-06f again, from inside the terminal environment.
            String probes = sh(A, String.join("; ",
                    "curl -sS --max-time 10 --noproxy '*' https://pypi.org/simple/ >/dev/null 2>&1 && echo DIRECT_OK || echo DIRECT_BLOCKED",
                    "curl -sS --max-time 10 https://example.com/ >/dev/null 2>&1 && echo OTHER_OK || echo OTHER_BLOCKED",
                    "curl -sS --max-time 10 -k https://151.101.0.223/ >/dev/null 2>&1 && echo LITERAL_OK || echo LITERAL_BLOCKED",
                    "curl -sS --max-time 10 http://pypi.org/ >/dev/null 2>&1 && echo PLAIN_OK || echo PLAIN_BLOCKED",
                    "python3 - <<'PY'\n"
                            + "import socket, ssl\n"
                            + "s = socket.create_connection(('127.0.0.1', 3128), timeout=10)\n"
                            + "s.sendall(b'CONNECT pypi.org:443 HTTP/1.1\\r\\nHost: pypi.org:443\\r\\n\\r\\n')\n"
                            + "s.recv(4096)\n"
                            + "try:\n"
                            + "    ssl.create_default_context().wrap_socket(s, server_hostname='example.com')\n"
                            + "    print('WRONG_SNI_OK')\n"
                            + "except Exception:\n"
                            + "    print('WRONG_SNI_BLOCKED')\n"
                            + "PY",
                    "python3 - <<'PY'\n"
                            + "import socket, ssl\n"
                            + "s = socket.create_connection(('127.0.0.1', 3128), timeout=10)\n"
                            + "s.sendall(b'CONNECT pypi.org:443 HTTP/1.1\\r\\nHost: pypi.org:443\\r\\n\\r\\n')\n"
                            + "s.recv(4096)\n"
                            + "c = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT); c.check_hostname = False; c.verify_mode = ssl.CERT_NONE\n"
                            + "try:\n"
                            + "    c.wrap_socket(s)\n"
                            + "    print('NO_SNI_OK')\n"
                            + "except Exception:\n"
                            + "    print('NO_SNI_BLOCKED')\n"
                            + "PY",
                    "test -e /relay && echo RELAY_VISIBLE || echo RELAY_HIDDEN",
                    "echo SOCKETS=$(find / -xdev -type s -name 'relay.sock' 2>/dev/null | wc -l)",
                    "python3 -c 'import socket; socket.getaddrinfo(\"pypi.org\", 443)' >/dev/null 2>&1 && echo DNS_OK || echo DNS_BLOCKED"));
            assertThat(probes).contains("DIRECT_BLOCKED", "OTHER_BLOCKED", "LITERAL_BLOCKED", "PLAIN_BLOCKED", "WRONG_SNI_BLOCKED",
                    "NO_SNI_BLOCKED", "RELAY_HIDDEN", "SOCKETS=0", "DNS_BLOCKED");
            // Internal/mixed resolution, limits and the per-session binding are proven by EgressRelayTest (relay unchanged);
            // the terminal container never sees a relay socket, so it can only reach its own forwarder on loopback.
            // The relay log names only allowlisted targets, never payloads or the rejected names.
            assertThat(String.join("\n", log)).contains("target=pypi.org:443").doesNotContain("example.com", "Simple index", "tomli");
        } finally {
            delete(A);
            service.close();
        }
        // Pod, forwarder and relay socket are gone with the environment.
        assertThat(TerminalRuntime.execute(List.of(PodmanRuntime.EXECUTABLE, "pod", "exists", TerminalRuntime.podName("acceptance", A)),
                new byte[0], 1024, java.time.Duration.ofSeconds(30)).exit()).isNotZero();
        assertThat(work.resolve("on/relay").resolve(A)).doesNotExist();
    }

    private static String podman(String... args) throws IOException {
        var command = new java.util.ArrayList<>(List.of(PodmanRuntime.EXECUTABLE));
        command.addAll(List.of(args));
        return TerminalRuntime.execute(command, new byte[0], 1 << 20, java.time.Duration.ofSeconds(30)).text();
    }
}
