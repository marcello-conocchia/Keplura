package com.keplura.server.bridge;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** R12, R13 and R16 of TU-06f plus the fixed pod layout for workers with egress. */
class RelayDeclarationTest {
    private static final String IMAGE = "registry.example.test/tool@sha256:" + "1".repeat(64);
    private static final String RELAY_IMAGE = "registry.example.test/relay@sha256:" + "2".repeat(64);
    private static final String INFRA = "c".repeat(64);
    private static final String SESSION = "d".repeat(32);

    private static ObjectNode declaration() {
        var root = BridgeWire.JSON.createObjectNode().put("instance", "fixture").put("probeImage", IMAGE);
        root.putObject("relay").put("image", RELAY_IMAGE).put("program", "/opt/java/openjdk/bin/java");
        var servers = root.putObject("servers");
        servers.putObject("plain").put("image", IMAGE).put("program", "/bin/tool");
        var networked = servers.putObject("github").put("image", IMAGE).put("program", "/bin/tool");
        networked.putArray("egress").addObject().put("host", "api.github.com").put("port", 443);
        return root;
    }

    @Test void parsesExactTargetsAndKeepsWorkersWithoutEgressOffline() {
        var config = WorkerConfig.parse(declaration());
        assertThat(config.servers().get("github").egress()).containsExactly("api.github.com:443");
        assertThat(config.servers().get("plain").networked()).isFalse();
        assertThat(config.relay().image()).isEqualTo(RELAY_IMAGE);
    }

