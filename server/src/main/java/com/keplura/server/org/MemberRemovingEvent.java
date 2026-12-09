package com.keplura.server.org;

/** Published inside the transaction that removes a person from an org (leave or removal by an owner). */
public record MemberRemovingEvent(Long orgId, Long userId) {
}
