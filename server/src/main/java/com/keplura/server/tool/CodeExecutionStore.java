package com.keplura.server.tool;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * TU-07e1: one client job per code card ({@code code_execution}). The execution id is 256 random bits, handed to
 * the client once over the answer stream; only its SHA-256 is stored. A result is accepted exactly once, only from
 * the bound person, organization, chat, card and HTTP session, and only while the job waits.
 */
public final class CodeExecutionStore {

    public enum Status { WAITING, DONE, EXPIRED, CANCELLED, CONSUMED }

    /** A newly created job: row id and the plain execution id (never stored). */
    public record Created(long id, String executionId) {
        @Override public String toString() { return "Created[" + id + "]"; }
    }

    /** One image as the client sent it (structure already checked). */
    public record Image(String mediaType, byte[] data) {
        @Override public String toString() { return "Image[" + mediaType + ", " + (data == null ? 0 : data.length) + " bytes]"; }
    }

    /** The client's result, already bounded by the controller. */
    public record Submitted(String stdout, String stderr, String result, String error, List<Image> images) { }

    public enum Accepted { OK, NOT_FOUND, CONFLICT }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final tools.jackson.databind.json.JsonMapper mapper = tools.jackson.databind.json.JsonMapper.builder().build();

    public CodeExecutionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getDataSource())));
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String newExecutionId() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public Created create(ToolCallStore.Row card, String sessionHash, Instant now, Duration timeout) {
        String executionId = newExecutionId();
        var keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var st = c.prepareStatement("""
                    insert into code_execution(execution_hash, tool_call_id, conversation_id, prompt_message_id, user_id, org_id,
                      space_id, session_hash, status, created_at, expires_at) values (?,?,?,?,?,?,?,?,'WAITING',?,?)""", new String[]{"id"});
            st.setString(1, sha256(executionId));
            st.setLong(2, card.id());
            st.setLong(3, card.conversationId());
            st.setObject(4, card.promptMessageId());
            st.setLong(5, card.userId());
            st.setLong(6, card.orgId());
            st.setLong(7, card.spaceId());
            st.setString(8, sessionHash);
            st.setTimestamp(9, Timestamp.from(now));
            st.setTimestamp(10, Timestamp.from(now.plus(timeout)));
            return st;
        }, keys);
        return new Created(Objects.requireNonNull(keys.getKey(), "execution id missing").longValue(), executionId);
    }

    public Optional<Status> status(long id) {
        return jdbc.queryForList("select status from code_execution where id=?", String.class, id).stream()
                .findFirst().map(Status::valueOf);
    }

    /** WAITING → EXPIRED; {@code false} if a result (or a cancellation) won the race. */
    public boolean expire(long id, Instant now) {
        return jdbc.update("update code_execution set status='EXPIRED',finished_at=? where id=? and status='WAITING'",
                Timestamp.from(now), id) == 1;
    }

    public boolean cancel(long id, Instant now) {
        return jdbc.update("update code_execution set status='CANCELLED',finished_at=? where id=? and status='WAITING'",
                Timestamp.from(now), id) == 1;
    }

    /** Org switch turned off: every waiting job of the organization ends; later results are refused. */
    public int cancelOrg(long orgId, Instant now) {
        return jdbc.update("update code_execution set status='CANCELLED',finished_at=? where org_id=? and status='WAITING'",
                Timestamp.from(now), orgId);
    }

    /** Stop, a new message or deletion: waiting jobs of the chat end. */
    public int cancelConversation(long conversationId, Instant now) {
        return jdbc.update("update code_execution set status='CANCELLED',finished_at=? where conversation_id=? and status='WAITING'",
                Timestamp.from(now), conversationId);
    }

    /**
     * Accepts one result. Every binding must match: execution id (by hash), card, person, organization, chat and
     * session. A mismatch is {@link Accepted#NOT_FOUND} (no oracle); a job that no longer waits is
     * {@link Accepted#CONFLICT}. Nothing changes in either case.
     */
    public Accepted accept(String executionId, String cardPublicId, long userId, long orgId, long conversationId,
                           String sessionHash, Submitted result, Instant now) {
        if (executionId == null || executionId.length() < 22 || executionId.length() > 128 || cardPublicId == null
                || cardPublicId.length() > 36 || sessionHash == null) return Accepted.NOT_FOUND;
        Accepted outcome = tx.execute(status -> {
            var rows = jdbc.query("""
                    select e.id, e.status, e.expires_at from code_execution e
                    join tool_call t on t.id=e.tool_call_id and t.conversation_id=e.conversation_id and t.user_id=e.user_id
                      and t.org_id=e.org_id and t.space_id=e.space_id and t.adapter=?
                    where e.execution_hash=? and t.public_id=? and e.user_id=? and e.org_id=? and e.conversation_id=?
                      and e.session_hash=?""",
                    (rs, n) -> new Object[]{rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant()},
                    CodeInterpreterToolAdapter.KIND, sha256(executionId), cardPublicId, userId, orgId, conversationId, sessionHash);
            if (rows.isEmpty()) return Accepted.NOT_FOUND;
            long id = (Long) rows.getFirst()[0];
            if (!"WAITING".equals(rows.getFirst()[1]) || !((Instant) rows.getFirst()[2]).isAfter(now)) return Accepted.CONFLICT;
            String json = mapper.createObjectNode().put("stdout", result.stdout()).put("stderr", result.stderr())
                    .put("result", result.result()).put("error", result.error()).toString();
            int won = jdbc.update("""
                    update code_execution set status='DONE',result_json=?,finished_at=? where id=? and status='WAITING' and expires_at>?""",
                    json, Timestamp.from(now), id, Timestamp.from(now));
            if (won != 1) return Accepted.CONFLICT;
            int position = 0;
            for (Image image : result.images()) {
                jdbc.update("insert into code_execution_image(execution_id,position,media_type,data) values(?,?,?,?)",
                        id, position++, image.mediaType(), image.data());
            }
            return Accepted.OK;
        });
        return outcome == null ? Accepted.CONFLICT : outcome;
    }

    /** Reads a DONE result once (DONE → CONSUMED) and deletes the stored copy; empty if it was not DONE. */
    public Optional<Submitted> consume(long id) {
        return Optional.ofNullable(tx.execute(status -> {
            var json = jdbc.queryForList("select result_json from code_execution where id=? and status='DONE'", String.class, id);
            if (json.isEmpty() || jdbc.update("update code_execution set status='CONSUMED',result_json=null where id=? and status='DONE'", id) != 1) {
                return null;
            }
            var images = jdbc.query("select media_type,data from code_execution_image where execution_id=? order by position",
                    (rs, n) -> new Image(rs.getString(1), rs.getBytes(2)), id);
            jdbc.update("delete from code_execution_image where execution_id=?", id);
            var node = mapper.readTree(json.getFirst());
            return new Submitted(node.path("stdout").asString(""), node.path("stderr").asString(""),
                    node.path("result").asString(""), node.path("error").asString(""), images);
        }));
    }

    public void deleteConversation(long conversationId) {
        jdbc.update("delete from code_execution_image where execution_id in (select id from code_execution where conversation_id=?)", conversationId);
        jdbc.update("delete from code_execution where conversation_id=?", conversationId);
    }
}
