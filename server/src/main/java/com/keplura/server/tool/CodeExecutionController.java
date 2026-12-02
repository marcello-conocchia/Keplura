package com.keplura.server.tool;

import com.keplura.server.auth.AuthPrincipal;
import com.keplura.server.auth.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * TU-07e1: the person's app posts the result of one code job. Session + CSRF like every route under
 * {@code /api/v1/orgs/**}. The result is accepted once and only with the matching one-time execution id, card,
 * person, organization, chat and HTTP session; anything else changes nothing. The client is untrusted: text is
 * bounded here, images are checked for structure here and by content when stored on the card.
 */
@RestController
@RequestMapping("/api/v1/orgs/{orgId}/chat/conversations/{conversationId}/tool-calls/{callId}/execution")
public class CodeExecutionController {

    /** 4 images of 2 MB as base64 plus text and framing. */
    public static final int MAX_BODY = 12 * 1024 * 1024;
    /** Raw text accepted per field before bounding (the client already cuts; this only stops abuse). */
    static final int MAX_RAW_FIELD = 64_000;

    private final ToolExecutionService tools;
    private final CodeInterpreterToolAdapter adapter;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public CodeExecutionController(ToolExecutionService tools, CodeInterpreterToolAdapter adapter) {
        this.tools = tools;
        this.adapter = adapter;
    }

    @PostMapping
    public ResponseEntity<?> submit(@PathVariable("orgId") long orgId, @PathVariable("conversationId") long conversationId,
                                    @PathVariable("callId") String callId, HttpServletRequest request) throws IOException {
        var session = request.getSession(false);
        Object principal = session == null ? null : session.getAttribute(AuthService.SESSION_PRINCIPAL_ATTR);
        if (!(principal instanceof AuthPrincipal p)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        byte[] raw = readCapped(request);
        if (raw == null) return error(HttpStatus.PAYLOAD_TOO_LARGE, "result too large");
        JsonNode body;
        try { body = mapper.readTree(raw); }
        catch (RuntimeException e) { return error(HttpStatus.BAD_REQUEST, "result is not valid JSON"); }
        if (body == null || !body.isObject() || !body.path("executionId").isString()) return error(HttpStatus.BAD_REQUEST, "executionId missing");
        String[] text = new String[4];
        String[] fields = {"stdout", "stderr", "result", "error"};
        for (int i = 0; i < fields.length; i++) {
            JsonNode v = body.get(fields[i]);
            if (v != null && !v.isNull() && !v.isString()) return error(HttpStatus.BAD_REQUEST, fields[i] + " must be text");
            text[i] = v == null || v.isNull() ? "" : v.asString();
            if (text[i].length() > MAX_RAW_FIELD) return error(HttpStatus.BAD_REQUEST, fields[i] + " too long");
        }
        List<CodeExecutionStore.Image> images = new ArrayList<>();
        JsonNode list = body.get("images");
        if (list != null && !list.isNull()) {
            if (!list.isArray() || list.size() > CodeInterpreterToolAdapter.MAX_IMAGES) return error(HttpStatus.BAD_REQUEST, "at most 4 images");
            for (JsonNode image : list) {
                String type = image.path("mediaType").asString("");
                if (!CodeInterpreterToolAdapter.IMAGE_TYPES.contains(type) || !image.path("data").isString()) {
                    return error(HttpStatus.BAD_REQUEST, "only PNG or JPEG images");
                }
                String data = image.path("data").asString();
                if (data.length() > (CodeInterpreterToolAdapter.MAX_IMAGE_BYTES / 3 + 1) * 4) return error(HttpStatus.BAD_REQUEST, "image larger than 2 MB");
                byte[] bytes;
                try { bytes = Base64.getDecoder().decode(data); }
                catch (IllegalArgumentException e) { return error(HttpStatus.BAD_REQUEST, "image is not base64"); }
                if (bytes.length == 0 || bytes.length > CodeInterpreterToolAdapter.MAX_IMAGE_BYTES) return error(HttpStatus.BAD_REQUEST, "image larger than 2 MB");
                images.add(new CodeExecutionStore.Image(type, bytes));
            }
        }
        // Fresh context: the chat still belongs to the person in this organization, and the switch is still on.
        if (tools.resolveContext(p.userId(), orgId, conversationId) == null) return error(HttpStatus.NOT_FOUND, "execution not found");
        if (adapter.enabledRevision(orgId) == null) return error(HttpStatus.CONFLICT, "execution is no longer waiting");
        var submitted = CodeInterpreterToolAdapter.bounded(text[0], text[1], text[2], text[3], images);
        var outcome = adapter.store().accept(body.path("executionId").asString(), callId, p.userId(), orgId, conversationId,
                CodeExecutionStore.sha256(session.getId()), submitted, Instant.now());
        return switch (outcome) {
            case OK -> ResponseEntity.noContent().build();
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "execution not found");
            case CONFLICT -> error(HttpStatus.CONFLICT, "execution is no longer waiting");
        };
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }

    /** {@code null} when the body exceeds {@link #MAX_BODY} (declared or streamed). */
    private static byte[] readCapped(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buffer = new byte[8192];
        long total = 0;
        int n;
        try (InputStream in = request.getInputStream()) {
            while ((n = in.read(buffer)) > 0) {
                total += n;
                if (total > MAX_BODY) return null;
                out.write(buffer, 0, n);
            }
        }
        return out.toByteArray();
    }
}
