package com.platform.core.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The wallet of a user exists and holds the onboarding credit. Appended to the outbox in the same ACID transaction as
 * the wallet and published to {@code wallet.lifecycle.events}; identity then moves the user PROVISIONING to ACTIVE.
 */
public record WalletProvisionedEvent(UUID userId, UUID walletId, Instant provisionedAt) {

    public static final String EVENT_TYPE = "WALLET_PROVISIONED";

    public WalletProvisionedEvent {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(walletId, "walletId");
        Objects.requireNonNull(provisionedAt, "provisionedAt");
    }

    /** JSON payload: only UUIDs and an ISO-8601 instant, so plain concatenation cannot produce invalid JSON. */
    public String toPayload() {
        return "{\"userId\":\"" + userId + "\",\"walletId\":\"" + walletId + "\",\"provisionedAt\":\""
                + provisionedAt + "\"}";
    }
}
