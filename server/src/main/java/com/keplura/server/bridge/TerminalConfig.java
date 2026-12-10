package com.keplura.server.bridge;

import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/**
 * TU-07e2: deployment declaration of the terminal service (/etc/keplura-terminal/terminal.json). Every container
 * parameter comes from here or from constants; a request can never set image, mounts, network or limits (T6).
 * Slots are pre-created, project-quota'd directories under {@code slotsDir} (the rootless service cannot set quotas).
 * {@code egress} (optional, T5) names exact package sources; they are reachable only through the TU-06f relay.
 */
record TerminalConfig(String instance, String imageId, Path slotsDir, int slots, long slotQuotaBytes, long slotInodes,
                      int maxActive, int maxActivePerOrg, int maxActivePerPerson, int maxVolumesPerOrg,
                      int maxVolumesPerPerson, int idleMinutes, int retentionDays, Set<String> egress,
                      WorkerConfig.Relay relay) {
    static final int MEMORY_MIB = 2048;
    static final int PIDS = 64;
    static final int CPUS = 1;
    static final int TMP_MIB = 256;
    static final int OUTPUT_TMPFS_MIB = 64;
    static final int EXEC_PER_ENV = 4;
    static final int EXEC_PER_ORG = 8;
    static final int EXEC_TOTAL = 32;
    static final int MAX_IDLE_MINUTES = 60;
    static final int MAX_RETENTION_DAYS = 30;

    static TerminalConfig read(Path file) throws IOException {
        if (Files.size(file) > 16_384) throw new IOException("invalid configuration");
        return parse(BridgeWire.JSON.readTree(Files.readAllBytes(file)));
    }

    static TerminalConfig parse(JsonNode root) {
        WorkerConfig.fields(root, Set.of("instance", "imageId", "slotsDir", "slots", "slotQuotaBytes", "slotInodes",
                "maxActive", "maxActivePerOrg", "maxActivePerPerson", "maxVolumesPerOrg", "maxVolumesPerPerson",
                "idleMinutes", "retentionDays", "egress", "relay"));
        String instance = root.path("instance").asString("");
        if (!BridgeWire.name(instance)) throw new IllegalArgumentException("invalid instance");
        String imageId = root.path("imageId").asString("");
        if (!imageId.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("image id required");
        String dir = root.path("slotsDir").asString("");
        if (!dir.matches("/[A-Za-z0-9_./-]{1,200}") || dir.contains("/../") || dir.endsWith("/..")) {
            throw new IllegalArgumentException("invalid slots directory");
        }
        int slots = number(root, "slots", 16, 1, 256);
        long quota = longNumber(root, "slotQuotaBytes", 2L * 1024 * 1024 * 1024, 64L * 1024 * 1024, 64L * 1024 * 1024 * 1024);
        long inodes = longNumber(root, "slotInodes", 200_000, 1_000, 10_000_000);
        int active = number(root, "maxActive", 8, 1, 64);
        int activeOrg = number(root, "maxActivePerOrg", 2, 1, active);
        int activePerson = number(root, "maxActivePerPerson", 1, 1, activeOrg);
        int volumesOrg = number(root, "maxVolumesPerOrg", 4, 1, slots);
        int volumesPerson = number(root, "maxVolumesPerPerson", 2, 1, volumesOrg);
        int idle = number(root, "idleMinutes", 15, 1, MAX_IDLE_MINUTES);
        int retention = number(root, "retentionDays", MAX_RETENTION_DAYS, 1, MAX_RETENTION_DAYS); // backup; the server governs
        // T5: exact package sources (host:port) only through the TU-06f relay; without them the network stays none.
        Set<String> egress = WorkerConfig.egress(root);
        WorkerConfig.Relay relay = null;
        if (root.has("relay")) {
            var node = root.path("relay");
            WorkerConfig.fields(node, Set.of("image", "program"));
            String program = node.path("program").asString("");
            if (!WorkerConfig.program(program)) throw new IllegalArgumentException("invalid relay");
            relay = new WorkerConfig.Relay(WorkerConfig.image(node.path("image").asString("")), program);
        }
        if (!egress.isEmpty() && relay == null) throw new IllegalArgumentException("relay required");
        if (egress.isEmpty() && relay != null) throw new IllegalArgumentException("relay without egress");
        return new TerminalConfig(instance, imageId, Path.of(dir), slots, quota, inodes, active, activeOrg, activePerson,
                volumesOrg, volumesPerson, idle, retention, egress, relay);
    }

    /** With declared package sources each environment is a pod with the relay forwarder (T5). */
    boolean networked() { return !egress.isEmpty(); }

    Path slot(int index) { return slotsDir.resolve(String.format("%02d", index)); }

    private static int number(JsonNode root, String key, int fallback, int min, int max) {
        long value = longNumber(root, key, fallback, min, max);
        return (int) value;
    }

    private static long longNumber(JsonNode root, String key, long fallback, long min, long max) {
        if (!root.has(key)) {
            if (fallback < min || fallback > max) throw new IllegalArgumentException("invalid " + key);
            return fallback;
        }
        var value = root.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < min || value.asLong() > max) {
            throw new IllegalArgumentException("invalid " + key);
        }
        return value.asLong();
    }
}
