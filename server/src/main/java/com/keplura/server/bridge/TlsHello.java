package com.keplura.server.bridge;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * Reads exactly one TLS ClientHello from a client and extracts its single host_name. The raw records are kept so the
 * relay can send them unchanged once the target is checked. Nothing is sent anywhere before this returns.
 */
final class TlsHello {
    static final int MAX_BYTES = 16 * 1024;
    private static final int HANDSHAKE = 22, CLIENT_HELLO = 1, SERVER_NAME = 0, ENCRYPTED_CLIENT_HELLO = 0xfe0d;

    record Hello(String serverName, byte[] raw) { }

    private TlsHello() { }

    static Hello read(InputStream input) throws IOException {
        var in = new DataInputStream(input);
        var raw = new ByteArrayOutputStream();
        var handshake = new ByteArrayOutputStream();
        int needed = -1;
        while (needed < 0 || handshake.size() < needed) {
            byte[] header = in.readNBytes(5);
            if (header.length != 5 || (header[0] & 0xff) != HANDSHAKE || header[1] != 3) throw refused();
            int length = ((header[3] & 0xff) << 8) | (header[4] & 0xff);
            if (length == 0 || length > 16_384 || raw.size() + 5 + length > MAX_BYTES) throw refused();
            byte[] fragment = in.readNBytes(length);
            if (fragment.length != length) throw refused();
            raw.write(header);
            raw.write(fragment);
            handshake.write(fragment);
            if (needed < 0 && handshake.size() >= 4) {
                byte[] start = handshake.toByteArray();
                if ((start[0] & 0xff) != CLIENT_HELLO) throw refused();
                needed = 4 + (((start[1] & 0xff) << 16) | ((start[2] & 0xff) << 8) | (start[3] & 0xff));
                if (needed > MAX_BYTES) throw refused();
            }
        }
        // A record carrying bytes beyond the ClientHello would smuggle unchecked handshake data.
        if (handshake.size() != needed) throw refused();
        return new Hello(serverName(ByteBuffer.wrap(handshake.toByteArray(), 4, needed - 4).slice()), raw.toByteArray());
    }

    private static String serverName(ByteBuffer body) throws IOException {
        try {
            if (body.get() != 3) throw refused(); // legacy_version major
            body.get();
            skip(body, 32); // random
            skip(body, body.get() & 0xff); // legacy_session_id
            int suites = body.getShort() & 0xffff;
            if (suites == 0 || suites % 2 != 0) throw refused();
            skip(body, suites);
            skip(body, body.get() & 0xff); // compression methods
            int extensionsLength = body.getShort() & 0xffff;
            if (extensionsLength != body.remaining()) throw refused();
            String name = null;
            while (body.hasRemaining()) {
                int type = body.getShort() & 0xffff;
                int length = body.getShort() & 0xffff;
                if (length > body.remaining()) throw refused();
                var extension = body.slice(body.position(), length);
                skip(body, length);
                if (type == ENCRYPTED_CLIENT_HELLO) throw refused(); // inner name would be hidden from the relay
                if (type != SERVER_NAME) continue;
                if (name != null) throw refused();
                int listLength = extension.getShort() & 0xffff;
                if (listLength != extension.remaining() || extension.get() != 0) throw refused();
                int nameLength = extension.getShort() & 0xffff;
                if (nameLength == 0 || nameLength > 253 || nameLength != extension.remaining()) throw refused();
                byte[] bytes = new byte[nameLength];
                extension.get(bytes);
                name = new String(bytes, StandardCharsets.US_ASCII);
            }
            if (name == null || !EgressRelay.hostname(name)) throw refused();
            return name;
        } catch (java.nio.BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException e) {
            throw refused();
        }
    }

    private static void skip(ByteBuffer buffer, int count) {
        buffer.position(buffer.position() + count);
    }

    private static IOException refused() { return new IOException("tls refused"); }
}
