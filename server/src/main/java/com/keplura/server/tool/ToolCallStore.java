package com.keplura.server.tool;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Aufrufkarten (TU-02, Tabelle {@code tool_call}). Zustandswechsel sind bedingte UPDATEs, damit
 * ein ausstehender Aufruf genau einmal verbraucht wird (Doppelklick, parallele Entscheidungen,
 * Wiederholung einer HTTP-Anfrage). Keine Zugangsdaten; Argumente und Ergebnis nur für die
 * Person des Chats sichtbar.
 */
@Component
public class ToolCallStore {

    /** Zustände einer Karte. */
    public enum Status {
        /** wartet auf die Bestätigung der Person (nur CRITICAL) */ PENDING,
        /** externer Aufruf begonnen */ RUNNING,
        SUCCEEDED, FAILED,
        /** von der Person abgelehnt */ REJECTED,
        /** vom Server nicht ausgeführt (Prüfung fehlgeschlagen) */ BLOCKED,
        /** Bestätigungsfrist abgelaufen */ EXPIRED,
        /** durch eine neue Nachricht im Chat abgebrochen */ CANCELLED,
        /** Ausgang unklar (z. B. Abbruch während des Aufrufs) — wird nie wiederholt */ UNKNOWN
    }

    /** Frist für eine Bestätigung. */
    public static final Duration CONFIRMATION_TTL = Duration.ofMinutes(10);
    /** Ab hier gilt ein RUNNING ohne Abschluss in der Anzeige als „unklar“. */
    public static final Duration RUNNING_STALE_AFTER = Duration.ofMinutes(5);
    /** Stored result bound (V43 column 20 000; adapters cap their own text lower, see {@link ToolAdapter#maxResultChars()}). */
    static final int MAX_RESULT_CHARS = 19_980;

    /** Vollständige Zeile (serverintern). */
    public record Row(long id, String publicId, long conversationId, Long promptMessageId, long userId, long orgId,
                      long spaceId, String adapter, String toolId, String functionName, String toolName, Long sourceId,
                      String sourceName, ToolRisk risk, String definitionHash, String argumentsJson, Status status,
                      boolean needsConfirmation, String resultText, String error, Instant createdAt,
                      Instant expiresAt, Instant startedAt, boolean superseded, Long parentCallId,boolean disclosureConfirmation) {
    }

    /** Default length of the canonical arguments (= turn limit of ordinary tools). */
    public static final int MAX_ARGUMENTS_JSON = ToolExecutionService.MAX_ARGUMENT_CHARS;
    /** Storage bound of the canonical arguments (V43); a single adapter may allow more than the default. */
    public static final int MAX_STORED_ARGUMENTS_JSON = 48_000;

    /**
     * SQL-Bedingung „Generation noch gültig“ für eine Karte des Chats {@code ?} und der Frage
     * {@code ?}: keine neuere Frage im Chat und kein Stopp, der diese Frage einschließt.
     */
    private static final String CURRENT_GENERATION = """
            not exists (select 1 from chat_message m where m.conversation_id = %1$s and m.role = 'user' and m.id > %2$s)
            and not exists (select 1 from chat_conversation c where c.id = %1$s and c.tool_selection_cutoff >= %2$s)
            and not exists (select 1 from tool_call_stop s where s.conversation_id = %1$s and s.stopped_prompt_id >= %2$s)""";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = JsonMapper.builder().build();

    public ToolCallStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Kanonischer JSON-Text der Argumente oder {@code null}, wenn kein Objekt bzw. zu groß. Nie Ersatzwerte. */
    public String canonical(JsonNode arguments) {
        return canonical(arguments, MAX_ARGUMENTS_JSON);
    }

    /** Like {@link #canonical(JsonNode)} with the tool's own limit (never above {@link #MAX_STORED_ARGUMENTS_JSON}). */
    public String canonical(JsonNode arguments, int limit) {
        if (arguments == null || !arguments.isObject()) return null;
        String text = mapper.writeValueAsString(arguments);
        return text.length() > Math.min(limit, MAX_STORED_ARGUMENTS_JSON) ? null : text;
    }

