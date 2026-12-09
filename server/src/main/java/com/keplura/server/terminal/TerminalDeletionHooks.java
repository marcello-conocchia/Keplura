package com.keplura.server.terminal;

import com.keplura.server.chat.AttachmentDeletingEvent;
import com.keplura.server.chat.ConversationDeletingEvent;
import com.keplura.server.org.MemberRemovingEvent;
import com.keplura.server.org.OrgDeletingEvent;
import com.keplura.server.space.SpaceDeletingEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * TU-07e2 (T10, T17): the common deletion hook. Every path that deletes a chat, a space (with its chats), an org, a
 * membership or a chat attachment publishes its event inside the deleting transaction; this listener sets the affected
 * environments to DELETING and creates durable jobs in that same transaction. {@code TerminalDeletionInventoryTest}
 * turns red for a deletion path that does not publish one of these events.
 */
@Component
public class TerminalDeletionHooks {
    private final JdbcTemplate jdbc;
    private final TerminalEnvironments environments;
    private final TerminalMaintenance maintenance;

    public TerminalDeletionHooks(JdbcTemplate jdbc, TerminalEnvironments environments, TerminalMaintenance maintenance) {
        this.jdbc = jdbc;
        this.environments = environments;
        this.maintenance = maintenance;
    }

    @EventListener
    public void onConversationDeleting(ConversationDeletingEvent event) {
        environments.deleteForConversation(event.conversationId(), Instant.now());
        maintenance.kickAfterCommit();
    }

    @EventListener
    public void onSpaceDeleting(SpaceDeletingEvent event) {
        Instant now = Instant.now();
        for (Long chat : jdbc.queryForList("select id from chat_conversation where org_id = ? and space_id = ?",
                Long.class, event.orgId(), event.spaceId())) {
            environments.deleteForConversation(chat, now);
        }
        maintenance.kickAfterCommit();
    }

    @EventListener
    public void onOrgDeleting(OrgDeletingEvent event) {
        environments.deleteForOrg(event.orgId(), Instant.now());
        maintenance.kickAfterCommit();
    }

    @EventListener
    public void onMemberRemoving(MemberRemovingEvent event) {
        environments.deleteForMember(event.orgId(), event.userId(), Instant.now());
        maintenance.kickAfterCommit();
    }

    @EventListener
    public void onAttachmentDeleting(AttachmentDeletingEvent event) {
        environments.deleteAttachment(event.conversationId(), event.attachmentId(), Instant.now());
        maintenance.kickAfterCommit();
    }
}
