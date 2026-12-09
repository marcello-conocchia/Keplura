package com.keplura.server.terminal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;

/** TU-07e2: control messages to the terminal service that are not tool calls (stop an org's containers). */
@Component
public class TerminalMaintenance {
    private static final Logger log = LoggerFactory.getLogger(TerminalMaintenance.class);

    private final TerminalClient client;

    public TerminalMaintenance(TerminalClient client) {
        this.client = client;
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
