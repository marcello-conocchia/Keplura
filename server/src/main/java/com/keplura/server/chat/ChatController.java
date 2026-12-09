package com.keplura.server.chat;

import com.keplura.server.auth.AuthPrincipal;
import com.keplura.server.auth.AuthService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The M4b chat API (desktop-facing, session-gated by living under the
 * protected {@code /api/v1/orgs/**} prefix — same interceptor + CORS mapping
 * the knowledge UI already uses; no new auth surface):
 *
 * <ul>
 *   <li>{@code GET  /api/v1/orgs/{orgId}/spaces/{spaceId}/chat/conversations}
 *       — my threads in one space, newest activity first</li>
 *   <li>{@code POST /api/v1/orgs/{orgId}/spaces/{spaceId}/chat/conversations}
 *       — create {knowledgeBaseId?, title?} (the kb pins the RAG context)</li>
 *   <li>{@code GET  /api/v1/orgs/{orgId}/chat/conversations/{id}} — transcript
 *       with per-answer citations + honest end status</li>
 *   <li>{@code DELETE /api/v1/orgs/{orgId}/chat/conversations/{id}} — hard delete</li>
 *   <li>{@code POST /api/v1/orgs/{orgId}/chat/conversations/{id}/stream}
 *       — the turn: {prompt} in, SSE out (upstream frames verbatim +
 *       chat-only {@code citations}/{@code turn} trailer events)</li>
 * </ul>
 *
 * <p>The stream route writes the response DIRECTLY like the M4a gateway does
 * and for the same reasons: Spring's converter layer would re-frame raw SSE,
 * and every error decision (400/401/404/503/429/502) is reached by
 * {@link ChatService#beginTurn} BEFORE the first byte, so
 * {@link ChatErrorAdvice} still owns the JSON error shape. Once frames flow,
 * truncation IS the failure signal (M4a precedent).
 *
 * <p>Abort handling: {@code ResponseBodyEmitter}'s completion callbacks cannot
 * run here (the body is written directly), so the client-gone signal is the
 * IOException on the next relay write — see {@link ChatService#relayTurn}.
 */
@RestController
@RequestMapping("/api/v1/orgs/{orgId}")
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    /** Error body — same generic shape as every other endpoint here. */
    public record ErrorResponse(String error) {
    }

    /** Create body: optional kb (RAG context) + optional title. */
    public record CreateConversationRequest(Long knowledgeBaseId, String title) {
    }

    private final ChatService chatService;
    private final ChatProperties chatProps;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public ChatController(ChatService chatService, ChatProperties chatProps) {
        this.chatService = chatService;
        this.chatProps = chatProps;
    }

    @GetMapping("/spaces/{spaceId}/chat/conversations")
    public ResponseEntity<?> list(@PathVariable("orgId") Long orgId,
                                  @PathVariable("spaceId") Long spaceId,
                                  HttpServletRequest httpRequest) {
        AuthPrincipal principal = currentPrincipal(httpRequest);
        List<ChatService.ConversationSummary> items =
                chatService.listConversations(principal.userId(), orgId, spaceId);
        return ResponseEntity.ok(items);
    }

    @PostMapping("/spaces/{spaceId}/chat/conversations")
    public ResponseEntity<?> create(@PathVariable("orgId") Long orgId,
                                    @PathVariable("spaceId") Long spaceId,
                                    @RequestBody(required = false) CreateConversationRequest request,
                                    HttpServletRequest httpRequest) {
        AuthPrincipal principal = currentPrincipal(httpRequest);
        if (request != null && request.title() != null
                && request.title().strip().length() > Conversation.MAX_TITLE_LENGTH) {
            throw new ChatException(HttpStatus.BAD_REQUEST, "title is invalid");
        }
        ChatService.ConversationSummary created = chatService.createConversation(
                principal.userId(), orgId, spaceId,
                request == null ? null : request.knowledgeBaseId(),
                request == null ? null : request.title());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/chat/conversations/{conversationId}")
    public ResponseEntity<ChatService.TranscriptDto> transcript(@PathVariable("orgId") Long orgId,
                                                                @PathVariable("conversationId") Long conversationId,
                                                                HttpServletRequest httpRequest) {
        AuthPrincipal principal = currentPrincipal(httpRequest);
        return ResponseEntity.ok(chatService.transcript(principal.userId(), orgId, conversationId));
    }

    /** PILOT 4e: body {"rating": "up" | "down" | null}. */
    public record FeedbackRequest(String rating) {
    }

    public record FeedbackResponse(Long messageId, String rating) {
    }

    @org.springframework.web.bind.annotation.PutMapping("/chat/conversations/{conversationId}/messages/{messageId}/feedback")
    public ResponseEntity<FeedbackResponse> feedback(@PathVariable("orgId") Long orgId,
                                                     @PathVariable("conversationId") Long conversationId,
                                                     @PathVariable("messageId") Long messageId,
                                                     @org.springframework.web.bind.annotation.RequestBody(required = false) FeedbackRequest request,
                                                     HttpServletRequest httpRequest) {
        AuthPrincipal principal = currentPrincipal(httpRequest);
        String rating = chatService.rateMessage(principal.userId(), orgId, conversationId, messageId,
                request == null ? null : request.rating());
        return ResponseEntity.ok(new FeedbackResponse(messageId, rating));
    }

    /** Antwort als Word (.docx) oder PDF herunterladen. */
    @GetMapping("/chat/conversations/{conversationId}/messages/{messageId}/export")
    public ResponseEntity<byte[]> export(@PathVariable("orgId") Long orgId,
                                         @PathVariable("conversationId") Long conversationId,
                                         @PathVariable("messageId") Long messageId,
                                         @org.springframework.web.bind.annotation.RequestParam(value = "format", defaultValue = "docx") String format,
                                         HttpServletRequest httpRequest) throws java.io.IOException {
        AuthPrincipal principal = currentPrincipal(httpRequest);
        var input = chatService.exportInput(principal.userId(), orgId, conversationId, messageId);
        boolean pdf = "pdf".equalsIgnoreCase(format);
        if (!pdf && !"docx".equalsIgnoreCase(format)) {
            throw new ChatException(HttpStatus.BAD_REQUEST, "format must be docx or pdf");
        }
        byte[] body = pdf ? exportService.pdf(input) : exportService.docx(input);
        String name = "Keplura-Antwort-" + java.time.LocalDate.now() + (pdf ? ".pdf" : ".docx");
        return ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_TYPE, pdf ? "application/pdf"
                        : "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(body);
    }

    private AnswerExportService exportService;

    @org.springframework.beans.factory.annotation.Autowired
    void setExportService(AnswerExportService exportService) {
        this.exportService = exportService;
    }

    /**
     * TU-02: body {"decision": "confirm" | "reject"} — nothing else is read (no arguments, targets or rights).
     * TU-05d: a question card additionally takes {"answer": "..."} with "confirm"; the server checks it against the
     * stored options. Any other card rejects an answer.
     */
    public record ToolCallDecisionRequest(String decision, String answer) {
    }

    /**
     * TU-02: decide one pending tool call of my own conversation. Session + CSRF like every
     * state-changing route under {@code /api/v1/orgs/**}. A card that is already decided, expired or
     * cancelled answers 409 with its current state and never triggers a second external call.
     */
    @PostMapping("/chat/conversations/{conversationId}/tool-calls/{callId}/decision")
    public ResponseEntity<?> decideToolCall(@PathVariable("orgId") Long orgId,
                                            @PathVariable("conversationId") Long conversationId,
                                            @PathVariable("callId") String callId,
                                            @org.springframework.web.bind.annotation.RequestBody(required = false) ToolCallDecisionRequest body,
                                            HttpServletRequest httpRequest) {
        AuthPrincipal principal = currentPrincipal(httpRequest);
        String decision = body == null ? null : body.decision();
        if (!"confirm".equals(decision) && !"reject".equals(decision)) {
            return ResponseEntity.badRequest().body(new ErrorResponse("decision must be confirm or reject"));
        }
        String answer = body.answer();
        if (answer != null && (!"confirm".equals(decision) || answer.length() > 4 * com.keplura.server.tool.UserQuestionToolAdapter.MAX_ANSWER)) {
            return ResponseEntity.badRequest().body(new ErrorResponse("answer is only possible when confirming a question"));
        }
        var outcome = chatService.decideToolCall(principal.userId(), orgId, conversationId, callId, "confirm".equals(decision), answer);
        return switch (outcome) {
            case com.keplura.server.tool.ToolExecutionService.Decision.Done d -> {
                var result = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(d.card());
                if (d.continuationToken() != null) result.put("continuationToken", d.continuationToken());
                yield ResponseEntity.ok(result);
            }
            case com.keplura.server.tool.ToolExecutionService.Decision.Conflict c -> ResponseEntity.status(HttpStatus.CONFLICT).body(c.card());
            case com.keplura.server.tool.ToolExecutionService.Decision.NotFound n ->
                    ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse("tool call not found"));
            case com.keplura.server.tool.ToolExecutionService.Decision.Invalid i ->
                    ResponseEntity.badRequest().body(new ErrorResponse(i.message()));
        };
    }

    /**
     * TU-02: the existing Stop in the chat — pending confirmations of this and older turns end
     * without a call, and a turn still planning can no longer create a confirmable card.
     */
    @PostMapping("/chat/conversations/{conversationId}/tool-calls/stop")
    public ResponseEntity<ErrorResponse> stopToolCalls(@PathVariable("orgId") Long orgId,
                                                       @PathVariable("conversationId") Long conversationId,
                                                       HttpServletRequest httpRequest) {
        AuthPrincipal principal = currentPrincipal(httpRequest);
        return chatService.stopToolCalls(principal.userId(), orgId, conversationId)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse("conversation not found"));
    }

    @DeleteMapping("/chat/conversations/{conversationId}")
    public ResponseEntity<ErrorResponse> delete(@PathVariable("orgId") Long orgId,
                                                @PathVariable("conversationId") Long conversationId,
                                                HttpServletRequest httpRequest) {
        AuthPrincipal principal = currentPrincipal(httpRequest);
        chatService.deleteConversation(principal.userId(), orgId, conversationId);
        return ResponseEntity.noContent().build();
    }

    /**
     * One streaming chat turn. Body: {@code {"prompt": "..."}} — read with a
     * byte bound derived from the prompt cap (never a model-request passthrough:
     * only the prompt text is taken from this body; the upstream request is
     * built server-side).
     */
    @PostMapping("/chat/conversations/{conversationId}/stream")
    public void stream(@PathVariable("orgId") Long orgId,
                       @PathVariable("conversationId") Long conversationId,
                       HttpServletRequest httpRequest,
                       HttpServletResponse httpResponse) throws IOException {
        AuthPrincipal principal = currentPrincipal(httpRequest);
        JsonNode body = readBody(httpRequest);
        String prompt = promptOf(body);
        boolean webSearch = body.path("webSearch").asBoolean(false);

        // ALL clean-JSON-error decisions happen inside beginTurn; a throw
        // here still owns an uncommitted response → ChatErrorAdvice maps it.
        // TU-07e1: a code job may go to the app while the tool loop still runs; that commits the stream early.
        var channel = new SseClientChannel(httpResponse, httpRequest);
        ChatService.StreamedTurn turn;
        try {
            turn = com.keplura.server.tool.ClientChannel.with(channel,
                    () -> chatService.beginTurn(principal.userId(), orgId, conversationId, prompt, webSearch));
        } catch (RuntimeException e) {
            if (!channel.opened()) throw e;
            channel.endFailed(); // the answer row is already persisted by beginTurn
            log.warn("chat turn failed after a client job (conversation={}, cause={})", conversationId, e.getClass().getSimpleName());
            return;
        }

        relay(turn, conversationId, httpResponse);
    }

    @PostMapping("/chat/conversations/{conversationId}/tool-calls/{callId}/continue")
    public void continueToolCall(@PathVariable("orgId") Long orgId,
            @PathVariable("conversationId") Long conversationId, @PathVariable("callId") String callId,
            HttpServletRequest request, HttpServletResponse response) throws IOException {
        var principal = currentPrincipal(request);
        JsonNode body = readBody(request);
        var channel = new SseClientChannel(response, request);
        ChatService.StreamedTurn turn;
        try {
            turn = com.keplura.server.tool.ClientChannel.with(channel,
                    () -> chatService.continueToolTurn(principal.userId(), orgId, conversationId, callId, body.path("token").asString("")));
        } catch (RuntimeException e) {
            if (!channel.opened()) throw e;
            channel.endFailed();
            log.warn("chat continuation failed after a client job (conversation={}, cause={})", conversationId, e.getClass().getSimpleName());
            return;
        }
        relay(turn, conversationId, response);
    }

    private static void sseHeaders(HttpServletResponse httpResponse) {
        if (httpResponse.isCommitted()) return;
        httpResponse.setStatus(HttpServletResponse.SC_OK);
        httpResponse.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        httpResponse.setCharacterEncoding("UTF-8");
        httpResponse.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        httpResponse.setHeader("X-Accel-Buffering", "no");
    }

    /**
     * TU-07e1: the answer stream as a {@link com.keplura.server.tool.ClientChannel}. The first event commits the
     * SSE response; the relay later continues on the same stream. Only the request thread writes.
     */
    static final class SseClientChannel implements com.keplura.server.tool.ClientChannel {
        private final HttpServletResponse response;
        private final String sessionHash;
        private OutputStream out;
        private boolean broken;

        SseClientChannel(HttpServletResponse response, HttpServletRequest request) {
            this.response = response;
            HttpSession session = request.getSession(false);
            this.sessionHash = session == null ? null : com.keplura.server.tool.CodeExecutionStore.sha256(session.getId());
        }

        boolean opened() { return out != null; }

        @Override public String sessionHash() { return sessionHash; }

        @Override public boolean send(String event, String dataJson) {
            if (broken || event == null || dataJson == null || dataJson.indexOf('\n') >= 0 || event.indexOf('\n') >= 0) return false;
            try {
                if (out == null) {
                    sseHeaders(response);
                    out = response.getOutputStream();
                }
                out.write(("event: " + event + "\ndata: " + dataJson + "\n\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.flush();
                return true;
            } catch (IOException | RuntimeException e) {
                broken = true;
                return false;
            }
        }

        @Override public boolean keepAlive() {
            if (broken) return false;
            try {
                if (out == null) {
                    sseHeaders(response);
                    out = response.getOutputStream();
                }
                out.write(": keep-alive\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.flush();
                return true;
            } catch (IOException | RuntimeException e) {
                broken = true;
                return false;
            }
        }

        void endFailed() {
            send("turn", "{\"status\":\"failed\"}");
        }
    }

    private void relay(ChatService.StreamedTurn turn, Long conversationId, HttpServletResponse httpResponse) throws IOException {

        sseHeaders(httpResponse);

        OutputStream out = httpResponse.getOutputStream();
        AtomicBoolean aborted = new AtomicBoolean(false);
        try {
            chatService.relayTurn(turn, out, aborted);
        } finally {
            // relayTurn closes the upstream; this guard covers a throw before
            // it could (e.g. an OutOfMemory during the pump)
            try {
                turn.upstream().close();
            } catch (RuntimeException ignored) {
                // already closed by the relay — nothing actionable
            }
        }
        if (aborted.get()) {
            log.debug("chat stream aborted by client (conversation={})", conversationId);
        }
    }

    // ---- request shaping ----

    private JsonNode readBody(HttpServletRequest request) throws IOException {
        // raw bound: prompt cap worst case is ~4x bytes in UTF-8 JSON escapes,
        // + framing — a body beyond this is framing noise, never a real prompt
        int bound = (int) Math.min(4L * chatProps.maxPromptChars() + 4096, Integer.MAX_VALUE);
        byte[] raw = readBodyCapped(request, bound);
        JsonNode root;
        try {
            root = mapper.readTree(raw);
        } catch (RuntimeException e) {
            // Jackson messages can quote input content — stay generic (M4a rule)
            throw new ChatException(HttpStatus.BAD_REQUEST, "request body is not valid JSON");
        }
        if (root == null || !root.isObject()) {
            throw new ChatException(HttpStatus.BAD_REQUEST, "prompt must be a string");
        }
        return root;
    }

    private static String promptOf(JsonNode root) {
        JsonNode prompt = root.path("prompt");
        if (prompt == null || !prompt.isString()) {
            throw new ChatException(HttpStatus.BAD_REQUEST, "prompt must be a string");
        }
        return prompt.stringValue();
    }

    /**
     * Bounded streaming read — the {@code GatewayController.readBodyCapped}
     * (M4a, security-approved) precedent applied to the chat prompt body: the
     * declared length is checked upfront AND the running total is checked on
     * every chunk, so a {@code Transfer-Encoding: chunked} body (which hides
     * the declared length) can never be buffered whole into the heap. The
     * server stops reading at {@code bound} and answers the clean 400 without
     * consuming the rest of the body.
     */
    private byte[] readBodyCapped(HttpServletRequest request, int bound) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > bound) {
            throw new ChatException(HttpStatus.BAD_REQUEST, "request body too large");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buffer = new byte[8192];
        long total = 0;
        int n;
        try (InputStream in = request.getInputStream()) {
            while ((n = in.read(buffer)) > 0) {
                total += n;
                if (total > bound) {
                    throw new ChatException(HttpStatus.BAD_REQUEST, "request body too large");
                }
                out.write(buffer, 0, n);
            }
        }
        return out.toByteArray();
    }

    /** Session principal guard — identical pattern as every protected controller. */
    private AuthPrincipal currentPrincipal(HttpServletRequest httpRequest) {
        HttpSession session = httpRequest.getSession(false);
        Object principal = (session == null) ? null
                : session.getAttribute(AuthService.SESSION_PRINCIPAL_ATTR);
        if (principal instanceof AuthPrincipal p) {
            return p;
        }
        throw new IllegalStateException("chat request reached controller without session principal");
    }
}
