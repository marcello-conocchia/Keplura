package com.keplura.server.terminal;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * TU-07e2: {@code terminal_environment} rows (one ACTIVE environment per chat) and durable deletion jobs.
 *
 * <p>Issuance: the row is committed before the first start reaches the terminal service. The row is locked only to check
 * the state and read the generation, never during the runtime call (no DB connection held over waits). Deletion
 * paths change the same row inside the deleting transaction, so issuance and deletion are serialized (T17).
 */
@Component
public class TerminalEnvironments {
    public static final String ACTIVE = "ACTIVE";
    public static final String DELETING = "DELETING";
    public static final String KIND_ENVIRONMENT = "ENVIRONMENT";
    public static final String KIND_ATTACHMENT = "ATTACHMENT";

    public record Environment(long id, String envId, long orgId, long userId, long conversationId, long generation, String state) { }

    public record Job(long id, String kind, String envId, Long attachmentId, int attempts, Instant createdAt) { }

    /** Refusal with a fixed reason; nothing was sent to the terminal service. */
    public static final class Blocked extends Exception {
        public Blocked(String reason) { super(reason, null, false, false); }
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public TerminalEnvironments(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
    }

    private static Environment map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Environment(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getString(7));
    }

    private static final String COLUMNS = "id, env_id, org_id, user_id, conversation_id, generation, state";

    public Optional<Environment> active(long conversationId) {
        return jdbc.query("select " + COLUMNS + " from terminal_environment where active_conversation_id=?",
                (rs, n) -> map(rs), conversationId).stream().findFirst();
    }

