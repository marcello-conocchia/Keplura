package com.keplura.server.bridge;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * TU-07e2: durable state of the terminal service, outside every slot: which environment holds which slot, and the
 * tombstones that keep a deleted environment or attachment from coming back through a late message (T10, T17).
 * Written atomically (temp file, fsync, rename, fsync of the directory) before any runtime action it guards.
 */
final class TerminalState {
    /** A slot's owner. {@code generation} is the highest environment revision the server has sent for it. */
    record Slot(String env, long org, long person, long generation, long lastUsed) { }

    /** {@code confirmed} is 0 while the teardown is not yet confirmed; such a tombstone never expires. */
    record Tombstone(long created, long confirmed) { }

    static final long TOMBSTONE_KEEP_MILLIS = 24L * 60 * 60 * 1000;

    private final Path file;
    final Map<Integer, Slot> slots = new TreeMap<>();
    final Map<String, Tombstone> environments = new HashMap<>();
    final Map<String, Long> attachments = new HashMap<>();

    private TerminalState(Path file) { this.file = file; }

    static boolean exists(Path file) { return Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS); }

    static TerminalState load(Path file) throws IOException {
        var state = new TerminalState(file);
        if (!exists(file)) return state;
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 4_000_000) {
            throw new IOException("invalid terminal state");
        }
        var root = BridgeWire.JSON.readTree(Files.readAllBytes(file));
        WorkerConfig.fields(root, java.util.Set.of("slots", "environments", "attachments"));
        for (var entry : root.path("slots").properties()) {
            var node = entry.getValue();
            WorkerConfig.fields(node, java.util.Set.of("env", "org", "person", "generation", "lastUsed"));
            String env = node.path("env").asString("");
            if (!BridgeWire.session(env)) throw new IOException("invalid terminal state");
            state.slots.put(Integer.parseInt(entry.getKey()), new Slot(env, node.path("org").asLong(), node.path("person").asLong(),
                    node.path("generation").asLong(), node.path("lastUsed").asLong()));
        }
        for (var entry : root.path("environments").properties()) {
            if (!BridgeWire.session(entry.getKey())) throw new IOException("invalid terminal state");
            state.environments.put(entry.getKey(), new Tombstone(entry.getValue().path("created").asLong(),
                    entry.getValue().path("confirmed").asLong()));
        }
        for (var entry : root.path("attachments").properties()) {
            state.attachments.put(entry.getKey(), entry.getValue().asLong());
        }
        return state;
    }

    Integer slotOf(String env) {
        for (var entry : slots.entrySet()) if (entry.getValue().env().equals(env)) return entry.getKey();
        return null;
    }

    static String attachmentKey(String env, long attachment) { return env + ":" + attachment; }

    /** Drops confirmed tombstones older than a day and attachment tombstones older than a day. */
    void prune(long now) {
        environments.entrySet().removeIf(e -> e.getValue().confirmed() > 0 && now - e.getValue().confirmed() > TOMBSTONE_KEEP_MILLIS);
        attachments.entrySet().removeIf(e -> now - e.getValue() > TOMBSTONE_KEEP_MILLIS);
    }

    void save() throws IOException {
        var root = BridgeWire.JSON.createObjectNode();
        var slotNodes = root.putObject("slots");
        slots.forEach((index, slot) -> slotNodes.putObject(Integer.toString(index)).put("env", slot.env()).put("org", slot.org())
                .put("person", slot.person()).put("generation", slot.generation()).put("lastUsed", slot.lastUsed()));
        var envNodes = root.putObject("environments");
        environments.forEach((env, tomb) -> envNodes.putObject(env).put("created", tomb.created()).put("confirmed", tomb.confirmed()));
        var attachmentNodes = root.putObject("attachments");
        attachments.forEach(attachmentNodes::put);
        byte[] bytes = BridgeWire.JSON.writeValueAsBytes(root);
        Path directory = file.getParent();
        Path temp = Files.createTempFile(directory, ".state-", ".json",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                channel.write(java.nio.ByteBuffer.wrap(bytes));
                channel.force(true);
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                throw new IOException("atomic state write unavailable");
            }
            try (var dir = FileChannel.open(directory, StandardOpenOption.READ)) {
                dir.force(true);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