    @Test void refusesInvalidTargetsAndReservedEnvironment() { // R12
        List<java.util.function.Consumer<ObjectNode>> invalid = new ArrayList<>();
        for (String host : List.of("*.github.com", "10.0.0.1", "[::1]", "localhost", "metadata.internal", "API.github.com",
                "github", "api.github.com.", "a b.example.test")) {
            invalid.add(root -> target(root).put("host", host));
        }
        for (int port : List.of(0, -1, 65_536)) invalid.add(root -> target(root).put("port", port));
        invalid.add(root -> target(root).put("port", "443"));
        invalid.add(root -> target(root).put("path", "/"));
        invalid.add(root -> target(root).remove("port"));
        invalid.add(root -> egress(root).addObject().put("host", "api.github.com").put("port", 443)); // duplicate
        invalid.add(root -> {
            var list = egress(root);
            for (int i = 0; i < WorkerConfig.MAX_EGRESS; i++) list.addObject().put("host", "h" + i + ".example.test").put("port", 443);
        });
        invalid.add(root -> ((ObjectNode) root.path("servers").path("github")).putArray("egress"));
        invalid.add(root -> root.remove("relay"));
        invalid.add(root -> ((ObjectNode) root.path("relay")).put("program", "/bin/sh"));
        invalid.add(root -> ((ObjectNode) root.path("relay")).put("image", "registry.example.test/relay:latest"));
        invalid.add(root -> ((ObjectNode) root.path("relay")).put("argv", "x"));
        for (String name : List.of("HTTPS_PROXY", "HTTP_PROXY", "NO_PROXY", "ALL_PROXY", "NODE_USE_ENV_PROXY", "NODE_OPTIONS",
                "SSL_CERT_FILE", "NODE_EXTRA_CA_CERTS", "https_proxy")) {
            invalid.add(root -> ((ObjectNode) root.path("servers").path("plain")).putObject("environment").put(name, "x"));
        }
        for (var change : invalid) {
            var root = declaration();
            change.accept(root);
            assertThatThrownBy(() -> WorkerConfig.parse(root)).as(root.toString()).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private static tools.jackson.databind.node.ArrayNode egress(ObjectNode root) {
        return (tools.jackson.databind.node.ArrayNode) root.path("servers").path("github").path("egress");
    }

    private static ObjectNode target(ObjectNode root) { return (ObjectNode) egress(root).get(0); }

    @Test void aStartRequestCannotCarryOrWidenTargets() throws IOException { // R13
        var service = new WorkerService(WorkerConfig.parse(declaration()), "k".repeat(40).getBytes(StandardCharsets.US_ASCII),
                new PodmanRuntime(new Fixture(Path.of("/unused"))));
        String request = "{\"server\":\"github\",\"session\":\"" + SESSION + "\",\"key\":\"" + "k".repeat(40) + "\"";
        assertThat(service.authenticate((request + "}").getBytes(StandardCharsets.UTF_8)).server()).isEqualTo("github");
        for (String extra : List.of(",\"egress\":[{\"host\":\"evil.example.test\",\"port\":443}]}", ",\"relay\":{}}", ",\"network\":\"host\"}")) {
            assertThatThrownBy(() -> service.authenticate((request + extra).getBytes(StandardCharsets.UTF_8)))
                    .isInstanceOfAny(IOException.class, IllegalArgumentException.class);
        }
    }

    /** Answers the runtime's inspect calls like a correctly built pod. */
    private static final class Fixture implements PodmanRuntime.Control {
        final List<List<String>> commands = new ArrayList<>();
        final Path relayDirectory;
        String infraNetwork = "none";
        String workerNetwork = "container:" + INFRA;
        String shared = "[\"net\"]";

        Fixture(Path relayDirectory) { this.relayDirectory = relayDirectory; }

        @Override public String run(List<String> args) {
            commands.add(List.copyOf(args));
            String joined = String.join(" ", args);
            if (joined.startsWith("pod inspect --format {{.InfraContainerID}}")) return INFRA + "\n";
            if (joined.startsWith("pod inspect --format {{json .SharedNamespaces}}")) return shared;
            if (joined.equals("inspect --format {{.HostConfig.NetworkMode}} " + INFRA)) return infraNetwork;
            if (joined.startsWith("inspect --format {{.HostConfig.NetworkMode}}")) return workerNetwork;
            if (joined.startsWith("inspect --format {{json .Mounts}}") && args.getLast().endsWith("-relay")) {
                return "[{\"Type\":\"bind\",\"Source\":\"" + relayDirectory.toString().replace("\\", "\\\\")
                        + "\",\"Destination\":\"/relay\",\"RW\":false},{\"Type\":\"tmpfs\",\"Destination\":\"/work\"}]";
            }
            if (joined.startsWith("inspect --format {{json .Mounts}}")) return "[{\"Type\":\"tmpfs\",\"Destination\":\"/work\"}]";
            if (joined.startsWith("inspect --format {{.Path}}")) return "/bin/tool";
            if (joined.startsWith("inspect --format {{json .Args}}")) return "[]";
            return "";
        }

        @Override public Process attach(List<String> args) {
            commands.add(List.copyOf(args));
            return null;
        }

        List<String> create(String name) {
            return commands.stream().filter(c -> c.getFirst().equals("create") && c.contains("--name=" + name)).findFirst().orElseThrow();
        }
    }

    @Test void networkedWorkersRunInALoopbackOnlyPodNextToAFixedForwarder() throws IOException {
        var config = WorkerConfig.parse(declaration());
        var fixture = new Fixture(Path.of("/run/relay/" + SESSION));
        new PodmanRuntime(fixture).startNetworked("fixture", SESSION, config.servers().get("github"), config.relay(), fixture.relayDirectory);
        String name = "keplura-fixture-" + SESSION;
        assertThat(fixture.commands.getFirst()).containsSequence("pod", "create", "--name=" + name, "--network=none", "--share=net");

        var forwarder = fixture.create(name + "-relay");
        assertThat(forwarder).contains("--pod=" + name, "--user=65533:65533", "--cap-drop=ALL", "--read-only",
                "--security-opt=no-new-privileges", "--pid=private", "--ipc=private",
                "--mount=type=bind,source=" + fixture.relayDirectory + ",target=/relay,readonly=true", RELAY_IMAGE);
        assertThat(forwarder).noneMatch(arg -> arg.startsWith("--network") || arg.startsWith("--volume") || arg.startsWith("--privileged"));

        var worker = fixture.create(name + "-worker");
        assertThat(worker).contains("--pod=" + name, "--user=65534:65534", "--pid=private", "--ipc=private",
                "--env=HTTPS_PROXY=http://127.0.0.1:3128", "--env=https_proxy=http://127.0.0.1:3128", "--env=NODE_USE_ENV_PROXY=1",
                "--entrypoint=/bin/tool", IMAGE);
        assertThat(worker).noneMatch(arg -> arg.startsWith("--mount") || arg.startsWith("--volume") || arg.startsWith("--network"));

        var starts = fixture.commands.stream().filter(c -> c.getFirst().equals("start")).toList();
        assertThat(starts).containsExactly(List.of("start", "--attach", name + "-relay"),
                List.of("start", "--attach", "--interactive", name + "-worker"));
    }

    @Test void refusesPodsThatDoNotIsolateTheNetwork() {
        var config = WorkerConfig.parse(declaration());
        for (int variant = 0; variant < 3; variant++) {
            var fixture = new Fixture(Path.of("/run/relay/" + SESSION));
            if (variant == 0) fixture.infraNetwork = "bridge";
            if (variant == 1) fixture.shared = "[\"net\",\"pid\"]";
            if (variant == 2) fixture.workerNetwork = "host";
            assertThatThrownBy(() -> new PodmanRuntime(fixture).startNetworked("fixture", SESSION, config.servers().get("github"),
                    config.relay(), fixture.relayDirectory)).isInstanceOf(IOException.class);
            assertThat(fixture.commands).noneMatch(c -> c.getFirst().equals("start") && c.getLast().endsWith("-worker"));
        }
    }

    @Test void workersWithoutEgressKeepTheOfflineStartAndCannotUseThePodPath() throws IOException { // R16
        var config = WorkerConfig.parse(declaration());
        var fixture = new Fixture(Path.of("/unused"));
        fixture.workerNetwork = "none";
        var runtime = new PodmanRuntime(fixture);
        runtime.start("fixture", SESSION, config.servers().get("plain"));
        assertThat(fixture.commands.getFirst()).contains("--network=none", "--ipc=none")
                .noneMatch(arg -> arg.startsWith("--pod") || arg.contains("PROXY"));
        assertThatThrownBy(() -> runtime.start("fixture", SESSION, config.servers().get("github"))).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> runtime.startNetworked("fixture", SESSION, config.servers().get("plain"), config.relay(), Path.of("/x")))
                .isInstanceOf(IOException.class);
    }

    @Test void reapRemovesPodsOfTheOwnInstanceBeforeContainers() throws IOException { // R17
        var commands = new ArrayList<List<String>>();
        new PodmanRuntime(new PodmanRuntime.Control() {
            @Override public String run(List<String> args) {
                commands.add(List.copyOf(args));
                return args.getFirst().equals("pod") && args.get(1).equals("ps") ? "abcdef123456\n" : "";
            }
            @Override public Process attach(List<String> args) { return null; }
        }).reap("fixture");
        assertThat(commands).containsExactly(
                List.of("pod", "ps", "--filter", "label=com.keplura.stdio.instance=fixture", "--format", "{{.ID}}"),
                List.of("pod", "rm", "--force", "--time=0", "--ignore", "abcdef123456"),
                List.of("ps", "--all", "--filter", "label=com.keplura.stdio.instance=fixture", "--format", "{{.ID}}"));
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void inetProfileAllowsOnlyInternetSocketFamilies(@TempDir Path directory) throws IOException {
        var baseline = directory.resolve("baseline.json");
        Files.writeString(baseline, """
                {"defaultAction":"SCMP_ACT_ERRNO","syscalls":[{"names":["read","socket","socketcall","io_uring_setup"],"action":"SCMP_ACT_ALLOW"}]}
                """);
        var result = BridgeWire.JSON.readTree(Files.readAllBytes(PodmanRuntime.writeWorkerProfile(baseline, directory, true)));
        assertThat(result.path("syscalls").toString()).isEqualTo("[{\"names\":[\"read\"],\"action\":\"SCMP_ACT_ALLOW\"},"
                + "{\"names\":[\"socket\"],\"action\":\"SCMP_ACT_ALLOW\",\"args\":[{\"index\":0,\"value\":2,\"op\":\"SCMP_CMP_EQ\"}]},"
                + "{\"names\":[\"socket\"],\"action\":\"SCMP_ACT_ALLOW\",\"args\":[{\"index\":0,\"value\":10,\"op\":\"SCMP_CMP_EQ\"}]}]");
        var offline = BridgeWire.JSON.readTree(Files.readAllBytes(PodmanRuntime.writeWorkerProfile(baseline, directory, false)));
        assertThat(offline.path("syscalls").toString()).doesNotContain("socket");
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    void relayRootMustBePrivateToTheServiceAccount(@TempDir Path directory) throws IOException {
        var root = Files.createDirectory(directory.resolve("relay"));
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"));
        WorkerService.prepareRelayRoot(root);
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx--x--x"));
        assertThatThrownBy(() -> WorkerService.prepareRelayRoot(root)).isInstanceOf(IOException.class);
        var link = Files.createSymbolicLink(directory.resolve("link"), root);
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"));
        assertThatThrownBy(() -> WorkerService.prepareRelayRoot(link)).isInstanceOf(IOException.class);
    }
}
