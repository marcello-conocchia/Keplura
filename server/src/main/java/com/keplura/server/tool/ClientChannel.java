package com.keplura.server.tool;

import java.util.function.Supplier;

/**
 * TU-07e1: the answer stream of the request that runs the current tool loop. A tool that needs the person's app
 * (the client-side code interpreter) sends its job over this stream to exactly this session. Bound per thread
 * for the duration of one chat request; without a binding nothing can be sent and such tools do not start.
 */
public interface ClientChannel {

    /** Sends one SSE event; {@code false} if the client is gone. Never throws. */
    boolean send(String event, String dataJson);

    /** TU-07e2: an SSE comment that keeps proxies from closing a quiet stream; {@code false} if not sent. Never throws. */
    default boolean keepAlive() { return false; }

    /** SHA-256 (hex) of the HTTP session id that opened the stream; results must come from the same session. */
    String sessionHash();

    ThreadLocal<ClientChannel> CURRENT = new ThreadLocal<>();

    /** The channel bound to this thread, or {@code null}. */
    static ClientChannel current() { return CURRENT.get(); }

    /** Runs {@code action} with {@code channel} bound to this thread, restoring the previous binding afterwards. */
    static <T> T with(ClientChannel channel, Supplier<T> action) {
        ClientChannel previous = CURRENT.get();
        CURRENT.set(channel);
        try {
            return action.get();
        } finally {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }
}
