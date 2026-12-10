package com.keplura.server.terminal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * TU-07e2: control messages to the terminal service that are not tool calls, and the durable deletion jobs.
 *
 * <p>Jobs (T10, T17): idempotent; done only when the service confirms the teardown after its own check. A failure
 * keeps the job open with bounded backoff; jobs open for more than an hour are logged without payload. At start, all
 * open jobs are tried first. Every 5 minutes orphaned rows (a deletion path without the hook) get a job, and the
 * service compares its inventory with the complete list of ACTIVE environments (reverse reconcile).
 */
@Component
public class TerminalMaintenance {
    private static final Logger log = LoggerFactory.getLogger(TerminalMaintenance.class);
    static final int BATCH = 50;

    private final TerminalClient client;
    private final TerminalEnvironments environments;
    private final Supplier<Instant> clock;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "terminal-maintenance");
        t.setDaemon(true);
        return t;
    });
    private long ticks;

    /** Days without use after which the server deletes an environment (the service's own retention is the backup). */
    private final int retentionDays;

    @org.springframework.beans.factory.annotation.Autowired
    public TerminalMaintenance(TerminalClient client, TerminalEnvironments environments,
                               @org.springframework.beans.factory.annotation.Value("${keplura.terminal.retention-days:7}") int retentionDays) {
        this(client, environments, Instant::now, retentionDays);
    }

    TerminalMaintenance(TerminalClient client, TerminalEnvironments environments) {
        this(client, environments, Instant::now, 7);
    }

    TerminalMaintenance(TerminalClient client, TerminalEnvironments environments, Supplier<Instant> clock) {
        this(client, environments, clock, 7);
    }

    TerminalMaintenance(TerminalClient client, TerminalEnvironments environments, Supplier<Instant> clock, int retentionDays) {
        this.client = client;
        this.environments = environments;
        this.clock = clock;
        this.retentionDays = Math.max(1, Math.min(retentionDays, 30));
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        scheduler.scheduleWithFixedDelay(this::tick, 0, 15, TimeUnit.SECONDS);
    }

    @jakarta.annotation.PreDestroy
    void stop() { scheduler.shutdownNow(); }

    /** Every 15 s: due jobs; every 5 minutes: orphans, reverse reconcile, overdue report. */
    void tick() {
        try {
            if (ticks++ % 20 == 0) reconcile();
            runJobs();
        } catch (RuntimeException | Error e) {
            // Never let one failure end the periodic schedule.
            log.warn("terminal maintenance failed ({})", e.getClass().getSimpleName());
        }
    }

    /** Runs the jobs that are due once the deleting transaction committed (best effort; the tick repeats them). */
    public void kickAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { scheduler.execute(TerminalMaintenance.this::runJobsQuietly); }
            });
        }
    }

    private void runJobsQuietly() {
        try { runJobs(); } catch (RuntimeException e) { log.warn("terminal jobs failed ({})", e.getClass().getSimpleName()); }
    }

    /** Returns how many jobs were confirmed. Without the deployment's service, jobs stay open (nothing to tear down here). */
    synchronized int runJobs() {
        if (!client.enabled()) return 0;
        int done = 0;
        for (var job : environments.dueJobs(clock.get(), BATCH)) {
            try {
                var request = TerminalEnvironments.KIND_ATTACHMENT.equals(job.kind())
                        ? client.envelope("deleteAttachment").put("env", job.envId()).put("attachmentId", job.attachmentId())
                        : client.envelope("delete").put("env", job.envId());
                var reply = client.call(request, null, Duration.ofSeconds(120)).json();
                boolean confirmed = TerminalEnvironments.KIND_ATTACHMENT.equals(job.kind())
                        ? reply.path("removed").asBoolean(false) : reply.path("deleted").asBoolean(false);
                if (confirmed) {
                    environments.finish(job, clock.get());
                    done++;
                } else {
                    environments.retryLater(job, clock.get());
                }
            } catch (TerminalClient.TerminalException | RuntimeException e) {
                environments.retryLater(job, clock.get());
            }
        }
        return done;
    }

    synchronized void reconcile() {
        Instant now = clock.get();
        int expired = environments.expire(now.minus(Duration.ofDays(retentionDays)), now);
        if (expired > 0) log.info("terminal retention: {} environment(s) scheduled for deletion", expired);
        int orphans = environments.reconcileOrphans(now);
        if (orphans > 0) log.info("terminal reconcile: {} orphaned environment(s) scheduled for deletion", orphans);
        int overdue = environments.openJobsOlderThan(now.minus(Duration.ofHours(1)));
        if (overdue > 0) log.warn("terminal deletion: {} job(s) open for more than an hour", overdue);
        environments.pruneFinished(now.minus(Duration.ofDays(1)));
        if (!client.enabled()) return;
        // Expired and orphaned environments go through their own jobs (tombstone first); otherwise the service would
        // see them as unknown, and a large batch would trip its mass-deletion guard.
        runJobs();
        try {
            var request = client.envelope("reconcile");
            var active = request.putArray("active");
            var ids = environments.activeEnvIds();
            if (ids.size() > 4096) return; // the service accepts only a complete list; never send a partial one
            ids.forEach(active::add);
            var reply = client.call(request, null, Duration.ofSeconds(120)).json();
            if (reply.path("withheld").asInt(0) > 0) log.warn("terminal reconcile withheld by the service");
        } catch (TerminalClient.TerminalException e) {
            log.warn("terminal reconcile not possible ({})", e.code());
        }
    }

    /**
     * Switch off (T15): after the switch is committed, running commands end with the org's containers. The raised
     * generation already refuses late messages; if the service is unreachable now, idle stop ends them later.
     */
    public void stopOrgAfterCommit(long orgId) {
        if (!client.enabled()) return;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { stopOrg(orgId); }
            });
        } else {
            stopOrg(orgId);
        }
    }

    boolean stopOrg(long orgId) {
        try {
            client.call(client.envelope("stopOrg").put("org", orgId), null, Duration.ofSeconds(60));
            return true;
        } catch (TerminalClient.TerminalException e) {
            log.warn("terminal containers of an org not stopped ({})", e.code());
            return false;
        }
    }
}