    /**
     * Legt eine Karte an. {@code argumentsJson} wird exakt so gespeichert (nie ersetzt); {@code null}
     * nur für gesperrte Pläne. PENDING-Karten entstehen nur, solange die Generation der Frage gültig
     * ist (atomar im INSERT); sonst {@link Optional#empty()}. Wirft bei jedem anderen Fehler.
     */
    public Optional<Row> create(ToolContext ctx, Long promptMessageId, ToolDefinition tool, String definitionHash,
                                String argumentsJson, Status status, boolean needsConfirmation, String error, Instant now) {
        return create(ctx, promptMessageId, tool, definitionHash, argumentsJson, status, needsConfirmation, error, now, null);
    }

    public Optional<Row> create(ToolContext ctx, Long promptMessageId, ToolDefinition tool, String definitionHash,
                                String argumentsJson, Status status, boolean needsConfirmation, String error, Instant now,
                                Long parentCallId) {
        return create(ctx,promptMessageId,tool,definitionHash,argumentsJson,status,needsConfirmation,error,now,parentCallId,false);
    }

    public Optional<Row> create(ToolContext ctx, Long promptMessageId, ToolDefinition tool, String definitionHash,
                                String argumentsJson, Status status, boolean needsConfirmation, String error, Instant now,
                                Long parentCallId,boolean disclosureConfirmation) {
        return create(ctx,promptMessageId,tool,definitionHash,argumentsJson,status,needsConfirmation,error,now,parentCallId,disclosureConfirmation,false);
    }

