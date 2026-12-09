package com.keplura.server.chat;

/**
 * Published inside the transaction that deletes one chat, before its row goes. Listeners remove or schedule the
 * removal of their data in the same transaction (TU-07e2: the chat's terminal environment).
 */
public record ConversationDeletingEvent(Long orgId, Long conversationId) {
}