    /**
     * Returns the chat's ACTIVE environment, creating it (committed) when missing. Fails with a fixed reason while an
     * attachment deletion job for it is open, or when the row does not belong to this person and org.
     */
    public Environment issue(long orgId, long userId, long conversationId, Instant now) throws Blocked {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                var result = tx.execute(status -> {
                    var rows = jdbc.query("select " + COLUMNS + " from terminal_environment where active_conversation_id=? for update",
                            (rs, n) -> map(rs), conversationId);
                    if (rows.isEmpty()) {
                        String envId = TerminalClient.newId();
                        jdbc.update("""
                                insert into terminal_environment(env_id, org_id, user_id, conversation_id, active_conversation_id,
                                generation, state, created_at, last_used_at) values(?,?,?,?,?,1,?,?,?)""",
                                envId, orgId, userId, conversationId, conversationId, ACTIVE, Timestamp.from(now), Timestamp.from(now));
                        return active(conversationId).orElseThrow();
                    }
                    var env = rows.getFirst();
                    if (env.orgId() != orgId || env.userId() != userId) return null;
                    if (openJob(env.envId(), KIND_ATTACHMENT)) return new Environment(-1, null, 0, 0, 0, 0, null);
                    // Using it counts as use: a retention run during this call must not tear it down (rechecked there).
                    jdbc.update("update terminal_environment set last_used_at=? where env_id=? and state=?", Timestamp.from(now), env.envId(), ACTIVE);
                    return env;
                });
                if (result == null) throw new Blocked("refused");
                if (result.id() < 0) throw new Blocked("attachment-pending");
                return result;
            } catch (DuplicateKeyException race) {
                // A parallel call created it: read it on the next attempt.
            }
        }
        throw new Blocked("busy");
    }

    public void touch(String envId, Instant now) {
        jdbc.update("update terminal_environment set last_used_at=? where env_id=? and state=?", Timestamp.from(now), envId, ACTIVE);
    }

    private boolean openJob(String envId, String kind) {
        Integer count = jdbc.queryForObject("select count(*) from terminal_deletion_job where env_id=? and kind=? and done_at is null",
                Integer.class, envId, kind);
        return count != null && count > 0;
    }

    // ---- deletion (called inside the deleting transaction) ----

    /** Marks the chat's environment DELETING and creates its durable job. Runs in the caller's transaction. */
    public void deleteForConversation(long conversationId, Instant now) {
        for (String envId : jdbc.queryForList("select env_id from terminal_environment where conversation_id=? and state=? for update",
                String.class, conversationId, ACTIVE)) {
            markDeleting(envId, now);
        }
    }

    public void deleteForOrg(long orgId, Instant now) {
        for (String envId : jdbc.queryForList("select env_id from terminal_environment where org_id=? and state=? for update",
                String.class, orgId, ACTIVE)) {
            markDeleting(envId, now);
        }
    }

    public void deleteForMember(long orgId, long userId, Instant now) {
        for (String envId : jdbc.queryForList("select env_id from terminal_environment where org_id=? and user_id=? and state=? for update",
                String.class, orgId, userId, ACTIVE)) {
            markDeleting(envId, now);
        }
    }

    public void markDeleting(String envId, Instant now) {
        int changed = jdbc.update("update terminal_environment set state=?, active_conversation_id=null where env_id=? and state=?",
                DELETING, envId, ACTIVE);
        if (changed == 1) {
            jdbc.update("insert into terminal_deletion_job(kind, env_id, created_at, next_attempt_at) values(?,?,?,?)",
                    KIND_ENVIRONMENT, envId, Timestamp.from(now), Timestamp.from(now));
        }
    }

    /** A deleted attachment: one job per environment of the chat that is still ACTIVE. Caller's transaction. */
    public void deleteAttachment(long conversationId, long attachmentId, Instant now) {
        for (String envId : jdbc.queryForList("select env_id from terminal_environment where conversation_id=? and state=? for update",
                String.class, conversationId, ACTIVE)) {
            jdbc.update("insert into terminal_deletion_job(kind, env_id, attachment_id, created_at, next_attempt_at) values(?,?,?,?,?)",
                    KIND_ATTACHMENT, envId, attachmentId, Timestamp.from(now), Timestamp.from(now));
        }
    }

    /** Raises the generation of every environment of the org (switch off): older messages are refused by the service. */
    public void bumpOrg(long orgId) {
        jdbc.update("update terminal_environment set generation=generation+1 where org_id=? and state=?", orgId, ACTIVE);
    }

    // ---- jobs ----

    public List<Job> dueJobs(Instant now, int limit) {
        return jdbc.query("""
                select id, kind, env_id, attachment_id, attempts, created_at from terminal_deletion_job
                where done_at is null and next_attempt_at<=? order by id""",
                (rs, n) -> new Job(rs.getLong(1), rs.getString(2), rs.getString(3), (Long) rs.getObject(4, Long.class), rs.getInt(5),
                        rs.getTimestamp(6).toInstant()),
                Timestamp.from(now)).stream().limit(limit).toList();
    }

    /** Confirmed by the terminal service. An environment job also removes the row (no data, only bookkeeping, left). */
    public void finish(Job job, Instant now) {
        tx.executeWithoutResult(status -> {
            jdbc.update("update terminal_deletion_job set done_at=? where id=? and done_at is null", Timestamp.from(now), job.id());
            if (KIND_ENVIRONMENT.equals(job.kind())) {
                jdbc.update("delete from terminal_environment where env_id=? and state=?", job.envId(), DELETING);
            }
        });
    }

    /** Bounded backoff: 30 s doubling up to 1 h. */
    public void retryLater(Job job, Instant now) {
        long seconds = Math.min(3600, 30L << Math.min(job.attempts(), 7));
        jdbc.update("update terminal_deletion_job set attempts=attempts+1, next_attempt_at=? where id=? and done_at is null",
                Timestamp.from(now.plusSeconds(seconds)), job.id());
    }

    public List<String> activeEnvIds() {
        return jdbc.queryForList("select env_id from terminal_environment where state=? order by id", String.class, ACTIVE);
    }

    public int openJobsOlderThan(Instant cutoff) {
        Integer count = jdbc.queryForObject("select count(*) from terminal_deletion_job where done_at is null and created_at<?",
                Integer.class, Timestamp.from(cutoff));
        return count == null ? 0 : count;
    }

    /** Old finished jobs carry no data; kept a day for diagnosis. */
    public void pruneFinished(Instant cutoff) {
        jdbc.update("delete from terminal_deletion_job where done_at is not null and done_at<?", Timestamp.from(cutoff));
    }

    /**
     * Retention (design: "Fristablauf" is a server deletion path): ACTIVE rows unused since {@code cutoff} become
     * DELETING with a durable job, so the chat gets a new environment ID next time. IDs are never reused.
     */
    public int expire(Instant cutoff, Instant now) {
        var expired = jdbc.queryForList("select env_id from terminal_environment where state=? and last_used_at<?",
                String.class, ACTIVE, Timestamp.from(cutoff));
        for (String envId : expired) {
            tx.executeWithoutResult(status -> {
                var still = jdbc.queryForList("select env_id from terminal_environment where env_id=? and state=? and last_used_at<? for update",
                        String.class, envId, ACTIVE, Timestamp.from(cutoff));
                if (!still.isEmpty()) markDeleting(envId, now);
            });
        }
        return expired.size();
    }

    /** The service reports the environment as deleted (e.g. its own retention): retire the row with a durable job. */
    public void retire(String envId, Instant now) {
        tx.executeWithoutResult(status -> {
            jdbc.queryForList("select env_id from terminal_environment where env_id=? for update", String.class, envId);
            markDeleting(envId, now);
        });
    }

    /** Orphans: ACTIVE rows whose chat, membership or org is gone (a path without the hook, or a test SQL delete). */
    public int reconcileOrphans(Instant now) {
        var orphans = jdbc.queryForList("""
                select e.env_id from terminal_environment e where e.state=? and (
                  not exists(select 1 from chat_conversation c where c.id=e.conversation_id and c.org_id=e.org_id and c.created_by=e.user_id)
                  or not exists(select 1 from membership m where m.org_id=e.org_id and m.user_id=e.user_id))""",
                String.class, ACTIVE);
        for (String envId : orphans) tx.executeWithoutResult(status -> markDeleting(envId, now));
        return orphans.size();
    }
}
