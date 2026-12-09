package com.keplura.server.chat;

/** Published inside the transaction that deletes one chat attachment (TU-07e2: copy in the terminal uploads). */
public record AttachmentDeletingEvent(Long conversationId, Long attachmentId) {
}
