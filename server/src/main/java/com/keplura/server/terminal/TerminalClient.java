package com.keplura.server.terminal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * TU-07e2: the Keplura server's only way to the terminal service ("Startdienst"): its private Unix socket with the
 * terminal key, one typed request per connection, framed like the stdio bridge (type byte, length, body). Every request
 * carries a fresh 128-bit message ID and its issue time (T17 g). The server never reaches a container directly.
 *
 * <p>Off unless the deployment sets {@code keplura.terminal.enabled=true} and the key file is readable; then the tool is
 * not offered at all (T15). Errors are fixed codes; payloads never reach logs.
 */
@Component
public class TerminalClient {
    static final int OK = 4, FAILED = 5, REQUEST = 2, DATA = 7;
    static final int MAX_REPLY = 1024 * 1024;
    static final int MAX_DATA = 10 * 1024 * 1024;

    /** Fixed error code from the terminal service (or "unavailable" for transport failures). */
    public static final class TerminalException extends Exception {
        private final String code;

        public TerminalException(String code) {
            super(code, null, false, false);
            this.code = code;
        }

        public String code() { return code; }
    }

    /** Reply JSON plus optional binary data (export). */
    public record Reply(JsonNode json, byte[] data) { }

    /** Transport seam for tests: sends one request (and optional data frame), returns the reply. */
    interface Transport {
        Reply exchange(byte[] request, byte[] data, Duration timeout) throws TerminalException;
    }

    static final JsonMapper JSON = JsonMapper.builder(tools.jackson.core.json.JsonFactory.builder()
                    .streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder()
                            .maxNestingDepth(32).maxTokenCount(200_000).build()).build())
            .enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "terminal-client-watchdog");
        t.setDaemon(true);
        return t;
    });

    private final boolean enabled;
    private final Path keyFile;
    private final Transport transport;
    private final LongSupplier clock;

    @org.springframework.beans.factory.annotation.Autowired
    public TerminalClient(@Value("${keplura.terminal.enabled:false}") boolean enabled,
                          @Value("${keplura.terminal.socket:/run/keplura-terminal/terminal.sock}") String socket,
                          @Value("${keplura.terminal.key-file:/etc/keplura/terminal.key}") String keyFile) {
        this(enabled, Path.of(keyFile), unixTransport(Path.of(socket)), System::currentTimeMillis);
    }

    TerminalClient(boolean enabled, Path keyFile, Transport transport, LongSupplier clock) {
        this.enabled = enabled;
        this.keyFile = keyFile;
        this.transport = transport;
        this.clock = clock;
    }

    /** The deployment activated the service (T15: otherwise the tool is never offered). */
    public boolean enabled() { return enabled; }

    public static String newId() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    /** Last issue time handed out; issue times are strictly increasing, even within one millisecond or after a clock step back. */
    private final java.util.concurrent.atomic.AtomicLong lastIssued = new java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE);

    /**
     * Builds the common envelope. The key is read fresh, never cached in memory longer than one request. T15: a message
     * built after a stopOrg message always carries a later issue time than that stop's cutoff.
     */
    ObjectNode envelope(String op) throws TerminalException {
        if (!enabled) throw new TerminalException("disabled");
        long now = clock.getAsLong();
        long issuedAt = lastIssued.updateAndGet(last -> Math.max(now, last + 1));
        return JSON.createObjectNode().put("key", key()).put("op", op).put("messageId", newId()).put("issuedAt", issuedAt);
    }

    public Reply call(ObjectNode request, byte[] data, Duration timeout) throws TerminalException {
        byte[] body = JSON.writeValueAsBytes(request);
        return transport.exchange(body, data, timeout);
    }

    private String key() throws TerminalException {
        try {
            if (!Files.isRegularFile(keyFile, LinkOption.NOFOLLOW_LINKS) || Files.size(keyFile) > 513) throw new TerminalException("unavailable");
            var prohibited = Set.of(PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE);
            if (Files.getPosixFilePermissions(keyFile).stream().anyMatch(prohibited::contains)) throw new TerminalException("unavailable");
            String value = Files.readString(keyFile).strip();
            if (!value.matches("[!-~]{32,512}")) throw new TerminalException("unavailable");
            return value;
        } catch (IOException | UnsupportedOperationException e) {
            throw new TerminalException("unavailable");
        }
    }

    static Transport unixTransport(Path socket) {
        return (request, data, timeout) -> {
            try (var channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
                var deadline = WATCHDOG.schedule(() -> {
                    try { channel.close(); } catch (IOException ignored) { }
                }, timeout.toMillis(), TimeUnit.MILLISECONDS);
                try {
                    channel.connect(UnixDomainSocketAddress.of(socket));
                    var out = new DataOutputStream(Channels.newOutputStream(channel));
                    var in = new DataInputStream(Channels.newInputStream(channel));
                    write(out, REQUEST, request);
                    if (data != null) write(out, DATA, data);
                    return read(in);
                } finally {
                    deadline.cancel(false);
                }
            } catch (IOException e) {
                throw new TerminalException("unavailable");
            }
        };
    }

    static void write(DataOutputStream out, int type, byte[] body) throws IOException {
        out.writeByte(type);
        out.writeInt(body.length);
        out.write(body);
        out.flush();
    }

    /** OK reply (plus an optional DATA frame) or FAILED with a fixed code; anything else is a transport failure. */
    static Reply read(DataInputStream in) throws IOException, TerminalException {
        int type = in.readUnsignedByte();
        byte[] body = frame(in, MAX_REPLY);
        JsonNode json;
        try {
            json = JSON.readTree(new String(body, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new TerminalException("unavailable");
        }
        if (type == FAILED) {
            String code = json == null ? "" : json.path("error").asString("");
            throw new TerminalException(code.matches("[a-z-]{1,40}") ? code : "unavailable");
        }
        if (type != OK || json == null || !json.isObject()) throw new TerminalException("unavailable");
        byte[] data = null;
        int next;
        try {
            next = in.readUnsignedByte();
        } catch (EOFException end) {
            return new Reply(json, null);
        }
        if (next != DATA) throw new TerminalException("unavailable");
        data = frame(in, MAX_DATA);
        return new Reply(json, data);
    }

    private static byte[] frame(DataInputStream in, int limit) throws IOException {
        int size = in.readInt();
        if (size < 0 || size > limit) throw new IOException("invalid frame");
        byte[] bytes = in.readNBytes(size);
        if (bytes.length != size) throw new EOFException();
        return bytes;
    }
}