    /**
     * {@code privateArguments}: the arguments may carry values from internal results of this question. They are
     * stored only while the card can still run ({@link #DROP_PRIVATE}); a blocked plan never stores them.
     */
    public Optional<Row> create(ToolContext ctx, Long promptMessageId, ToolDefinition tool, String definitionHash,
                                String argumentsJson, Status status, boolean needsConfirmation, String error, Instant now,
                                Long parentCallId,boolean disclosureConfirmation,boolean privateArguments) {
        if (privateArguments && status != Status.PENDING && status != Status.RUNNING) argumentsJson = null;
        if (argumentsJson != null && argumentsJson.length() > MAX_STORED_ARGUMENTS_JSON) {
            throw new IllegalArgumentException("arguments too large to store exactly");
        }
        if ((status == Status.PENDING || status == Status.RUNNING) && argumentsJson == null) {
            throw new IllegalArgumentException("an executable card needs its exact arguments");
        }
        if (status == Status.PENDING && promptMessageId == null) {
            throw new IllegalArgumentException("a pending card must belong to a question");
        }
        String publicId = UUID.randomUUID().toString();
        String args = argumentsJson;
        Instant expires = status == Status.PENDING ? now.plus(CONFIRMATION_TTL) : null;
        Instant started = status == Status.RUNNING ? now : null;
        String argsJson = args;
        var keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var st = c.prepareStatement("""
                    insert into tool_call (public_id, conversation_id, prompt_message_id, user_id, org_id, space_id,
                      adapter, tool_id, function_name, tool_name, source_id, source_name, risk, definition_hash,
                      fingerprint, arguments_json, status, needs_confirmation, error, created_at, expires_at, started_at, parent_call_id,disclosure_confirmation,private_arguments)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", new String[]{"id"});
            int i = 1;
            st.setString(i++, publicId);
            st.setLong(i++, ctx.conversationId());
            if (promptMessageId == null) st.setNull(i++, Types.BIGINT); else st.setLong(i++, promptMessageId);
            st.setLong(i++, ctx.userId());
            st.setLong(i++, ctx.orgId());
            st.setLong(i++, ctx.spaceId());
            st.setString(i++, tool.adapter());
            st.setString(i++, cap(tool.id(), 300));
            st.setString(i++, cap(tool.functionName(), 64));
            st.setString(i++, cap(tool.toolName(), 128));
            if (tool.sourceId() == null) st.setNull(i++, Types.BIGINT); else st.setLong(i++, tool.sourceId());
            st.setString(i++, cap(tool.sourceName(), 120));
            st.setString(i++, tool.risk() == null ? null : tool.risk().name());
            st.setString(i++, definitionHash);
            st.setString(i++, tool.fingerprint() == null ? null : cap(tool.fingerprint(), 64));
            st.setString(i++, argsJson);
            st.setString(i++, status.name());
            st.setBoolean(i++, needsConfirmation);
            st.setString(i++, error == null ? null : cap(error, 300));
            st.setTimestamp(i++, Timestamp.from(now));
            st.setTimestamp(i++, expires == null ? null : Timestamp.from(expires));
            st.setTimestamp(i++, started == null ? null : Timestamp.from(started));
            if (parentCallId == null) st.setNull(i++, Types.BIGINT); else st.setLong(i++, parentCallId);
            st.setBoolean(i++,disclosureConfirmation);
            st.setBoolean(i,privateArguments);
            return st;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey(), "tool_call id missing").longValue();
        if (status == Status.PENDING) {
            // Superseded meanwhile (newer question or stop)? Then it never becomes decidable. The
            // decision itself re-checks the generation atomically, so this only keeps the card honest.
            int cancelled = jdbc.update("update tool_call set status = 'CANCELLED', decided_at = ?, " + DROP_PRIVATE + " where id = ? and status = 'PENDING' and not ("
                    + CURRENT_GENERATION.formatted("tool_call.conversation_id", "tool_call.prompt_message_id") + ")",
                    Timestamp.from(now), id);
            if (cancelled == 1) return Optional.empty();
        }
        return Optional.of(find(id).orElseThrow());
    }

    /*
     * Private arguments live only while a card can still run. They are dropped IN THE SAME UPDATE as the status
     * change, never in a second statement: always for READ (the result is a reference or was disclosed with
     * confirmation), and for WRITE/CRITICAL whenever nothing was executed. An executed confirmed action keeps its
     * exact arguments as the record of what was done (and for the duplicate guard of TU-03c).
     */
    /** SET fragment for transitions into a state in which nothing was executed (cancelled, expired, rejected, blocked). */
    static final String DROP_PRIVATE = "arguments_json = case when private_arguments = true then null else arguments_json end";
    /** SET fragment after an execution attempt: READ drops, an attempted WRITE/CRITICAL keeps its record. */
    static final String DROP_PRIVATE_READ =
            "arguments_json = case when private_arguments = true and (risk is null or risk = 'READ') then null else arguments_json end";

    /**
     * Durable cleanup for cards whose normal transition never happened (crash while RUNNING, unanswered proposal).
     * Never re-executes anything and keeps an unclear RUNNING state as it is (shown as UNKNOWN).
     * {@code conversationId == null}: all chats.
     */
    public int sweepPrivate(Long conversationId, Instant now) {
        String scope = conversationId == null ? "" : " and conversation_id = " + conversationId.longValue();
        Timestamp ts = Timestamp.from(now);
        int n = jdbc.update("update tool_call set status = 'EXPIRED', decided_at = ?, " + DROP_PRIVATE
                + " where status = 'PENDING' and expires_at <= ?" + scope, ts, ts);
        n += jdbc.update("update tool_call set arguments_json = null where private_arguments = true and arguments_json is not null"
                + " and status = 'RUNNING' and (risk is null or risk = 'READ') and started_at < ?" + scope,
                Timestamp.from(now.minus(RUNNING_STALE_AFTER)));
        n += jdbc.update("update tool_call set arguments_json = null where private_arguments = true and arguments_json is not null"
                + " and status not in ('PENDING','RUNNING')"
                + " and (risk is null or risk = 'READ' or status in ('REJECTED','CANCELLED','EXPIRED','BLOCKED'))" + scope);
        return n;
    }

    public Optional<Row> find(long id) {
        return jdbc.query(SELECT + " where id = ?", ROWS, id).stream().findFirst();
    }

    /** Karte nur für genau diese Person, Organisation und diesen Chat. */
    public Optional<Row> findOwned(String publicId, long userId, long orgId, long conversationId) {
        if (publicId == null || publicId.length() > 36) return Optional.empty();
        return jdbc.query(SELECT + " where public_id = ? and user_id = ? and org_id = ? and conversation_id = ?",
                ROWS, publicId, userId, orgId, conversationId).stream().findFirst();
    }

    public List<Row> listOwned(long userId, long orgId, long conversationId) {
        return jdbc.query(SELECT + " where user_id = ? and org_id = ? and conversation_id = ? order by created_at, id",
                ROWS, userId, orgId, conversationId);
    }

    public List<Row> forQuestion(ToolContext ctx, long promptMessageId) {
        return jdbc.query(SELECT + " where user_id=? and org_id=? and conversation_id=? and prompt_message_id=?",
                ROWS, ctx.userId(), ctx.orgId(), ctx.conversationId(), promptMessageId);
    }

    /** A server-bound question is live only until a newer question or Stop supersedes it. */
    public boolean isCurrentQuestion(long conversationId, long promptMessageId) {
        return jdbc.queryForObject("select count(*) from chat_message q where q.id = ? and q.conversation_id = ? and q.role = 'user' and "
                + CURRENT_GENERATION.formatted("q.conversation_id", "q.id"), Integer.class,
                promptMessageId, conversationId) == 1;
    }

    /** Explicit Stop only; a newer question does not cancel an already delivered normal answer. */
    public boolean wasQuestionStopped(long conversationId, long promptMessageId) {
        return jdbc.queryForObject("select count(*) from tool_call_stop where conversation_id = ? and stopped_prompt_id >= ?",
                Integer.class, conversationId, promptMessageId) > 0;
    }

    /** Bounded previous confirmed results; authorization is rechecked by ToolExecutionService. */
    public List<Row> completedBefore(long userId, long orgId, long conversationId, long promptMessageId) {
        return jdbc.query(SELECT + " where user_id = ? and org_id = ? and conversation_id = ?"
                + " and prompt_message_id < ? and needs_confirmation = true and status = 'SUCCEEDED'"
                + " order by id desc limit 8", ROWS, userId, orgId, conversationId, promptMessageId);
    }

    /**
     * Verbraucht eine ausstehende Bestätigung atomar: PENDING → {@code next}, nur wenn noch nicht
     * abgelaufen. {@code true} genau für den einen Aufrufer, der den Wechsel bekommen hat.
     */
    public boolean claimPending(long id, Status next, Instant now) {
        // Running additionally requires the question's generation to be current, atomically.
        String generation = next == Status.RUNNING
                ? " and prompt_message_id is not null and "
                  + CURRENT_GENERATION.formatted("tool_call.conversation_id", "tool_call.prompt_message_id") : "";
        String drop = next == Status.RUNNING ? "" : ", " + DROP_PRIVATE;
        return jdbc.update("update tool_call set status = ?, decided_at = ?, started_at = ?" + drop
                + " where id = ? and status = 'PENDING' and expires_at > ?" + generation,
                next.name(), Timestamp.from(now), next == Status.RUNNING ? Timestamp.from(now) : null,
                id, Timestamp.from(now)) == 1;
    }

    /** Ausstehende Karte endgültig abbrechen (z. B. Generation überholt). */
    public boolean cancel(long id, Instant now) {
        return jdbc.update("update tool_call set status = 'CANCELLED', decided_at = ?, " + DROP_PRIVATE + " where id = ? and status = 'PENDING'",
                Timestamp.from(now), id) == 1;
    }

    /**
     * Stopp im Chat: alle Pläne bis einschließlich der neuesten Frage werden ungültig — auch solche,
     * die ein noch laufender Turn erst später anlegen würde. Offene Karten werden abgebrochen.
     */
    public void stop(long conversationId, Instant now) {
        Long latest = jdbc.queryForObject(
                "select max(id) from chat_message where conversation_id = ? and role = 'user'", Long.class, conversationId);
        long stopped = latest == null ? 0L : latest;
        int updated = jdbc.update("update tool_call_stop set stopped_prompt_id = ?, stopped_at = ? where conversation_id = ? and stopped_prompt_id <= ?",
                stopped, Timestamp.from(now), conversationId, stopped);
        if (updated == 0) {
            try {
                jdbc.update("insert into tool_call_stop (conversation_id, stopped_prompt_id, stopped_at) values (?, ?, ?)",
                        conversationId, stopped, Timestamp.from(now));
            } catch (org.springframework.dao.DuplicateKeyException race) {
                jdbc.update("update tool_call_stop set stopped_prompt_id = ?, stopped_at = ? where conversation_id = ? and stopped_prompt_id <= ?",
                        stopped, Timestamp.from(now), conversationId, stopped);
            }
        }
        jdbc.update("update tool_call set status = 'CANCELLED', decided_at = ?, " + DROP_PRIVATE + " where conversation_id = ? and status = 'PENDING' and prompt_message_id <= ?",
                Timestamp.from(now), conversationId, stopped);
    }

    /** Selection changes invalidate the old generation and drop private arguments from its open cards. */
    void cancelBeforeSelectionChange(long conversationId, Instant now) {
        jdbc.update("update tool_call set status = 'CANCELLED', decided_at = ?, " + DROP_PRIVATE + " " + """
                 where conversation_id = ? and status = 'PENDING' and prompt_message_id <=
                 (select tool_selection_cutoff from chat_conversation where id = ?)""",
                Timestamp.from(now), conversationId, conversationId);
    }

    /** Bereits verbrauchte Werkzeugzeit aller Aufrufe derselben Frage (laufende bis {@code now}). */
    public Duration timeUsed(long conversationId, long promptMessageId, Instant now) {
        Duration total = Duration.ZERO;
        List<Duration> spans = jdbc.query("""
                select started_at, finished_at from tool_call
                where conversation_id = ? and prompt_message_id = ? and started_at is not null""", (rs, n) -> {
            Instant start = rs.getTimestamp(1).toInstant();
            Timestamp fin = rs.getTimestamp(2);
            Instant end = fin == null ? now : fin.toInstant();
            return end.isAfter(start) ? Duration.between(start, end) : Duration.ZERO;
        }, conversationId, promptMessageId);
        for (Duration d : spans) total = total.plus(d);
        return total;
    }

    /** Abgelaufene ausstehende Karte endgültig als EXPIRED markieren. */
    public boolean expire(long id, Instant now) {
        return jdbc.update("update tool_call set status = 'EXPIRED', decided_at = ?, " + DROP_PRIVATE + " where id = ? and status = 'PENDING' and expires_at <= ?",
                Timestamp.from(now), id, Timestamp.from(now)) == 1;
    }

    /** Neue Nachricht im Chat: alle noch offenen Bestätigungen dieses Chats abbrechen. */
    public int cancelPending(long userId, long conversationId, Instant now) {
        // Older turns that plan later are refused by the generation guard in create/claim.
        return jdbc.update("update tool_call set status = 'CANCELLED', decided_at = ?, " + DROP_PRIVATE + " where user_id = ? and conversation_id = ? and status = 'PENDING'",
                Timestamp.from(now), userId, conversationId);
    }

    /** Abschluss eines RUNNING-Aufrufs (nur aus RUNNING heraus). */
    public void finish(long id, Status status, String resultText, String error, Instant now) {
        String result = resultText;
        if (result != null && result.length() > MAX_RESULT_CHARS) result = result.substring(0, MAX_RESULT_CHARS) + "\n[gekürzt]";
        // BLOCKED from RUNNING = never started: dropped like any other non-executed state.
        String drop = status == Status.BLOCKED ? DROP_PRIVATE : DROP_PRIVATE_READ;
        jdbc.update("update tool_call set status = ?, result_text = ?, error = ?, finished_at = ?, " + drop + " where id = ? and status = 'RUNNING'",
                status.name(), result, error == null ? null : cap(error, 300), Timestamp.from(now), id);
    }

    /** TU-07e2: full arguments of a projected card (with the SHA-256 of exactly this text). */
    public void savePayload(Row card, String argumentsJson, String sha256, String preview) {
        jdbc.update("insert into tool_call_payload(tool_call_id, conversation_id, prompt_message_id, arguments_json, sha256, preview, created_at) values(?,?,?,?,?,?,?)",
                card.id(), card.conversationId(), card.promptMessageId(), argumentsJson, sha256, preview, Timestamp.from(Instant.now()));
    }

    /** Short preview of the payload for the card (never the whole content). */
    public Optional<String> payloadPreview(long cardId) {
        return jdbc.query("select preview from tool_call_payload where tool_call_id = ?", (rs, n) -> rs.getString(1), cardId)
                .stream().filter(java.util.Objects::nonNull).findFirst();
    }

    /** Full arguments of the card, only when their hash still matches the stored one. */
    public Optional<String> payload(long cardId) {
        return jdbc.query("select arguments_json, sha256 from tool_call_payload where tool_call_id = ?",
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2)}, cardId).stream()
                .filter(p -> sha256(p[0]).equals(p[1])).map(p -> p[0]).findFirst();
    }

    /**
     * Full arguments of a card for exactly its owner, organization and chat, while the person is still a member and
     * the hash matches; otherwise empty (the caller answers 404).
     */
    public Optional<String> ownedPayload(String publicId, long userId, long orgId, long conversationId) {
        if (publicId == null || publicId.length() != 36) return Optional.empty();
        return jdbc.query("""
                select p.arguments_json, p.sha256 from tool_call_payload p
                join tool_call t on t.id=p.tool_call_id and t.conversation_id=p.conversation_id
                join chat_conversation c on c.id=t.conversation_id and c.org_id=t.org_id and c.created_by=t.user_id
                where t.public_id=? and t.user_id=? and t.org_id=? and t.conversation_id=?
                and exists(select 1 from membership m where m.org_id=c.org_id and m.user_id=c.created_by)""",
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2)}, publicId, userId, orgId, conversationId).stream()
                .filter(p -> sha256(p[0]).equals(p[1])).map(p -> p[0]).findFirst();
    }

    public int payloadsOfQuestion(long conversationId, long promptMessageId) {
        Integer n = jdbc.queryForObject("select count(*) from tool_call_payload where conversation_id = ? and prompt_message_id = ?",
                Integer.class, conversationId, promptMessageId);
        return n == null ? 0 : n;
    }

    public static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public void deleteConversation(long conversationId) {
        jdbc.update("delete from tool_call where conversation_id = ?", conversationId);
        jdbc.update("delete from tool_call_stop where conversation_id = ?", conversationId);
    }

    /** Anzeigezustand: abgelaufene PENDING als EXPIRED, hängende RUNNING als UNKNOWN (ohne DB-Änderung). */
    public static Status effectiveStatus(Row r, Instant now) {
        if (r.status() == Status.PENDING && r.superseded()) return Status.CANCELLED;
        if (r.status() == Status.PENDING && r.expiresAt() != null && !r.expiresAt().isAfter(now)) return Status.EXPIRED;
        if (r.status() == Status.RUNNING && r.startedAt() != null
                && r.startedAt().plus(RUNNING_STALE_AFTER).isBefore(now)) return Status.UNKNOWN;
        return r.status();
    }

    private static final String SELECT = """
            select id, public_id, conversation_id, prompt_message_id, user_id, org_id, space_id, adapter, tool_id,
              function_name, tool_name, source_id, source_name, risk, definition_hash, arguments_json, status,
              needs_confirmation, result_text, error, created_at, expires_at, started_at,
              case when prompt_message_id is null then false when (""" + " "
            + CURRENT_GENERATION.formatted("tool_call.conversation_id", "tool_call.prompt_message_id")
            + ") then false else true end as superseded, parent_call_id,disclosure_confirmation from tool_call";

    private static final RowMapper<Row> ROWS = (rs, n) -> {
        long prompt = rs.getLong(4);
        Long promptId = rs.wasNull() ? null : prompt;
        long source = rs.getLong(12);
        Long sourceId = rs.wasNull() ? null : source;
        Status status;
        try {
            status = Status.valueOf(rs.getString(17));
        } catch (IllegalArgumentException e) {
            status = Status.UNKNOWN;
        }
        return new Row(rs.getLong(1), rs.getString(2), rs.getLong(3), promptId, rs.getLong(5), rs.getLong(6),
                rs.getLong(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11), sourceId,
                rs.getString(13), ToolRisk.parse(rs.getString(14)), rs.getString(15), rs.getString(16), status,
                rs.getBoolean(18), rs.getString(19), rs.getString(20), instant(rs.getTimestamp(21)),
                instant(rs.getTimestamp(22)), instant(rs.getTimestamp(23)), rs.getBoolean(24), rs.getObject(25, Long.class),rs.getBoolean(26));
    };

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static String cap(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) : s;
    }
}
