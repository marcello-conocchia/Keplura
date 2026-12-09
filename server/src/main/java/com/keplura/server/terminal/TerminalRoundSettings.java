package com.keplura.server.terminal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * TU-07e2: deployment values for model rounds that offer the terminal. {@code 0} keeps the preset's
 * {@code max_tokens} and the gateway timeout. Bounded to 65 536 tokens and 300 seconds.
 */
@Component
public class TerminalRoundSettings {
    public static final int MAX_TOKENS_LIMIT = 65_536;
    public static final int TIMEOUT_LIMIT_SECONDS = 300;

    private final int maxTokens;
    private final int timeoutSeconds;

    public TerminalRoundSettings(@Value("${keplura.terminal.tool-round-max-tokens:0}") int maxTokens,
                                 @Value("${keplura.terminal.tool-round-timeout-seconds:0}") int timeoutSeconds) {
        this.maxTokens = Math.max(0, Math.min(maxTokens, MAX_TOKENS_LIMIT));
        this.timeoutSeconds = Math.max(0, Math.min(timeoutSeconds, TIMEOUT_LIMIT_SECONDS));
    }

    /** {@code 0} = keep the preset's value. */
    public int maxTokens() { return maxTokens; }

    /** {@code 0} = keep the gateway timeout. */
    public int timeoutSeconds() { return timeoutSeconds; }
}
