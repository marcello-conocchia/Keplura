package com.keplura.server.tool;

import com.keplura.server.auth.AuthPrincipal;
import com.keplura.server.auth.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;

/**
 * TU-07e2: the full file content of a card whose card shows only path, length, hash and a preview (write_file).
 * Behind Session + CSRF ({@code /api/v1/orgs/**}); only the chat's owner in that organization and chat gets it,
 * everyone else 404, and only while the card itself is readable (not {@code sourceUnavailable}). Always plain text as an attachment, never sniffed, sandboxed and not cached.
 */
@RestController
public class ToolPayloadController {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ToolCallStore cards;
    private final ToolExecutionService tools;

    public ToolPayloadController(ToolCallStore cards, ToolExecutionService tools) {
        this.cards = cards;
        this.tools = tools;
    }

    @GetMapping("/api/v1/orgs/{orgId}/chat/conversations/{conversationId}/tool-calls/{callId}/content")
    public ResponseEntity<byte[]> content(@PathVariable("orgId") long orgId, @PathVariable("conversationId") long conversationId,
                                          @PathVariable("callId") String callId, HttpServletRequest request) {
        var session = request.getSession(false);
        Object principal = session == null ? null : session.getAttribute(AuthService.SESSION_PRINCIPAL_ATTR);
        if (!(principal instanceof AuthPrincipal p)) return ResponseEntity.status(401).build();
        if (callId == null || callId.length() != 36 || !tools.payloadReadable(p.userId(), orgId, conversationId, callId)) {
            return ResponseEntity.notFound().build();
        }
        var payload = cards.ownedPayload(callId, p.userId(), orgId, conversationId);
        if (payload.isEmpty()) return ResponseEntity.notFound().build();
        JsonNode args;
        try {
            args = JSON.readTree(payload.get());
        } catch (RuntimeException e) {
            return ResponseEntity.notFound().build();
        }
        JsonNode content = args == null ? null : args.get("content");
        if (content == null || !content.isString()) return ResponseEntity.notFound().build();
        byte[] body = content.asString().getBytes(StandardCharsets.UTF_8);
        ContentDisposition disposition = ContentDisposition.attachment().filename(fileName(args.path("path").asString("")), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "sandbox; default-src 'none'")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("Cross-Origin-Resource-Policy", "same-origin")
                .contentLength(body.length)
                .body(body);
    }

    /** Last path segment with only harmless characters, always ending in {@code .txt}. */
    static String fileName(String path) {
        String base = path.substring(path.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
        if (base.length() > 100) base = base.substring(base.length() - 100);
        if (base.isBlank() || base.matches("[._]*")) base = "inhalt";
        return base.endsWith(".txt") ? base : base + ".txt";
    }
}
